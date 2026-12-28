package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject

enum class NodeId(val displayName: String, val shortLabel: String) {
    S23("S23 Ultra", "S23"),
    PC("omarchy", "PC"),
    A8("Galaxy A8", "A8")
}

enum class RouteKind(val label: String, val shortCode: String) {
    TAILSCALE("Tailscale", "TS"),
    LAN("LAN", "LAN"),
    USB("USB", "USB"),
    NGROK("ngrok", "NGK"),
    PIVOT("Pivot", "PVT"),
    OFFLINE("Offline", "OFF")
}

enum class ServerKind(val label: String, val defaultPort: Int, val defaultPath: String) {
    TUNNEL_HUB("Tunnel-Hub MCP", 8766, "/mcp"),
    OMARCHY("Omarchy MCP", 8765, "/mcp"),
    A8_MCP("Galaxy A8 MCP", 7682, "/mcp"),
    WEB_PTY("Web PTY Terminal", 7681, "/"),
    PC_BRIDGE("PC Bridge", 8799, "/"),
    CUSTOM("Custom Endpoint", 8080, "/mcp")
}

data class TransportRoute(
    val id: String,
    val kind: RouteKind,
    val host: String, // IP or full base URL for ngrok (e.g. https://xxx.ngrok-free.dev)
    val enabled: Boolean = true,
    val priority: Int = 0
) {
    val isHttpsBase: Boolean get() = host.startsWith("http://") || host.startsWith("https://")

    fun buildUrl(port: Int, directPath: String, ngrokPath: String = directPath): String {
        val base = host.trimEnd('/')
        return if (isHttpsBase) {
            val normalizedPath = if (ngrokPath.startsWith("/")) ngrokPath else "/$ngrokPath"
            if (ngrokPath == "/" || ngrokPath.isEmpty()) base else "$base$normalizedPath"
        } else {
            val normalizedPath = if (directPath.startsWith("/")) directPath else "/$directPath"
            "http://$base:$port$normalizedPath"
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("kind", kind.name)
        .put("host", host)
        .put("enabled", enabled)
        .put("priority", priority)

    companion object {
        fun fromJson(obj: JSONObject): TransportRoute = TransportRoute(
            id = obj.optString("id", "r_${System.nanoTime()}"),
            kind = runCatching { RouteKind.valueOf(obj.optString("kind", "LAN")) }.getOrDefault(RouteKind.LAN),
            host = obj.optString("host", ""),
            enabled = obj.optBoolean("enabled", true),
            priority = obj.optInt("priority", 0)
        )
    }
}

data class CustomEndpoint(
    val id: String,
    val name: String,
    val url: String,
    val kind: ServerKind = ServerKind.CUSTOM
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("url", url)
        .put("kind", kind.name)

    companion object {
        fun fromJson(obj: JSONObject): CustomEndpoint = CustomEndpoint(
            id = obj.optString("id", "ep_${System.nanoTime()}"),
            name = obj.optString("name", "Custom"),
            url = obj.optString("url", ""),
            kind = runCatching { ServerKind.valueOf(obj.optString("kind", "CUSTOM")) }.getOrDefault(ServerKind.CUSTOM)
        )
    }
}

data class RingConfig(
    val s23TailscaleIp: String = "100.75.185.36",
    val s23AdbPort: Int = 5555,
    val pcTailscaleIp: String = "100.106.181.1",
    val pcLanIp: String = "192.168.1.14",
    val pcUsbIp: String = "192.168.77.1",
    val pcNgrokUrl: String = "https://qualifier-sly-dingo.ngrok-free.dev",
    val pcTunnelHubPort: Int = 8766,
    val pcOmarchyPort: Int = 8765,
    val pcWebPtyPort: Int = 7681,
    val pcBridgePort: Int = 8799,
    val pcRoutes: List<TransportRoute> = defaultPcRoutes(),
    val pcTunnelHubUrlOverride: String = "",
    val pcOmarchyMcpUrlOverride: String = "",
    val pcWebPtyUrlOverride: String = "",
    val pcBridgeUrlOverride: String = "",
    val a8TailscaleIp: String = "100.119.161.87",
    val a8LanIp: String = "192.168.1.49",
    val a8UsbIp: String = "192.168.77.2",
    val a8NgrokUrl: String = "https://hexagon-caddie-scarf.ngrok-free.dev",
    val a8McpPort: Int = 7682,
    val a8Routes: List<TransportRoute> = defaultA8Routes(),
    val a8McpUrlOverride: String = "",
    val pinnedPcRouteId: String? = null, // null = Auto Failover; "PIVOT" = force via A8
    val pinnedA8RouteId: String? = null, // null = Auto Failover; "PIVOT" = force via PC
    val enablePivotBackup: Boolean = true,
    val defaultS23DownloadDir: String = "app://downloads",
    val defaultPcDownloadDir: String = "/home/dosa/Downloads",
    val defaultA8DownloadDir: String = "/root",
    val sshAliases: Map<String, String> = mapOf(
        "omarchy" to "100.106.181.1:22",
        "jackpotlte" to "100.119.161.87:22",
        "s23" to "100.75.185.36:5555"
    ),
    val customEndpoints: List<CustomEndpoint> = emptyList(),
    val amoledDarkMode: Boolean = true,
    val useDarkTheme: Boolean = true,
    val confirmRebootActions: Boolean = true,
    val preferredAgentBackend: AgentBackend = AgentBackend.GEMINI,
    val geminiPrimaryModel: String = DEFAULT_GEMINI_PRIMARY_MODEL,
    val geminiFallbackModel: String = DEFAULT_GEMINI_FALLBACK_MODEL,
    val maxAgentSteps: Int = DEFAULT_MAX_AGENT_STEPS,
    val claudeWorkDir: String = "/home/dosa",
    val nvidiaModelId: String = DEFAULT_NVIDIA_MODEL,
    val claudeApiModelId: String = DEFAULT_CLAUDE_API_MODEL,
    val claudeAuthPreference: ClaudeAuthPreference = ClaudeAuthPreference.AUTO,
    val claudeCliHeadersEnabled: Boolean = true,
    val claudeSkipPermissions: Boolean = true,
    val anthropicApiBaseUrl: String = "https://api.anthropic.com",
    val allowBuildConfigSecretsFallback: Boolean = true
) {
    fun toJsonString(): String {
        val obj = JSONObject()
        obj.put("s23TailscaleIp", s23TailscaleIp)
        obj.put("s23AdbPort", s23AdbPort)
        obj.put("pcTailscaleIp", pcTailscaleIp)
        obj.put("pcLanIp", pcLanIp)
        obj.put("pcUsbIp", pcUsbIp)
        obj.put("pcNgrokUrl", pcNgrokUrl)
        obj.put("pcTunnelHubPort", pcTunnelHubPort)
        obj.put("pcOmarchyPort", pcOmarchyPort)
        obj.put("pcWebPtyPort", pcWebPtyPort)
        obj.put("pcBridgePort", pcBridgePort)
        obj.put("pcRoutes", JSONArray().apply { pcRoutes.forEach { put(it.toJson()) } })
        obj.put("pcTunnelHubUrlOverride", pcTunnelHubUrlOverride)
        obj.put("pcOmarchyMcpUrlOverride", pcOmarchyMcpUrlOverride)
        obj.put("pcWebPtyUrlOverride", pcWebPtyUrlOverride)
        obj.put("pcBridgeUrlOverride", pcBridgeUrlOverride)
        obj.put("a8TailscaleIp", a8TailscaleIp)
        obj.put("a8LanIp", a8LanIp)
        obj.put("a8UsbIp", a8UsbIp)
        obj.put("a8NgrokUrl", a8NgrokUrl)
        obj.put("a8McpPort", a8McpPort)
        obj.put("a8Routes", JSONArray().apply { a8Routes.forEach { put(it.toJson()) } })
        obj.put("a8McpUrlOverride", a8McpUrlOverride)
        if (pinnedPcRouteId != null) obj.put("pinnedPcRouteId", pinnedPcRouteId)
        if (pinnedA8RouteId != null) obj.put("pinnedA8RouteId", pinnedA8RouteId)
        obj.put("enablePivotBackup", enablePivotBackup)
        obj.put("defaultS23DownloadDir", defaultS23DownloadDir)
        obj.put("defaultPcDownloadDir", defaultPcDownloadDir)
        obj.put("defaultA8DownloadDir", defaultA8DownloadDir)
        obj.put("sshAliases", JSONObject().apply { sshAliases.forEach { (k, v) -> put(k, v) } })
        obj.put("customEndpoints", JSONArray().apply { customEndpoints.forEach { put(it.toJson()) } })
        obj.put("amoledDarkMode", amoledDarkMode)
        obj.put("useDarkTheme", useDarkTheme)
        obj.put("confirmRebootActions", confirmRebootActions)
        obj.put("preferredAgentBackend", preferredAgentBackend.name)
        obj.put("geminiPrimaryModel", geminiPrimaryModel)
        obj.put("geminiFallbackModel", geminiFallbackModel)
        obj.put("maxAgentSteps", maxAgentSteps.coerceIn(4, 32))
        obj.put("claudeWorkDir", claudeWorkDir)
        obj.put("nvidiaModelId", nvidiaModelId)
        obj.put("claudeApiModelId", claudeApiModelId)
        obj.put("claudeAuthPreference", claudeAuthPreference.name)
        obj.put("claudeCliHeadersEnabled", claudeCliHeadersEnabled)
        obj.put("claudeSkipPermissions", claudeSkipPermissions)
        obj.put("anthropicApiBaseUrl", anthropicApiBaseUrl)
        obj.put("allowBuildConfigSecretsFallback", allowBuildConfigSecretsFallback)
        return obj.toString(2)
    }

    companion object {
        fun defaultPcRoutes(): List<TransportRoute> = listOf(
            TransportRoute("pc_ts", RouteKind.TAILSCALE, "100.106.181.1", true, 0),
            TransportRoute("pc_lan", RouteKind.LAN, "192.168.1.14", true, 1),
            TransportRoute("pc_usb", RouteKind.USB, "192.168.77.1", true, 2),
            TransportRoute("pc_ngrok", RouteKind.NGROK, "https://qualifier-sly-dingo.ngrok-free.dev", true, 3)
        )

        fun defaultA8Routes(): List<TransportRoute> = listOf(
            TransportRoute("a8_ts", RouteKind.TAILSCALE, "100.119.161.87", true, 0),
            TransportRoute("a8_lan", RouteKind.LAN, "192.168.1.49", true, 1),
            TransportRoute("a8_usb", RouteKind.USB, "192.168.77.2", true, 2),
            TransportRoute("a8_ngrok", RouteKind.NGROK, "https://hexagon-caddie-scarf.ngrok-free.dev", true, 3)
        )

        fun fromJsonString(raw: String): RingConfig {
            val obj = JSONObject(raw)
            val pcRoutesArr = obj.optJSONArray("pcRoutes")
            val pcRoutes = if (pcRoutesArr != null && pcRoutesArr.length() > 0) {
                (0 until pcRoutesArr.length()).mapNotNull {
                    runCatching { TransportRoute.fromJson(pcRoutesArr.getJSONObject(it)) }.getOrNull()
                }.sortedBy { it.priority }
            } else defaultPcRoutes()

            val a8RoutesArr = obj.optJSONArray("a8Routes")
            val a8Routes = if (a8RoutesArr != null && a8RoutesArr.length() > 0) {
                (0 until a8RoutesArr.length()).mapNotNull {
                    runCatching { TransportRoute.fromJson(a8RoutesArr.getJSONObject(it)) }.getOrNull()
                }.sortedBy { it.priority }
            } else defaultA8Routes()

            val aliasesObj = obj.optJSONObject("sshAliases")
            val aliases = mutableMapOf<String, String>()
            if (aliasesObj != null) {
                aliasesObj.keys().forEach { k -> aliases[k] = aliasesObj.optString(k) }
            } else {
                aliases["omarchy"] = "100.106.181.1:22"
                aliases["jackpotlte"] = "100.119.161.87:22"
                aliases["s23"] = "100.75.185.36:5555"
            }

            val customArr = obj.optJSONArray("customEndpoints")
            val customEps = if (customArr != null) {
                (0 until customArr.length()).mapNotNull {
                    runCatching { CustomEndpoint.fromJson(customArr.getJSONObject(it)) }.getOrNull()
                }
            } else emptyList()

            return RingConfig(
                s23TailscaleIp = obj.optString("s23TailscaleIp", "100.75.185.36"),
                s23AdbPort = obj.optInt("s23AdbPort", 5555),
                pcTailscaleIp = obj.optString("pcTailscaleIp", "100.106.181.1"),
                pcLanIp = obj.optString("pcLanIp", "192.168.1.14"),
                pcUsbIp = obj.optString("pcUsbIp", "192.168.77.1"),
                pcNgrokUrl = obj.optString("pcNgrokUrl", "https://qualifier-sly-dingo.ngrok-free.dev"),
                pcTunnelHubPort = obj.optInt("pcTunnelHubPort", 8766),
                pcOmarchyPort = obj.optInt("pcOmarchyPort", 8765),
                pcWebPtyPort = obj.optInt("pcWebPtyPort", 7681),
                pcBridgePort = obj.optInt("pcBridgePort", 8799),
                pcRoutes = pcRoutes,
                pcTunnelHubUrlOverride = obj.optString("pcTunnelHubUrlOverride", "").trim(),
                pcOmarchyMcpUrlOverride = obj.optString("pcOmarchyMcpUrlOverride", "").trim(),
                pcWebPtyUrlOverride = obj.optString("pcWebPtyUrlOverride", "").trim(),
                pcBridgeUrlOverride = obj.optString("pcBridgeUrlOverride", "").trim(),
                a8TailscaleIp = obj.optString("a8TailscaleIp", "100.119.161.87"),
                a8LanIp = obj.optString("a8LanIp", "192.168.1.49"),
                a8UsbIp = obj.optString("a8UsbIp", "192.168.77.2"),
                a8NgrokUrl = obj.optString("a8NgrokUrl", "https://hexagon-caddie-scarf.ngrok-free.dev"),
                a8McpPort = obj.optInt("a8McpPort", 7682),
                a8Routes = a8Routes,
                a8McpUrlOverride = obj.optString("a8McpUrlOverride", "").trim(),
                pinnedPcRouteId = obj.optString("pinnedPcRouteId", "").ifBlank { null },
                pinnedA8RouteId = obj.optString("pinnedA8RouteId", "").ifBlank { null },
                enablePivotBackup = obj.optBoolean("enablePivotBackup", true),
                defaultS23DownloadDir = obj.optString("defaultS23DownloadDir", "app://downloads"),
                defaultPcDownloadDir = obj.optString("defaultPcDownloadDir", "/home/dosa/Downloads"),
                defaultA8DownloadDir = obj.optString("defaultA8DownloadDir", "/root"),
                sshAliases = aliases,
                customEndpoints = customEps,
                amoledDarkMode = obj.optBoolean("amoledDarkMode", true),
                useDarkTheme = obj.optBoolean("useDarkTheme", true),
                confirmRebootActions = obj.optBoolean("confirmRebootActions", true),
                preferredAgentBackend = runCatching {
                    AgentBackend.valueOf(obj.optString("preferredAgentBackend", AgentBackend.GEMINI.name))
                }.getOrDefault(AgentBackend.GEMINI),
                geminiPrimaryModel = obj.optString("geminiPrimaryModel", DEFAULT_GEMINI_PRIMARY_MODEL).ifBlank { DEFAULT_GEMINI_PRIMARY_MODEL },
                geminiFallbackModel = obj.optString("geminiFallbackModel", DEFAULT_GEMINI_FALLBACK_MODEL).ifBlank { DEFAULT_GEMINI_FALLBACK_MODEL },
                maxAgentSteps = obj.optInt("maxAgentSteps", DEFAULT_MAX_AGENT_STEPS).coerceIn(4, 32),
                claudeWorkDir = obj.optString("claudeWorkDir", "/home/dosa"),
                nvidiaModelId = obj.optString("nvidiaModelId", DEFAULT_NVIDIA_MODEL).ifBlank { DEFAULT_NVIDIA_MODEL },
                claudeApiModelId = obj.optString("claudeApiModelId", DEFAULT_CLAUDE_API_MODEL).ifBlank { DEFAULT_CLAUDE_API_MODEL },
                claudeAuthPreference = runCatching {
                    ClaudeAuthPreference.valueOf(obj.optString("claudeAuthPreference", ClaudeAuthPreference.AUTO.name))
                }.getOrDefault(ClaudeAuthPreference.AUTO),
                claudeCliHeadersEnabled = obj.optBoolean("claudeCliHeadersEnabled", true),
                claudeSkipPermissions = obj.optBoolean("claudeSkipPermissions", true),
                anthropicApiBaseUrl = obj.optString("anthropicApiBaseUrl", "https://api.anthropic.com").ifBlank { "https://api.anthropic.com" },
                allowBuildConfigSecretsFallback = obj.optBoolean("allowBuildConfigSecretsFallback", true)
            )
        }
    }
}

data class ProbeResult(
    val routeId: String,
    val kind: RouteKind,
    val host: String,
    val reachable: Boolean,
    val latencyMs: Long = -1L,
    val detail: String = "",
    val checkedAtMs: Long = System.currentTimeMillis()
)

data class ResolvedRoute(
    val node: NodeId,
    val activeKind: RouteKind,
    val activeRouteId: String?,
    val baseHostOrUrl: String?,
    val latencyMs: Long,
    val isPinned: Boolean,
    val isPivot: Boolean,
    val allProbes: List<ProbeResult> = emptyList()
) {
    val isOnline: Boolean get() = activeKind != RouteKind.OFFLINE
}

data class ServiceStatusItem(
    val name: String,
    val state: String,
    val detail: String = ""
) {
    val isActive: Boolean
        get() = state.equals("active", ignoreCase = true) ||
            state.equals("running", ignoreCase = true) ||
            state.equals("online", ignoreCase = true) ||
            state.equals("up", ignoreCase = true) ||
            state.equals("ok", ignoreCase = true)
}

data class NgrokTunnelInfo(
    val name: String,
    val publicUrl: String,
    val addr: String,
    val proto: String
)

data class PcHealthSnapshot(
    val reachable: Boolean = false,
    val services: List<ServiceStatusItem> = emptyList(),
    val ngrokPublicUrl: String = "",
    val ngrokTunnels: List<NgrokTunnelInfo> = emptyList(),
    val omarchyMcpStatus: String = "unknown",
    val omarchyMcpToolsCount: Int = 0,
    val tunnelHubToolsCount: Int = 0,
    val adbDevicesRaw: String = "",
    val adbS23Connected: Boolean = false,
    val webPtyHealthy: Boolean = false,
    val pcBridgeHealthy: Boolean = false,
    val tailscaleIp: String = "",
    val tailscaleStatus: String = "",
    val cpuMemDiskSummary: String = "",
    val sshHosts: List<String> = emptyList(),
    val rawSnapshotJson: String = "",
    val lastUpdatedMs: Long = 0L,
    val error: String? = null
)

data class A8HealthSnapshot(
    val reachable: Boolean = false,
    val viaPivot: Boolean = false,
    val tailscaleIp: String = "",
    val wlanIp: String = "",
    val usbIp: String = "",
    val dynamicNgrokUrl: String = "",
    val pcAddr: String = "",
    val adbDevices: String = "",
    val adbS23Connected: Boolean = false,
    val daemons: List<ServiceStatusItem> = emptyList(),
    val batterySummary: String = "",
    val tempSummary: String = "",
    val uptimeSummary: String = "",
    val diskSummary: String = "",
    val rawRingJson: String = "",
    val lastUpdatedMs: Long = 0L,
    val error: String? = null
)

data class S23LocalInfo(
    val model: String = "",
    val androidVersion: String = "",
    val activeTransports: List<String> = emptyList(),
    val interfaces: List<Pair<String, String>> = emptyList(),
    val detectedTailscaleIp: String = "",
    val detectedLanIp: String = "",
    val appDownloadsPath: String = "",
    val safTreeUri: String? = null
)

data class FileEntry(
    val node: NodeId,
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val permissions: String = "",
    val modified: String = "",
    val isSaf: Boolean = false,
    val safUriString: String? = null
)

enum class TransferStatus {
    RUNNING, COMPLETED, FAILED, CANCELLED
}

data class TransferTask(
    val id: String,
    val fileName: String,
    val sourceNode: NodeId,
    val sourcePath: String,
    val targetNode: NodeId,
    val targetPath: String,
    val targetDir: String = "",
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val speedMBps: Double = 0.0,
    val routeUsed: String = "",
    val status: TransferStatus = TransferStatus.RUNNING,
    val message: String = "",
    val startedAtMs: Long = System.currentTimeMillis(),
    val isSaf: Boolean = false,
    val safUriString: String? = null,
    val isUriUpload: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val canRetry: Boolean
        get() = status == TransferStatus.FAILED || status == TransferStatus.CANCELLED
}

@Entity(tableName = "macros")
data class MacroEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val target: String, // "PC", "A8", "PC_VIA_A8", "A8_VIA_PC", "TRIANGLE"
    val command: String,
    val category: String = "CUSTOM", // "PC", "A8", "SYNC", "CUSTOM"
    val accentHex: String = "#10B981",
    val isPreset: Boolean = false,
    val confirmBeforeRun: Boolean = false,
    val specialAction: String = "" // e.g. "SCREENSHOT", "CLIPBOARD_READ", "NOTIFY", "TRIANGLE", etc.
)

@Entity(tableName = "shell_history")
data class ShellHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val target: String,
    val command: String,
    val outputPreview: String,
    val exitCode: Int = 0,
    val routeUsed: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "transfer_tasks")
