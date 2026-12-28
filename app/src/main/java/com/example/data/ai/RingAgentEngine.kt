package com.example.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import com.example.data.mcp.RingRepository
import com.example.data.model.A8HealthSnapshot
import com.example.data.model.AgentBackend
import com.example.data.model.AgentMessage
import com.example.data.model.AgentTraceStep
import com.example.data.model.ClaudeAuthPreference
import com.example.data.model.ClaudeAuthState
import com.example.data.model.DEFAULT_CLAUDE_API_MODEL
import com.example.data.model.DEFAULT_CLAUDE_API_MODELS
import com.example.data.model.DEFAULT_GEMINI_FALLBACK_MODEL
import com.example.data.model.DEFAULT_GEMINI_PRIMARY_MODEL
import com.example.data.model.DEFAULT_NVIDIA_MODEL
import com.example.data.model.DEFAULT_NVIDIA_MODELS
import com.example.data.model.MacroEntity
import com.example.data.model.NodeId
import com.example.data.model.PcHealthSnapshot
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.ServerKind
import com.example.data.network.HttpClients
import com.example.data.transfer.FileTransferManager
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.Part
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray as KxJsonArray
import kotlinx.serialization.json.JsonElement as KxJsonElement
import kotlinx.serialization.json.JsonNull as KxJsonNull
import kotlinx.serialization.json.JsonObject as KxJsonObject
import kotlinx.serialization.json.JsonPrimitive as KxJsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put as kxPut
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "RingAgentEngine"
private const val PRIMARY_TIMEOUT_MS = 30_000L
private const val FALLBACK_TIMEOUT_MS = 40_000L
private const val HISTORY_WINDOW = 12
private const val HISTORY_CHAR_LIMIT = 2_000
private const val TOOL_OUTPUT_CHAR_LIMIT = 12_000

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class RingContextSnapshot(
    val config: RingConfig,
    val pcRoute: ResolvedRoute,
    val a8Route: ResolvedRoute,
    val pcHealth: PcHealthSnapshot,
    val a8Health: A8HealthSnapshot,
    val macros: List<MacroEntity>
)

