package com.example.data.ai

import android.util.Base64
import com.example.BuildConfig
import com.example.data.mcp.RingRepository
import com.example.data.model.ClaudeOAuthCredentials
import com.example.data.model.ClaudeOAuthSource
import com.example.data.network.HttpClients
import com.example.data.store.RingConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private const val CLAUDE_OAUTH_CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"
private const val CLAUDE_OAUTH_TOKEN_URL = "https://api.anthropic.com/v1/oauth/token"
private const val SECRETS_DEFAULT_PLACEHOLDER = "CLAUDE_OAUTH_JSON_DEFAULT_VALUE"

class ClaudeOAuthManager(
    private val configStore: RingConfigStore,
    private val repository: RingRepository
) {
    private val refreshMutex = Mutex()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Invoked (outside refreshMutex) whenever S23 rotates a single-use Anthropic refresh token.
     * Used by RingHubViewModel to sync the rotated token back to omarchy PC if both share the session.
     */
    @Volatile
    var onTokenRotated: (suspend (oldRefreshToken: String, updated: ClaudeOAuthCredentials) -> Unit)? = null

    companion object {
        internal fun shouldOverwritePcCredentials(
            localCreds: ClaudeOAuthCredentials,
            remoteExpiresAtMs: Long,
            forceOverwrite: Boolean
        ): Boolean {
            if (forceOverwrite) return true
            if (remoteExpiresAtMs <= 0L) return true
            return localCreds.expiresAtMs >= remoteExpiresAtMs
        }

        internal fun shouldAutoSyncRotatedToken(
            oldRefreshToken: String,
            remoteCreds: ClaudeOAuthCredentials?
        ): Boolean {
            if (remoteCreds == null || oldRefreshToken.isBlank()) return false
            return remoteCreds.refreshToken == oldRefreshToken
        }
    }

    fun getSecretsFallbackRaw(): String? {
        val raw = BuildConfig.CLAUDE_OAUTH_JSON.trim()
        return if (raw.isBlank() || raw == SECRETS_DEFAULT_PLACEHOLDER) null else raw
    }

    fun hasSecretsFallback(): Boolean = getSecretsFallbackRaw() != null

    suspend fun seedFromSecretsIfNeeded(): ClaudeOAuthCredentials? = withContext(Dispatchers.IO) {
        val existing = configStore.claudeOAuthFlow.first()
        if (existing != null) return@withContext existing
        val cfg = configStore.configFlow.first()
        if (!cfg.allowBuildConfigSecretsFallback) return@withContext null
        val cleared = configStore.claudeOAuthClearedFlow.first()
        if (cleared) return@withContext null
        val fallbackRaw = getSecretsFallbackRaw() ?: return@withContext null
        val parsed = ClaudeOAuthCredentials.parseFlexible(fallbackRaw, ClaudeOAuthSource.SECRETS).getOrNull()
            ?: return@withContext null
        configStore.saveClaudeOAuth(parsed)
        parsed
    }

    suspend fun reloadFromSecrets(): Result<ClaudeOAuthCredentials> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = getSecretsFallbackRaw()
                ?: throw IllegalStateException("CLAUDE_OAUTH_JSON is not set in AI Studio Secrets.")
            val parsed = ClaudeOAuthCredentials.parseFlexible(raw, ClaudeOAuthSource.SECRETS).getOrThrow()
            configStore.saveClaudeOAuth(parsed)
            parsed
        }
    }

    suspend fun importFromJson(
        rawJson: String,
        source: ClaudeOAuthSource = ClaudeOAuthSource.IMPORTED
    ): Result<ClaudeOAuthCredentials> = withContext(Dispatchers.IO) {
        val parsed = ClaudeOAuthCredentials.parseFlexible(rawJson, source)
        parsed.onSuccess { configStore.saveClaudeOAuth(it) }
        parsed
    }

    suspend fun clearSession() {
        configStore.clearClaudeOAuth(markCleared = true)
    }

    suspend fun ensureFreshCredentials(forceRefresh: Boolean = false): Result<ClaudeOAuthCredentials> =
        withContext(Dispatchers.IO) {
            var rotatedPair: Pair<String, ClaudeOAuthCredentials>? = null
            val result = refreshMutex.withLock {
                runCatching {
                    val current = seedFromSecretsIfNeeded()
                        ?: throw IllegalStateException("No Claude OAuth credentials configured. Import .credentials.json in Routes & Settings.")
                    if (!forceRefresh && !current.needsRefresh()) {
                        return@runCatching current
                    }
                    if (current.refreshToken.isBlank()) {
                        if (forceRefresh) {
                            throw IllegalStateException("Stored token has no refreshToken (access-only token). Import full ~/.claude/.credentials.json to auto-refresh.")
                        }
                        if (!current.isExpired()) return@runCatching current
                        throw IllegalStateException("Claude OAuth token expired and has no refreshToken. Re-import ~/.claude/.credentials.json or add an API key.")
                    }

                    val cfg = configStore.configFlow.first()
                    val base = cfg.anthropicApiBaseUrl.trim().trimEnd('/').ifBlank { "https://api.anthropic.com" }
                    val tokenUrl = if (base == "https://api.anthropic.com") CLAUDE_OAUTH_TOKEN_URL else "$base/v1/oauth/token"

                    val body = JSONObject()
                        .put("grant_type", "refresh_token")
                        .put("refresh_token", current.refreshToken)
                        .put("client_id", CLAUDE_OAUTH_CLIENT_ID)

                    val reqBuilder = Request.Builder()
                        .url(tokenUrl)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                    if (cfg.claudeCliHeadersEnabled) {
                        reqBuilder.header("User-Agent", "claude-cli/2.1.2")
                    }
                    val req = reqBuilder
                        .post(body.toString().toRequestBody(jsonMediaType))
                        .build()

                    val respJson = HttpClients.commandClient.newCall(req).execute().use { resp ->
                        val str = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("Claude OAuth refresh HTTP ${resp.code}: ${str.take(300)}")
                        }
                        JSONObject(str)
                    }

                    val newAccess = respJson.optString("access_token", "").trim()
                    if (newAccess.isBlank()) {
                        throw IllegalStateException("Claude OAuth refresh response missing access_token")
                    }
                    val newRefresh = respJson.optString("refresh_token", "").trim()
                        .ifBlank { current.refreshToken }
                    val expiresInSec = respJson.optLong("expires_in", 28_800L).coerceAtLeast(60L)
                    val newExpiresAt = System.currentTimeMillis() + (expiresInSec * 1000L)
                    val newScopes = respJson.optString("scope", "")
                        .split(" ")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .ifEmpty { current.scopes }

                    val updated = current.copy(
                        accessToken = newAccess,
                        refreshToken = newRefresh,
                        expiresAtMs = newExpiresAt,
                        scopes = newScopes,
                        source = ClaudeOAuthSource.REFRESHED
                    )
                    configStore.saveClaudeOAuth(updated)
                    if (newRefresh != current.refreshToken || newAccess != current.accessToken) {
                        rotatedPair = current.refreshToken to updated
                    }
                    updated
                }
            }
            rotatedPair?.let { (oldRefresh, updated) ->
                runCatching { onTokenRotated?.invoke(oldRefresh, updated) }
            }
            result
        }

    private suspend fun readRemotePcCredentials(ctx: RingContextSnapshot): ClaudeOAuthCredentials? {
        val cmd = """
            if [ -f ~/.claude/.credentials.json ]; then
                cat ~/.claude/.credentials.json
            else
                echo "__NO_CREDS_FILE__"
            fi
        """.trimIndent()
        val out = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
        if (!out.success || out.output.contains("__NO_CREDS_FILE__")) return null
        return ClaudeOAuthCredentials.parseFlexible(out.output, ClaudeOAuthSource.PC_SYNC).getOrNull()
    }

    private suspend fun writeRemotePcCredentialsWithBackup(
        ctx: RingContextSnapshot,
        creds: ClaudeOAuthCredentials
    ): Pair<Boolean, String> {
        val filePayload = creds.toCredentialsFileJson()
        val b64 = Base64.encodeToString(filePayload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cmd = """
            mkdir -p ~/.claude && chmod 700 ~/.claude
            if [ -f ~/.claude/.credentials.json ]; then
                cp -f ~/.claude/.credentials.json ~/.claude/.credentials.json.bak
                chmod 600 ~/.claude/.credentials.json.bak
            fi
            printf '%s' '$b64' | base64 -d > ~/.claude/.credentials.json.tmp
            chmod 600 ~/.claude/.credentials.json.tmp
            mv ~/.claude/.credentials.json.tmp ~/.claude/.credentials.json
            echo "__SYNCED_CLAUDE_CREDS__"
            if command -v claude >/dev/null 2>&1; then
                claude auth status 2>&1 || true
            fi
        """.trimIndent()
        val out = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
        return (out.success && out.output.contains("__SYNCED_CLAUDE_CREDS__")) to "${out.routeUsed}|${out.output.take(240)}"
    }

    /**
     * When S23 rotates a single-use refresh token, update omarchy PC ONLY if PC still holds
     * the exact same old refresh token — preventing logout collision without overwriting unrelated PC logins.
     */
    suspend fun syncRotatedTokenToPcIfMatching(
        ctx: RingContextSnapshot,
        oldRefreshToken: String,
        updated: ClaudeOAuthCredentials
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val remote = readRemotePcCredentials(ctx)
            if (!shouldAutoSyncRotatedToken(oldRefreshToken, remote)) {
                return@runCatching false
            }
            val (ok, detail) = writeRemotePcCredentialsWithBackup(ctx, updated)
            if (!ok) {
                throw IllegalStateException("Rotated token sync failed ($detail)")
            }
            true
        }
    }

    suspend fun pushToPc(ctx: RingContextSnapshot, forceOverwrite: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val activeCreds = ensureFreshCredentials(forceRefresh = false).getOrThrow()
            val remote = readRemotePcCredentials(ctx)
            if (remote != null && !shouldOverwritePcCredentials(activeCreds, remote.expiresAtMs, forceOverwrite)) {
                throw IllegalStateException(
                    "omarchy PC has a newer Claude OAuth session (${remote.expirySummary()}). Tap 'Pull ← PC' so you don't log out PC."
                )
            }
            val (ok, detail) = writeRemotePcCredentialsWithBackup(ctx, activeCreds)
            if (!ok) {
                throw IllegalStateException("PC sync failed: $detail")
            }
            val routeLabel = detail.substringBefore('|')
            "Synced to omarchy ~/.claude/.credentials.json via $routeLabel (backup saved as .bak)"
        }
    }

    suspend fun pullFromPc(ctx: RingContextSnapshot): Result<ClaudeOAuthCredentials> = withContext(Dispatchers.IO) {
        runCatching {
            val cmd = """
                if [ -f ~/.claude/.credentials.json ]; then
                    cat ~/.claude/.credentials.json
                else
                    echo "__NO_CREDS_FILE__"
                fi
            """.trimIndent()
            val out = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
            if (!out.success) {
                throw IllegalStateException("PC unreachable (${out.routeUsed}): ${out.output.take(200)}")
            }
            if (out.output.contains("__NO_CREDS_FILE__")) {
                throw IllegalStateException("~/.claude/.credentials.json not found on omarchy")
            }
            importFromJson(out.output, ClaudeOAuthSource.PC_SYNC).getOrThrow()
        }
    }
}