data class TransferTaskEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val sourceNode: String,
    val sourcePath: String,
    val targetNode: String,
    val targetPath: String,
    val targetDir: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val speedMBps: Double,
    val routeUsed: String,
    val status: String,
    val message: String,
    val startedAtMs: Long,
    val isSaf: Boolean,
    val safUriString: String?,
    val isUriUpload: Boolean
) {
    fun toDomain(): TransferTask = TransferTask(
        id = id,
        fileName = fileName,
        sourceNode = runCatching { NodeId.valueOf(sourceNode) }.getOrDefault(NodeId.PC),
        sourcePath = sourcePath,
        targetNode = runCatching { NodeId.valueOf(targetNode) }.getOrDefault(NodeId.S23),
        targetPath = targetPath,
        targetDir = targetDir,
        totalBytes = totalBytes,
        transferredBytes = transferredBytes,
        speedMBps = speedMBps,
        routeUsed = routeUsed,
        status = runCatching { TransferStatus.valueOf(status) }.getOrDefault(TransferStatus.FAILED),
        message = message,
        startedAtMs = startedAtMs,
        isSaf = isSaf,
        safUriString = safUriString,
        isUriUpload = isUriUpload
    )

    companion object {
        fun fromDomain(task: TransferTask): TransferTaskEntity = TransferTaskEntity(
            id = task.id,
            fileName = task.fileName,
            sourceNode = task.sourceNode.name,
            sourcePath = task.sourcePath,
            targetNode = task.targetNode.name,
            targetPath = task.targetPath,
            targetDir = task.targetDir,
            totalBytes = task.totalBytes,
            transferredBytes = task.transferredBytes,
            speedMBps = task.speedMBps,
            routeUsed = task.routeUsed,
            status = task.status.name,
            message = task.message,
            startedAtMs = task.startedAtMs,
            isSaf = task.isSaf,
            safUriString = task.safUriString,
            isUriUpload = task.isUriUpload
        )
    }
}