class RingAgentEngine(
    private val repository: RingRepository,
    private val transferManager: FileTransferManager,
    private val claudeOAuthManager: ClaudeOAuthManager
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val geminiModelCache = ConcurrentHashMap<String, GenerativeModel>()

    private val geminiTools: Tool by lazy {
        Tool.functionDeclarations(buildGeminiFunctionDeclarations())
    }

    private fun buildGeminiFunctionDeclarations(): List<FunctionDeclaration> = listOf(
        FunctionDeclaration(
            name = "get_ring_status",
            description = "Fetch live PC, A8, and S23 connectivity & health snapshot.",
            parameters = emptyMap()
        ),
        FunctionDeclaration(
            name = "run_pc_shell",
            description = "Run unrestricted bash command on omarchy PC (auto-fails over & pivots via A8).",
            parameters = mapOf(
                "command" to Schema.string("Shell command to execute on omarchy PC."),
                "force_pivot_via_a8" to Schema.boolean("Force routing through Galaxy A8 pivot.")
            ),
            optionalParameters = listOf("force_pivot_via_a8")
        ),
        FunctionDeclaration(
            name = "run_a8_shell",
            description = "Run unrestricted sh command as root on Galaxy A8.",
            parameters = mapOf(
                "command" to Schema.string("Shell command to execute on Galaxy A8."),
                "force_pivot_via_pc" to Schema.boolean("Force routing through omarchy PC pivot.")
            ),
            optionalParameters = listOf("force_pivot_via_pc")
        ),
        FunctionDeclaration(
            name = "list_mcp_tools",
            description = "List tools on TUNNEL_HUB, OMARCHY, A8_MCP, or a custom MCP URL.",
            parameters = mapOf(
                "server" to Schema.string("Server alias (TUNNEL_HUB, OMARCHY, A8_MCP) or full URL.")
            )
        ),
        FunctionDeclaration(
            name = "call_mcp_tool",
            description = "Invoke an MCP tool on TUNNEL_HUB, OMARCHY, A8_MCP, or a custom URL.",
            parameters = mapOf(
                "server" to Schema.string("Server alias (TUNNEL_HUB, OMARCHY, A8_MCP) or full URL."),
                "tool_name" to Schema.string("Exact MCP tool name to invoke."),
                "arguments_json" to Schema.string("JSON object string of arguments for the tool.")
            ),
            optionalParameters = listOf("arguments_json")
        ),
        FunctionDeclaration(
            name = "list_files",
            description = "List directory entries on S23, PC, or A8.",
            parameters = mapOf(
                "node" to Schema.enumeration(listOf("S23", "PC", "A8"), "Target node."),
                "path" to Schema.string("Directory path (or app://downloads / SAF URI on S23).")
            )
        ),
        FunctionDeclaration(
            name = "read_file",
            description = "Read a text file (size-guarded up to 1 MiB) from S23, PC, or A8.",
            parameters = mapOf(
                "node" to Schema.enumeration(listOf("S23", "PC", "A8"), "Target node."),
                "path" to Schema.string("Absolute file path or SAF URI.")
            )
        ),
        FunctionDeclaration(
            name = "transfer_file",
            description = "Queue a file transfer between S23, PC, and A8.",
            parameters = mapOf(
                "source_node" to Schema.enumeration(listOf("S23", "PC", "A8"), "Source node."),
                "source_path" to Schema.string("Source file path or SAF URI."),
                "target_node" to Schema.enumeration(listOf("S23", "PC", "A8"), "Destination node."),
                "target_dir" to Schema.string("Optional destination folder path or SAF URI.")
            ),
            optionalParameters = listOf("target_dir")
        ),
        FunctionDeclaration(
            name = "run_macro",
            description = "Run a saved RingHub macro by title or specialAction.",
            parameters = mapOf(
                "title_or_action" to Schema.string("Macro title or specialAction identifier.")
            )
        )
    )

    private fun getOrCreateGeminiModel(modelId: String): GenerativeModel {
        val cleanId = modelId.trim().ifBlank { DEFAULT_GEMINI_PRIMARY_MODEL }
        val level = thinkingLevelForGeminiModel(cleanId)
        val cacheKey = "$cleanId|$level"
        return geminiModelCache.getOrPut(cacheKey) {
            Firebase.ai.generativeModel(
                modelName = cleanId,
                generationConfig = generationConfig {
                    maxOutputTokens = 8192
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = level
                    }
                },
                tools = listOf(geminiTools)
            )
        }
    }

    companion object {
        internal fun thinkingLevelForGeminiModel(modelId: String): ThinkingLevel {
            val normalized = modelId.trim().lowercase()
            return if (normalized.contains("flash-lite")) {
                ThinkingLevel.MINIMAL
            } else {
                // gemini-4-hydrogen and gemini-3.8-flash must never use MINIMAL
                ThinkingLevel.LOW
            }
        }

        internal fun parseAnthropicModelsResponse(rawJson: String): List<String> {
            val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return DEFAULT_CLAUDE_API_MODELS
            val data = json.optJSONArray("data") ?: return DEFAULT_CLAUDE_API_MODELS
            data class ModelEntry(val id: String, val createdAt: String)
            val entries = (0 until data.length()).mapNotNull { idx ->
                val obj = data.optJSONObject(idx) ?: return@mapNotNull null
                val id = obj.optString("id", "").trim()
                if (id.isBlank()) return@mapNotNull null
                val created = obj.optString("created_at", "").trim()
                ModelEntry(id, created)
            }
            val sortedIds = entries
                .sortedWith(compareByDescending<ModelEntry> { it.createdAt }.thenBy { it.id })
                .map { it.id }
                .distinct()
            return sortedIds.ifEmpty { DEFAULT_CLAUDE_API_MODELS }
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel?,
        block: suspend (GenerativeModel, Boolean) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary, false) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (fallback == null) throw e
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (fallback == null || !isTransientAiFailure(e)) {
                val diag = AppCheckStatusHolder.current
                val msg = e.message.orEmpty()
                if (diag.isPlaceholderFirebase || "app check" in msg.lowercase() || "403" in msg) {
                    throw IllegalStateException(
                        "Gemini request blocked (${diag.detail}). Underlying error: ${msg.take(260)}",
                        e
                    )
                }
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback, true) }
    }

    suspend fun checkClaudeAuth(ctx: RingContextSnapshot): ClaudeAuthState = withContext(Dispatchers.IO) {
        val cmd = """
            if ! command -v claude >/dev/null 2>&1; then
                echo "__NO_CLAUDE__"
                exit 0
            fi
            claude --version 2>&1 || true
            if claude auth status 2>&1; then
                echo "__AUTH_OK__"
            else
                echo "__AUTH_REQUIRED__"
            fi
        """.trimIndent()
        val out = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
        if (!out.success && out.output.contains("offline", ignoreCase = true)) {
            return@withContext ClaudeAuthState(
                checked = true,
                cliInstalled = false,
                authenticated = false,
                statusText = "PC offline (${out.routeUsed})"
            )
        }
        val text = out.output
        when {
            text.contains("__NO_CLAUDE__") -> ClaudeAuthState(
                checked = true,
                cliInstalled = false,
                authenticated = false,
                statusText = "claude CLI not installed on omarchy"
            )
            text.contains("__AUTH_OK__") || text.contains("loggedIn\": true", ignoreCase = true) || text.contains("authenticated", ignoreCase = true) -> {
                val summary = text.lineSequence()
                    .filterNot { it.startsWith("__") }
                    .take(2)
                    .joinToString(" • ")
                    .ifBlank { "Signed in on omarchy" }
                ClaudeAuthState(
                    checked = true,
                    cliInstalled = true,
                    authenticated = true,
                    statusText = summary
                )
            }
            else -> ClaudeAuthState(
                checked = true,
                cliInstalled = true,
                authenticated = false,
                statusText = "Sign-in required on omarchy (claude auth login)"
            )
        }
    }

    fun getSecretsNvidiaApiKey(): String {
        val raw = BuildConfig.NVIDIA_API_KEY.trim()
        return if (raw.isBlank() || raw == "NVIDIA_API_KEY_DEFAULT_VALUE") "" else raw
    }

    fun hasBuildConfigNvidiaKey(): Boolean = getSecretsNvidiaApiKey().isNotEmpty()

    fun getNvidiaApiKey(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): String {
        val trimmedRuntime = runtimeKey.trim()
        if (trimmedRuntime.isNotEmpty()) return trimmedRuntime
        return if (allowBuildConfigFallback) getSecretsNvidiaApiKey() else ""
    }

    fun isNvidiaKeyConfigured(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): Boolean = getNvidiaApiKey(runtimeKey, allowBuildConfigFallback).isNotEmpty()

    suspend fun fetchNvidiaModels(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = getNvidiaApiKey(runtimeKey, allowBuildConfigFallback)
            if (apiKey.isEmpty()) {
                throw IllegalStateException("NVIDIA API key is missing. Add it in Routes & Settings (or AI Studio Secrets).")
            }
            val req = Request.Builder()
                .url("https://integrate.api.nvidia.com/v1/models")
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .get()
                .build()
            val json = HttpClients.commandClient.newCall(req).execute().use { resp ->
                val str = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("NVIDIA /models HTTP ${resp.code}: ${str.take(280)}")
                }
                JSONObject(str)
            }
            val data = json.optJSONArray("data") ?: JSONArray()
            val remoteIds = (0 until data.length())
                .mapNotNull { data.optJSONObject(it)?.optString("id")?.trim() }
                .filter { it.isNotBlank() }
                .sorted()
            if (remoteIds.isEmpty()) {
                DEFAULT_NVIDIA_MODELS
            } else {
                (DEFAULT_NVIDIA_MODELS.filter { it in remoteIds } + remoteIds).distinct()
            }
        }
    }

    suspend fun fetchClaudeModels(
        anthropicApiKey: String,
        config: RingConfig
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val manualCleanKey = anthropicApiKey.trim()
            val manualIsOAuth = manualCleanKey.startsWith("sk-ant-oat")
            val manualStandardApiKey = manualCleanKey.takeIf { it.isNotBlank() && !manualIsOAuth }
            val authPref = config.claudeAuthPreference

            val oauthResult = if (authPref != ClaudeAuthPreference.API_KEY_ONLY &&
                claudeOAuthManager.seedFromSecretsIfNeeded() != null
            ) {
                claudeOAuthManager.ensureFreshCredentials(forceRefresh = false)
            } else {
                null
            }

            var activeOAuthToken: String? = when (authPref) {
                ClaudeAuthPreference.API_KEY_ONLY -> if (manualIsOAuth) manualCleanKey else null
                ClaudeAuthPreference.OAUTH_FIRST, ClaudeAuthPreference.AUTO -> {
                    oauthResult?.getOrNull()?.accessToken ?: if (manualIsOAuth) manualCleanKey else null
                }
            }

            if (activeOAuthToken.isNullOrBlank() && manualStandardApiKey.isNullOrBlank() && !manualIsOAuth) {
                val detail = oauthResult?.exceptionOrNull()?.message?.let { " ($it)" }.orEmpty()
                throw IllegalStateException(
                    "No Claude OAuth session or Anthropic API key configured$detail. Import .credentials.json or add an API key in Routes & Settings."
                )
            }

            val baseUrl = config.anthropicApiBaseUrl
                .trim()
                .trimEnd('/')
                .removeSuffix("/v1/messages")
                .ifBlank { "https://api.anthropic.com" }
            val modelsUrl = "$baseUrl/v1/models?limit=100"
            val useCliHeaders = config.claudeCliHeadersEnabled

            fun executeModelsCall(bearerToken: String?, xApiKey: String?): Pair<Int, String> {
                val builder = Request.Builder()
                    .url(modelsUrl)
                    .header("anthropic-version", "2023-06-01")
                    .header("Accept", "application/json")
                if (!bearerToken.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $bearerToken")
                    if (useCliHeaders) {
                        builder
                            .header("anthropic-beta", "claude-code-20250219,oauth-2025-04-20")
                            .header("user-agent", "claude-cli/2.1.2")
                    }
                } else if (!xApiKey.isNullOrBlank()) {
                    builder.header("x-api-key", xApiKey)
                }
                return HttpClients.commandClient.newCall(builder.get().build()).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
            }

            var usingOAuth = !activeOAuthToken.isNullOrBlank()
            var (code, body) = executeModelsCall(
                bearerToken = if (usingOAuth) activeOAuthToken else null,
                xApiKey = if (!usingOAuth) manualStandardApiKey else null
            )

            if (code == 401 && usingOAuth && !manualIsOAuth) {
                val newAccess = claudeOAuthManager.ensureFreshCredentials(forceRefresh = true).getOrNull()?.accessToken
                if (!newAccess.isNullOrBlank()) {
                    activeOAuthToken = newAccess
                    val retry = executeModelsCall(bearerToken = activeOAuthToken, xApiKey = null)
                    code = retry.first
                    body = retry.second
                }
            }

            if ((code == 401 || code == 403) &&
                usingOAuth &&
                authPref == ClaudeAuthPreference.AUTO &&
                !manualStandardApiKey.isNullOrBlank()
            ) {
                usingOAuth = false
                val retry = executeModelsCall(bearerToken = null, xApiKey = manualStandardApiKey)
                code = retry.first
                body = retry.second
            }

            if (code !in 200..299) {
                throw IllegalStateException("Anthropic /v1/models HTTP $code: ${body.take(280)}")
            }
            parseAnthropicModelsResponse(body)
        }
    }

    suspend fun runTurn(
        backend: AgentBackend,
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        anthropicApiKey: String,
        runtimeNvidiaApiKey: String = "",
        nvidiaModelId: String = DEFAULT_NVIDIA_MODEL,
        claudeApiModelId: String = DEFAULT_CLAUDE_API_MODEL,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        return when (backend) {
            AgentBackend.GEMINI -> runGeminiLoop(userPrompt, history, ctx, onStepUpdate, onTextDelta)
            AgentBackend.NVIDIA -> runNvidiaLoop(userPrompt, history, ctx, runtimeNvidiaApiKey, nvidiaModelId, onStepUpdate, onTextDelta)
            AgentBackend.CLAUDE_CODE -> runClaudeCodeCli(userPrompt, ctx, onStepUpdate, onTextDelta)
            AgentBackend.CLAUDE_API -> runClaudeApiLoop(userPrompt, history, ctx, anthropicApiKey, claudeApiModelId, onStepUpdate, onTextDelta)
        }
    }

    private fun kxElementToJsonValue(el: KxJsonElement): Any = when (el) {
        is KxJsonNull -> JSONObject.NULL
        is KxJsonPrimitive -> when {
            el.isString -> el.content
            el.content.equals("true", ignoreCase = true) -> true
            el.content.equals("false", ignoreCase = true) -> false
            else -> el.content.toLongOrNull() ?: el.content.toDoubleOrNull() ?: el.content
        }
        is KxJsonObject -> JSONObject().apply {
            el.forEach { (k, v) -> put(k, kxElementToJsonValue(v)) }
        }
        is KxJsonArray -> JSONArray().apply {
            el.forEach { put(kxElementToJsonValue(it)) }
        }
    }

    private fun functionCallArgsToJsonString(args: Map<String, KxJsonElement>): String {
        val obj = JSONObject()
        args.forEach { (k, v) -> obj.put(k, kxElementToJsonValue(v)) }
        return obj.toString()
    }

    private suspend fun runGeminiLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        val primaryId = ctx.config.geminiPrimaryModel.trim().ifBlank { DEFAULT_GEMINI_PRIMARY_MODEL }
        val fallbackId = ctx.config.geminiFallbackModel.trim().ifBlank { DEFAULT_GEMINI_FALLBACK_MODEL }
        val maxSteps = ctx.config.maxAgentSteps.coerceIn(4, 32)
        val primaryModel = getOrCreateGeminiModel(primaryId)
        val fallbackModel = if (fallbackId.equals(primaryId, ignoreCase = true)) null else getOrCreateGeminiModel(fallbackId)

        val steps = mutableListOf<AgentTraceStep>()
        var modelUsedLabel = primaryId

        val conversation = mutableListOf<Content>()
        conversation += content(role = "user") {
            text(
                buildString {
                    appendLine(buildSystemPrompt(ctx))
                    appendLine("\nUse the declared native RingHub function calls to inspect real node state, recover from route failures, and execute actions before answering.")
                }
            )
        }
        conversation += content(role = "model") {
            text("Understood. I will use RingHub native tool calls to inspect and act across S23, omarchy PC, and Galaxy A8.")
        }

        history.takeLast(HISTORY_WINDOW).forEach { m ->
            if (m.role == "user" || m.role == "assistant") {
                val r = if (m.role == "user") "user" else "model"
                conversation += content(role = r) { text(m.text.take(HISTORY_CHAR_LIMIT)) }
            }
        }
        conversation += content(role = "user") { text(userPrompt) }

        val accumulatedReply = StringBuilder()

        for (stepIdx in 0 until maxSteps) {
            currentCoroutineContext().ensureActive()

            data class TurnStreamOutcome(
                val text: String,
                val modelParts: List<Part>,
                val functionCalls: List<FunctionCallPart>
            )

            val turnResult = runWithFallback(primaryModel, fallbackModel) { model, usedFallback ->
                if (usedFallback) modelUsedLabel = fallbackId
                val stepText = StringBuilder()
                val modelParts = mutableListOf<Part>()
                val calls = mutableListOf<FunctionCallPart>()

                val streamPrefix = if (accumulatedReply.isNotEmpty()) "${accumulatedReply}\n\n" else ""
                model.generateContentStream(conversation.toList()).collect { chunk ->
                    val chunkText = chunk.text
                    if (!chunkText.isNullOrEmpty()) {
                        stepText.append(chunkText)
                        onTextDelta(streamPrefix + stepText.toString())
                    }
                    chunk.candidates.firstOrNull()?.content?.parts?.forEach { part ->
                        if (part is FunctionCallPart) {
                            calls.add(part)
                        }
                        modelParts.add(part)
                    }
                    if (chunk.candidates.isEmpty() && chunk.functionCalls.isNotEmpty()) {
                        calls.addAll(chunk.functionCalls)
                        modelParts.addAll(chunk.functionCalls)
                    }
                }
                TurnStreamOutcome(stepText.toString(), modelParts, calls)
            }

            if (turnResult.text.isNotBlank()) {
                if (accumulatedReply.isNotEmpty()) accumulatedReply.append("\n\n")
                accumulatedReply.append(turnResult.text)
                onTextDelta(accumulatedReply.toString())
            }

            if (turnResult.functionCalls.isEmpty()) {
                break
            }

            // Preserve model Content (including FunctionCallPart + thought signatures) verbatim
            conversation += content(role = "model") {
                turnResult.modelParts.forEach { part(it) }
            }

            val responseParts = mutableListOf<Part>()
            val attachedBitmaps = mutableListOf<Pair<String, Bitmap>>()

            for (fc in turnResult.functionCalls) {
                currentCoroutineContext().ensureActive()
                val toolName = fc.name
                val argsRaw = functionCallArgsToJsonString(fc.args)
                val stepId = UUID.randomUUID().toString()
                val pendingStep = AgentTraceStep(
                    id = stepId,
                    toolName = toolName,
                    nodeLabel = inferNodeLabel(toolName, argsRaw),
                    argsSummary = argsRaw.take(180),
                    isRunning = true
                )
                steps.add(pendingStep)
                onStepUpdate(steps.toList())

                val executed = executeTool(toolName, argsRaw, ctx)
                val finishedStep = pendingStep.copy(
                    routeUsed = executed.routeUsed,
                    outputPreview = executed.output.take(1200),
                    base64Image = executed.base64Image,
                    elapsedMs = executed.elapsedMs,
                    success = executed.success,
                    isRunning = false
                )
                val idx = steps.indexOfFirst { it.id == stepId }
                if (idx >= 0) steps[idx] = finishedStep
                onStepUpdate(steps.toList())

                if (!executed.base64Image.isNullOrBlank()) {
                    decodeBitmap(executed.base64Image)?.let { attachedBitmaps.add(toolName to it) }
                }

                val responseJson: KxJsonObject = buildJsonObject {
                    kxPut("success", executed.success)
                    kxPut("route_used", executed.routeUsed)
                    kxPut("elapsed_ms", executed.elapsedMs)
                    kxPut("output", executed.output.take(TOOL_OUTPUT_CHAR_LIMIT))
                    if (!executed.base64Image.isNullOrBlank()) {
                        kxPut("image_attached", true)
                    }
                }
                responseParts.add(FunctionResponsePart(name = toolName, response = responseJson, id = fc.id))
            }

            conversation += content(role = "user") {
                responseParts.forEach { part(it) }
            }
            if (attachedBitmaps.isNotEmpty()) {
                conversation += content(role = "user") {
                    attachedBitmaps.forEach { (toolName, bmp) ->
                        image(bmp)
                        text("Image returned by tool `$toolName` for visual inspection.")
                    }
                }
            }
        }

        val finalReply = accumulatedReply.toString().ifBlank {
            if (steps.isNotEmpty()) "Completed ${steps.size} tool step(s)."
            else throw IllegalStateException("Gemini returned an empty response.")
        }
        onTextDelta(finalReply)
        return finalReply to "$modelUsedLabel (native tools)"
    }

    private suspend fun runClaudeCodeCli(
        userPrompt: String,
        ctx: RingContextSnapshot,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        val workDir = ctx.config.claudeWorkDir.ifBlank { "/home/dosa" }
        val stepId = UUID.randomUUID().toString()
        val runningStep = AgentTraceStep(
            id = stepId,
            toolName = "claude -p (omarchy)",
            nodeLabel = "PC",
            argsSummary = "workdir=$workDir",
            isRunning = true
        )
        val steps = mutableListOf(runningStep)
        onStepUpdate(steps.toList())

        val permFlag = if (ctx.config.claudeSkipPermissions) " --dangerously-skip-permissions" else ""
        val syncCmd = """
            if ! command -v claude >/dev/null 2>&1; then
                echo "__CLAUDE_MISSING__"
                exit 127
            fi
            cd ${FileTransferManager.shellQuote(workDir)} 2>/dev/null || cd /home/dosa
            claude -p ${FileTransferManager.shellQuote(userPrompt)} --output-format stream-json --verbose$permFlag 2>&1
        """.trimIndent()

        val streamedResult = runClaudeCodeCliStreaming(userPrompt, workDir, permFlag, ctx, runningStep, onStepUpdate, onTextDelta)
        if (streamedResult != null) {
            return streamedResult
        }

        // Fallback to single synchronous shell call if background polling wasn't supported
        var shellOut = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, syncCmd)
        var raw = shellOut.output

        if (raw.contains("__CLAUDE_MISSING__")) {
            steps[0] = runningStep.copy(
                routeUsed = shellOut.routeUsed,
                outputPreview = "claude CLI not found on omarchy",
                elapsedMs = shellOut.elapsedMs,
                success = false,
                isRunning = false
            )
            onStepUpdate(steps.toList())
            throw IllegalStateException("Claude Code CLI (`claude`) is not installed or not in PATH on omarchy.")
        }

        if (raw.contains("not logged in", ignoreCase = true) ||
            raw.contains("please run claude login", ignoreCase = true) ||
            (raw.contains("authentication", ignoreCase = true) && !shellOut.success)
        ) {
            steps[0] = runningStep.copy(
                routeUsed = shellOut.routeUsed,
                outputPreview = raw.take(600),
                elapsedMs = shellOut.elapsedMs,
                success = false,
                isRunning = false
            )
            onStepUpdate(steps.toList())
            throw IllegalStateException(
                "Claude Code requires sign-in on omarchy. RingHub did not overwrite ~/.claude/.credentials.json to protect your PC session — tap 'Sign In via PTY' or manually sync in Routes & Settings."
            )
        }

        val parsedSteps = mutableListOf<AgentTraceStep>()
        val finalText = StringBuilder()
        var sessionResultText = ""
        var claudeModel = "claude-code"

        raw.lineSequence().forEach { line ->
            val updated = AgentStreamParsers.applyClaudeCliNdjsonLine(
                line = line,
                routeUsed = shellOut.routeUsed,
                parsedSteps = parsedSteps,
                liveText = finalText,
                currentModel = claudeModel,
                currentResult = sessionResultText
            )
            claudeModel = updated.first
            sessionResultText = updated.second
        }

        val finalSteps = if (parsedSteps.isNotEmpty()) {
            parsedSteps.map { it.copy(isRunning = false) }
        } else {
            listOf(
                runningStep.copy(
                    routeUsed = shellOut.routeUsed,
                    outputPreview = raw.take(600),
                    elapsedMs = shellOut.elapsedMs,
                    success = shellOut.success,
                    isRunning = false
                )
            )
        }
        onStepUpdate(finalSteps)

        val reply = sessionResultText.ifBlank { finalText.toString() }.ifBlank { raw }
        if (!shellOut.success && reply.isBlank()) {
            throw IllegalStateException("Claude Code failed (${shellOut.routeUsed})")
        }
        onTextDelta(reply)
        return reply to "$claudeModel (${shellOut.routeUsed})"
    }

    /**
     * Runs Claude Code CLI detached on omarchy and polls NDJSON lines incrementally every ~1s
     * so long tasks emit live trace steps & text and never hit HTTP/ngrok idle timeouts.
     */
    private suspend fun runClaudeCodeCliStreaming(
        userPrompt: String,
        workDir: String,
        permFlag: String,
        ctx: RingContextSnapshot,
        runningStep: AgentTraceStep,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String>? {
        val jobId = UUID.randomUUID().toString().replace("-", "").take(12)
        val baseTmp = "/tmp/ringhub_claude_$jobId"
        val logPath = "$baseTmp.ndjson"
        val exitPath = "$baseTmp.exit"
        val pidPath = "$baseTmp.pid"
        val qLog = FileTransferManager.shellQuote(logPath)
        val qExit = FileTransferManager.shellQuote(exitPath)
        val qPid = FileTransferManager.shellQuote(pidPath)
        val qWork = FileTransferManager.shellQuote(workDir)
        val qPrompt = FileTransferManager.shellQuote(userPrompt)

        val launchCmd = """
            if ! command -v claude >/dev/null 2>&1; then
                echo "__CLAUDE_MISSING__"
                exit 0
            fi
            : > $qLog
            rm -f $qExit $qPid
            (
                cd $qWork 2>/dev/null || cd /home/dosa
                claude -p $qPrompt --output-format stream-json --verbose$permFlag > $qLog 2>&1
                echo "${'$'}?" > $qExit
            ) </dev/null >/dev/null 2>&1 &
            echo "${'$'}!" > $qPid
            echo "__STREAM_STARTED__"
        """.trimIndent()

        val startTime = SystemClock.elapsedRealtime()
        val launchRes = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, launchCmd)
        if (launchRes.output.contains("__CLAUDE_MISSING__")) {
            onStepUpdate(
                listOf(
                    runningStep.copy(
                        routeUsed = launchRes.routeUsed,
                        outputPreview = "claude CLI not found on omarchy",
                        elapsedMs = launchRes.elapsedMs,
                        success = false,
                        isRunning = false
                    )
                )
            )
            throw IllegalStateException("Claude Code CLI (`claude`) is not installed or not in PATH on omarchy.")
        }
        if (!launchRes.success || !launchRes.output.contains("__STREAM_STARTED__")) {
            return null
        }

        val parsedSteps = mutableListOf<AgentTraceStep>()
        val liveText = StringBuilder()
        val rawAccum = StringBuilder()
        var sessionResultText = ""
        var claudeModel = "claude-code"
        var nextLine = 1
        var exitCode: Int? = null
        val routeLabel = launchRes.routeUsed
        var completedNormally = false

        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val pollCmd = """
                    if [ -f $qExit ]; then echo "__RING_EXIT__:$(cat $qExit 2>/dev/null)"; fi
                    tail -n +$nextLine $qLog 2>/dev/null || true
                """.trimIndent()
                val pollRes = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, pollCmd)
                if (pollRes.success && pollRes.output.isNotBlank()) {
                    var emittedText = false
                    pollRes.output.lineSequence().forEach { line ->
                        if (line.startsWith("__RING_EXIT__:")) {
                            exitCode = line.removePrefix("__RING_EXIT__:").trim().toIntOrNull()
                        } else {
                            nextLine++
                            if (line.isNotBlank()) {
                                rawAccum.appendLine(line)
                                val prevLen = liveText.length
                                val updated = AgentStreamParsers.applyClaudeCliNdjsonLine(
                                    line = line,
                                    routeUsed = routeLabel,
                                    parsedSteps = parsedSteps,
                                    liveText = liveText,
                                    currentModel = claudeModel,
                                    currentResult = sessionResultText
                                )
                                claudeModel = updated.first
                                sessionResultText = updated.second
                                if (liveText.length != prevLen) emittedText = true
                            }
                        }
                    }
                    if (parsedSteps.isNotEmpty()) {
                        onStepUpdate(parsedSteps.toList())
                    }
                    if (sessionResultText.isNotBlank()) {
                        onTextDelta(sessionResultText)
                    } else if (emittedText) {
                        onTextDelta(liveText.toString())
                    }
                }
                if (exitCode != null) {
                    completedNormally = true
                    break
                }
                delay(1000L)
            }
        } finally {
            withContext(NonCancellable) {
                val cleanupCmd = if (completedNormally) {
                    "rm -f $qLog $qExit $qPid"
                } else {
                    "PID=\$(cat $qPid 2>/dev/null); if [ -n \"${'$'}PID\" ]; then kill \"${'$'}PID\" 2>/dev/null || true; fi; rm -f $qLog $qExit $qPid"
                }
                runCatching { repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cleanupCmd) }
            }
        }

        val elapsed = (SystemClock.elapsedRealtime() - startTime).coerceAtLeast(1L)
        val rawStr = rawAccum.toString()
        val finalOk = exitCode == 0

        if (rawStr.contains("not logged in", ignoreCase = true) ||
            rawStr.contains("please run claude login", ignoreCase = true) ||
            (rawStr.contains("authentication", ignoreCase = true) && !finalOk)
        ) {
            onStepUpdate(
                listOf(
                    runningStep.copy(
                        routeUsed = routeLabel,
                        outputPreview = rawStr.take(600),
                        elapsedMs = elapsed,
                        success = false,
                        isRunning = false
                    )
                )
            )
            throw IllegalStateException("Claude Code requires sign-in on omarchy. Tap 'Sync OAuth to PC' or 'Sign In via PTY' above.")
        }

        val finalSteps = if (parsedSteps.isNotEmpty()) {
            parsedSteps.map { it.copy(isRunning = false) }
        } else {
            listOf(
                runningStep.copy(
                    routeUsed = routeLabel,
                    outputPreview = rawStr.take(600),
                    elapsedMs = elapsed,
                    success = finalOk,
                    isRunning = false
                )
            )
        }
        onStepUpdate(finalSteps)

        val reply = sessionResultText.ifBlank { liveText.toString() }.ifBlank { rawStr }
        if (!finalOk && reply.isBlank()) {
            throw IllegalStateException("Claude Code exited with code $exitCode ($routeLabel)")
        }
        onTextDelta(reply)
        return reply to "$claudeModel ($routeLabel • live)"
    }

    private suspend fun runClaudeApiLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        apiKey: String,
        claudeApiModelId: String,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val manualCleanKey = apiKey.trim()
        val manualIsOAuth = manualCleanKey.startsWith("sk-ant-oat")
        val manualStandardApiKey = manualCleanKey.takeIf { it.isNotBlank() && !manualIsOAuth }
        val authPref = ctx.config.claudeAuthPreference

        val oauthResult = if (authPref != ClaudeAuthPreference.API_KEY_ONLY &&
            claudeOAuthManager.seedFromSecretsIfNeeded() != null
        ) {
            claudeOAuthManager.ensureFreshCredentials(forceRefresh = false)
        } else {
            null
        }

        var activeOAuthToken: String? = when (authPref) {
            ClaudeAuthPreference.API_KEY_ONLY -> if (manualIsOAuth) manualCleanKey else null
            ClaudeAuthPreference.OAUTH_FIRST, ClaudeAuthPreference.AUTO -> {
                oauthResult?.getOrNull()?.accessToken ?: if (manualIsOAuth) manualCleanKey else null
            }
        }
        val oauthError = oauthResult?.exceptionOrNull()

        if (authPref == ClaudeAuthPreference.API_KEY_ONLY && manualCleanKey.isBlank()) {
            throw IllegalStateException(
                "Claude Auth is set to 'Standard API Key Only', but no API key is saved in Routes & Settings."
            )
        }
        if (authPref == ClaudeAuthPreference.OAUTH_FIRST && activeOAuthToken.isNullOrBlank()) {
            val detail = oauthError?.message?.let { " ($it)" }.orEmpty()
            throw IllegalStateException(
                "Claude Auth is set to 'OAuth Bearer Only', but no OAuth session is ready$detail."
            )
        }
        if (activeOAuthToken.isNullOrBlank() && manualCleanKey.isBlank()) {
            val detail = oauthError?.message?.let { " ($it)" }.orEmpty()
            throw IllegalStateException(
                "No Claude OAuth session or Anthropic API key configured$detail. Import .credentials.json or add an API key in Routes & Settings."
            )
        }

        var usingOAuth = !activeOAuthToken.isNullOrBlank()
        var authUsedLabel = if (usingOAuth) {
            oauthResult?.getOrNull()?.tierDisplayLabel() ?: "Claude OAuth"
        } else {
            "API Key"
        }

        val steps = mutableListOf<AgentTraceStep>()
        val messagesArr = JSONArray()
        history.takeLast(HISTORY_WINDOW).forEach { m ->
            if (m.role == "user" || m.role == "assistant") {
                messagesArr.put(
                    JSONObject()
                        .put("role", m.role)
                        .put("content", m.text.take(HISTORY_CHAR_LIMIT))
                )
            }
        }
        messagesArr.put(
            JSONObject()
                .put("role", "user")
                .put("content", userPrompt)
        )

        val toolsArr = buildAnthropicToolsSchema()
        val systemPrompt = buildSystemPrompt(ctx)
        var finalReply = ""
        val modelId = claudeApiModelId.trim().ifBlank { DEFAULT_CLAUDE_API_MODEL }
        val baseUrl = ctx.config.anthropicApiBaseUrl.trim().trimEnd('/').ifBlank { "https://api.anthropic.com" }
        val messagesUrl = if (baseUrl.endsWith("/v1/messages")) baseUrl else "$baseUrl/v1/messages"
        val useCliHeaders = ctx.config.claudeCliHeadersEnabled
        val maxSteps = ctx.config.maxAgentSteps.coerceIn(4, 32)

        for (stepIdx in 0 until maxSteps) {
            currentCoroutineContext().ensureActive()

            fun buildPayloadJson(forOAuth: Boolean): JSONObject {
                return JSONObject()
                    .put("model", modelId)
                    .put("max_tokens", 8192)
                    .put("stream", true)
                    .put("tools", toolsArr)
                    .put("messages", messagesArr)
                    .apply {
                        if (forOAuth && useCliHeaders) {
                            put(
                                "system",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("type", "text")
                                            .put("text", "You are Claude Code, Anthropic's official CLI for Claude.")
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "text")
                                            .put("text", systemPrompt)
                                    )
                            )
                        } else {
                            put("system", systemPrompt)
                        }
                    }
            }

            fun buildMessagesRequest(bearerToken: String?, xApiKey: String): Request {
                val payload = buildPayloadJson(forOAuth = !bearerToken.isNullOrBlank())
                val builder = Request.Builder()
                    .url(messagesUrl)
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .header("Accept", "text/event-stream, application/json")
                if (!bearerToken.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $bearerToken")
                    if (useCliHeaders) {
                        builder
                            .header("anthropic-beta", "claude-code-20250219,oauth-2025-04-20")
                            .header("user-agent", "claude-cli/2.1.2")
                    }
                } else {
                    builder.header("x-api-key", xApiKey)
                }
                return builder
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()
            }

            data class ClaudeCallOutcome(
                val code: Int,
                val contentBlocks: JSONArray,
                val streamedText: String,
                val errorBody: String
            )

            fun executeClaudeCall(bearerToken: String?, xApiKey: String): ClaudeCallOutcome {
                val req = buildMessagesRequest(bearerToken, xApiKey)
                return HttpClients.commandClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@use ClaudeCallOutcome(resp.code, JSONArray(), "", resp.body?.string().orEmpty())
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    val body = resp.body ?: return@use ClaudeCallOutcome(resp.code, JSONArray(), "", "")
                    if (contentType.contains("text/event-stream")) {
                        val parsed = body.byteStream().bufferedReader(Charsets.UTF_8).use { reader ->
                            AgentStreamParsers.parseAnthropicSseStream(reader) { deltaFull ->
                                onTextDelta(deltaFull)
                            }
                        }
                        ClaudeCallOutcome(resp.code, parsed.assistantContentBlocks, parsed.text, "")
                    } else {
                        val str = body.string()
                        val json = JSONObject(str)
                        val arr = json.optJSONArray("content") ?: JSONArray()
                        ClaudeCallOutcome(resp.code, arr, "", "")
                    }
                }
            }

            var outcome = executeClaudeCall(if (usingOAuth) activeOAuthToken else null, manualCleanKey)

            if (outcome.code == 401 && usingOAuth && !manualIsOAuth) {
                val refreshed = claudeOAuthManager.ensureFreshCredentials(forceRefresh = true)
                val newAccess = refreshed.getOrNull()?.accessToken
                if (!newAccess.isNullOrBlank()) {
                    activeOAuthToken = newAccess
                    outcome = executeClaudeCall(activeOAuthToken, manualCleanKey)
                }
            }

            if ((outcome.code == 401 || outcome.code == 403) &&
                usingOAuth &&
                authPref == ClaudeAuthPreference.AUTO &&
                !manualStandardApiKey.isNullOrBlank()
            ) {
                usingOAuth = false
                authUsedLabel = "API Key (OAuth fallback)"
                outcome = executeClaudeCall(null, manualStandardApiKey)
            }

            if (outcome.code !in 200..299) {
                val hint = if (usingOAuth && (outcome.code == 401 || outcome.code == 403)) {
                    " (OAuth rejected by endpoint — re-import ~/.claude/.credentials.json, toggle CLI OAuth headers, or set an Anthropic API key fallback)"
                } else ""
                throw IllegalStateException("Claude API HTTP ${outcome.code}$hint: ${outcome.errorBody.take(360)}")
            }

            val contentArr = outcome.contentBlocks
            messagesArr.put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", contentArr)
            )

            val toolResultsArr = JSONArray()
            val textParts = mutableListOf<String>()

            for (i in 0 until contentArr.length()) {
                val block = contentArr.optJSONObject(i) ?: continue
                when (block.optString("type")) {
                    "text" -> {
                        val t = block.optString("text")
                        if (t.isNotBlank()) textParts += t
                    }
                    "tool_use" -> {
                        val toolUseId = block.optString("id", UUID.randomUUID().toString())
                        val toolName = block.optString("name", "")
                        val inputObj = block.optJSONObject("input") ?: JSONObject()
                        val argsStr = inputObj.toString()

                        val stepId = UUID.randomUUID().toString()
                        val pending = AgentTraceStep(
                            id = stepId,
                            toolName = toolName,
                            nodeLabel = inferNodeLabel(toolName, argsStr),
                            argsSummary = argsStr.take(180),
                            isRunning = true
                        )
                        steps.add(pending)
                        onStepUpdate(steps.toList())

                        val executed = executeTool(toolName, argsStr, ctx)
                        val done = pending.copy(
                            routeUsed = executed.routeUsed,
                            outputPreview = executed.output.take(1200),
                            base64Image = executed.base64Image,
                            elapsedMs = executed.elapsedMs,
                            success = executed.success,
                            isRunning = false
                        )
                        val idx = steps.indexOfFirst { it.id == stepId }
                        if (idx >= 0) steps[idx] = done
                        onStepUpdate(steps.toList())

                        val resultContent: Any = if (!executed.base64Image.isNullOrBlank()) {
                            val mime = AgentStreamParsers.detectImageMimeType(executed.base64Image)
                            val cleanData = AgentStreamParsers.stripDataUriPrefix(executed.base64Image)
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("type", "text")
                                        .put("text", executed.output.take(TOOL_OUTPUT_CHAR_LIMIT))
                                )
                                .put(
                                    JSONObject()
                                        .put("type", "image")
                                        .put(
                                            "source",
                                            JSONObject()
                                                .put("type", "base64")
                                                .put("media_type", mime)
                                                .put("data", cleanData)
                                        )
                                )
                        } else {
                            executed.output.take(TOOL_OUTPUT_CHAR_LIMIT)
                        }

                        toolResultsArr.put(
                            JSONObject()
                                .put("type", "tool_result")
                                .put("tool_use_id", toolUseId)
                                .put("is_error", !executed.success)
                                .put("content", resultContent)
                        )
                    }
                }
            }

            if (textParts.isNotEmpty()) {
                finalReply = textParts.joinToString("\n\n")
                onTextDelta(finalReply)
            } else if (outcome.streamedText.isNotBlank()) {
                finalReply = outcome.streamedText
                onTextDelta(finalReply)
            }

            if (toolResultsArr.length() == 0) {
                break
            }

            messagesArr.put(
                JSONObject()
                    .put("role", "user")
                    .put("content", toolResultsArr)
            )
        }

        if (finalReply.isBlank()) {
            finalReply = "Completed ${steps.size} tool step(s)."
            onTextDelta(finalReply)
        }
        finalReply to "$modelId • $authUsedLabel (stream)"
    }

    private suspend fun runNvidiaLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        runtimeNvidiaApiKey: String,
        modelId: String,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val apiKey = getNvidiaApiKey(runtimeNvidiaApiKey, ctx.config.allowBuildConfigSecretsFallback)
        if (apiKey.isEmpty()) {
            throw IllegalStateException(
                "NVIDIA API key is not configured. Enter your key in Routes & Settings (or add NVIDIA_API_KEY in AI Studio Secrets)."
            )
        }

        val activeModel = modelId.trim().ifBlank { DEFAULT_NVIDIA_MODEL }
        val steps = mutableListOf<AgentTraceStep>()
        val messagesArr = JSONArray().apply {
            put(
                JSONObject()
                    .put("role", "system")
                    .put("content", buildSystemPrompt(ctx))
            )
            history.takeLast(HISTORY_WINDOW).forEach { m ->
                if (m.role == "user" || m.role == "assistant") {
                    put(
                        JSONObject()
                            .put("role", m.role)
                            .put("content", m.text.take(HISTORY_CHAR_LIMIT))
                    )
                }
            }
            put(
                JSONObject()
                    .put("role", "user")
                    .put("content", userPrompt)
            )
        }

        val openAiTools = buildOpenAiToolsSchema()
        var toolsSupported = true
        var visionSupported = true
        var finalReply = ""
        val maxSteps = ctx.config.maxAgentSteps.coerceIn(4, 32)

        fun stripImageMessages(arr: JSONArray): JSONArray {
            val cleaned = JSONArray()
            for (i in 0 until arr.length()) {
                val msg = arr.optJSONObject(i) ?: continue
                val content = msg.opt("content")
                if (content is JSONArray) {
                    val textOnly = buildString {
                        for (j in 0 until content.length()) {
                            val part = content.optJSONObject(j) ?: continue
                            if (part.optString("type") == "text") appendLine(part.optString("text"))
                            else if (part.optString("type") == "image_url") appendLine("[Image omitted: model rejected image input]")
                        }
                    }.trim()
                    cleaned.put(JSONObject(msg.toString()).put("content", textOnly))
                } else {
                    cleaned.put(msg)
                }
            }
            return cleaned
        }

        for (stepIdx in 0 until maxSteps) {
            currentCoroutineContext().ensureActive()

            val bodyJson = JSONObject()
                .put("model", activeModel)
                .put("messages", if (visionSupported) messagesArr else stripImageMessages(messagesArr))
                .put("temperature", 0.2)
                .put("max_tokens", 8192)
                .put("stream", true)

            if (toolsSupported) {
                bodyJson.put("tools", openAiTools)
                bodyJson.put("tool_choice", "auto")
            }

            val req = Request.Builder()
                .url("https://integrate.api.nvidia.com/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream, application/json")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            data class NvidiaCallOutcome(
                val code: Int,
                val choiceMsg: JSONObject?,
                val text: String,
                val toolCalls: JSONArray?,
                val errorBody: String
            )

            val outcome = HttpClients.commandClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use NvidiaCallOutcome(resp.code, null, "", null, resp.body?.string().orEmpty())
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val body = resp.body ?: return@use NvidiaCallOutcome(resp.code, null, "", null, "")
                if (contentType.contains("text/event-stream")) {
                    val parsed = body.byteStream().bufferedReader(Charsets.UTF_8).use { reader ->
                        AgentStreamParsers.parseOpenAiSseStream(reader) { deltaFull ->
                            onTextDelta(deltaFull)
                        }
                    }
                    NvidiaCallOutcome(resp.code, parsed.assistantMessage, parsed.text, parsed.toolCalls, "")
                } else {
                    val rawResp = body.string()
                    val respJson = JSONObject(rawResp)
                    val choiceMsg = respJson.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?: throw IllegalStateException("NVIDIA NIM returned empty choices")
                    val content = choiceMsg.optString("content", "").takeIf { it != "null" }.orEmpty()
                    val tools = choiceMsg.optJSONArray("tool_calls")
                    NvidiaCallOutcome(resp.code, choiceMsg, content, tools, "")
                }
            }

            if (outcome.code !in 200..299) {
                val errLower = outcome.errorBody.lowercase()
                if (visionSupported && (outcome.code == 400 || outcome.code == 422) &&
                    ("image" in errLower || "vision" in errLower || "multimodal" in errLower || "content" in errLower)
                ) {
                    visionSupported = false
                    continue
                }
                if (toolsSupported && (outcome.code == 400 || outcome.code == 422) &&
                    ("tool" in errLower || "function" in errLower)
                ) {
                    toolsSupported = false
                    continue
                }
                throw IllegalStateException("NVIDIA NIM HTTP ${outcome.code}: ${outcome.errorBody.take(400)}")
            }

            val choiceMsg = outcome.choiceMsg ?: throw IllegalStateException("NVIDIA NIM returned empty message")
            val assistantContent = outcome.text
            val toolCalls = outcome.toolCalls

            messagesArr.put(choiceMsg)

            if (assistantContent.isNotBlank()) {
                finalReply = assistantContent
                onTextDelta(finalReply)
            }

            if (toolCalls == null || toolCalls.length() == 0) {
                break
            }

            val pendingImages = mutableListOf<Pair<String, String>>()

            for (i in 0 until toolCalls.length()) {
                currentCoroutineContext().ensureActive()
                val tc = toolCalls.optJSONObject(i) ?: continue
                val tcId = tc.optString("id", UUID.randomUUID().toString())
                val fn = tc.optJSONObject("function") ?: continue
                val toolName = fn.optString("name", "")
                val argsStr = fn.optString("arguments", "{}")

                val stepId = UUID.randomUUID().toString()
                val pending = AgentTraceStep(
                    id = stepId,
                    toolName = toolName,
                    nodeLabel = inferNodeLabel(toolName, argsStr),
                    argsSummary = argsStr.take(180),
                    isRunning = true
                )
                steps.add(pending)
                onStepUpdate(steps.toList())

                val executed = executeTool(toolName, argsStr, ctx)
                val done = pending.copy(
                    routeUsed = executed.routeUsed,
                    outputPreview = executed.output.take(1200),
                    base64Image = executed.base64Image,
                    elapsedMs = executed.elapsedMs,
                    success = executed.success,
                    isRunning = false
                )
                val idx = steps.indexOfFirst { it.id == stepId }
                if (idx >= 0) steps[idx] = done
                onStepUpdate(steps.toList())

                messagesArr.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tcId)
                        .put("content", executed.output.take(TOOL_OUTPUT_CHAR_LIMIT))
                )
                if (!executed.base64Image.isNullOrBlank() && visionSupported) {
                    pendingImages.add(toolName to executed.base64Image)
                }
            }

            if (pendingImages.isNotEmpty() && visionSupported) {
                val multimodalContent = JSONArray()
                pendingImages.forEach { (toolName, b64) ->
                    val mime = AgentStreamParsers.detectImageMimeType(b64)
                    val cleanData = AgentStreamParsers.stripDataUriPrefix(b64)
                    multimodalContent.put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", "Screenshot/image returned by tool `$toolName`:")
                    )
                    multimodalContent.put(
                        JSONObject()
                            .put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:$mime;base64,$cleanData"))
                    )
                }
                messagesArr.put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", multimodalContent)
                )
            }
        }

        if (finalReply.isBlank()) {
            finalReply = "Completed ${steps.size} tool step(s) on $activeModel."
            onTextDelta(finalReply)
        }
        finalReply to "$activeModel (stream)"
    }

    private data class ToolExecOutcome(
        val success: Boolean,
        val output: String,
        val routeUsed: String,
        val elapsedMs: Long,
        val base64Image: String? = null
    )

    private suspend fun executeTool(
        toolName: String,
        argsRaw: String,
        ctx: RingContextSnapshot
    ): ToolExecOutcome {
        val start = SystemClock.elapsedRealtime()
        val args = runCatching { JSONObject(argsRaw.ifBlank { "{}" }) }.getOrElse { JSONObject() }

        return try {
            when (toolName) {
                "get_ring_status" -> {
                    val pcSnap = repository.fetchPcHealth(ctx.config, ctx.pcRoute, ctx.a8Route)
                    val a8Snap = repository.fetchA8Health(ctx.config, ctx.a8Route, ctx.pcRoute)
                    val summary = buildString {
                        appendLine("PC Route: ${ctx.pcRoute.activeKind.label} (${ctx.pcRoute.baseHostOrUrl ?: "Offline"}, ${ctx.pcRoute.latencyMs}ms)")
                        appendLine("PC Reachable: ${pcSnap.reachable}, ADB S23: ${pcSnap.adbS23Connected}, WebPTY: ${pcSnap.webPtyHealthy}, Bridge: ${pcSnap.pcBridgeHealthy}")
                        if (pcSnap.cpuMemDiskSummary.isNotBlank()) appendLine("PC Sys: ${pcSnap.cpuMemDiskSummary}")
                        if (pcSnap.services.isNotEmpty()) {
                            appendLine("PC Services: " + pcSnap.services.joinToString { "${it.name}=${it.state}" })
                        }
                        appendLine("A8 Route: ${ctx.a8Route.activeKind.label} (${ctx.a8Route.baseHostOrUrl ?: "Offline"}, ${ctx.a8Route.latencyMs}ms)")
                        appendLine("A8 Reachable: ${a8Snap.reachable}, viaPivot: ${a8Snap.viaPivot}, ADB S23: ${a8Snap.adbS23Connected}, Battery: ${a8Snap.batterySummary}, Temp: ${a8Snap.tempSummary}")
                        if (a8Snap.daemons.isNotEmpty()) {
                            appendLine("A8 Daemons: " + a8Snap.daemons.joinToString { "${it.name}=${it.state}" })
                        }
                    }
                    ToolExecOutcome(
                        success = true,
                        output = summary,
                        routeUsed = "Ring Probe",
                        elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                "run_pc_shell" -> {
                    val cmd = args.optString("command", "")
                    val pivot = args.optBoolean("force_pivot_via_a8", false)
                    val res = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd, pivot)
                    ToolExecOutcome(res.success, res.output.ifBlank { "(empty output)" }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "run_a8_shell" -> {
                    val cmd = args.optString("command", "")
                    val pivot = args.optBoolean("force_pivot_via_pc", false)
                    val res = repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, cmd, pivot)
                    ToolExecOutcome(res.success, res.output.ifBlank { "(empty output)" }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "list_mcp_tools" -> {
                    val serverStr = args.optString("server", "TUNNEL_HUB")
                    val url = resolveMcpUrl(serverStr, ctx)
                    val res = repository.listToolsForServer(url)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { tools ->
                            val out = tools.joinToString("\n") { "${it.name}: ${it.description.take(90)}" }
                            ToolExecOutcome(true, out.ifBlank { "No tools found" }, url, elapsed)
                        },
                        onFailure = { e ->
                            ToolExecOutcome(false, e.message ?: "tools/list failed", url, elapsed)
                        }
                    )
                }

                "call_mcp_tool" -> {
                    val serverStr = args.optString("server", "TUNNEL_HUB")
                    val targetTool = args.optString("tool_name", "")
                    val toolArgs = args.optJSONObject("arguments") ?: runCatching {
                        JSONObject(args.optString("arguments_json", "{}"))
                    }.getOrDefault(JSONObject())
                    val res = when (serverStr.uppercase()) {
                        "OMARCHY" -> repository.callOmarchy(ctx.config, ctx.pcRoute, targetTool, toolArgs)
                        "A8_MCP", "A8" -> repository.callA8Mcp(ctx.config, ctx.a8Route, targetTool, toolArgs)
                        "TUNNEL_HUB" -> repository.callTunnelHub(ctx.config, ctx.pcRoute, targetTool, toolArgs)
                        else -> repository.mcpClient.callTool(resolveMcpUrl(serverStr, ctx), targetTool, toolArgs, serverStr)
                    }
                    ToolExecOutcome(res.success, res.textContent.ifBlank { res.rawJson }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "list_files" -> {
                    val node = parseNodeId(args.optString("node", "PC"))
                    val path = args.optString("path", when (node) {
                        NodeId.S23 -> ctx.config.defaultS23DownloadDir
                        NodeId.PC -> "/home/dosa"
                        NodeId.A8 -> "/root"
                    })
                    val res = transferManager.listDirectory(node, path, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { list ->
                            val out = list.take(60).joinToString("\n") { e ->
                                "${if (e.isDirectory) "DIR " else "FILE"} ${e.name} (${e.sizeBytes}B) ${e.permissions}"
                            }
                            ToolExecOutcome(true, out.ifBlank { "(empty directory)" }, node.shortLabel, elapsed)
                        },
                        onFailure = { e -> ToolExecOutcome(false, e.message ?: "list failed", node.shortLabel, elapsed) }
                    )
                }

                "read_file" -> {
                    val node = parseNodeId(args.optString("node", "PC"))
                    val path = args.optString("path", "")
                    val entry = com.example.data.model.FileEntry(node, path.substringAfterLast('/'), path, false)
                    val res = transferManager.readTextFile(entry, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { text -> ToolExecOutcome(true, text.take(6000), node.shortLabel, elapsed) },
                        onFailure = { e -> ToolExecOutcome(false, e.message ?: "read failed", node.shortLabel, elapsed) }
                    )
                }

                "transfer_file" -> {
                    val srcNode = parseNodeId(args.optString("source_node", "PC"))
                    val srcPath = args.optString("source_path", "")
                    val dstNode = parseNodeId(args.optString("target_node", "S23"))
                    val dstDir = args.optString("target_dir", "").ifBlank {
                        when (dstNode) {
                            NodeId.S23 -> ctx.config.defaultS23DownloadDir
                            NodeId.PC -> ctx.config.defaultPcDownloadDir
                            NodeId.A8 -> ctx.config.defaultA8DownloadDir
                        }
                    }
                    val entry = com.example.data.model.FileEntry(srcNode, srcPath.substringAfterLast('/'), srcPath, false)
                    val taskId = transferManager.startTransfer(entry, dstNode, dstDir, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    ToolExecOutcome(true, "Queued transfer $taskId: ${srcNode.shortLabel}:$srcPath -> ${dstNode.shortLabel}:$dstDir", "${srcNode.shortLabel}→${dstNode.shortLabel}", elapsed)
                }

                "run_macro" -> {
                    val query = args.optString("title_or_action", "")
                    val macro = ctx.macros.firstOrNull {
                        it.title.equals(query, ignoreCase = true) ||
                            it.specialAction.equals(query, ignoreCase = true) ||
                            it.title.contains(query, ignoreCase = true)
                    }
                    if (macro == null) {
                        val available = ctx.macros.joinToString(", ") { it.title }
                        ToolExecOutcome(false, "Macro '$query' not found. Available: $available", "Macros", 1L)
                    } else {
                        val out = when (macro.specialAction) {
                            "TRIANGLE" -> repository.verifyTriangle(ctx.config, ctx.pcRoute, ctx.a8Route)
                            "PC_SYSTEM_STATUS" -> {
                                val r = repository.callOmarchy(ctx.config, ctx.pcRoute, "omarchy_system_status", JSONObject())
                                com.example.data.model.ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                            }
                            "PC_SCREENSHOT" -> {
                                val r = repository.callOmarchy(ctx.config, ctx.pcRoute, "omarchy_screenshot", JSONObject())
                                com.example.data.model.ShellOutput(r.success, r.textContent.ifBlank { "Screenshot captured" }, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                            }
                            else -> when (macro.target) {
                                "A8" -> repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, macro.command)
                                "PC_VIA_A8" -> repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, macro.command, forcePivotViaA8 = true)
                                "A8_VIA_PC" -> repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, macro.command, forcePivotViaPc = true)
                                else -> repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, macro.command)
                            }
                        }
                        ToolExecOutcome(out.success, out.output, out.routeUsed, out.elapsedMs, out.base64Image)
                    }
                }

                else -> ToolExecOutcome(false, "Unknown tool: $toolName", "Agent", 1L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ToolExecOutcome(
                success = false,
                output = e.message ?: "Tool execution error",
                routeUsed = "Agent",
                elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            )
        }
    }

    private fun resolveMcpUrl(server: String, ctx: RingContextSnapshot): String {
        val router = repository.router
        return when (server.uppercase()) {
            "TUNNEL_HUB" -> {
                val r = router.orderedPcRoutes(ctx.config, ctx.pcRoute).firstOrNull()
                if (r != null) router.tunnelHubUrl(r, ctx.config) else "http://${ctx.config.pcTailscaleIp}:${ctx.config.pcTunnelHubPort}/mcp"
            }
            "OMARCHY" -> {
                val r = router.orderedPcRoutes(ctx.config, ctx.pcRoute).firstOrNull()
                if (r != null) router.omarchyMcpUrl(r, ctx.config) else "http://${ctx.config.pcTailscaleIp}:${ctx.config.pcOmarchyPort}/mcp"
            }
            "A8_MCP", "A8" -> {
                val r = router.orderedA8Routes(ctx.config, ctx.a8Route).firstOrNull()
                if (r != null) router.a8McpUrl(r, ctx.config) else "http://${ctx.config.a8TailscaleIp}:${ctx.config.a8McpPort}/mcp"
            }
            else -> {
                if (server.startsWith("http://") || server.startsWith("https://")) server
                else ctx.config.customEndpoints.firstOrNull { it.name.equals(server, ignoreCase = true) }?.url
                    ?: server
            }
        }
    }

    private fun parseNodeId(raw: String): NodeId = when (raw.uppercase()) {
        "S23" -> NodeId.S23
        "A8" -> NodeId.A8
        else -> NodeId.PC
    }

    private fun inferNodeLabel(toolName: String, argsRaw: String): String {
        return when (toolName) {
            "run_pc_shell" -> "PC"
            "run_a8_shell" -> "A8"
            "get_ring_status" -> "RING"
            else -> runCatching {
                val o = JSONObject(argsRaw)
                o.optString("node").ifBlank { o.optString("server") }.ifBlank { "RING" }
            }.getOrDefault("RING")
        }
    }

    private fun decodeBitmap(b64: String): Bitmap? = runCatching {
        val clean = b64.substringAfter("base64,", b64).trim()
        val bytes = Base64.decode(clean, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun buildSystemPrompt(ctx: RingContextSnapshot): String {
        val macroNames = ctx.macros.joinToString(", ") { it.title }
        return """
            You are RingHub Agent, an autonomous personal connectivity & systems engineer running on Samsung S23 Ultra uniting three nodes:
            1. S23 Ultra (local Android device, Tailscale ${ctx.config.s23TailscaleIp}:${ctx.config.s23AdbPort})
            2. omarchy PC (Arch Linux x86_64) — active route: ${ctx.pcRoute.activeKind.label} (${ctx.pcRoute.baseHostOrUrl ?: "Offline"}, ${ctx.pcRoute.latencyMs}ms)
            3. Galaxy A8 (jackpotlte, Alpine Linux aarch64) — active route: ${ctx.a8Route.activeKind.label} (${ctx.a8Route.baseHostOrUrl ?: "Offline"}, ${ctx.a8Route.latencyMs}ms)

            Tools available:
            - get_ring_status {} : Live probe & health across S23, PC, and A8.
            - run_pc_shell {"command": "...", "force_pivot_via_a8": false} : Unrestricted bash on omarchy (auto-fails over & pivots via A8).
            - run_a8_shell {"command": "...", "force_pivot_via_pc": false} : Unrestricted sh as root on Galaxy A8.
            - list_mcp_tools {"server": "TUNNEL_HUB|OMARCHY|A8_MCP|<url>"}
            - call_mcp_tool {"server": "TUNNEL_HUB|OMARCHY|A8_MCP|<url>", "tool_name": "...", "arguments": {...}}
              (Notable tools: tunnel_adb, tunnel_a8, tunnel_service_control, tunnel_ngrok_start/stop, tunnel_tailscale_serve, omarchy_screenshot, omarchy_system_status, omarchy_clipboard_read/write, omarchy_notify)
            - list_files {"node": "S23|PC|A8", "path": "..."}
            - read_file {"node": "S23|PC|A8", "path": "..."}
            - transfer_file {"source_node": "S23|PC|A8", "source_path": "...", "target_node": "S23|PC|A8", "target_dir": "..."}
            - run_macro {"title_or_action": "..."} (Available macros: $macroNames)

            Act autonomously: inspect real state before claiming facts, recover from failed routes using backup/pivot flags, and report exact commands/outputs cleanly.
        """.trimIndent()
    }

    private fun buildAnthropicToolsSchema(): JSONArray {
        fun toolObj(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()): JSONObject {
            return JSONObject()
                .put("name", name)
                .put("description", desc)
                .put(
                    "input_schema",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", props)
                        .put("required", JSONArray(required))
                )
        }

        return JSONArray().apply {
            put(toolObj("get_ring_status", "Fetch live PC, A8, and S23 connectivity & health snapshot.", JSONObject()))
            put(
                toolObj(
                    "run_pc_shell",
                    "Run unrestricted bash command on omarchy PC.",
                    JSONObject()
                        .put("command", JSONObject().put("type", "string"))
                        .put("force_pivot_via_a8", JSONObject().put("type", "boolean")),
                    listOf("command")
                )
            )
            put(
                toolObj(
                    "run_a8_shell",
                    "Run unrestricted sh command as root on Galaxy A8.",
                    JSONObject()
                        .put("command", JSONObject().put("type", "string"))
                        .put("force_pivot_via_pc", JSONObject().put("type", "boolean")),
                    listOf("command")
                )
            )
            put(
                toolObj(
                    "list_mcp_tools",
                    "List tools on TUNNEL_HUB, OMARCHY, A8_MCP, or a custom URL.",
                    JSONObject().put("server", JSONObject().put("type", "string")),
                    listOf("server")
                )
            )
            put(
                toolObj(
                    "call_mcp_tool",
                    "Invoke an MCP tool on TUNNEL_HUB, OMARCHY, A8_MCP, or custom URL.",
                    JSONObject()
                        .put("server", JSONObject().put("type", "string"))
                        .put("tool_name", JSONObject().put("type", "string"))
                        .put("arguments", JSONObject().put("type", "object")),
                    listOf("server", "tool_name")
                )
            )
            put(
                toolObj(
                    "list_files",
                    "List directory entries on S23, PC, or A8.",
                    JSONObject()
                        .put("node", JSONObject().put("type", "string"))
                        .put("path", JSONObject().put("type", "string")),
                    listOf("node", "path")
                )
            )
            put(
                toolObj(
                    "read_file",
                    "Read a text file from S23, PC, or A8.",
                    JSONObject()
                        .put("node", JSONObject().put("type", "string"))
                        .put("path", JSONObject().put("type", "string")),
                    listOf("node", "path")
                )
            )
            put(
                toolObj(
                    "transfer_file",
                    "Transfer a file between S23, PC, and A8.",
                    JSONObject()
                        .put("source_node", JSONObject().put("type", "string"))
                        .put("source_path", JSONObject().put("type", "string"))
                        .put("target_node", JSONObject().put("type", "string"))
                        .put("target_dir", JSONObject().put("type", "string")),
                    listOf("source_node", "source_path", "target_node")
                )
            )
            put(
                toolObj(
                    "run_macro",
                    "Run a RingHub macro by title or specialAction.",
                    JSONObject().put("title_or_action", JSONObject().put("type", "string")),
                    listOf("title_or_action")
                )
            )
        }
    }

    private fun buildOpenAiToolsSchema(): JSONArray {
        val anthropicTools = buildAnthropicToolsSchema()
        val openAiArr = JSONArray()
        for (i in 0 until anthropicTools.length()) {
            val item = anthropicTools.optJSONObject(i) ?: continue
            openAiArr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", item.optString("name"))
                            .put("description", item.optString("description"))
                            .put("parameters", item.optJSONObject("input_schema") ?: JSONObject())
                    )
            )
        }
        return openAiArr
    }
}
