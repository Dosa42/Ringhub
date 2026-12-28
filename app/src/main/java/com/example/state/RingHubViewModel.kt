package com.example.state

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.model.A8HealthSnapshot
import com.example.data.model.CustomEndpoint
import com.example.data.model.FileEntry
import com.example.data.model.MacroEntity
import com.example.data.model.McpCallResult
import com.example.data.model.McpToolSchema
import com.example.data.model.NodeId
import com.example.data.model.PcHealthSnapshot
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.RouteKind
import com.example.data.model.S23LocalInfo
import com.example.data.model.ServerKind
import com.example.data.model.ShellHistoryEntity
import com.example.data.model.ShellOutput
import com.example.data.model.TransferTask
import com.example.data.model.TransportRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

data class FileBrowserState(
    val currentNode: NodeId = NodeId.S23,
    val paths: Map<NodeId, String> = mapOf(
        NodeId.S23 to "/sdcard/Download",
        NodeId.PC to "/home/dosa",
        NodeId.A8 to "/root"
    ),
    val entries: Map<NodeId, List<FileEntry>> = emptyMap(),
    val loading: Boolean = false,
    val error: String? = null,
    val activeEditorEntry: FileEntry? = null,
    val editorContent: String = "",
    val editorLoading: Boolean = false,
    val checksumEntry: FileEntry? = null,
    val checksumOutput: String? = null
)

data class MacroDeckState(
    val isRunning: Boolean = false,
    val lastMacroTitle: String = "",
    val lastOutput: ShellOutput? = null,
    val drawerExpanded: Boolean = false
)

data class ConsoleState(
    val selectedMode: Int = 0, // 0=Web PTY, 1=Shell Runner, 2=MCP Inspector
    val shellTarget: String = "PC", // "PC", "A8", "PC_VIA_A8", "A8_VIA_PC"
    val shellRunning: Boolean = false,
    val shellOutput: ShellOutput? = null,
    val webPtyCustomUrl: String? = null,
    val webPtyPendingCommand: String? = null,
    val mcpServerKind: ServerKind = ServerKind.TUNNEL_HUB,
    val mcpCustomUrl: String = "",
    val mcpTools: List<McpToolSchema> = emptyList(),
    val mcpLoadingTools: Boolean = false,
    val mcpToolsError: String? = null,
    val mcpSelectedTool: McpToolSchema? = null,
    val mcpCalling: Boolean = false,
    val mcpLastResult: McpCallResult? = null
)

data class RingDashboardState(
    val isProbing: Boolean = false,
    val pcRoute: ResolvedRoute = ResolvedRoute(NodeId.PC, RouteKind.OFFLINE, null, null, -1L, false, false),
    val a8Route: ResolvedRoute = ResolvedRoute(NodeId.A8, RouteKind.OFFLINE, null, null, -1L, false, false),
    val pcHealth: PcHealthSnapshot = PcHealthSnapshot(),
    val a8Health: A8HealthSnapshot = A8HealthSnapshot(),
    val s23Info: S23LocalInfo = S23LocalInfo(),
    val lastActionBanner: String? = null,
    val lastProbeAtMs: Long = 0L
)

class RingHubViewModel(private val container: AppContainer) : ViewModel() {