data class McpToolSchema(
    val name: String,
    val description: String,
    val inputSchemaJson: String,
    val properties: List<McpToolParam> = emptyList()
)

data class McpToolParam(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean,
    val enumValues: List<String> = emptyList(),
    val defaultValue: String = ""
)

data class McpCallResult(
    val success: Boolean,
    val textContent: String,
    val rawJson: String,
    val base64Image: String? = null,
    val routeUsed: String = "",
    val elapsedMs: Long = 0L,
    val error: String? = null
)

data class ShellOutput(
    val success: Boolean,
    val output: String,
    val routeUsed: String,
    val elapsedMs: Long,
    val base64Image: String? = null
)

const val DEFAULT_GEMINI_PRIMARY_MODEL = "gemini-4-hydrogen"
const val DEFAULT_GEMINI_FALLBACK_MODEL = "gemini-3.5-flash-lite"
const val DEFAULT_MAX_AGENT_STEPS = 16

val SUPPORTED_GEMINI_MODELS = listOf(
    "gemini-4-hydrogen",
    "gemini-3.5-flash-lite",
    "gemini-3.8-flash"
)

const val DEFAULT_NVIDIA_MODEL = "nvidia/llama-3.3-nemotron-super-49b-v1.5"

val DEFAULT_NVIDIA_MODELS = listOf(
    "nvidia/llama-3.3-nemotron-super-49b-v1.5",
    "nvidia/llama-3.1-nemotron-ultra-253b-v1",
    "meta/llama-3.3-70b-instruct",
    "deepseek-ai/deepseek-r1",
    "qwen/qwen2.5-coder-32b-instruct",
    "mistralai/mistral-large-2-instruct"
)

