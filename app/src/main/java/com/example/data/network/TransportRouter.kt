package com.example.data.network

import android.os.SystemClock
import com.example.data.model.NodeId
import com.example.data.model.ProbeResult
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.RouteKind
import com.example.data.model.TransportRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Socket

class TransportRouter {

    /**
     * Probes all configured PC & A8 endpoints in parallel using fast 1500ms connect probes,
     * selects the highest-priority reachable route (or user-pinned override), and calculates
     * indirect pivot fallback when direct links are unreachable.
     */
    suspend fun resolveAll(config: RingConfig): Pair<ResolvedRoute, ResolvedRoute> = coroutineScope {
        val pcProbesDeferred = config.pcRoutes.filter { it.enabled }.map { route ->
            async(Dispatchers.IO) { probePcRoute(route, config) }
        }
        val a8ProbesDeferred = config.a8Routes.filter { it.enabled }.map { route ->
            async(Dispatchers.IO) { probeA8Route(route, config) }
        }

        val pcProbes = pcProbesDeferred.awaitAll().sortedBy { p ->
            config.pcRoutes.firstOrNull { it.id == p.routeId }?.priority ?: 99
        }
        val a8Probes = a8ProbesDeferred.awaitAll().sortedBy { p ->
            config.a8Routes.firstOrNull { it.id == p.routeId }?.priority ?: 99
        }

        val pcHasDirect = pcProbes.any { it.reachable }
        val a8HasDirect = a8Probes.any { it.reachable }

        val resolvedPc = pickRoute(
            node = NodeId.PC,
            probes = pcProbes,
            pinnedId = config.pinnedPcRouteId,
            otherNodeOnline = a8HasDirect,
            enablePivot = config.enablePivotBackup
        )
        val resolvedA8 = pickRoute(
            node = NodeId.A8,
            probes = a8Probes,
            pinnedId = config.pinnedA8RouteId,
            otherNodeOnline = pcHasDirect,
            enablePivot = config.enablePivotBackup
        )
        resolvedPc to resolvedA8
    }

    private fun pickRoute(
        node: NodeId,
        probes: List<ProbeResult>,
        pinnedId: String?,
        otherNodeOnline: Boolean,
        enablePivot: Boolean
    ): ResolvedRoute {
        if (pinnedId == "PIVOT") {
            return ResolvedRoute(
                node = node,
                activeKind = if (otherNodeOnline) RouteKind.PIVOT else RouteKind.OFFLINE,
                activeRouteId = "PIVOT",
                baseHostOrUrl = if (node == NodeId.PC) "via A8 pc" else "via PC tunnel_a8",
                latencyMs = -1L,
                isPinned = true,
                isPivot = otherNodeOnline,
                allProbes = probes
            )
        }

        if (!pinnedId.isNullOrBlank()) {
            val pinned = probes.firstOrNull { it.routeId == pinnedId }
            if (pinned != null && pinned.reachable) {
                return ResolvedRoute(
                    node = node,
                    activeKind = pinned.kind,
                    activeRouteId = pinned.routeId,
                    baseHostOrUrl = pinned.host,
                    latencyMs = pinned.latencyMs,
                    isPinned = true,
                    isPivot = false,
                    allProbes = probes
                )
            }
            // If user pinned a route that's temporarily down, fall back gracefully only if pivot enabled?
            // Still mark isPinned = true so user sees their override.
            val pinnedFallback = pinned?.let {
                ResolvedRoute(
                    node = node,
                    activeKind = RouteKind.OFFLINE,
                    activeRouteId = it.routeId,
                    baseHostOrUrl = it.host,
                    latencyMs = -1L,
                    isPinned = true,
                    isPivot = false,
                    allProbes = probes
                )
            }
            if (pinnedFallback != null) return pinnedFallback
        }

        val bestDirect = probes.firstOrNull { it.reachable }
        if (bestDirect != null) {
            return ResolvedRoute(
                node = node,
                activeKind = bestDirect.kind,
                activeRouteId = bestDirect.routeId,
                baseHostOrUrl = bestDirect.host,
                latencyMs = bestDirect.latencyMs,
                isPinned = false,
                isPivot = false,
                allProbes = probes
            )
        }

        if (enablePivot && otherNodeOnline) {
            return ResolvedRoute(
                node = node,
                activeKind = RouteKind.PIVOT,
                activeRouteId = "PIVOT",
                baseHostOrUrl = if (node == NodeId.PC) "via A8 pc" else "via PC tunnel_a8",
                latencyMs = -1L,
                isPinned = false,
                isPivot = true,
                allProbes = probes
            )
        }

        return ResolvedRoute(
            node = node,
            activeKind = RouteKind.OFFLINE,
            activeRouteId = null,
            baseHostOrUrl = null,
            latencyMs = -1L,
            isPinned = false,
            isPivot = false,
            allProbes = probes
        )
    }

