package com.example.ui.console

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.model.McpToolSchema
import com.example.data.model.RingConfig
import com.example.data.model.ServerKind
import com.example.data.model.ShellHistoryEntity
import com.example.state.ConsoleState
import com.example.ui.components.MonospaceOutputBox
import com.example.ui.components.RingPanel
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont
import com.example.ui.theme.VioletMcp
import org.json.JSONObject

@Composable
fun ConsoleScreen(
    state: ConsoleState,
    config: RingConfig,
    activeWebPtyUrl: String,
    activeMcpUrl: String,
    shellHistory: List<ShellHistoryEntity>,
    onSelectMode: (Int) -> Unit,
    onSelectShellTarget: (String) -> Unit,
    onRunShell: (String) -> Unit,
    onClearHistory: () -> Unit,
    onSelectMcpServer: (ServerKind, String) -> Unit,
    onFetchMcpTools: () -> Unit,
    onSelectMcpTool: (McpToolSchema) -> Unit,
    onCallMcpTool: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        // Header + Mode Switcher
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Terminal & MCP", style = MaterialTheme.typography.headlineMedium)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = listOf("Web PTY", "Shell", "MCP Tools")
                modes.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = state.selectedMode == idx,
                        onClick = { onSelectMode(idx) },
                        shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                        modifier = Modifier.testTag("console_mode_$idx")
                    ) {
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        when (state.selectedMode) {
            0 -> WebPtyPane(
                baseUrl = activeWebPtyUrl,
                config = config,
                modifier = Modifier.weight(1f)
            )
            1 -> ShellRunnerPane(
                state = state,
                history = shellHistory,
                onSelectTarget = onSelectShellTarget,
                onRun = onRunShell,
                onClearHistory = onClearHistory,
                modifier = Modifier.weight(1f)
            )
            2 -> McpInspectorPane(
                state = state,
                activeMcpUrl = activeMcpUrl,
                config = config,
                onSelectServer = onSelectMcpServer,
                onFetchTools = onFetchMcpTools,
                onSelectTool = onSelectMcpTool,
                onCallTool = onCallMcpTool,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPtyPane(
    baseUrl: String,
    config: RingConfig,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var ctrlArmed by remember { mutableStateOf(false) }

    fun sendKeyJs(key: String, code: String = key, keyCode: Int = 0, ctrl: Boolean = false) {
        val wv = webViewRef ?: return
        val js = """
            (function() {
              var ev = new KeyboardEvent('keydown', { key: '$key', code: '$code', keyCode: $keyCode, which: $keyCode, ctrlKey: $ctrl, bubbles: true, cancelable: true });
              var target = document.querySelector('.xterm-helper-textarea') || document.activeElement || document.body;
              target.dispatchEvent(ev);
              if (${key.length == 1 && !ctrl}) {
                var inp = document.querySelector('.xterm-helper-textarea');
                if (inp) { inp.value = '$key'; inp.dispatchEvent(new Event('input', { bubbles: true })); }
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    fun injectText(text: String) {
        val wv = webViewRef ?: return
        val escaped = text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")
        val js = """
            (function() {
              var inp = document.querySelector('.xterm-helper-textarea');
              if (inp) {
                inp.focus();
                var dt = new DataTransfer();
                dt.setData('text/plain', '$escaped');
                inp.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    val headers = remember(baseUrl) {
        if (baseUrl.contains("ngrok", ignoreCase = true)) {
            mapOf("ngrok-skip-browser-warning" to "1")
        } else emptyMap()
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Active URL + Shortcut Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = baseUrl,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                color = EmeraldOnline,
                maxLines = 1
            )
            Surface(
                modifier = Modifier.clickable { webViewRef?.loadUrl(baseUrl, headers) },
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload PTY", modifier = Modifier.size(14.dp), tint = CyanLink)
                    Text("Reload", style = MaterialTheme.typography.labelSmall, color = CyanLink)
                }
            }
            Surface(
                modifier = Modifier.clickable { injectText("ssh jackpotlte\n") },
                shape = RoundedCornerShape(8.dp),
                color = AmberPivot.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, AmberPivot.copy(alpha = 0.5f))
            ) {
                Text(
                    "ssh jackpotlte",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = AmberPivot,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
            Surface(
                modifier = Modifier.clickable { injectText("adb -s ${config.s23TailscaleIp}:${config.s23AdbPort} shell\n") },
                shape = RoundedCornerShape(8.dp),
                color = CyanLink.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, CyanLink.copy(alpha = 0.5f))
            ) {
                Text(
                    "adb s23 shell",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = CyanLink,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // Embedded WebView for xterm.js Web PTY
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
                    }
                    loadUrl(baseUrl, headers)
                    webViewRef = this
                }
            },
            update = { wv ->
                webViewRef = wv
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
        )

        // Custom Soft-Key Terminal Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SoftKeyButton("CTRL", active = ctrlArmed) { ctrlArmed = !ctrlArmed }
            SoftKeyButton("C-c") { sendKeyJs("c", "KeyC", 67, ctrl = true); ctrlArmed = false }
            SoftKeyButton("TAB") { sendKeyJs("Tab", "Tab", 9, ctrl = ctrlArmed); ctrlArmed = false }
            SoftKeyButton("ESC") { sendKeyJs("Escape", "Escape", 27, ctrl = false); ctrlArmed = false }
            SoftKeyButton("←") { sendKeyJs("ArrowLeft", "ArrowLeft", 37) }
            SoftKeyButton("↓") { sendKeyJs("ArrowDown", "ArrowDown", 40) }
            SoftKeyButton("↑") { sendKeyJs("ArrowUp", "ArrowUp", 38) }
            SoftKeyButton("→") { sendKeyJs("ArrowRight", "ArrowRight", 39) }
            SoftKeyButton("/") { injectText("/") }
            SoftKeyButton("-") { injectText("-") }
            SoftKeyButton("|") { injectText("|") }
            SoftKeyButton("PASTE") {
                val txt = clipboard.getText()?.text
                if (!txt.isNullOrEmpty()) injectText(txt)
            }
        }
    }
}

@Composable
private fun SoftKeyButton(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (active) EmeraldOnline.copy(alpha = 0.28f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, if (active) EmeraldOnline else MaterialTheme.colorScheme.outline)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont, fontWeight = FontWeight.Bold),
            color = if (active) EmeraldOnline else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun ShellRunnerPane(
    state: ConsoleState,
    history: List<ShellHistoryEntity>,
    onSelectTarget: (String) -> Unit,
    onRun: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var cmdInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Target Switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "PC" to "PC (bash)",
                "A8" to "A8 (sh)",
                "PC_VIA_A8" to "PC via A8",
                "A8_VIA_PC" to "A8 via PC"
            ).forEach { (id, label) ->
                FilterChip(
                    selected = state.shellTarget == id,
                    onClick = { onSelectTarget(id) },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        // Unrestricted Command Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                placeholder = { Text("Enter unrestricted shell command...", style = MaterialTheme.typography.labelMedium) },
                textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                modifier = Modifier
                    .weight(1f)
                    .testTag("shell_command_input"),
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (cmdInput.isNotBlank()) onRun(cmdInput)
                })
            )
            Button(
                onClick = { onRun(cmdInput) },
                enabled = !state.shellRunning && cmdInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldOnline),
                modifier = Modifier.testTag("shell_run_button")
            ) {
                if (state.shellRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Run command")
                }
            }
        }

        // Live Output
        state.shellOutput?.let { out ->
            MonospaceOutputBox(
                title = if (out.success) "STDOUT" else "ERROR",
                text = out.output,
                base64Image = out.base64Image,
                isError = !out.success,
                routeUsed = out.routeUsed,
                elapsedMs = out.elapsedMs,
                maxHeight = 250.dp
            )
        }

        // History Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("COMMAND HISTORY (${history.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (history.isNotEmpty()) {
                IconButton(onClick = onClearHistory) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear history", modifier = Modifier.size(18.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(history, key = { it.id }) { h ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            cmdInput = h.command
                            onSelectTarget(h.target)
                        },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                h.target,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (h.exitCode == 0) EmeraldOnline else CrimsonOffline
                            )
                            Text(h.routeUsed, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            h.command,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun McpInspectorPane(
    state: ConsoleState,
    activeMcpUrl: String,
    config: RingConfig,
    onSelectServer: (ServerKind, String) -> Unit,
    onFetchTools: () -> Unit,
    onSelectTool: (McpToolSchema) -> Unit,
    onCallTool: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var customUrlDraft by remember(state.mcpCustomUrl) { mutableStateOf(state.mcpCustomUrl) }
    var rawJsonMode by remember { mutableStateOf(false) }
    var rawJsonText by remember { mutableStateOf("{}") }
    val paramValues = remember(state.mcpSelectedTool?.name) {
        mutableStateMapOf<String, String>().apply {
            state.mcpSelectedTool?.properties?.forEach { p ->
                put(p.name, p.defaultValue)
            }
        }
    }

    LaunchedEffect(state.mcpSelectedTool?.name) {
        rawJsonText = buildJsonFromParams(state.mcpSelectedTool, paramValues)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Server Picker Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                ServerKind.TUNNEL_HUB to "Tunnel-Hub :${config.pcTunnelHubPort}",
                ServerKind.OMARCHY to "Omarchy :${config.pcOmarchyPort}",
                ServerKind.A8_MCP to "Galaxy A8 :${config.a8McpPort}",
                ServerKind.CUSTOM to "Custom URL"
            ).forEach { (kind, label) ->
                FilterChip(
                    selected = state.mcpServerKind == kind,
                    onClick = { onSelectServer(kind, customUrlDraft) },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        if (state.mcpServerKind == ServerKind.CUSTOM) {
            OutlinedTextField(
                value = customUrlDraft,
                onValueChange = {
                    customUrlDraft = it
                    onSelectServer(ServerKind.CUSTOM, it)
                },
                label = { Text("Custom MCP Endpoint URL") },
                placeholder = { Text("http://host:port/mcp") },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(
                text = "Endpoint: $activeMcpUrl",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                color = VioletMcp
            )
        }

        Button(
            onClick = onFetchTools,
            enabled = !state.mcpLoadingTools,
            modifier = Modifier.fillMaxWidth().testTag("mcp_fetch_tools_button"),
            colors = ButtonDefaults.buttonColors(containerColor = VioletMcp.copy(alpha = 0.2f), contentColor = VioletMcp),
            border = BorderStroke(1.dp, VioletMcp.copy(alpha = 0.6f))
        ) {
            if (state.mcpLoadingTools) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VioletMcp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Fetch tools/list (${state.mcpTools.size})")
        }

        state.mcpToolsError?.let { err ->
            Text(err, style = MaterialTheme.typography.bodySmall, color = CrimsonOffline)
        }

        if (state.mcpTools.isNotEmpty()) {
            // Tool Selector Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.mcpTools.forEach { tool ->
                    FilterChip(
                        selected = state.mcpSelectedTool?.name == tool.name,
                        onClick = { onSelectTool(tool) },
                        label = { Text(tool.name, style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont)) }
                    )
                }
            }
        }

        state.mcpSelectedTool?.let { tool ->
            RingPanel(borderColor = VioletMcp.copy(alpha = 0.4f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tool.name, style = MaterialTheme.typography.titleMedium.copy(fontFamily = MonoFont), color = VioletMcp)
                        if (tool.description.isNotBlank()) {
                            Text(tool.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("JSON", style = MaterialTheme.typography.labelSmall)
                        Switch(checked = rawJsonMode, onCheckedChange = {
                            if (it) rawJsonText = buildJsonFromParams(tool, paramValues)
                            rawJsonMode = it
                        })
                    }
                }

                if (rawJsonMode) {
                    OutlinedTextField(
                        value = rawJsonText,
                        onValueChange = { rawJsonText = it },
                        label = { Text("Raw JSON Arguments") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (tool.properties.isEmpty()) {
                    Text("No parameters required ({})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    tool.properties.forEach { p ->
                        OutlinedTextField(
                            value = paramValues[p.name].orEmpty(),
                            onValueChange = { paramValues[p.name] = it },
                            label = {
                                Text(
                                    "${p.name} (${p.type})${if (p.required) " *" else ""}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            supportingText = if (p.description.isNotBlank()) ({ Text(p.description, style = MaterialTheme.typography.labelSmall) }) else null,
                            textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Button(
                    onClick = {
                        val payload = if (rawJsonMode) rawJsonText else buildJsonFromParams(tool, paramValues)
                        onCallTool(tool.name, payload)
                    },
                    enabled = !state.mcpCalling,
                    modifier = Modifier.fillMaxWidth().testTag("mcp_call_tool_button")
                ) {
                    if (state.mcpCalling) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Call ${tool.name}")
                }
            }
        }

        state.mcpLastResult?.let { res ->
            MonospaceOutputBox(
                title = if (res.success) "MCP RESULT" else "MCP ERROR",
                text = res.textContent.ifBlank { res.rawJson },
                base64Image = res.base64Image,
                isError = !res.success,
                routeUsed = res.routeUsed,
                elapsedMs = res.elapsedMs,
                maxHeight = 320.dp
            )
        }
    }
}

private fun buildJsonFromParams(tool: McpToolSchema?, values: Map<String, String>): String {
    if (tool == null) return "{}"
    val obj = JSONObject()
    tool.properties.forEach { p ->
        val raw = values[p.name]?.trim().orEmpty()
        if (raw.isEmpty() && !p.required) return@forEach
        when (p.type.lowercase()) {
            "integer" -> obj.put(p.name, raw.toLongOrNull() ?: 0L)
            "number" -> obj.put(p.name, raw.toDoubleOrNull() ?: 0.0)
            "boolean" -> obj.put(p.name, raw.equals("true", ignoreCase = true) || raw == "1")
            "object" -> obj.put(p.name, runCatching { JSONObject(raw) }.getOrDefault(JSONObject()))
            else -> obj.put(p.name, raw)
        }
    }
    return obj.toString(2)
}