const val DEFAULT_CLAUDE_API_MODEL = "claude-sonnet-4-6"

val DEFAULT_CLAUDE_API_MODELS = listOf(
    "claude-sonnet-4-6",
    "claude-opus-4-6",
    "claude-haiku-4-5",
    "claude-sonnet-4-20250514"
)

enum class ClaudeAuthPreference(val label: String) {
    AUTO("Auto (OAuth + Key Fallback)"),
    OAUTH_FIRST("OAuth Bearer Only"),
    API_KEY_ONLY("Standard API Key Only")
}

enum class AgentBackend(val label: String, val subtitle: String) {
    GEMINI("Gemini", "Native Function Calling • Firebase AI Logic"),
    NVIDIA("NVIDIA", "NIM Cloud • Streaming + Vision"),
    CLAUDE_CODE("Claude Code", "omarchy CLI • Live Stream"),
    CLAUDE_API("Claude API", "Anthropic OAuth / API • Streaming")
}

data class AgentTraceStep(
    val id: String,
    val toolName: String,
    val nodeLabel: String,
    val routeUsed: String = "",
    val argsSummary: String = "",
    val outputPreview: String = "",
    val base64Image: String? = null,
    val elapsedMs: Long = 0L,
    val success: Boolean = true,
    val isRunning: Boolean = false
)

