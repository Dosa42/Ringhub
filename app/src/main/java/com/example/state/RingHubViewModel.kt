package com.example.state

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.ai.AppCheckDiagnostics
import com.example.data.ai.AppCheckStatusHolder
import com.example.data.ai.RingContextSnapshot
import com.example.data.transfer.FileTransferManager
import com.example.data.model.A8HealthSnapshot
import com.example.data.model.AgentBackend
import com.example.data.model.AgentMessage
import com.example.data.model.AgentTraceStep
import com.example.data.model.ClaudeAuthState
import com.example.data.model.ClaudeOAuthSource
import com.example.data.model.ClaudeOAuthStatus
import com.example.data.model.CustomEndpoint
import com.example.data.model.DEFAULT_CLAUDE_API_MODEL
import com.example.data.model.DEFAULT_CLAUDE_API_MODELS
import com.example.data.model.DEFAULT_NVIDIA_MODEL
import com.example.data.model.DEFAULT_NVIDIA_MODELS
import com.example.data.model.FileEntry
import com.example.data.model.MacroEntity
import com.example.data.model.McpCallResult
import com.example.data.model.McpToolSchema
import com.example.data.model.NodeId
import com.example.data.model.PcHealthSnapshot
import com.example.data.model.PtyHostOption
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.RouteKind
import com.example.data.model.S23LocalInfo
import com.example.data.model.ServerKind
import com.example.data.model.ShellHistoryEntity
import com.example.data.model.ShellOutput
import com.example.data.model.TransferTask
import com.example.data.model.TransportRoute
import com.example.data.model.WsPtyStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class FileBrowserState(
    val currentNode: NodeId = NodeId.S23,
    val paths: Map<NodeId, String> = mapOf(
        NodeId.S23 to FileTransferManager.APP_DOWNLOADS_ALIAS,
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

data class AgentUiState(
    val messages: List<AgentMessage> = emptyList(),
    val isRunning: Boolean = false,
    val selectedBackend: AgentBackend = AgentBackend.GEMINI,
    val claudeAuth: ClaudeAuthState = ClaudeAuthState(),
    val claudeOAuth: ClaudeOAuthStatus = ClaudeOAuthStatus(),
    val claudeModels: List<String> = DEFAULT_CLAUDE_API_MODELS,
    val selectedClaudeModel: String = DEFAULT_CLAUDE_API_MODEL,
    val loadingClaudeModels: Boolean = false,
    val claudeModelsError: String? = null,
    val claudeModelsLoadedOnce: Boolean = false,
    val nvidiaKeyConfigured: Boolean = false,
    val hasSecretsNvidiaFallback: Boolean = false,
    val nvidiaKeySourceLabel: String = "Not configured",
    val nvidiaModels: List<String> = DEFAULT_NVIDIA_MODELS,
    val selectedNvidiaModel: String = DEFAULT_NVIDIA_MODEL,
    val loadingNvidiaModels: Boolean = false,
    val nvidiaModelsError: String? = null,
    val appCheck: AppCheckDiagnostics = AppCheckStatusHolder.current,
    val askSheetVisible: Boolean = false,
    val askSheetSeed: String = ""
)

data class ConsoleState(
    val selectedMode: Int = 0, // 0=Agent, 1=Web PTY, 2=Shell Runner, 3=MCP Inspector
    val shellTarget: String = "PC", // "PC", "A8", "PC_VIA_A8", "A8_VIA_PC"
    val shellRunning: Boolean = false,
    val shellOutput: ShellOutput? = null,
    val webPtyEngine: Int = 0, // 0=WebView xterm.js, 1=Native WS PTY
    val webPtyEndpointId: String? = null, // null = active PC route, else CustomEndpoint.id
    val webPtyCustomUrl: String? = null,
    val webPtyPendingCommand: String? = null,
    val ptyHosts: List<PtyHostOption> = listOf(PtyHostOption("local", "local bash", "local")),
    val selectedPtyHost: PtyHostOption = PtyHostOption("local", "local bash", "local"),
    val mcpServerKind: ServerKind = ServerKind.TUNNEL_HUB,
    val mcpSelectedCustomId: String? = null,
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

    val anthropicApiKey: StateFlow<String> = container.configStore.anthropicApiKeyFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val nvidiaApiKey: StateFlow<String> = container.configStore.nvidiaApiKeyFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val macros: StateFlow<List<MacroEntity>> = container.macroRepository.allMacros
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val shellHistory: StateFlow<List<ShellHistoryEntity>> = container.macroRepository.shellHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transfers: StateFlow<List<TransferTask>> = container.transferManager.transfers

    val wsPtyStatus: StateFlow<WsPtyStatus> = container.wsPtyClient.status
    val wsPtyOutput: StateFlow<String> = container.wsPtyClient.outputBuffer
    val wsPtyError: StateFlow<String?> = container.wsPtyClient.errorMessage
    val wsPtyActiveEndpoint: StateFlow<String> = container.wsPtyClient.activeEndpoint

    private val _dashboard = MutableStateFlow(RingDashboardState())
    val dashboard: StateFlow<RingDashboardState> = _dashboard.asStateFlow()

    private val _files = MutableStateFlow(FileBrowserState())
    val files: StateFlow<FileBrowserState> = _files.asStateFlow()

    private val _macroDeck = MutableStateFlow(MacroDeckState())
    val macroDeck: StateFlow<MacroDeckState> = _macroDeck.asStateFlow()

    private val _console = MutableStateFlow(ConsoleState())
    val console: StateFlow<ConsoleState> = _console.asStateFlow()

    private val _agent = MutableStateFlow(AgentUiState())
    val agent: StateFlow<AgentUiState> = _agent.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var lastNetworkEvent = 0L
    private var activeAgentJob: Job? = null

    init {
        val secretsNvidiaAvailable = container.agentEngine.hasBuildConfigNvidiaKey()
        _agent.update {
            it.copy(
                hasSecretsNvidiaFallback = secretsNvidiaAvailable,
                nvidiaKeyConfigured = container.agentEngine.isNvidiaKeyConfigured("", config.value.allowBuildConfigSecretsFallback),
                nvidiaKeySourceLabel = resolveNvidiaKeySourceLabel("", secretsNvidiaAvailable, config.value.allowBuildConfigSecretsFallback),
                appCheck = AppCheckStatusHolder.current,
                claudeOAuth = it.claudeOAuth.copy(
                    hasSecretsFallback = container.claudeOAuthManager.hasSecretsFallback() && config.value.allowBuildConfigSecretsFallback
                )
            )
        }
        container.claudeOAuthManager.onTokenRotated = { oldRefresh, updated ->
            val pcOnline = _dashboard.value.pcRoute.activeKind != RouteKind.OFFLINE
            if (pcOnline) {
                val ctx = RingContextSnapshot(
                    config = config.value,
                    pcRoute = _dashboard.value.pcRoute,
                    a8Route = _dashboard.value.a8Route,
                    pcHealth = _dashboard.value.pcHealth,
                    a8Health = _dashboard.value.a8Health,
                    macros = macros.value
                )
                container.claudeOAuthManager.syncRotatedTokenToPcIfMatching(ctx, oldRefresh, updated).onSuccess { synced ->
                    if (synced) {
                        postToast("Auto-synced rotated Claude OAuth token to omarchy")
                    }
                }
            } else if (oldRefresh.isNotBlank()) {
                postToast("Claude token rotated on S23 while PC offline — tap 'Sync → PC' when online")
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            container.macroRepository.ensureDefaultPresets()
            container.claudeOAuthManager.seedFromSecretsIfNeeded()
        }
        viewModelScope.launch {
            container.configStore.claudeOAuthFlow.collectLatest { creds ->
                _agent.update {
                    it.copy(
                        claudeOAuth = it.claudeOAuth.copy(
                            credentials = creds,
                            hasSecretsFallback = container.claudeOAuthManager.hasSecretsFallback() && config.value.allowBuildConfigSecretsFallback
                        )
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(config, nvidiaApiKey) { cfg, runtimeNvKey -> cfg to runtimeNvKey }.collectLatest { (cfg, runtimeNvKey) ->
                val secretsAvail = container.agentEngine.hasBuildConfigNvidiaKey()
                val nvConfigured = container.agentEngine.isNvidiaKeyConfigured(runtimeNvKey, cfg.allowBuildConfigSecretsFallback)
                val nvSource = resolveNvidiaKeySourceLabel(runtimeNvKey, secretsAvail, cfg.allowBuildConfigSecretsFallback)
                _agent.update {
                    val mergedModels = if (cfg.nvidiaModelId in it.nvidiaModels) it.nvidiaModels else listOf(cfg.nvidiaModelId) + it.nvidiaModels
                    val mergedClaudeModels = if (cfg.claudeApiModelId in it.claudeModels) it.claudeModels else listOf(cfg.claudeApiModelId) + it.claudeModels
                    it.copy(
                        selectedBackend = cfg.preferredAgentBackend,
                        selectedNvidiaModel = cfg.nvidiaModelId,
                        selectedClaudeModel = cfg.claudeApiModelId,
                        claudeModels = mergedClaudeModels,
                        nvidiaModels = mergedModels,
                        hasSecretsNvidiaFallback = secretsAvail,
                        nvidiaKeyConfigured = nvConfigured,
                        nvidiaKeySourceLabel = nvSource,
                        appCheck = AppCheckStatusHolder.current,
                        claudeOAuth = it.claudeOAuth.copy(
                            hasSecretsFallback = container.claudeOAuthManager.hasSecretsFallback() && cfg.allowBuildConfigSecretsFallback
                        )
                    )
                }
            }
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
            loadDirectory(NodeId.S23, FileTransferManager.APP_DOWNLOADS_ALIAS)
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
        if (entry.node == NodeId.S23) {
            if (entry.isSaf) {
                val uri = Uri.parse(entry.fullPath)
                if (openInstead) container.transferManager.openLocalUri(uri, entry.name)
                else container.transferManager.shareLocalUri(uri, entry.name)
            } else {
                val f = File(entry.fullPath)
                if (openInstead) container.transferManager.openLocalFile(f)
                else container.transferManager.shareLocalFile(f)
            }
            return
        }
        val destDir = container.transferManager.appDownloadsDir().absolutePath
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

    fun retryTransfer(id: String) {
        container.transferManager.retryTransfer(
            taskId = id,
            config = config.value,
            activePc = _dashboard.value.pcRoute,
            activeA8 = _dashboard.value.a8Route
        )
        postToast("Retrying transfer...")
    }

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
        NodeId.S23 -> safTreeUri.value ?: FileTransferManager.APP_DOWNLOADS_ALIAS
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

    // ─── AI Agent (Gemini + Claude Code + Claude API) ───────────────────────

    fun openAskRingSheet(seedPrompt: String = "") {
        _agent.update { it.copy(askSheetVisible = true, askSheetSeed = seedPrompt, appCheck = AppCheckStatusHolder.current) }
        if (!_agent.value.claudeAuth.checked && _agent.value.selectedBackend == AgentBackend.CLAUDE_CODE) {
            refreshClaudeAuth()
        }
        if (_agent.value.selectedBackend == AgentBackend.NVIDIA && _agent.value.nvidiaKeyConfigured && _agent.value.nvidiaModels.size <= DEFAULT_NVIDIA_MODELS.size) {
            refreshNvidiaModels()
        }
        if (_agent.value.selectedBackend == AgentBackend.CLAUDE_API && !_agent.value.claudeModelsLoadedOnce && hasClaudeAuthConfigured()) {
            refreshClaudeModels()
        }
    }

    fun dismissAskRingSheet() {
        _agent.update { it.copy(askSheetVisible = false) }
    }

    fun selectAgentBackend(backend: AgentBackend) {
        _agent.update { it.copy(selectedBackend = backend, appCheck = AppCheckStatusHolder.current) }
        viewModelScope.launch {
            container.configStore.updateConfig { it.copy(preferredAgentBackend = backend) }
        }
        if (backend == AgentBackend.CLAUDE_CODE && !_agent.value.claudeAuth.checked) {
            refreshClaudeAuth()
        }
        if (backend == AgentBackend.NVIDIA && _agent.value.nvidiaKeyConfigured && _agent.value.nvidiaModels.size <= DEFAULT_NVIDIA_MODELS.size) {
            refreshNvidiaModels()
        }
        if (backend == AgentBackend.CLAUDE_API && !_agent.value.claudeModelsLoadedOnce && hasClaudeAuthConfigured()) {
            refreshClaudeModels()
        }
    }

    private fun hasClaudeAuthConfigured(): Boolean {
        return _agent.value.claudeOAuth.credentials != null || anthropicApiKey.value.isNotBlank()
    }

    fun selectNvidiaModel(modelId: String) {
        val clean = modelId.trim().ifBlank { DEFAULT_NVIDIA_MODEL }
        _agent.update {
            val list = if (clean in it.nvidiaModels) it.nvidiaModels else listOf(clean) + it.nvidiaModels
            it.copy(selectedNvidiaModel = clean, nvidiaModels = list)
        }
        viewModelScope.launch {
            container.configStore.updateConfig { it.copy(nvidiaModelId = clean) }
        }
    }

    fun refreshNvidiaModels() {
        viewModelScope.launch {
            _agent.update { it.copy(loadingNvidiaModels = true, nvidiaModelsError = null) }
            val res = container.agentEngine.fetchNvidiaModels(
                runtimeKey = nvidiaApiKey.value,
                allowBuildConfigFallback = config.value.allowBuildConfigSecretsFallback
            )
            res.fold(
                onSuccess = { models ->
                    _agent.update { st ->
                        val merged = (if (st.selectedNvidiaModel in models) models else listOf(st.selectedNvidiaModel) + models).distinct()
                        st.copy(
                            nvidiaModels = merged,
                            loadingNvidiaModels = false,
                            nvidiaModelsError = null
                        )
                    }
                    postToast("Loaded ${models.size} NVIDIA models")
                },
                onFailure = { e ->
                    _agent.update {
                        it.copy(
                            loadingNvidiaModels = false,
                            nvidiaModelsError = e.message ?: "Failed to load NVIDIA models"
                        )
                    }
                }
            )
        }
    }

    fun selectClaudeApiModel(modelId: String) {
        val clean = modelId.trim().ifBlank { DEFAULT_CLAUDE_API_MODEL }
        _agent.update {
            val list = if (clean in it.claudeModels) it.claudeModels else listOf(clean) + it.claudeModels
            it.copy(selectedClaudeModel = clean, claudeModels = list)
        }
        viewModelScope.launch {
            container.configStore.updateConfig { it.copy(claudeApiModelId = clean) }
        }
    }

    fun refreshClaudeModels() {
        if (_agent.value.loadingClaudeModels) return
        viewModelScope.launch {
            _agent.update { it.copy(loadingClaudeModels = true, claudeModelsError = null) }
            container.agentEngine.fetchClaudeModels(
                anthropicApiKey = anthropicApiKey.value,
                config = config.value
            ).fold(
                onSuccess = { models ->
                    _agent.update { st ->
                        val merged = (if (st.selectedClaudeModel in models) models else listOf(st.selectedClaudeModel) + models).distinct()
                        st.copy(
                            claudeModels = merged,
                            loadingClaudeModels = false,
                            claudeModelsError = null,
                            claudeModelsLoadedOnce = true
                        )
                    }
                    postToast("Loaded ${models.size} live Claude models")
                },
                onFailure = { e ->
                    val msg = e.message ?: "Failed to load Claude models"
                    _agent.update {
                        it.copy(
                            loadingClaudeModels = false,
                            claudeModelsError = msg
                        )
                    }
                    postToast(msg)
                }
            )
        }
    }

    fun importClaudeOAuthJson(rawJson: String, source: ClaudeOAuthSource = ClaudeOAuthSource.IMPORTED) {
        viewModelScope.launch {
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(lastError = null)) }
            container.claudeOAuthManager.importFromJson(rawJson, source).fold(
                onSuccess = { creds ->
                    postToast("Imported ${creds.tierDisplayLabel()} (${creds.expirySummary()})")
                },
                onFailure = { e ->
                    val msg = e.message ?: "Invalid Claude credentials JSON"
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(lastError = msg)) }
                    postToast(msg)
                }
            )
        }
    }

    fun reloadClaudeOAuthFromSecrets() {
        viewModelScope.launch {
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(lastError = null)) }
            container.claudeOAuthManager.reloadFromSecrets().fold(
                onSuccess = { creds ->
                    postToast("Loaded ${creds.tierDisplayLabel()} from AI Studio Secrets")
                },
                onFailure = { e ->
                    val msg = e.message ?: "Secrets load failed"
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(lastError = msg)) }
                    postToast(msg)
                }
            )
        }
    }

    fun refreshClaudeOAuthToken() {
        viewModelScope.launch {
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isRefreshing = true, lastError = null)) }
            container.claudeOAuthManager.ensureFreshCredentials(forceRefresh = true).fold(
                onSuccess = { creds ->
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isRefreshing = false, lastError = null)) }
                    postToast("Claude OAuth refreshed (${creds.expirySummary()})")
                },
                onFailure = { e ->
                    val msg = e.message ?: "Token refresh failed"
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isRefreshing = false, lastError = msg)) }
                    postToast(msg)
                }
            )
        }
    }

    fun syncClaudeOAuthToPc() {
        viewModelScope.launch {
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = true, lastError = null)) }
            val ctx = RingContextSnapshot(
                config = config.value,
                pcRoute = _dashboard.value.pcRoute,
                a8Route = _dashboard.value.a8Route,
                pcHealth = _dashboard.value.pcHealth,
                a8Health = _dashboard.value.a8Health,
                macros = macros.value
            )
            container.claudeOAuthManager.pushToPc(ctx).fold(
                onSuccess = { msg ->
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = false, lastError = null)) }
                    postToast(msg)
                    refreshClaudeAuth()
                },
                onFailure = { e ->
                    val msg = e.message ?: "Failed to sync OAuth to omarchy"
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = false, lastError = msg)) }
                    postToast(msg)
                }
            )
        }
    }

    fun pullClaudeOAuthFromPc() {
        viewModelScope.launch {
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = true, lastError = null)) }
            val ctx = RingContextSnapshot(
                config = config.value,
                pcRoute = _dashboard.value.pcRoute,
                a8Route = _dashboard.value.a8Route,
                pcHealth = _dashboard.value.pcHealth,
                a8Health = _dashboard.value.a8Health,
                macros = macros.value
            )
            container.claudeOAuthManager.pullFromPc(ctx).fold(
                onSuccess = { creds ->
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = false, lastError = null)) }
                    postToast("Pulled ${creds.tierDisplayLabel()} from omarchy")
                },
                onFailure = { e ->
                    val msg = e.message ?: "Failed to pull credentials from omarchy"
                    _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(isSyncingPc = false, lastError = msg)) }
                    postToast(msg)
                }
            )
        }
    }

    fun clearClaudeOAuthSession() {
        viewModelScope.launch {
            container.claudeOAuthManager.clearSession()
            _agent.update { it.copy(claudeOAuth = it.claudeOAuth.copy(lastError = null)) }
            postToast("Cleared stored Claude OAuth session")
        }
    }

    fun refreshClaudeAuth() {
        viewModelScope.launch {
            _agent.update { it.copy(claudeAuth = it.claudeAuth.copy(checking = true)) }
            val ctx = RingContextSnapshot(
                config = config.value,
                pcRoute = _dashboard.value.pcRoute,
                a8Route = _dashboard.value.a8Route,
                pcHealth = _dashboard.value.pcHealth,
                a8Health = _dashboard.value.a8Health,
                macros = macros.value
            )
            val status = container.agentEngine.checkClaudeAuth(ctx)
            _agent.update { it.copy(claudeAuth = status) }
        }
    }

    fun sendAgentMessage(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty() || _agent.value.isRunning) return

        val backend = _agent.value.selectedBackend
        val userMsg = AgentMessage(
            id = UUID.randomUUID().toString(),
            role = "user",
            text = clean
        )
        val assistantMsgId = UUID.randomUUID().toString()
        val placeholderMsg = AgentMessage(
            id = assistantMsgId,
            role = "assistant",
            text = "",
            backendUsed = backend,
            modelDetail = backend.subtitle,
            isStreaming = true
        )

        val priorHistory = _agent.value.messages
        _agent.update {
            it.copy(
                messages = it.messages + userMsg + placeholderMsg,
                isRunning = true
            )
        }

        activeAgentJob = viewModelScope.launch {
            try {
                val ctx = RingContextSnapshot(
                    config = config.value,
                    pcRoute = _dashboard.value.pcRoute,
                    a8Route = _dashboard.value.a8Route,
                    pcHealth = _dashboard.value.pcHealth,
                    a8Health = _dashboard.value.a8Health,
                    macros = macros.value
                )
                val (finalText, modelLabel) = container.agentEngine.runTurn(
                    backend = backend,
                    userPrompt = clean,
                    history = priorHistory,
                    ctx = ctx,
                    anthropicApiKey = anthropicApiKey.value,
                    runtimeNvidiaApiKey = nvidiaApiKey.value,
                    nvidiaModelId = _agent.value.selectedNvidiaModel,
                    claudeApiModelId = _agent.value.selectedClaudeModel,
                    onStepUpdate = { steps ->
                        updateAgentMessage(assistantMsgId) { msg ->
                            msg.copy(steps = steps)
                        }
                    },
                    onTextDelta = { partial ->
                        updateAgentMessage(assistantMsgId) { msg ->
                            msg.copy(text = partial, isStreaming = true)
                        }
                    }
                )
                updateAgentMessage(assistantMsgId) { msg ->
                    msg.copy(
                        text = finalText,
                        modelDetail = modelLabel,
                        isStreaming = false
                    )
                }
            } catch (ce: CancellationException) {
                updateAgentMessage(assistantMsgId) { msg ->
                    val currentText = msg.text.ifBlank { "Agent run stopped." }
                    msg.copy(text = currentText, isStreaming = false)
                }
                throw ce
            } catch (e: Exception) {
                Log.e("RingHubViewModel", "Agent turn failed", e)
                val errText = e.localizedMessage ?: e.message ?: "Agent execution failed."
                updateAgentMessage(assistantMsgId) { msg ->
                    msg.copy(
                        role = "error",
                        text = errText,
                        isStreaming = false
                    )
                }
            } finally {
                _agent.update { it.copy(isRunning = false) }
            }
        }
    }

    fun stopAgentRun() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        _agent.update { it.copy(isRunning = false) }
        postToast("Stopped Agent run")
    }

    fun clearAgentChat() {
        if (_agent.value.isRunning) stopAgentRun()
        _agent.update { it.copy(messages = emptyList()) }
    }

    private fun updateAgentMessage(id: String, transform: (AgentMessage) -> AgentMessage) {
        _agent.update { state ->
            state.copy(messages = state.messages.map { if (it.id == id) transform(it) else it })
        }
    }

    // ─── Console (Agent / Web PTY / Raw Shell / MCP Inspector) ───────────────

    fun setConsoleMode(mode: Int) {
        _console.update { it.copy(selectedMode = mode) }
        if (mode == 0 && _agent.value.selectedBackend == AgentBackend.CLAUDE_CODE && !_agent.value.claudeAuth.checked) {
            refreshClaudeAuth()
        }
        if (mode == 1) {
            refreshPtyHosts()
        }
        if (mode == 3 && _console.value.mcpTools.isEmpty() && !_console.value.mcpLoadingTools) {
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

    fun selectWebPtyEngine(engine: Int) {
        _console.update { it.copy(webPtyEngine = engine) }
        if (engine == 1 && wsPtyStatus.value == WsPtyStatus.DISCONNECTED) {
            connectWsPty()
        }
    }

    fun selectWebPtyEndpoint(endpointId: String?) {
        _console.update { it.copy(webPtyEndpointId = endpointId) }
        if (_console.value.webPtyEngine == 1) {
            connectWsPty()
        }
    }

    fun selectPtyHost(host: PtyHostOption) {
        _console.update { it.copy(selectedPtyHost = host) }
        if (_console.value.webPtyEngine == 1) {
            connectWsPty(host)
        }
    }

    fun clearPendingWebPtyCommand() {
        _console.update { it.copy(webPtyPendingCommand = null) }
    }

    fun launchCommandInWebPty(command: String) {
        _agent.update { it.copy(askSheetVisible = false) }
        _console.update {
            it.copy(
                selectedMode = 1,
                webPtyPendingCommand = command
            )
        }
        if (_console.value.webPtyEngine == 1) {
            if (wsPtyStatus.value != WsPtyStatus.CONNECTED) {
                connectWsPty()
            }
            container.wsPtyClient.sendInput(command)
        }
    }

    fun launchSshInPty(host: String) {
        val option = PtyHostOption(host, "ssh $host", "ssh", host, 22)
        _console.update {
            it.copy(
                selectedMode = 1,
                selectedPtyHost = option,
                webPtyPendingCommand = "ssh $host\n"
            )
        }
        if (_console.value.webPtyEngine == 1) {
            connectWsPty(option)
        }
    }

    fun refreshPtyHosts() {
        viewModelScope.launch {
            val hosts = container.wsPtyClient.fetchHosts(activeWebPtyUrl(), config.value)
            _console.update { it.copy(ptyHosts = hosts) }
        }
    }

    fun connectWsPty(hostOption: PtyHostOption = _console.value.selectedPtyHost) {
        container.wsPtyClient.connect(activeWebPtyUrl(), hostOption)
    }

    fun disconnectWsPty() {
        container.wsPtyClient.disconnect()
    }

    fun sendWsPtyInput(raw: String) {
        if (!container.wsPtyClient.sendInput(raw)) {
            postToast("WS PTY not connected")
        }
    }

    fun clearWsPtyOutput() {
        container.wsPtyClient.clearBuffer()
    }

    fun activeWebPtyUrl(): String {
        val epId = _console.value.webPtyEndpointId
        if (!epId.isNullOrBlank()) {
            config.value.customEndpoints.firstOrNull { it.id == epId }?.let { return it.url }
        }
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

    fun setMcpServer(kind: ServerKind, customUrl: String = _console.value.mcpCustomUrl, customEndpointId: String? = null) {
        _console.update {
            it.copy(
                mcpServerKind = kind,
                mcpSelectedCustomId = customEndpointId,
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
        val customId = _console.value.mcpSelectedCustomId
        if (!customId.isNullOrBlank()) {
            cfg.customEndpoints.firstOrNull { it.id == customId }?.let { return it.url.trim() }
        }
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

    fun saveAnthropicApiKey(key: String) {
        viewModelScope.launch {
            container.configStore.saveAnthropicApiKey(key)
            postToast(if (key.isBlank()) "Cleared Anthropic key" else "Saved Anthropic API key")
        }
    }

    fun saveNvidiaApiKey(key: String) {
        viewModelScope.launch {
            container.configStore.saveNvidiaApiKey(key)
            postToast(if (key.isBlank()) "Cleared runtime NVIDIA key" else "Saved runtime NVIDIA API key")
        }
    }

    private fun resolveNvidiaKeySourceLabel(
        runtimeKey: String,
        secretsAvailable: Boolean,
        allowBuildConfigFallback: Boolean
    ): String = when {
        runtimeKey.isNotBlank() -> "Runtime Key (Device)"
        secretsAvailable && allowBuildConfigFallback -> "AI Studio Secrets (APK BuildConfig)"
        secretsAvailable -> "Blocked (BuildConfig fallback off)"
        else -> "Not configured"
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

    override fun onCleared() {
        container.claudeOAuthManager.onTokenRotated = null
        super.onCleared()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return RingHubViewModel(container) as T
        }
    }
}