    private suspend fun probePcRoute(route: TransportRoute, config: RingConfig): ProbeResult =
        withContext(Dispatchers.IO) {
            val healthUrl = if (route.isHttpsBase) {
                val override = config.pcTunnelHubUrlOverride.trim()
                if (override.isNotEmpty()) {
                    val base = override.trimEnd('/').removeSuffix("/mcp")
                    "$base/health"
                } else {
                    "${route.host.trimEnd('/')}/health"
                }
            } else {
                "http://${route.host}:${config.pcTunnelHubPort}/health"
            }
            val start = SystemClock.elapsedRealtime()
            val httpResult = probeHttp(healthUrl)
            if (httpResult.first) {
                return@withContext ProbeResult(
                    routeId = route.id,
                    kind = route.kind,
                    host = route.host,
                    reachable = true,
                    latencyMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L),
                    detail = httpResult.second
                )
            }
            // Fallback TCP check for direct hosts on Tunnel-Hub or Web PTY port
            if (!route.isHttpsBase) {
                val tcpStart = SystemClock.elapsedRealtime()
                val tcpOk = probeTcp(route.host, config.pcTunnelHubPort) ||
                    probeTcp(route.host, config.pcOmarchyPort) ||
                    probeTcp(route.host, config.pcWebPtyPort)
                if (tcpOk) {
                    return@withContext ProbeResult(
                        routeId = route.id,
                        kind = route.kind,
                        host = route.host,
                        reachable = true,
                        latencyMs = (SystemClock.elapsedRealtime() - tcpStart).coerceAtLeast(1L),
                        detail = "TCP open"
                    )
                }
            }
            ProbeResult(
                routeId = route.id,
                kind = route.kind,
                host = route.host,
                reachable = false,
                latencyMs = -1L,
                detail = httpResult.second
            )
        }

    private suspend fun probeA8Route(route: TransportRoute, config: RingConfig): ProbeResult =
        withContext(Dispatchers.IO) {
            val start = SystemClock.elapsedRealtime()
            if (route.isHttpsBase) {
                val targetUrl = a8McpUrl(route, config)
                val (ok, detail) = probeHttp(targetUrl, acceptAnyStatusBelow500 = true)
                return@withContext ProbeResult(
                    routeId = route.id,
                    kind = route.kind,
                    host = route.host,
                    reachable = ok,
                    latencyMs = if (ok) (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L) else -1L,
                    detail = detail
                )
            } else {
                val tcpOk = probeTcp(route.host, config.a8McpPort)
                if (tcpOk) {
                    return@withContext ProbeResult(
                        routeId = route.id,
                        kind = route.kind,
                        host = route.host,
                        reachable = true,
                        latencyMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L),
                        detail = "TCP :${config.a8McpPort} open"
                    )
                }
                val (httpOk, detail) = probeHttp(
                    "http://${route.host}:${config.a8McpPort}/health",
                    acceptAnyStatusBelow500 = true
                )
                return@withContext ProbeResult(
                    routeId = route.id,
                    kind = route.kind,
                    host = route.host,
                    reachable = httpOk,
                    latencyMs = if (httpOk) (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L) else -1L,
                    detail = detail
                )
            }
        }

    fun probeHttp(url: String, acceptAnyStatusBelow500: Boolean = false): Pair<Boolean, String> {
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            HttpClients.probeClient.newCall(req).execute().use { resp ->
                val code = resp.code
                val ok = if (acceptAnyStatusBelow500) {
                    // For MCP endpoints, GET may return 405 Method Not Allowed or 400 when alive (except ngrok 404 tunnel offline)
                    code in 200..499 && code != 404 && code != 502 && code != 503 && code != 504
                } else {
                    code in 200..299
                }
                ok to "HTTP $code"
            }
        }.getOrElse { e ->
            false to (e.message ?: "Unreachable")
        }
    }

    private fun probeTcp(host: String, port: Int, timeoutMs: Int = 1500): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    fun orderedPcRoutes(config: RingConfig, activeFirst: ResolvedRoute?): List<TransportRoute> {
        val enabled = config.pcRoutes.filter { it.enabled }.sortedBy { it.priority }
        val pinned = config.pinnedPcRouteId
        if (!pinned.isNullOrBlank() && pinned != "PIVOT") {
            return enabled.filter { it.id == pinned } + enabled.filter { it.id != pinned }
        }
        val activeId = activeFirst?.activeRouteId
        return if (!activeId.isNullOrBlank() && activeId != "PIVOT") {
            enabled.filter { it.id == activeId } + enabled.filter { it.id != activeId }
        } else enabled
    }

    fun orderedA8Routes(config: RingConfig, activeFirst: ResolvedRoute?): List<TransportRoute> {
        val enabled = config.a8Routes.filter { it.enabled }.sortedBy { it.priority }
        val pinned = config.pinnedA8RouteId
        if (!pinned.isNullOrBlank() && pinned != "PIVOT") {
            return enabled.filter { it.id == pinned } + enabled.filter { it.id != pinned }
        }
        val activeId = activeFirst?.activeRouteId
        return if (!activeId.isNullOrBlank() && activeId != "PIVOT") {
            enabled.filter { it.id == activeId } + enabled.filter { it.id != activeId }
        } else enabled
    }

    private fun normalizeOverrideUrl(override: String, defaultPath: String, ensureTrailingSlash: Boolean = false): String? {
        val trimmed = override.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
        val clean = withScheme.trimEnd('/')
        return when {
            ensureTrailingSlash -> "$clean/"
            defaultPath.isEmpty() || clean.endsWith(defaultPath) -> clean
            else -> {
                // If user provided a bare origin (no path beyond host), append defaultPath
                val afterScheme = clean.substringAfter("://", "")
                if (!afterScheme.contains('/')) "$clean$defaultPath" else clean
            }
        }
    }

    fun tunnelHubUrl(route: TransportRoute, config: RingConfig): String {
        if (route.isHttpsBase) {
            normalizeOverrideUrl(config.pcTunnelHubUrlOverride, "/mcp")?.let { return it }
        }
        return route.buildUrl(config.pcTunnelHubPort, "/mcp", "/mcp")
    }

    fun omarchyMcpUrl(route: TransportRoute, config: RingConfig): String {
        if (route.isHttpsBase) {
            normalizeOverrideUrl(config.pcOmarchyMcpUrlOverride, "/mcp")?.let { return it }
        }
        return route.buildUrl(config.pcOmarchyPort, "/mcp", "/omarchy/mcp")
    }

    fun webPtyUrl(route: TransportRoute, config: RingConfig): String {
        if (route.isHttpsBase) {
            normalizeOverrideUrl(config.pcWebPtyUrlOverride, "", ensureTrailingSlash = true)?.let { return it }
            return "${route.host.trimEnd('/')}/pty/"
        }
        return "http://${route.host}:${config.pcWebPtyPort}/"
    }

    fun pcBridgeUrl(route: TransportRoute, config: RingConfig): String {
        if (route.isHttpsBase) {
            normalizeOverrideUrl(config.pcBridgeUrlOverride, "", ensureTrailingSlash = true)?.let { return it }
            return "${route.host.trimEnd('/')}/bridge/"
        }
        return "http://${route.host}:${config.pcBridgePort}/"
    }

    fun a8McpUrl(route: TransportRoute, config: RingConfig): String {
        if (route.isHttpsBase) {
            normalizeOverrideUrl(config.a8McpUrlOverride, "/mcp")?.let { return it }
        }
        return route.buildUrl(config.a8McpPort, "/mcp", "/mcp")
    }
}