data class AgentMessage(
    val id: String,
    val role: String, // "user" | "assistant" | "error"
    val text: String,
    val backendUsed: AgentBackend? = null,
    val modelDetail: String = "",
    val steps: List<AgentTraceStep> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false
)

data class ClaudeAuthState(
    val checked: Boolean = false,
    val checking: Boolean = false,
    val cliInstalled: Boolean = false,
    val authenticated: Boolean = false,
    val statusText: String = "Not checked yet"
)

enum class ClaudeOAuthSource(val label: String) {
    IMPORTED("Imported JSON"),
    SECRETS("AI Studio Secrets"),
    PC_SYNC("Pulled from omarchy"),
    REFRESHED("OAuth Refreshed")
}

data class ClaudeOAuthCredentials(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val refreshTokenExpiresAtMs: Long = 0L,
    val scopes: List<String> = emptyList(),
    val subscriptionType: String = "",
    val subscriptionTypeSource: String = "sign_in",
    val rateLimitTier: String = "",
    val accountUuid: String = "",
    val organizationUuid: String = "",
    val source: ClaudeOAuthSource = ClaudeOAuthSource.IMPORTED
) {
    val isConfigured: Boolean get() = accessToken.isNotBlank()
    val canAutoRefresh: Boolean get() = refreshToken.isNotBlank()

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs > 0L && nowMs >= expiresAtMs

    fun needsRefresh(nowMs: Long = System.currentTimeMillis(), skewMs: Long = 5 * 60 * 1000L): Boolean =
        expiresAtMs > 0L && nowMs >= (expiresAtMs - skewMs)

    fun tierDisplayLabel(): String = when {
        rateLimitTier.contains("20x", ignoreCase = true) -> "Claude Max 20x"
        rateLimitTier.contains("5x", ignoreCase = true) -> "Claude Max 5x"
        subscriptionType.isNotBlank() -> "Claude ${subscriptionType.replaceFirstChar { it.uppercase() }}"
        else -> "Claude OAuth"
    }

    fun expirySummary(nowMs: Long = System.currentTimeMillis()): String {
        if (expiresAtMs <= 0L) {
            return if (canAutoRefresh) "Refresh token available" else "Access token only (no auto-refresh)"
        }
        val remainingMs = expiresAtMs - nowMs
        if (remainingMs <= 0L) {
            return if (canAutoRefresh) "Expired (will auto-refresh)" else "Expired (no refresh token — re-import)"
        }
        val totalMinutes = remainingMs / 60_000L
        val days = totalMinutes / (60 * 24)
        val hours = (totalMinutes % (60 * 24)) / 60
        val mins = totalMinutes % 60
        return when {
            days > 0 -> "${days}d ${hours}h left"
            hours > 0 -> "${hours}h ${mins}m left"
            else -> "${mins.coerceAtLeast(1)}m left"
        }
    }

    fun toCredentialsJsonObject(): JSONObject = JSONObject().apply {
        put("accessToken", accessToken)
        put("refreshToken", refreshToken)
        if (expiresAtMs > 0L) put("expiresAt", expiresAtMs)
        if (refreshTokenExpiresAtMs > 0L) put("refreshTokenExpiresAt", refreshTokenExpiresAtMs)
        put("scopes", JSONArray(scopes))
        if (subscriptionType.isNotBlank()) put("subscriptionType", subscriptionType)
        if (subscriptionTypeSource.isNotBlank()) put("subscriptionTypeSource", subscriptionTypeSource)
        if (rateLimitTier.isNotBlank()) put("rateLimitTier", rateLimitTier)
        if (accountUuid.isNotBlank()) put("accountUuid", accountUuid)
        if (organizationUuid.isNotBlank()) put("organizationUuid", organizationUuid)
    }

    fun toCredentialsFileJson(): String = JSONObject()
        .put("claudeAiOauth", toCredentialsJsonObject())
        .toString(2)

    fun toStorageJson(): String = JSONObject()
        .put("claudeAiOauth", toCredentialsJsonObject())
        .put("ringHubSource", source.name)
        .toString()

    companion object {
        fun parseFlexible(
            raw: String,
            fallbackSource: ClaudeOAuthSource = ClaudeOAuthSource.IMPORTED
        ): Result<ClaudeOAuthCredentials> = runCatching {
            var trimmed = raw.trim()
            require(trimmed.isNotEmpty()) { "Credentials JSON is empty" }

            // Support Base64-encoded JSON payloads (used when passed via .env / CI secrets)
            if (!trimmed.startsWith("{") && !trimmed.startsWith("sk-ant-")) {
                val decoded = runCatching {
                    String(android.util.Base64.decode(trimmed, android.util.Base64.DEFAULT), Charsets.UTF_8).trim()
                }.getOrNull()
                if (!decoded.isNullOrBlank() && (decoded.startsWith("{") || decoded.startsWith("sk-ant-"))) {
                    trimmed = decoded
                }
            }

            // Support raw OAuth access token pasted directly (e.g. sk-ant-oat01-...)
            if (trimmed.startsWith("sk-ant-oat")) {
                return@runCatching ClaudeOAuthCredentials(
                    accessToken = trimmed,
                    refreshToken = "",
                    expiresAtMs = 0L,
                    scopes = listOf("user:inference"),
                    subscriptionType = "oauth",
                    source = fallbackSource
                )
            }

            val root = JSONObject(trimmed)
            val oauthObj = root.optJSONObject("claudeAiOauth") ?: root
            val accessToken = oauthObj.optString("accessToken", "").ifBlank {
                oauthObj.optString("access_token", "")
            }.trim()
            require(accessToken.isNotBlank()) { "Missing accessToken inside claudeAiOauth JSON" }
            val refreshToken = oauthObj.optString("refreshToken", "").ifBlank {
                oauthObj.optString("refresh_token", "")
            }.trim()
            val expiresAtMs = oauthObj.optLong("expiresAt", 0L)
            val refreshExpiresAtMs = oauthObj.optLong("refreshTokenExpiresAt", 0L)
            val scopesArr = oauthObj.optJSONArray("scopes")
            val scopes = if (scopesArr != null) {
                (0 until scopesArr.length()).mapNotNull { idx ->
                    scopesArr.optString(idx).takeIf { it.isNotBlank() }
                }
            } else {
                oauthObj.optString("scope", "")
                    .split(" ")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
            }
            val storedSource = root.optString("ringHubSource", "").let { s ->
                runCatching { ClaudeOAuthSource.valueOf(s) }.getOrNull()
            }
            ClaudeOAuthCredentials(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtMs = expiresAtMs,
                refreshTokenExpiresAtMs = refreshExpiresAtMs,
                scopes = scopes,
                subscriptionType = oauthObj.optString("subscriptionType", ""),
                subscriptionTypeSource = oauthObj.optString("subscriptionTypeSource", "sign_in"),
                rateLimitTier = oauthObj.optString("rateLimitTier", ""),
                accountUuid = oauthObj.optString("accountUuid", ""),
                organizationUuid = oauthObj.optString("organizationUuid", ""),
                source = storedSource ?: fallbackSource
            )
        }
    }
}

data class ClaudeOAuthStatus(
    val credentials: ClaudeOAuthCredentials? = null,
    val isRefreshing: Boolean = false,
    val isSyncingPc: Boolean = false,
    val lastError: String? = null,
    val hasSecretsFallback: Boolean = false
)

enum class WsPtyStatus {
    DISCONNECTED, CONNECTING, CONNECTED, ERROR
}

data class PtyHostOption(
    val id: String,
    val label: String,
    val mode: String, // "local" | "ssh"
    val target: String = "",
    val port: Int = 22
)
