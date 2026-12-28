package com.example.ui.agent

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AgentBackend
import com.example.data.model.AgentMessage
import com.example.data.model.AgentTraceStep
import com.example.state.AgentUiState
import com.example.ui.components.StatusDot
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont
import com.example.ui.theme.VioletMcp

private val starterPrompts = listOf(
    "Diagnose ring & reconnect offline ADB",
    "Inspect PC & A8 disk, battery & daemons",
    "Take PC screenshot and summarize screen",
    "Check Claude Code status in workspace"
)

@Composable
fun AgentPane(
    state: AgentUiState,
    seedPrompt: String = "",
    anthropicKeyConfigured: Boolean = false,
    onSelectBackend: (AgentBackend) -> Unit,
    onSelectNvidiaModel: (String) -> Unit,
    onRefreshNvidiaModels: () -> Unit,
    onSelectClaudeModel: (String) -> Unit = {},
    onRefreshClaudeModels: () -> Unit = {},
    onRefreshClaudeOAuth: () -> Unit = {},
    onSyncClaudeOAuthToPc: () -> Unit = {},
    onOpenRoutesSettings: () -> Unit = {},
    onRefreshClaudeAuth: () -> Unit,
    onLaunchClaudeSignIn: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopRun: () -> Unit,
    onClearChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputDraft by remember(seedPrompt) { mutableStateOf(seedPrompt) }
    var nvidiaMenuExpanded by remember { mutableStateOf(false) }
    var claudeMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.text?.length) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Backend Selector & Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AgentBackend.entries.forEach { backend ->
                    FilterChip(
                        selected = state.selectedBackend == backend,
                        onClick = { onSelectBackend(backend) },
                        label = {
                            Text(
                                backend.label,
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        modifier = Modifier.testTag("agent_backend_${backend.name.lowercase()}")
                    )
                }
            }
            if (state.isRunning) {
                IconButton(
                    onClick = onStopRun,
                    modifier = Modifier.testTag("agent_stop_button")
                ) {
                    Icon(
                        Icons.Rounded.Stop,
                        contentDescription = "Stop agent run",
                        tint = CrimsonOffline
                    )
                }
            } else if (state.messages.isNotEmpty()) {
                IconButton(
                    onClick = onClearChat,
                    modifier = Modifier.testTag("agent_clear_button")
                ) {
                    Icon(
                        Icons.Rounded.DeleteSweep,
                        contentDescription = "Clear agent chat",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Firebase App Check Diagnostics Banner when GEMINI needs attention
        if (state.selectedBackend == AgentBackend.GEMINI && (!state.appCheck.configured || state.appCheck.isPlaceholderFirebase)) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gemini_appcheck_banner"),
                shape = RoundedCornerShape(12.dp),
                color = AmberPivot.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, AmberPivot.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusDot(AmberPivot, size = 7.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Firebase App Check • ${state.appCheck.mode}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = AmberPivot
                        )
                        Text(
                            text = state.appCheck.detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // NVIDIA NIM Model Selector & Key Status Banner
        if (state.selectedBackend == AgentBackend.NVIDIA) {
            val accent = if (state.nvidiaKeyConfigured) EmeraldOnline else AmberPivot
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusDot(accent, size = 7.dp)
                            Column {
                                Text(
                                    text = "NVIDIA NIM (${state.nvidiaModels.size} models)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = accent
                                )
                                Text(
                                    text = when {
                                        !state.nvidiaKeyConfigured -> "Set NVIDIA API key in Routes & Settings (or AI Studio Secrets)"
                                        state.nvidiaModelsError != null -> state.nvidiaModelsError
                                        else -> "${state.selectedNvidiaModel} • ${state.nvidiaKeySourceLabel}"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!state.nvidiaKeyConfigured) {
                                OutlinedButton(
                                    onClick = onOpenRoutesSettings,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                                    modifier = Modifier.testTag("nvidia_setup_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Settings,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Setup", style = MaterialTheme.typography.labelSmall, color = accent)
                                }
                            } else {
                                IconButton(
                                    onClick = onRefreshNvidiaModels,
                                    enabled = !state.loadingNvidiaModels,
                                    modifier = Modifier.testTag("nvidia_refresh_models_button")
                                ) {
                                    if (state.loadingNvidiaModels) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = accent
                                        )
                                    } else {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            contentDescription = "Fetch live NVIDIA models",
                                            tint = accent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Box {
                                OutlinedButton(
                                    onClick = { nvidiaMenuExpanded = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                                    modifier = Modifier.testTag("nvidia_model_dropdown_button")
                                ) {
                                    Text("Models", style = MaterialTheme.typography.labelSmall, color = accent)
                                    Icon(
                                        Icons.Rounded.ExpandMore,
                                        contentDescription = "Pick NVIDIA model",
                                        tint = accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = nvidiaMenuExpanded,
                                    onDismissRequest = { nvidiaMenuExpanded = false }
                                ) {
                                    state.nvidiaModels.take(40).forEach { modelId ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = modelId,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = MonoFont,
                                                        fontWeight = if (modelId == state.selectedNvidiaModel) FontWeight.Bold else FontWeight.Normal
                                                    ),
                                                    color = if (modelId == state.selectedNvidiaModel) EmeraldOnline else MaterialTheme.colorScheme.onSurface
                                                )
                                            },
                                            onClick = {
                                                nvidiaMenuExpanded = false
                                                onSelectNvidiaModel(modelId)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.nvidiaModels.take(8).forEach { modelId ->
                            val shortName = modelId.substringAfterLast('/')
                            FilterChip(
                                selected = state.selectedNvidiaModel == modelId,
                                onClick = { onSelectNvidiaModel(modelId) },
                                label = {
                                    Text(
                                        shortName,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont)
                                    )
                                },
                                modifier = Modifier.testTag("nvidia_chip_${shortName}")
                            )
                        }
                    }
                }
            }
        }

        // Claude API OAuth / Key Status & Model Selector
        if (state.selectedBackend == AgentBackend.CLAUDE_API) {
            val oauth = state.claudeOAuth
            val creds = oauth.credentials
            val accent = when {
                oauth.lastError != null -> CrimsonOffline
                creds != null && !creds.isExpired() -> EmeraldOnline
                creds != null -> AmberPivot
                anthropicKeyConfigured -> CyanLink
                else -> AmberPivot
            }
            val titleText = when {
                creds != null -> "${creds.tierDisplayLabel()} • OAuth"
                anthropicKeyConfigured -> "Claude API • API Key"
                else -> "Claude Auth Needed"
            }
            val subText = when {
                oauth.lastError != null -> oauth.lastError
                creds != null -> "${creds.expirySummary()} • ${creds.source.label}"
                anthropicKeyConfigured -> "Using Anthropic API Key from Settings"
                else -> "Import .credentials.json or set API key in Routes & Settings"
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusDot(accent, size = 7.dp)
                            Column {
                                Text(
                                    text = titleText,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = accent
                                )
                                Text(
                                    text = subText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (creds != null) {
                                IconButton(
                                    onClick = onRefreshClaudeOAuth,
                                    enabled = creds.canAutoRefresh && !oauth.isRefreshing,
                                    modifier = Modifier.testTag("claude_oauth_refresh_button")
                                ) {
                                    if (oauth.isRefreshing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = accent
                                        )
                                    } else {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            contentDescription = if (creds.canAutoRefresh) {
                                                "Refresh Claude OAuth token"
                                            } else {
                                                "No refresh token in session"
                                            },
                                            tint = if (creds.canAutoRefresh) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenRoutesSettings,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                                    modifier = Modifier.testTag("claude_oauth_setup_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Settings,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Setup", style = MaterialTheme.typography.labelSmall, color = accent)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Model: ${state.selectedClaudeModel}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!state.claudeModelsError.isNullOrBlank()) {
                                Text(
                                    text = state.claudeModelsError,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CrimsonOffline,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onRefreshClaudeModels,
                                enabled = !state.loadingClaudeModels && (creds != null || anthropicKeyConfigured),
                                modifier = Modifier.testTag("agent_fetch_claude_models_button")
                            ) {
                                if (state.loadingClaudeModels) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = accent
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.CloudDownload,
                                        contentDescription = "Fetch live Claude models",
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Box {
                                OutlinedButton(
                                    onClick = { claudeMenuExpanded = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                                    modifier = Modifier.testTag("claude_model_dropdown_button")
                                ) {
                                    Text("Models", style = MaterialTheme.typography.labelSmall, color = accent)
                                    Icon(
                                        Icons.Rounded.ExpandMore,
                                        contentDescription = "Pick Claude model",
                                        tint = accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = claudeMenuExpanded,
                                    onDismissRequest = { claudeMenuExpanded = false }
                                ) {
                                    state.claudeModels.take(40).forEach { modelId ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = modelId,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = MonoFont,
                                                        fontWeight = if (modelId == state.selectedClaudeModel) FontWeight.Bold else FontWeight.Normal
                                                    ),
                                                    color = if (modelId == state.selectedClaudeModel) EmeraldOnline else MaterialTheme.colorScheme.onSurface
                                                )
                                            },
                                            onClick = {
                                                claudeMenuExpanded = false
                                                onSelectClaudeModel(modelId)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.claudeModels.take(10).forEach { modelId ->
                            FilterChip(
                                selected = state.selectedClaudeModel == modelId,
                                onClick = { onSelectClaudeModel(modelId) },
                                label = {
                                    Text(
                                        modelId,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont)
                                    )
                                },
                                modifier = Modifier.testTag("claude_chip_${modelId}")
                            )
                        }
                    }
                }
            }
        }

        // Claude Code Auth Status Banner when CLAUDE_CODE is active
        if (state.selectedBackend == AgentBackend.CLAUDE_CODE) {
            val auth = state.claudeAuth
            val hasOAuth = state.claudeOAuth.credentials != null
            val bannerColor = when {
                !auth.checked -> CyanLink
                auth.authenticated -> EmeraldOnline
                else -> AmberPivot
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = bannerColor.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusDot(bannerColor, size = 7.dp)
                            Column {
                                Text(
                                    text = "Claude Code CLI",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = bannerColor
                                )
                                Text(
                                    text = if (auth.checking) "Checking claude auth status on omarchy..." else auth.statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(
                            onClick = onRefreshClaudeAuth,
                            enabled = !auth.checking,
                            modifier = Modifier.testTag("claude_auth_refresh_button")
                        ) {
                            if (auth.checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = bannerColor
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = "Refresh Claude CLI auth",
                                    tint = bannerColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasOAuth) {
                            OutlinedButton(
                                onClick = onSyncClaudeOAuthToPc,
                                enabled = !state.claudeOAuth.isSyncingPc,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                border = BorderStroke(1.dp, CyanLink.copy(alpha = 0.6f)),
                                modifier = Modifier.testTag("claude_code_sync_oauth_button")
                            ) {
                                if (state.claudeOAuth.isSyncingPc) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = CyanLink
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.Sync,
                                        contentDescription = null,
                                        tint = CyanLink,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "Sync OAuth to PC",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanLink
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onLaunchClaudeSignIn,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.6f)),
                            modifier = Modifier.testTag("claude_sign_in_pty_button")
                        ) {
                            Icon(
                                Icons.Rounded.Login,
                                contentDescription = null,
                                tint = bannerColor,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (auth.authenticated) "PTY Auth" else "Sign In via PTY",
                                style = MaterialTheme.typography.labelSmall,
                                color = bannerColor
                            )
                        }
                    }
                }
            }
        }

        // Messages or Starter Chips
        if (state.messages.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = EmeraldOnline,
                    modifier = Modifier.size(34.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "RingHub Autonomous Agent",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    state.selectedBackend.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    starterPrompts.forEachIndexed { idx, prompt ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("agent_starter_$idx")
                                .clickable(enabled = !state.isRunning) { onSendPrompt(prompt) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Terminal,
                                    contentDescription = null,
                                    tint = CyanLink,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    AgentMessageCard(msg)
                }
            }
        }

        // Input Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputDraft,
                onValueChange = { inputDraft = it },
                placeholder = {
                    Text(
                        "Ask RingHub across S23, omarchy & A8...",
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall,
                minLines = 1,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    val trimmed = inputDraft.trim()
                    if (trimmed.isNotEmpty() && !state.isRunning) {
                        inputDraft = ""
                        onSendPrompt(trimmed)
                    }
                }),
                modifier = Modifier
                    .weight(1f)
                    .testTag("agent_prompt_input")
            )
            if (state.isRunning) {
                Button(
                    onClick = onStopRun,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonOffline,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("agent_stop_send_button")
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop agent")
                }
            } else {
                Button(
                    onClick = {
                        val trimmed = inputDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            inputDraft = ""
                            onSendPrompt(trimmed)
                        }
                    },
                    enabled = inputDraft.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldOnline),
                    modifier = Modifier.testTag("agent_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send to agent")
                }
            }
        }
    }
}

@Composable
private fun AgentMessageCard(msg: AgentMessage) {
    val isUser = msg.role == "user"
    val isError = msg.role == "error"

    val borderColor = when {
        isUser -> CyanLink.copy(alpha = 0.5f)
        isError -> CrimsonOffline.copy(alpha = 0.6f)
        else -> EmeraldOnline.copy(alpha = 0.4f)
    }
    val containerColor = when {
        isUser -> CyanLink.copy(alpha = 0.12f)
        isError -> CrimsonOffline.copy(alpha = 0.10f)
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        isUser -> "YOU"
                        isError -> "AGENT ERROR"
                        else -> msg.backendUsed?.label?.uppercase() ?: "RING AGENT"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = when {
                        isUser -> CyanLink
                        isError -> CrimsonOffline
                        else -> EmeraldOnline
                    }
                )
                if (!isUser && msg.modelDetail.isNotBlank()) {
                    Text(
                        text = msg.modelDetail,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (msg.steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    msg.steps.forEach { step ->
                        AgentTraceStepCard(step)
                    }
                }
            }

            if (msg.text.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = msg.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isError) CrimsonOffline else MaterialTheme.colorScheme.onSurface
                    )
                }
            } else if (msg.isStreaming) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = EmeraldOnline
                    )
                    Text(
                        text = if (msg.steps.any { it.isRunning }) "Executing RingHub tools..." else "Thinking...",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanLink
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentTraceStepCard(step: AgentTraceStep) {
    var expanded by remember(step.id) { mutableStateOf(false) }
    val accent = when {
        step.isRunning -> CyanLink
        step.success -> VioletMcp
        else -> CrimsonOffline
    }
    val decodedBitmap = remember(step.base64Image) {
        val raw = step.base64Image
        if (raw.isNullOrBlank()) null
        else runCatching {
            val clean = raw.substringAfter("base64,", raw).trim()
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                when {
                    step.isRunning -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = CyanLink
                    )
                    step.success -> Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = "Step succeeded",
                        tint = EmeraldOnline,
                        modifier = Modifier.size(15.dp)
                    )
                    else -> Icon(
                        Icons.Rounded.ErrorOutline,
                        contentDescription = "Step failed",
                        tint = CrimsonOffline,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Text(
                    text = step.toolName,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont, fontWeight = FontWeight.Bold),
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = accent.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = step.nodeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!step.isRunning && step.elapsedMs > 0L) {
                    Text(
                        text = "${step.elapsedMs}ms",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse step" else "Expand step",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        AnimatedVisibility(visible = expanded || decodedBitmap != null) {
            Column(
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (step.routeUsed.isNotBlank()) {
                    Text(
                        text = "Route: ${step.routeUsed}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                        color = CyanLink
                    )
                }
                if (step.argsSummary.isNotBlank()) {
                    Text(
                        text = "Args: ${step.argsSummary}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont, fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (decodedBitmap != null) {
                    Image(
                        bitmap = decodedBitmap,
                        contentDescription = "Tool screenshot output",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit
                    )
                }
                if (step.outputPreview.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = step.outputPreview,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = MonoFont,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskRingBottomSheet(
    state: AgentUiState,
    anthropicKeyConfigured: Boolean = false,
    onDismiss: () -> Unit,
    onOpenFullConsole: () -> Unit,
    onSelectBackend: (AgentBackend) -> Unit,
    onSelectNvidiaModel: (String) -> Unit,
    onRefreshNvidiaModels: () -> Unit,
    onSelectClaudeModel: (String) -> Unit = {},
    onRefreshClaudeModels: () -> Unit = {},
    onRefreshClaudeOAuth: () -> Unit = {},
    onSyncClaudeOAuthToPc: () -> Unit = {},
    onOpenRoutesSettings: () -> Unit = {},
    onRefreshClaudeAuth: () -> Unit,
    onLaunchClaudeSignIn: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopRun: () -> Unit,
    onClearChat: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = EmeraldOnline,
                        modifier = Modifier.size(20.dp)
                    )
                    Text("Ask Ring Agent", style = MaterialTheme.typography.titleMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onOpenFullConsole,
                        modifier = Modifier.testTag("ask_ring_open_console")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Full Console", style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("ask_ring_close")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close Ask Ring sheet")
                    }
                }
            }
            AgentPane(
                state = state,
                seedPrompt = state.askSheetSeed,
                anthropicKeyConfigured = anthropicKeyConfigured,
                onSelectBackend = onSelectBackend,
                onSelectNvidiaModel = onSelectNvidiaModel,
                onRefreshNvidiaModels = onRefreshNvidiaModels,
                onSelectClaudeModel = onSelectClaudeModel,
                onRefreshClaudeModels = onRefreshClaudeModels,
                onRefreshClaudeOAuth = onRefreshClaudeOAuth,
                onSyncClaudeOAuthToPc = onSyncClaudeOAuthToPc,
                onOpenRoutesSettings = onOpenRoutesSettings,
                onRefreshClaudeAuth = onRefreshClaudeAuth,
                onLaunchClaudeSignIn = onLaunchClaudeSignIn,
                onSendPrompt = onSendPrompt,
                onStopRun = onStopRun,
                onClearChat = onClearChat,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
