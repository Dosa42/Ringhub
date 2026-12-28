package com.example.data.store

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.ClaudeOAuthCredentials
import com.example.data.model.RingConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.ringDataStore by preferencesDataStore(name = "ringhub_config")

class RingConfigStore(private val context: Context) {
    private val keyConfigJson = stringPreferencesKey("ring_config_json")
    private val keySafTreeUri = stringPreferencesKey("saf_tree_uri")
    private val keyAnthropicApiKey = stringPreferencesKey("anthropic_api_key")
    private val keyNvidiaApiKey = stringPreferencesKey("nvidia_api_key")
    private val keyClaudeOAuthJson = stringPreferencesKey("claude_oauth_json")
    private val keyClaudeOAuthCleared = booleanPreferencesKey("claude_oauth_cleared")

    val configFlow: Flow<RingConfig> = context.ringDataStore.data.map { prefs ->
        val raw = prefs[keyConfigJson]
        if (raw.isNullOrBlank()) {
            RingConfig()
        } else {
            runCatching { RingConfig.fromJsonString(raw) }.getOrDefault(RingConfig())
        }
    }

    val safTreeUriFlow: Flow<String?> = context.ringDataStore.data.map { prefs ->
        prefs[keySafTreeUri]
    }

    val anthropicApiKeyFlow: Flow<String> = context.ringDataStore.data.map { prefs ->
        prefs[keyAnthropicApiKey].orEmpty()
    }

    val nvidiaApiKeyFlow: Flow<String> = context.ringDataStore.data.map { prefs ->
        prefs[keyNvidiaApiKey].orEmpty()
    }

    val claudeOAuthFlow: Flow<ClaudeOAuthCredentials?> = context.ringDataStore.data.map { prefs ->
        val raw = prefs[keyClaudeOAuthJson]
        if (raw.isNullOrBlank()) {
            null
        } else {
            ClaudeOAuthCredentials.parseFlexible(raw).getOrNull()
        }
    }

    val claudeOAuthClearedFlow: Flow<Boolean> = context.ringDataStore.data.map { prefs ->
        prefs[keyClaudeOAuthCleared] ?: false
    }

    suspend fun saveConfig(config: RingConfig) {
        context.ringDataStore.edit { prefs ->
            prefs[keyConfigJson] = config.toJsonString()
        }
    }

    suspend fun updateConfig(transform: (RingConfig) -> RingConfig) {
        context.ringDataStore.edit { prefs ->
            val current = prefs[keyConfigJson]?.let {
                runCatching { RingConfig.fromJsonString(it) }.getOrNull()
            } ?: RingConfig()
            prefs[keyConfigJson] = transform(current).toJsonString()
        }
    }

    suspend fun saveSafTreeUri(uriString: String?) {
        context.ringDataStore.edit { prefs ->
            if (uriString.isNullOrBlank()) {
                prefs.remove(keySafTreeUri)
            } else {
                prefs[keySafTreeUri] = uriString
            }
        }
    }

    suspend fun saveAnthropicApiKey(key: String) {
        context.ringDataStore.edit { prefs ->
            val trimmed = key.trim()
            if (trimmed.isEmpty()) {
                prefs.remove(keyAnthropicApiKey)
            } else {
                prefs[keyAnthropicApiKey] = trimmed
            }
        }
    }

    suspend fun saveNvidiaApiKey(key: String) {
        context.ringDataStore.edit { prefs ->
            val trimmed = key.trim()
            if (trimmed.isEmpty()) {
                prefs.remove(keyNvidiaApiKey)
            } else {
                prefs[keyNvidiaApiKey] = trimmed
            }
        }
    }

    suspend fun saveClaudeOAuth(creds: ClaudeOAuthCredentials) {
        context.ringDataStore.edit { prefs ->
            prefs[keyClaudeOAuthJson] = creds.toStorageJson()
            prefs[keyClaudeOAuthCleared] = false
        }
    }

    suspend fun clearClaudeOAuth(markCleared: Boolean = true) {
        context.ringDataStore.edit { prefs ->
            prefs.remove(keyClaudeOAuthJson)
            prefs[keyClaudeOAuthCleared] = markCleared
        }
    }

    suspend fun importJson(rawJson: String): Result<RingConfig> = runCatching {
        val parsed = RingConfig.fromJsonString(rawJson)
        saveConfig(parsed)
        parsed
    }

    suspend fun resetDefaults() {
        saveConfig(RingConfig())
    }
}