    val config: StateFlow<RingConfig> = container.configStore.configFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, RingConfig())

    val safTreeUri: StateFlow<String?> = container.configStore.safTreeUriFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val macros: StateFlow<List<MacroEntity>> = container.macroRepository.allMacros
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val shellHistory: StateFlow<List<ShellHistoryEntity>> = container.macroRepository.shellHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transfers: StateFlow<List<TransferTask>> = container.transferManager.transfers

    private val _dashboard = MutableStateFlow(RingDashboardState())
    val dashboard: StateFlow<RingDashboardState> = _dashboard.asStateFlow()

    private val _files = MutableStateFlow(FileBrowserState())
    val files: StateFlow<FileBrowserState> = _files.asStateFlow()

    private val _macroDeck = MutableStateFlow(MacroDeckState())
    val macroDeck: StateFlow<MacroDeckState> = _macroDeck.asStateFlow()

    private val _console = MutableStateFlow(ConsoleState())
    val console: StateFlow<ConsoleState> = _console.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var lastNetworkEvent = 0L

    init {
        viewModelScope.launch(Dispatchers.IO) {
            container.macroRepository.ensureDefaultPresets()
        }
        // Event-driven refresh on ConnectivityManager.NetworkCallback transitions ONLY
        viewModelScope.launch {
            container.networkMonitor.networkEventCounter.collectLatest { eventId ->
                if (eventId > 0 && eventId != lastNetworkEvent) {
                    lastNetworkEvent = eventId
                    refreshRing(silent = true)
                }
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    private fun postToast(msg: String) {
        _toastMessage.value = msg
    }

    // ─── Event-Driven Ring Probe & Health ────────────────────────────────────

    fun refreshRing(silent: Boolean = false) {
        if (_dashboard.value.isProbing) return
        viewModelScope.launch {
            val currentCfg = config.value
            val local = container.networkMonitor.collectLocalInfo(safTreeUri.value)
            _dashboard.update {
                it.copy(
                    isProbing = true,
                    s23Info = local,
                    lastActionBanner = if (!silent) "Probing Tailscale / LAN / USB / ngrok..." else it.lastActionBanner
                )
            }

            val (pcResolved, a8Resolved) = container.transportRouter.resolveAll(currentCfg)
            _dashboard.update {
                it.copy(
                    pcRoute = pcResolved,
                    a8Route = a8Resolved,
                    lastProbeAtMs = System.currentTimeMillis()
                )
            }

            val pcSnapDeferred = launch {
                val snap = if (pcResolved.isOnline || a8Resolved.isOnline) {
                    container.ringRepository.fetchPcHealth(currentCfg, pcResolved, a8Resolved)
                } else {
                    PcHealthSnapshot(reachable = false, error = "All PC routes offline")
                }
                _dashboard.update { it.copy(pcHealth = snap) }
            }

            val a8SnapDeferred = launch {
                val snap = if (a8Resolved.isOnline || pcResolved.isOnline) {
                    container.ringRepository.fetchA8Health(currentCfg, a8Resolved, pcResolved)
                } else {
                    A8HealthSnapshot(reachable = false, error = "All A8 routes offline")
                }
                _dashboard.update { it.copy(a8Health = snap) }
            }

            pcSnapDeferred.join()
            a8SnapDeferred.join()
            _dashboard.update { it.copy(isProbing = false, lastActionBanner = null) }
        }
    }

    fun setRouteOverride(node: NodeId, routeIdOrPivotOrNull: String?) {
        viewModelScope.launch {
            container.configStore.updateConfig { cfg ->
                when (node) {
                    NodeId.PC -> cfg.copy(pinnedPcRouteId = routeIdOrPivotOrNull)
                    NodeId.A8 -> cfg.copy(pinnedA8RouteId = routeIdOrPivotOrNull)
                    NodeId.S23 -> cfg
                }
            }
            val label = when (routeIdOrPivotOrNull) {
                null -> "Auto Failover"
                "PIVOT" -> "Indirect Pivot"
                else -> routeIdOrPivotOrNull
            }
            postToast("${node.shortLabel} route → $label")
            refreshRing()
        }
    }

    fun reconnectS23AdbFromPc() {
        viewModelScope.launch {
            val cfg = config.value
            val target = "${cfg.s23TailscaleIp}:${cfg.s23AdbPort}"
            postToast("Calling tunnel_adb connect $target...")
            val res = container.ringRepository.callTunnelHub(
                cfg,
                _dashboard.value.pcRoute,
                "tunnel_adb",
                JSONObject()
                    .put("action", "connect")
                    .put("target", target)
                    .put("port", cfg.s23AdbPort.toString())
            )
            postToast(if (res.success) "ADB connected: ${res.textContent.take(120)}" else "ADB failed: ${res.textContent.take(120)}")
            refreshRing(silent = true)
        }
    }

    fun reconcileA8Ring() {
        viewModelScope.launch {
            postToast("Running tunnel_a8 reconcile...")
            val res = container.ringRepository.callTunnelHub(
                config.value,
                _dashboard.value.pcRoute,
                "tunnel_a8",
                JSONObject().put("action", "reconcile")
            )
            postToast(if (res.success) "A8 ring reconciled" else "Reconcile error: ${res.textContent.take(120)}")
            refreshRing(silent = true)
        }
    }

    fun controlPcService(service: String, action: String) {
        viewModelScope.launch {
            val res = container.ringRepository.callTunnelHub(
                config.value,
                _dashboard.value.pcRoute,
                "tunnel_service_control",
                JSONObject().put("service", service).put("action", action)
            )
            postToast(if (res.success) "$service → $action OK" else "$service error: ${res.textContent.take(100)}")
            refreshRing(silent = true)
        }
    }

    fun setTailscaleServe(mode: String, port: Int = 7681) {
        viewModelScope.launch {
            val res = container.ringRepository.callTunnelHub(
                config.value,
                _dashboard.value.pcRoute,
                "tunnel_tailscale_serve",
                JSONObject().put("mode", mode).put("port", port)
            )
            postToast(if (res.success) "Tailscale $mode (:$port) updated" else "Tailscale error: ${res.textContent.take(100)}")
            refreshRing(silent = true)
        }
    }

    fun controlNgrokAgent(start: Boolean) {
        viewModelScope.launch {
            val res = if (start) {
                container.ringRepository.callTunnelHub(
                    config.value,
                    _dashboard.value.pcRoute,
                    "tunnel_ngrok_start",
                    JSONObject().put("proto", "http").put("addr", config.value.pcWebPtyPort.toString()).put("replace", true)
                )
            } else {
                container.ringRepository.callTunnelHub(
                    config.value,
                    _dashboard.value.pcRoute,
                    "tunnel_ngrok_stop",
                    JSONObject().put("target", "__agent__")
                )
            }
            postToast(if (res.success) "Ngrok ${if (start) "started" else "stopped"}" else "Ngrok error: ${res.textContent.take(100)}")
            refreshRing(silent = true)
        }
    }

    fun controlA8Daemon(daemonName: String, action: String) {
        viewModelScope.launch {
            val cmd = when (action) {
                "stop" -> "kill \$(pidof $daemonName 2>/dev/null) 2>/dev/null || true; sleep 1; ps | grep -E 'a8-|tailscale|ngrok' | grep -v grep"
                "restart" -> "kill \$(pidof $daemonName 2>/dev/null) 2>/dev/null || true; sleep 1; [ '$daemonName' = 'a8-ring' ] && a8-ring reconcile || true; ps | grep -E 'a8-|tailscale|ngrok' | grep -v grep"
                else -> "a8-tailscale status 2>&1; a8-ring status 2>&1"
            }
            val res = container.ringRepository.runA8Shell(config.value, _dashboard.value.a8Route, _dashboard.value.pcRoute, cmd)
            postToast(if (res.success) "A8 $daemonName $action OK" else "A8 error: ${res.output.take(100)}")
            refreshRing(silent = true)
        }
    }

    // ─── File Hub ────────────────────────────────────────────────────────────

    fun selectFileNode(node: NodeId) {
        _files.update { it.copy(currentNode = node, error = null) }
        val path = _files.value.paths[node] ?: defaultPathFor(node)
        loadDirectory(node, path)
    }

    fun loadDirectory(node: NodeId, path: String) {
        viewModelScope.launch {
            _files.update {
                it.copy(
                    currentNode = node,
                    paths = it.paths + (node to path),
                    loading = true,
                    error = null
                )
            }
            val result = container.transferManager.listDirectory(
                node, path, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            result.fold(
                onSuccess = { list ->
                    _files.update {
                        it.copy(
                            entries = it.entries + (node to list),
                            loading = false,
                            error = null
                        )
                    }
                },
                onFailure = { e ->
                    _files.update {
                        it.copy(
                            loading = false,
                            error = e.message ?: "Failed to list directory"
                        )
                    }
                }
            )
        }
    }

    fun navigateUp() {
        val node = _files.value.currentNode
        val cur = _files.value.paths[node] ?: defaultPathFor(node)
        if (cur.startsWith("content://")) {
            loadDirectory(NodeId.S23, "/sdcard/Download")
            return
        }
        val parent = cur.trimEnd('/').substringBeforeLast('/', "/").ifBlank { "/" }
        loadDirectory(node, parent)
    }

    fun setSafTreeUri(uriString: String?) {
        viewModelScope.launch {
            container.configStore.saveSafTreeUri(uriString)
            if (!uriString.isNullOrBlank()) {
                loadDirectory(NodeId.S23, uriString)
            }
            _dashboard.update { it.copy(s23Info = container.networkMonitor.collectLocalInfo(uriString)) }
        }
    }

    fun openFileEditor(entry: FileEntry) {
        viewModelScope.launch {
            _files.update { it.copy(activeEditorEntry = entry, editorContent = "", editorLoading = true) }
            val res = container.transferManager.readTextFile(
                entry, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = { text -> _files.update { it.copy(editorContent = text, editorLoading = false) } },
                onFailure = { e ->
                    postToast("Open failed: ${e.message}")
                    _files.update { it.copy(activeEditorEntry = null, editorLoading = false) }
                }
            )
        }
    }

    fun updateEditorContent(text: String) {
        _files.update { it.copy(editorContent = text) }
    }

    fun closeFileEditor() {
        _files.update { it.copy(activeEditorEntry = null, editorContent = "", editorLoading = false) }
    }

    fun saveEditorFile() {
        val entry = _files.value.activeEditorEntry ?: return
        val content = _files.value.editorContent
        viewModelScope.launch {
            _files.update { it.copy(editorLoading = true) }
            val res = container.transferManager.writeTextFile(
                entry, content, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = { msg ->
                    postToast(msg)
                    _files.update { it.copy(editorLoading = false, activeEditorEntry = null) }
                    loadDirectory(entry.node, _files.value.paths[entry.node] ?: defaultPathFor(entry.node))
                },
                onFailure = { e ->
                    postToast("Save failed: ${e.message}")
                    _files.update { it.copy(editorLoading = false) }
                }
            )
        }
    }

    fun inspectChecksums(entry: FileEntry) {
        viewModelScope.launch {
            _files.update { it.copy(checksumEntry = entry, checksumOutput = "Calculating MD5 & SHA256...") }
            val res = container.transferManager.computeChecksums(
                entry, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = { hash -> _files.update { it.copy(checksumOutput = hash) } },
                onFailure = { e -> _files.update { it.copy(checksumOutput = "Error: ${e.message}") } }
            )
        }
    }

    fun closeChecksumDialog() {
        _files.update { it.copy(checksumEntry = null, checksumOutput = null) }
    }

    fun deleteFile(entry: FileEntry) {
        viewModelScope.launch {
            val res = container.transferManager.deleteEntry(
                entry, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = {
                    postToast("Deleted ${entry.name}")
                    loadDirectory(entry.node, _files.value.paths[entry.node] ?: defaultPathFor(entry.node))
                },
                onFailure = { e -> postToast("Delete failed: ${e.message}") }
            )
        }
    }

    fun renameFile(entry: FileEntry, newName: String) {
        viewModelScope.launch {
            val res = container.transferManager.renameEntry(
                entry, newName, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = {
                    postToast("Renamed to $newName")
                    loadDirectory(entry.node, _files.value.paths[entry.node] ?: defaultPathFor(entry.node))
                },
                onFailure = { e -> postToast("Rename failed: ${e.message}") }
            )
        }
    }

    fun createFolder(node: NodeId, name: String) {
        val parent = _files.value.paths[node] ?: defaultPathFor(node)
        viewModelScope.launch {
            val res = container.transferManager.createDirectory(
                node, parent, name, config.value, _dashboard.value.pcRoute, _dashboard.value.a8Route
            )
            res.fold(
                onSuccess = {
                    postToast("Created folder $name")
                    loadDirectory(node, parent)
                },
                onFailure = { e -> postToast("mkdir failed: ${e.message}") }
            )
        }
    }

    fun transferFile(entry: FileEntry, targetNode: NodeId, customTargetDir: String? = null) {
        val cfg = config.value
        val destDir = customTargetDir?.takeIf { it.isNotBlank() } ?: when (targetNode) {
            NodeId.S23 -> cfg.defaultS23DownloadDir
            NodeId.PC -> cfg.defaultPcDownloadDir
            NodeId.A8 -> cfg.defaultA8DownloadDir
        }
        container.transferManager.startTransfer(
            source = entry,
            targetNode = targetNode,
            targetDir = destDir,
            config = cfg,
            activePc = _dashboard.value.pcRoute,
            activeA8 = _dashboard.value.a8Route
        )
        postToast("Queued ${entry.name} → ${targetNode.shortLabel}:$destDir")
    }

    fun pullAndShare(entry: FileEntry, openInstead: Boolean = false) {
        if (entry.node == NodeId.S23 && !entry.isSaf) {
            val f = File(entry.fullPath)
            if (openInstead) container.transferManager.openLocalFile(f)
            else container.transferManager.shareLocalFile(f)
            return
        }
        val cacheDir = File(System.getProperty("java.io.tmpdir") ?: config.value.defaultS23DownloadDir)
        val destDir = config.value.defaultS23DownloadDir.ifBlank { cacheDir.absolutePath }
        container.transferManager.startTransfer(
            source = entry,
            targetNode = NodeId.S23,
            targetDir = destDir,
            config = config.value,
            activePc = _dashboard.value.pcRoute,
            activeA8 = _dashboard.value.a8Route,
            onComplete = { file ->
                if (file != null && file.exists()) {
                    if (openInstead) container.transferManager.openLocalFile(file)
                    else container.transferManager.shareLocalFile(file)
                }
            }
        )
        postToast("Pulling ${entry.name} to S23 before ${if (openInstead) "opening" else "sharing"}...")
    }

    fun cancelTransfer(id: String) = container.transferManager.cancelTransfer(id)
    fun clearFinishedTransfers() = container.transferManager.clearFinishedTransfers()

    fun uploadUriToTarget(uri: Uri, targetNode: NodeId) {
        val cfg = config.value
        val dir = _files.value.paths[targetNode] ?: when (targetNode) {
            NodeId.PC -> cfg.defaultPcDownloadDir
            NodeId.A8 -> cfg.defaultA8DownloadDir
            NodeId.S23 -> cfg.defaultS23DownloadDir
        }
        container.transferManager.sendUriToNode(uri, targetNode, dir, cfg, _dashboard.value.pcRoute, _dashboard.value.a8Route)
        postToast("Uploading picked file to ${targetNode.shortLabel}:$dir")
    }

    private fun defaultPathFor(node: NodeId): String = when (node) {
        NodeId.S23 -> "/sdcard/Download"
        NodeId.PC -> "/home/dosa"
        NodeId.A8 -> "/root"
    }

    // ─── Macros Deck ─────────────────────────────────────────────────────────

    fun runMacro(macro: MacroEntity) {
        viewModelScope.launch {
            _macroDeck.update { it.copy(isRunning = true, lastMacroTitle = macro.title, drawerExpanded = true) }
            val cfg = config.value
            val pcRoute = _dashboard.value.pcRoute
            val a8Route = _dashboard.value.a8Route

            val out: ShellOutput = when (macro.specialAction) {
                "TRIANGLE" -> container.ringRepository.verifyTriangle(cfg, pcRoute, a8Route)
                "PC_SYSTEM_STATUS" -> {
                    val r = container.ringRepository.callOmarchy(cfg, pcRoute, "omarchy_system_status", JSONObject())
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                }
                "PC_SCREENSHOT" -> {
                    val r = container.ringRepository.callOmarchy(cfg, pcRoute, "omarchy_screenshot", JSONObject())
                    ShellOutput(r.success, r.textContent.ifBlank { if (r.base64Image != null) "Screenshot captured" else "" }, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                }
                "PC_CLIPBOARD_READ" -> {
                    val r = container.ringRepository.callOmarchy(cfg, pcRoute, "omarchy_clipboard_read", JSONObject())
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs)
                }
                "PC_NOTIFY" -> {
                    val r = container.ringRepository.callOmarchy(
                        cfg, pcRoute, "omarchy_notify",
                        JSONObject()
                            .put("headline", "RingHub S23")
                            .put("description", macro.command.ifBlank { "Ping from S23 Ultra" })
                    )
                    ShellOutput(r.success, r.textContent.ifBlank { "Notification sent" }, "PC ${r.routeUsed}", r.elapsedMs)
                }
                "PC_RESTART_WEB_PTY" -> {
                    val r = container.ringRepository.callTunnelHub(
                        cfg, pcRoute, "tunnel_service_control",
                        JSONObject().put("service", "web-pty-terminal").put("action", "restart")
                    )
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs)
                }
                "PC_RESTART_NGROK" -> {
                    container.ringRepository.callTunnelHub(cfg, pcRoute, "tunnel_ngrok_stop", JSONObject().put("target", "__agent__"))
                    val r = container.ringRepository.callTunnelHub(
                        cfg, pcRoute, "tunnel_ngrok_start",
                        JSONObject().put("proto", "http").put("addr", cfg.pcWebPtyPort.toString()).put("replace", true)
                    )
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs)
                }
                "PC_ADB_CONNECT_S23" -> {
                    val r = container.ringRepository.callTunnelHub(
                        cfg, pcRoute, "tunnel_adb",
                        JSONObject().put("action", "connect").put("target", "${cfg.s23TailscaleIp}:${cfg.s23AdbPort}")
                    )
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs)
                }
                "PC_RESTART_TUNNEL_HUB" -> {
                    val r = container.ringRepository.runPcShell(
                        cfg, pcRoute, a8Route,
                        "systemctl --user restart tunnel-hub-mcp.service && systemctl --user is-active tunnel-hub-mcp.service"
                    )
                    ShellOutput(r.success, r.output, r.routeUsed, r.elapsedMs)
                }
                "A8_RECONCILE" -> {
                    val r = container.ringRepository.callTunnelHub(
                        cfg, pcRoute, "tunnel_a8",
                        JSONObject().put("action", "reconcile")
                    )
                    ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs)
                }
                else -> when (macro.target) {
                    "A8" -> container.ringRepository.runA8Shell(cfg, a8Route, pcRoute, macro.command)
                    "PC_VIA_A8" -> container.ringRepository.runPcShell(cfg, pcRoute, a8Route, macro.command, forcePivotViaA8 = true)
                    "A8_VIA_PC" -> container.ringRepository.runA8Shell(cfg, a8Route, pcRoute, macro.command, forcePivotViaPc = true)
                    else -> container.ringRepository.runPcShell(cfg, pcRoute, a8Route, macro.command)
                }
            }

            _macroDeck.update { it.copy(isRunning = false, lastOutput = out) }
            container.macroRepository.addHistory(
                ShellHistoryEntity(
                    target = macro.target,
                    command = if (macro.command.isNotBlank()) macro.command else macro.title,
                    outputPreview = out.output.take(400),
                    exitCode = if (out.success) 0 else 1,
                    routeUsed = out.routeUsed
                )
            )
        }
    }

    fun saveCustomMacro(title: String, target: String, command: String, confirmBeforeRun: Boolean) {
        viewModelScope.launch {
            container.macroRepository.saveMacro(
                MacroEntity(
                    title = title.trim(),
                    target = target,
                    command = command.trim(),
                    category = "CUSTOM",
                    accentHex = when (target) {
                        "A8", "A8_VIA_PC" -> "#22D3EE"
                        "PC_VIA_A8" -> "#F59E0B"
                        else -> "#10B981"
                    },
                    isPreset = false,
                    confirmBeforeRun = confirmBeforeRun
                )
            )
            postToast("Saved macro: $title")
        }
    }

    fun deleteMacro(macro: MacroEntity) {
        viewModelScope.launch {
            container.macroRepository.deleteMacro(macro)
            postToast("Deleted ${macro.title}")
        }
    }

    fun dismissMacroDrawer() {
        _macroDeck.update { it.copy(drawerExpanded = false) }
    }

    fun writePcClipboard(text: String) {
        viewModelScope.launch {
            val r = container.ringRepository.callOmarchy(
                config.value, _dashboard.value.pcRoute,
                "omarchy_clipboard_write",
                JSONObject().put("text", text)
            )
            postToast(if (r.success) "PC clipboard updated" else "Clipboard failed: ${r.textContent.take(100)}")
        }
    }

    // ─── Console (Web PTY / Raw Shell / MCP Inspector) ───────────────────────

    fun setConsoleMode(mode: Int) {
        _console.update { it.copy(selectedMode = mode) }
        if (mode == 2 && _console.value.mcpTools.isEmpty() && !_console.value.mcpLoadingTools) {
            fetchMcpTools()
        }
    }

    fun setShellTarget(target: String) {
        _console.update { it.copy(shellTarget = target) }
    }

    fun runShellCommand(command: String) {
        if (command.isBlank()) return
        viewModelScope.launch {
            _console.update { it.copy(shellRunning = true) }
            val cfg = config.value
            val target = _console.value.shellTarget
            val out = when (target) {
                "A8" -> container.ringRepository.runA8Shell(cfg, _dashboard.value.a8Route, _dashboard.value.pcRoute, command)
                "PC_VIA_A8" -> container.ringRepository.runPcShell(cfg, _dashboard.value.pcRoute, _dashboard.value.a8Route, command, forcePivotViaA8 = true)
                "A8_VIA_PC" -> container.ringRepository.runA8Shell(cfg, _dashboard.value.a8Route, _dashboard.value.pcRoute, command, forcePivotViaPc = true)
                else -> container.ringRepository.runPcShell(cfg, _dashboard.value.pcRoute, _dashboard.value.a8Route, command)
            }
            _console.update { it.copy(shellRunning = false, shellOutput = out) }
            container.macroRepository.addHistory(
                ShellHistoryEntity(
                    target = target,
                    command = command,
                    outputPreview = out.output.take(400),
                    exitCode = if (out.success) 0 else 1,
                    routeUsed = out.routeUsed
                )
            )
        }
    }

    fun clearShellHistory() {
        viewModelScope.launch { container.macroRepository.clearHistory() }
    }

    fun activeWebPtyUrl(): String {
        val custom = _console.value.webPtyCustomUrl
        if (!custom.isNullOrBlank()) return custom
        val cfg = config.value
        val activePc = _dashboard.value.pcRoute
        val route = container.transportRouter.orderedPcRoutes(cfg, activePc).firstOrNull()
        return if (route != null) {
            container.transportRouter.webPtyUrl(route, cfg)
        } else {
            "http://${cfg.pcTailscaleIp}:${cfg.pcWebPtyPort}/"
        }
    }

    fun setMcpServer(kind: ServerKind, customUrl: String = _console.value.mcpCustomUrl) {
        _console.update {
            it.copy(
                mcpServerKind = kind,
                mcpCustomUrl = customUrl,
                mcpTools = emptyList(),
                mcpSelectedTool = null,
                mcpToolsError = null,
                mcpLastResult = null
            )
        }
    }

    fun currentMcpServerUrl(): String {
        val cfg = config.value
        return when (_console.value.mcpServerKind) {
            ServerKind.TUNNEL_HUB -> {
                val r = container.transportRouter.orderedPcRoutes(cfg, _dashboard.value.pcRoute).firstOrNull()
                if (r != null) container.transportRouter.tunnelHubUrl(r, cfg) else "http://${cfg.pcTailscaleIp}:${cfg.pcTunnelHubPort}/mcp"
            }
            ServerKind.OMARCHY -> {
                val r = container.transportRouter.orderedPcRoutes(cfg, _dashboard.value.pcRoute).firstOrNull()
                if (r != null) container.transportRouter.omarchyMcpUrl(r, cfg) else "http://${cfg.pcTailscaleIp}:${cfg.pcOmarchyPort}/mcp"
            }
            ServerKind.A8_MCP -> {
                val r = container.transportRouter.orderedA8Routes(cfg, _dashboard.value.a8Route).firstOrNull()
                if (r != null) container.transportRouter.a8McpUrl(r, cfg) else "http://${cfg.a8TailscaleIp}:${cfg.a8McpPort}/mcp"
            }
            else -> _console.value.mcpCustomUrl.trim()
        }
    }

    fun fetchMcpTools() {
        val url = currentMcpServerUrl()
        if (url.isBlank()) {
            _console.update { it.copy(mcpToolsError = "Enter a valid MCP URL") }
            return
        }
        viewModelScope.launch {
            _console.update { it.copy(mcpLoadingTools = true, mcpToolsError = null) }
            val res = container.ringRepository.listToolsForServer(url)
            res.fold(
                onSuccess = { list ->
                    _console.update {
                        it.copy(
                            mcpLoadingTools = false,
                            mcpTools = list,
                            mcpSelectedTool = list.firstOrNull(),
                            mcpToolsError = null
                        )
                    }
                },
                onFailure = { e ->
                    _console.update {
                        it.copy(
                            mcpLoadingTools = false,
                            mcpToolsError = e.message ?: "Failed to fetch tools/list"
                        )
                    }
                }
            )
        }
    }

    fun selectMcpTool(tool: McpToolSchema) {
        _console.update { it.copy(mcpSelectedTool = tool, mcpLastResult = null) }
    }

    fun callMcpTool(toolName: String, argsJsonString: String) {
        val url = currentMcpServerUrl()
        viewModelScope.launch {
            _console.update { it.copy(mcpCalling = true) }
            val parsed = runCatching {
                if (argsJsonString.isBlank()) JSONObject() else JSONObject(argsJsonString)
            }.getOrElse { e ->
                _console.update {
                    it.copy(
                        mcpCalling = false,
                        mcpLastResult = McpCallResult(false, "Invalid JSON: ${e.message}", "", error = e.message)
                    )
                }
                return@launch
            }
            val result = container.ringRepository.mcpClient.callTool(url, toolName, parsed, routeLabel = url)
            _console.update { it.copy(mcpCalling = false, mcpLastResult = result) }
        }
    }

    // ─── Settings & Routes Customization ─────────────────────────────────────

    fun updateConfig(transform: (RingConfig) -> RingConfig) {
        viewModelScope.launch {
            container.configStore.updateConfig(transform)
            postToast("Saved ring settings")
        }
    }

    fun moveRoutePriority(node: NodeId, routeId: String, delta: Int) {
        viewModelScope.launch {
            container.configStore.updateConfig { cfg ->
                val list = (if (node == NodeId.PC) cfg.pcRoutes else cfg.a8Routes).toMutableList()
                val idx = list.indexOfFirst { it.id == routeId }
                val target = (idx + delta).coerceIn(0, list.lastIndex)
                if (idx >= 0 && idx != target) {
                    val item = list.removeAt(idx)
                    list.add(target, item)
                }
                val reindexed = list.mapIndexed { i, r -> r.copy(priority = i) }
                if (node == NodeId.PC) cfg.copy(pcRoutes = reindexed) else cfg.copy(a8Routes = reindexed)
            }
        }
    }

    fun updateRouteEntry(node: NodeId, updated: TransportRoute) {
        viewModelScope.launch {
            container.configStore.updateConfig { cfg ->
                val list = (if (node == NodeId.PC) cfg.pcRoutes else cfg.a8Routes).map {
                    if (it.id == updated.id) updated else it
                }
                if (node == NodeId.PC) cfg.copy(pcRoutes = list) else cfg.copy(a8Routes = list)
            }
        }
    }

    fun addCustomEndpoint(name: String, url: String, kind: ServerKind) {
        viewModelScope.launch {
            val ep = CustomEndpoint("ep_${System.currentTimeMillis()}", name.trim(), url.trim(), kind)
            container.configStore.updateConfig { it.copy(customEndpoints = it.customEndpoints + ep) }
            postToast("Added endpoint $name")
        }
    }

    fun removeCustomEndpoint(id: String) {
        viewModelScope.launch {
            container.configStore.updateConfig { cfg ->
                cfg.copy(customEndpoints = cfg.customEndpoints.filterNot { it.id == id })
            }
        }
    }

    fun exportConfigJson(): String = config.value.toJsonString()

    fun importConfigJson(raw: String) {
        viewModelScope.launch {
            container.configStore.importJson(raw).fold(
                onSuccess = {
                    postToast("Imported RingConfig successfully")
                    refreshRing()
                },
                onFailure = { e -> postToast("Import error: ${e.message}") }
            )
        }
    }

    fun resetConfigDefaults() {
        viewModelScope.launch {
            container.configStore.resetDefaults()
            postToast("Restored default RingHub routes")
            refreshRing()
        }
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return RingHubViewModel(container) as T
        }
    }
}
