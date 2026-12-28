package com.example.ui.routes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.ai.AppCheckDiagnostics
import com.example.data.model.AgentBackend
import com.example.data.model.ClaudeAuthPreference
import com.example.data.model.ClaudeOAuthStatus
import com.example.data.model.NodeId
import com.example.data.model.RingConfig
import com.example.data.model.SUPPORTED_GEMINI_MODELS
import com.example.data.model.ServerKind
import com.example.data.model.TransportRoute
import com.example.ui.components.RingPanel
import com.example.ui.components.StatusDot
import com.example.ui.components.routeColor
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont
import com.example.ui.theme.VioletMcp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RoutesSettingsScreen(
    config: RingConfig,
    anthropicApiKey: String,
    nvidiaApiKey: String,
    claudeOAuth: ClaudeOAuthStatus,
    claudeModels: List<String>,
    loadingClaudeModels: Boolean,
    claudeModelsError: String?,
    nvidiaKeyConfigured: Boolean,
    nvidiaKeySourceLabel: String,
    nvidiaModels: List<String>,
    loadingNvidiaModels: Boolean,
    appCheckDiagnostics: AppCheckDiagnostics,
    onUpdateConfig: ((RingConfig) -> RingConfig) -> Unit,
    onSaveAnthropicApiKey: (String) -> Unit,
    onSaveNvidiaApiKey: (String) -> Unit,
    onSelectClaudeModel: (String) -> Unit,
    onRefreshClaudeModels: () -> Unit,
    onImportClaudeOAuthJson: (String) -> Unit,
    onReloadClaudeOAuthFromSecrets: () -> Unit,
    onRefreshClaudeOAuthToken: () -> Unit,
    onSyncClaudeOAuthToPc: () -> Unit,
    onPullClaudeOAuthFromPc: () -> Unit,
    onClearClaudeOAuthSession: () -> Unit,
    onSelectNvidiaModel: (String) -> Unit,
    onRefreshNvidiaModels: () -> Unit,
    onMoveRoutePriority: (NodeId, String, Int) -> Unit,
    onUpdateRouteEntry: (NodeId, TransportRoute) -> Unit,
    onAddCustomEndpoint: (String, String, ServerKind) -> Unit,
    onRemoveCustomEndpoint: (String) -> Unit,
    onExportJson: () -> String,
    onImportJson: (String) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showExportDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showClaudeOAuthPasteDialog by remember { mutableStateOf(false) }
    var showAddEndpointDialog by remember { mutableStateOf(false) }
    var exportedJsonText by remember { mutableStateOf("") }

    val claudeCredsPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val rawText = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (!rawText.isNullOrBlank()) {
                    onImportClaudeOAuthJson(rawText)
                }
            }
        }
    }

    var s23Ip by remember(config.s23TailscaleIp) { mutableStateOf(config.s23TailscaleIp) }
    var s23AdbPort by remember(config.s23AdbPort) { mutableStateOf(config.s23AdbPort.toString()) }
    var pcHubPort by remember(config.pcTunnelHubPort) { mutableStateOf(config.pcTunnelHubPort.toString()) }
    var pcOmarchyPort by remember(config.pcOmarchyPort) { mutableStateOf(config.pcOmarchyPort.toString()) }
    var pcPtyPort by remember(config.pcWebPtyPort) { mutableStateOf(config.pcWebPtyPort.toString()) }
    var pcBridgePort by remember(config.pcBridgePort) { mutableStateOf(config.pcBridgePort.toString()) }
    var a8McpPort by remember(config.a8McpPort) { mutableStateOf(config.a8McpPort.toString()) }
    var hubOverride by remember(config.pcTunnelHubUrlOverride) { mutableStateOf(config.pcTunnelHubUrlOverride) }
    var omarchyOverride by remember(config.pcOmarchyMcpUrlOverride) { mutableStateOf(config.pcOmarchyMcpUrlOverride) }
    var ptyOverride by remember(config.pcWebPtyUrlOverride) { mutableStateOf(config.pcWebPtyUrlOverride) }
    var bridgeOverride by remember(config.pcBridgeUrlOverride) { mutableStateOf(config.pcBridgeUrlOverride) }
    var a8Override by remember(config.a8McpUrlOverride) { mutableStateOf(config.a8McpUrlOverride) }
    var showOverrides by remember {
        mutableStateOf(
            config.pcTunnelHubUrlOverride.isNotBlank() ||
                config.pcOmarchyMcpUrlOverride.isNotBlank() ||
                config.pcWebPtyUrlOverride.isNotBlank() ||
                config.pcBridgeUrlOverride.isNotBlank() ||
                config.a8McpUrlOverride.isNotBlank()
        )
    }
    var dlS23 by remember(config.defaultS23DownloadDir) { mutableStateOf(config.defaultS23DownloadDir) }
    var dlPc by remember(config.defaultPcDownloadDir) { mutableStateOf(config.defaultPcDownloadDir) }
    var dlA8 by remember(config.defaultA8DownloadDir) { mutableStateOf(config.defaultA8DownloadDir) }
    var claudeWorkDir by remember(config.claudeWorkDir) { mutableStateOf(config.claudeWorkDir) }
    var anthropicKeyDraft by remember(anthropicApiKey) { mutableStateOf(anthropicApiKey) }
    var showAnthropicKey by remember { mutableStateOf(false) }
    var nvidiaKeyDraft by remember(nvidiaApiKey) { mutableStateOf(nvidiaApiKey) }
    var showNvidiaKey by remember { mutableStateOf(false) }
    var anthropicBaseDraft by remember(config.anthropicApiBaseUrl) { mutableStateOf(config.anthropicApiBaseUrl) }
    var claudeModelDraft by remember(config.claudeApiModelId) { mutableStateOf(config.claudeApiModelId) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Routes & Settings", style = MaterialTheme.typography.headlineMedium)
                    Text("Failover priority, ports, theme & backup", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onResetDefaults) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset defaults", tint = AmberPivot)
                }
            }
        }

        // AI Agent & Claude Settings
        item {
            RingPanel(borderColor = VioletMcp.copy(alpha = 0.45f)) {
                Text("AI AGENT, NVIDIA NIM & CLAUDE", style = MaterialTheme.typography.labelSmall, color = VioletMcp)
                Text(
                    "Default Agent Backend",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AgentBackend.entries.forEach { backend ->
                        FilterChip(
                            selected = config.preferredAgentBackend == backend,
                            onClick = {
                                onUpdateConfig { it.copy(preferredAgentBackend = backend) }
                            },
                            label = { Text(backend.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("settings_backend_${backend.name.lowercase()}")
                        )
                    }
                }
                Text(
                    "Gemini Primary Model (${config.geminiPrimaryModel})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SUPPORTED_GEMINI_MODELS.forEach { modelId ->
                        FilterChip(
                            selected = config.geminiPrimaryModel == modelId,
                            onClick = { onUpdateConfig { it.copy(geminiPrimaryModel = modelId) } },
                            label = {
                                Text(modelId, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont))
                            },
                            modifier = Modifier.testTag("settings_gemini_primary_$modelId")
                        )
                    }
                }
                Text(
                    "Gemini Fallback Model (${config.geminiFallbackModel})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SUPPORTED_GEMINI_MODELS.forEach { modelId ->
                        FilterChip(
                            selected = config.geminiFallbackModel == modelId,
                            onClick = { onUpdateConfig { it.copy(geminiFallbackModel = modelId) } },
                            label = {
                                Text(modelId, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont))
                            },
                            modifier = Modifier.testTag("settings_gemini_fallback_$modelId")
                        )
                    }
                }
                Text(
                    "Max Agent Steps (${config.maxAgentSteps})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(8, 12, 16, 24).forEach { stepsCount ->
                        FilterChip(
                            selected = config.maxAgentSteps == stepsCount,
                            onClick = { onUpdateConfig { it.copy(maxAgentSteps = stepsCount) } },
                            label = {
                                Text("$stepsCount steps", style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.testTag("settings_max_steps_$stepsCount")
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "NVIDIA NIM Model (${config.nvidiaModelId.substringAfterLast('/')})",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (nvidiaKeyConfigured) EmeraldOnline else AmberPivot
                        )
                        Text(
                            "Key source: $nvidiaKeySourceLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onRefreshNvidiaModels,
                        enabled = nvidiaKeyConfigured && !loadingNvidiaModels
                    ) {
                        Text(if (loadingNvidiaModels) "Syncing..." else "Fetch Models", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    nvidiaModels.take(10).forEach { modelId ->
                        FilterChip(
                            selected = config.nvidiaModelId == modelId,
                            onClick = { onSelectNvidiaModel(modelId) },
                            label = {
                                Text(
                                    modelId.substringAfterLast('/'),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont)
                                )
                            }
                        )
                    }
                }
                OutlinedTextField(
                    value = nvidiaKeyDraft,
                    onValueChange = { nvidiaKeyDraft = it },
                    label = { Text("Runtime NVIDIA NIM API Key (on-device)") },
                    placeholder = { Text("nvapi-...") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    visualTransformation = if (showNvidiaKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showNvidiaKey = !showNvidiaKey }) {
                            Icon(
                                imageVector = if (showNvidiaKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showNvidiaKey) "Hide NVIDIA key" else "Show NVIDIA key"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_nvidia_key_input")
                )
                Button(
                    onClick = { onSaveNvidiaApiKey(nvidiaKeyDraft) },
                    modifier = Modifier.fillMaxWidth().testTag("save_nvidia_key_button")
                ) {
                    Text(if (nvidiaKeyDraft.isBlank() && nvidiaApiKey.isNotBlank()) "Clear Runtime NVIDIA Key" else "Save NVIDIA Key")
                }
                SettingSwitchRow(
                    title = "Allow APK-Baked Secrets Fallback",
                    subtitle = "Disable to require explicit device-local NVIDIA / Claude keys instead of BuildConfig",
                    checked = config.allowBuildConfigSecretsFallback,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(allowBuildConfigSecretsFallback = v) } }
                )
                Text(
                    text = "Gemini App Check (${appCheckDiagnostics.mode}): ${appCheckDiagnostics.detail}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (appCheckDiagnostics.configured && !appCheckDiagnostics.isPlaceholderFirebase) EmeraldOnline else AmberPivot
                )
                // Claude Max OAuth Session Card
                val oauthCreds = claudeOAuth.credentials
                val oauthAccent = when {
                    claudeOAuth.lastError != null -> CrimsonOffline
                    oauthCreds != null && !oauthCreds.isExpired() -> EmeraldOnline
                    oauthCreds != null -> AmberPivot
                    else -> AmberPivot
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = oauthAccent.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, oauthAccent.copy(alpha = 0.4f))
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusDot(oauthAccent, size = 8.dp)
                                Column {
                                    Text(
                                        text = if (oauthCreds != null) "${oauthCreds.tierDisplayLabel()} Session" else "Claude OAuth Session",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = oauthAccent
                                    )
                                    Text(
                                        text = if (oauthCreds != null) {
                                            "${oauthCreds.expirySummary()} • ${oauthCreds.source.label}"
                                        } else {
                                            "Import ~/.claude/.credentials.json to use Claude without an API key"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (oauthCreds != null && oauthCreds.scopes.isNotEmpty()) {
                                        Text(
                                            text = "Scopes: ${oauthCreds.scopes.joinToString(", ")}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                            color = CyanLink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!claudeOAuth.lastError.isNullOrBlank()) {
                                        Text(
                                            text = claudeOAuth.lastError,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CrimsonOffline,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (oauthCreds != null) {
                                IconButton(
                                    onClick = onClearClaudeOAuthSession,
                                    modifier = Modifier.testTag("settings_clear_claude_oauth_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Clear Claude OAuth session",
                                        tint = CrimsonOffline,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { claudeCredsPicker.launch(arrayOf("application/json", "*/*")) },
                                modifier = Modifier.weight(1f).testTag("settings_import_claude_file_button")
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Import File", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { showClaudeOAuthPasteDialog = true },
                                modifier = Modifier.weight(1f).testTag("settings_paste_claude_json_button")
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Paste JSON", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (oauthCreds != null) {
                                OutlinedButton(
                                    onClick = onRefreshClaudeOAuthToken,
                                    enabled = oauthCreds.canAutoRefresh && !claudeOAuth.isRefreshing,
                                    modifier = Modifier.testTag("settings_refresh_claude_oauth_button")
                                ) {
                                    if (claudeOAuth.isRefreshing) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (oauthCreds.canAutoRefresh) "Refresh Token" else "No Refresh Token",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                OutlinedButton(
                                    onClick = onSyncClaudeOAuthToPc,
                                    enabled = !claudeOAuth.isSyncingPc,
                                    modifier = Modifier.testTag("settings_push_claude_pc_button")
                                ) {
                                    if (claudeOAuth.isSyncingPc) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(15.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text("Sync → PC", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            OutlinedButton(
                                onClick = onPullClaudeOAuthFromPc,
                                enabled = !claudeOAuth.isSyncingPc,
                                modifier = Modifier.testTag("settings_pull_claude_pc_button")
                            ) {
                                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pull ← PC", style = MaterialTheme.typography.labelSmall)
                            }
                            if (claudeOAuth.hasSecretsFallback) {
                                OutlinedButton(
                                    onClick = onReloadClaudeOAuthFromSecrets,
                                    modifier = Modifier.testTag("settings_secrets_claude_oauth_button")
                                ) {
                                    Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Load Secrets", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        if (oauthCreds != null && !oauthCreds.canAutoRefresh) {
                            Text(
                                text = "Access-token-only session imported (no refreshToken). Import full ~/.claude/.credentials.json to enable auto-refresh.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberPivot
                            )
                        }

                        Text(
                            text = "Note: Anthropic refresh tokens are single-use. When S23 refreshes a shared session while omarchy is reachable, it auto-syncs the rotated token (with a .bak backup); if rotated offline, tap 'Pull ← PC' or 'Sync → PC' before launching Claude Code.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            "Claude Auth Mode (${config.claudeAuthPreference.label})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ClaudeAuthPreference.entries.forEach { pref ->
                                FilterChip(
                                    selected = config.claudeAuthPreference == pref,
                                    onClick = { onUpdateConfig { it.copy(claudeAuthPreference = pref) } },
                                    label = {
                                        Text(pref.label, style = MaterialTheme.typography.labelSmall)
                                    },
                                    modifier = Modifier.testTag("settings_claude_auth_${pref.name.lowercase()}")
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Claude API Model (${config.claudeApiModelId})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (oauthCreds != null || anthropicApiKey.isNotBlank()) EmeraldOnline else AmberPivot,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!claudeModelsError.isNullOrBlank()) {
                                    Text(
                                        claudeModelsError,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CrimsonOffline,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            TextButton(
                                onClick = onRefreshClaudeModels,
                                enabled = !loadingClaudeModels && (oauthCreds != null || anthropicApiKey.isNotBlank()),
                                modifier = Modifier.testTag("settings_fetch_claude_models_button")
                            ) {
                                Text(if (loadingClaudeModels) "Syncing..." else "Fetch Models", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            claudeModels.take(20).forEach { modelId ->
                                FilterChip(
                                    selected = config.claudeApiModelId == modelId,
                                    onClick = { onSelectClaudeModel(modelId) },
                                    label = {
                                        Text(
                                            modelId,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont)
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_claude_model_${modelId}")
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = claudeModelDraft,
                                onValueChange = { claudeModelDraft = it },
                                label = { Text("Custom Claude Model ID") },
                                placeholder = { Text("claude-sonnet-4-6") },
                                textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_custom_claude_model_input")
                            )
                            OutlinedButton(
                                onClick = {
                                    if (claudeModelDraft.isNotBlank()) onSelectClaudeModel(claudeModelDraft)
                                },
                                modifier = Modifier.testTag("settings_apply_claude_model_button")
                            ) {
                                Text("Use", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                SettingSwitchRow(
                    title = "Claude OAuth CLI Headers",
                    subtitle = "Send claude-cli / oauth-2025-04-20 headers with Bearer tokens (disable for standard gateways)",
                    checked = config.claudeCliHeadersEnabled,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(claudeCliHeadersEnabled = v) } }
                )
                SettingSwitchRow(
                    title = "Claude CLI Auto-Approve Flags",
                    subtitle = "Pass --dangerously-skip-permissions on omarchy headless CLI runs",
                    checked = config.claudeSkipPermissions,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(claudeSkipPermissions = v) } }
                )

                OutlinedTextField(
                    value = anthropicBaseDraft,
                    onValueChange = { anthropicBaseDraft = it },
                    label = { Text("Anthropic / Proxy API Base URL") },
                    placeholder = { Text("https://api.anthropic.com") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_anthropic_base_url_input")
                )
                OutlinedTextField(
                    value = claudeWorkDir,
                    onValueChange = { claudeWorkDir = it },
                    label = { Text("Claude Code Working Directory (PC)") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = anthropicKeyDraft,
                    onValueChange = { anthropicKeyDraft = it },
                    label = { Text("Optional Anthropic API Key (off-PC fallback)") },
                    placeholder = { Text("sk-ant-...") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    visualTransformation = if (showAnthropicKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showAnthropicKey = !showAnthropicKey }) {
                            Icon(
                                imageVector = if (showAnthropicKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showAnthropicKey) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_anthropic_key_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onUpdateConfig {
                                it.copy(
                                    claudeWorkDir = claudeWorkDir.trim().ifBlank { "/home/dosa" },
                                    anthropicApiBaseUrl = anthropicBaseDraft.trim().ifBlank { "https://api.anthropic.com" }
                                )
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("save_claude_workdir_button")
                    ) {
                        Text("Save Claude Paths")
                    }
                    Button(
                        onClick = { onSaveAnthropicApiKey(anthropicKeyDraft) },
                        modifier = Modifier.weight(1f).testTag("save_anthropic_key_button")
                    ) {
                        Text("Save API Key")
                    }
                }
            }
        }

        // Appearance & Failover Toggles
        item {
            RingPanel {
                Text("RING & APPEARANCE", style = MaterialTheme.typography.labelSmall, color = EmeraldOnline)
                SettingSwitchRow(
                    title = "Enable Indirect Pivot Failover",
                    subtitle = "Use A8.pc or PC.tunnel_a8 if direct routes drop",
                    checked = config.enablePivotBackup,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(enablePivotBackup = v) } }
                )
                SettingSwitchRow(
                    title = "AMOLED True-Black Theme",
                    subtitle = "Pure #000000 canvas for S23 Ultra OLED",
                    checked = config.amoledDarkMode,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(amoledDarkMode = v) } }
                )
                SettingSwitchRow(
                    title = "Dark Mode",
                    subtitle = "Disable for light surface contrast",
                    checked = config.useDarkTheme,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(useDarkTheme = v) } }
                )
                SettingSwitchRow(
                    title = "Confirm Reboot Macros",
                    subtitle = "Prompt once before rebooting edge nodes",
                    checked = config.confirmRebootActions,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(confirmRebootActions = v) } }
                )
            }
        }

        // PC Failover Route Priority List
        item {
            RingPanel(borderColor = EmeraldOnline.copy(alpha = 0.4f)) {
                Text("PC (omarchy) ROUTE PRIORITY", style = MaterialTheme.typography.labelSmall, color = EmeraldOnline)
                config.pcRoutes.forEachIndexed { idx, route ->
                    EditableRouteRow(
                        route = route,
                        canMoveUp = idx > 0,
                        canMoveDown = idx < config.pcRoutes.lastIndex,
                        onMoveUp = { onMoveRoutePriority(NodeId.PC, route.id, -1) },
                        onMoveDown = { onMoveRoutePriority(NodeId.PC, route.id, 1) },
                        onUpdate = { onUpdateRouteEntry(NodeId.PC, it) }
                    )
                }
            }
        }

        // A8 Failover Route Priority List
        item {
            RingPanel(borderColor = AmberPivot.copy(alpha = 0.4f)) {
                Text("GALAXY A8 ROUTE PRIORITY", style = MaterialTheme.typography.labelSmall, color = AmberPivot)
                config.a8Routes.forEachIndexed { idx, route ->
                    EditableRouteRow(
                        route = route,
                        canMoveUp = idx > 0,
                        canMoveDown = idx < config.a8Routes.lastIndex,
                        onMoveUp = { onMoveRoutePriority(NodeId.A8, route.id, -1) },
                        onMoveDown = { onMoveRoutePriority(NodeId.A8, route.id, 1) },
                        onUpdate = { onUpdateRouteEntry(NodeId.A8, it) }
                    )
                }
            }
        }

        // Ports & S23 Defaults
        item {
            RingPanel {
                Text("PORTS & S23 ADB TARGET", style = MaterialTheme.typography.labelSmall, color = CyanLink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = s23Ip,
                        onValueChange = { s23Ip = it },
                        label = { Text("S23 Tailscale IP") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier.weight(1.4f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = s23AdbPort,
                        onValueChange = { s23AdbPort = it },
                        label = { Text("ADB Port") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier.weight(0.8f),
                        singleLine = true
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = pcHubPort,
                        onValueChange = { pcHubPort = it },
                        label = { Text("Hub Port") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = pcOmarchyPort,
                        onValueChange = { pcOmarchyPort = it },
                        label = { Text("Omarchy") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = pcPtyPort,
                        onValueChange = { pcPtyPort = it },
                        label = { Text("Web PTY") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = pcBridgePort,
                        onValueChange = { pcBridgePort = it },
                        label = { Text("PC Bridge Port") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_pc_bridge_port_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = a8McpPort,
                        onValueChange = { a8McpPort = it },
                        label = { Text("A8 MCP Port") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_a8_mcp_port_input"),
                        singleLine = true
                    )
                }
                OutlinedTextField(
                    value = dlS23,
                    onValueChange = { dlS23 = it },
                    label = { Text("Default S23 Folder (app://downloads or SAF URI)") },
                    placeholder = { Text("app://downloads") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = dlPc,
                    onValueChange = { dlPc = it },
                    label = { Text("Default PC Download Folder") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = dlA8,
                    onValueChange = { dlA8 = it },
                    label = { Text("Default A8 Download Folder") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                SettingSwitchRow(
                    title = "Split-Host HTTPS / ngrok Overrides",
                    subtitle = "Optional per-service URLs when PC/A8 services use separate tunnels instead of one reverse proxy",
                    checked = showOverrides,
                    onCheckedChange = { showOverrides = it }
                )
                if (showOverrides) {
                    OutlinedTextField(
                        value = hubOverride,
                        onValueChange = { hubOverride = it },
                        label = { Text("PC Tunnel-Hub URL Override") },
                        placeholder = { Text("https://hub.example.dev/mcp") },
                        textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_override_tunnel_hub"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = omarchyOverride,
                        onValueChange = { omarchyOverride = it },
                        label = { Text("PC Omarchy MCP URL Override") },
                        placeholder = { Text("https://omarchy.example.dev/mcp") },
                        textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_override_omarchy"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = ptyOverride,
                        onValueChange = { ptyOverride = it },
                        label = { Text("PC Web PTY URL Override") },
                        placeholder = { Text("https://pty.example.dev/") },
                        textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_override_web_pty"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = bridgeOverride,
                        onValueChange = { bridgeOverride = it },
                        label = { Text("PC Bridge URL Override") },
                        placeholder = { Text("https://bridge.example.dev/") },
                        textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_override_pc_bridge"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = a8Override,
                        onValueChange = { a8Override = it },
                        label = { Text("A8 MCP URL Override") },
                        placeholder = { Text("https://a8.example.dev/mcp") },
                        textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_override_a8_mcp"),
                        singleLine = true
                    )
                }
                Button(
                    onClick = {
                        onUpdateConfig {
                            it.copy(
                                s23TailscaleIp = s23Ip.trim(),
                                s23AdbPort = s23AdbPort.toIntOrNull() ?: 5555,
                                pcTunnelHubPort = pcHubPort.toIntOrNull() ?: 8766,
                                pcOmarchyPort = pcOmarchyPort.toIntOrNull() ?: 8765,
                                pcWebPtyPort = pcPtyPort.toIntOrNull() ?: 7681,
                                pcBridgePort = pcBridgePort.toIntOrNull() ?: 8799,
                                a8McpPort = a8McpPort.toIntOrNull() ?: 7682,
                                pcTunnelHubUrlOverride = hubOverride.trim(),
                                pcOmarchyMcpUrlOverride = omarchyOverride.trim(),
                                pcWebPtyUrlOverride = ptyOverride.trim(),
                                pcBridgeUrlOverride = bridgeOverride.trim(),
                                a8McpUrlOverride = a8Override.trim(),
                                defaultS23DownloadDir = dlS23.trim(),
                                defaultPcDownloadDir = dlPc.trim(),
                                defaultA8DownloadDir = dlA8.trim()
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("save_ports_button")
                ) {
                    Text("Save Ports, Overrides & Folders")
                }
            }
        }

        // Custom Endpoints
        item {
            RingPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CUSTOM ENDPOINTS (${config.customEndpoints.size})", style = MaterialTheme.typography.labelSmall, color = CyanLink)
                    IconButton(onClick = { showAddEndpointDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add endpoint", tint = EmeraldOnline)
                    }
                }
                if (config.customEndpoints.isEmpty()) {
                    Text(
                        "Add extra HTTP, MCP, or Web PTY nodes to keep them inside your backup JSON profile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    config.customEndpoints.forEach { ep ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ep.name, style = MaterialTheme.typography.titleSmall)
                                Text(ep.url, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont), color = CyanLink)
                            }
                            IconButton(onClick = { onRemoveCustomEndpoint(ep.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Remove", tint = CrimsonOffline, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // Export / Import JSON Config
        item {
            RingPanel {
                Text("CONFIG BACKUP (JSON)", style = MaterialTheme.typography.labelSmall, color = EmeraldOnline)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            exportedJsonText = onExportJson()
                            clipboard.setText(AnnotatedString(exportedJsonText))
                            showExportDialog = true
                        },
                        modifier = Modifier.weight(1f).testTag("export_config_button")
                    ) {
                        Icon(Icons.Rounded.Upload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export JSON")
                    }
                    Button(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.weight(1f).testTag("import_config_button")
                    ) {
                        Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import JSON")
                    }
                }
            }
        }
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Exported RingConfig (copied)") },
            text = {
                OutlinedTextField(
                    value = exportedJsonText,
                    onValueChange = {},
                    readOnly = true,
                    textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = { TextButton(onClick = { showExportDialog = false }) { Text("Done") } }
        )
    }

    if (showImportDialog) {
        var jsonDraft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import RingConfig JSON") },
            text = {
                OutlinedTextField(
                    value = jsonDraft,
                    onValueChange = { jsonDraft = it },
                    placeholder = { Text("{ ... }") },
                    textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (jsonDraft.isNotBlank()) {
                        onImportJson(jsonDraft)
                        showImportDialog = false
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("Cancel") } }
        )
    }

    if (showClaudeOAuthPasteDialog) {
        var oauthDraft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showClaudeOAuthPasteDialog = false },
            title = { Text("Paste Claude .credentials.json") },
            text = {
                OutlinedTextField(
                    value = oauthDraft,
                    onValueChange = { oauthDraft = it },
                    placeholder = { Text("{\"claudeAiOauth\": {\"accessToken\": ...}}") },
                    textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_claude_oauth_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (oauthDraft.isNotBlank()) {
                            onImportClaudeOAuthJson(oauthDraft)
                            showClaudeOAuthPasteDialog = false
                        }
                    },
                    modifier = Modifier.testTag("confirm_paste_claude_oauth_button")
                ) { Text("Import OAuth") }
            },
            dismissButton = { TextButton(onClick = { showClaudeOAuthPasteDialog = false }) { Text("Cancel") } }
        )
    }

    if (showAddEndpointDialog) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddEndpointDialog = false },
            title = { Text("Add Custom Endpoint") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("URL") },
                        placeholder = { Text("http://100.x.x.x:8080/mcp") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank() && url.isNotBlank()) {
                        onAddCustomEndpoint(name, url, ServerKind.CUSTOM)
                        showAddEndpointDialog = false
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showAddEndpointDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun EditableRouteRow(
    route: TransportRoute,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onUpdate: (TransportRoute) -> Unit
) {
    var hostDraft by remember(route.host) { mutableStateOf(route.host) }
    val accent = routeColor(route.kind)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, accent.copy(alpha = if (route.enabled) 0.45f else 0.18f))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${route.priority + 1}. ${route.kind.label}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = accent
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                        Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                    }
                    Switch(
                        checked = route.enabled,
                        onCheckedChange = { onUpdate(route.copy(enabled = it)) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = hostDraft,
                    onValueChange = { hostDraft = it },
                    textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                if (hostDraft != route.host) {
                    TextButton(onClick = { onUpdate(route.copy(host = hostDraft.trim())) }) {
                        Text("Apply", color = EmeraldOnline)
                    }
                }
            }
        }
    }
}
