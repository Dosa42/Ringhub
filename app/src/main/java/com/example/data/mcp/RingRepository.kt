package com.example.data.mcp

import android.os.SystemClock
import com.example.data.model.A8HealthSnapshot
import com.example.data.model.McpCallResult
import com.example.data.model.McpToolSchema
import com.example.data.model.NgrokTunnelInfo
import com.example.data.model.PcHealthSnapshot
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.ServiceStatusItem
import com.example.data.model.ShellOutput
import com.example.data.network.TransportRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * High-level repository exposing all RingHub MCP servers (`tunnel-hub`, `omarchy`, `a8-mcp`)
 * with seamless failover across backup routes AND indirect cross-node pivot (`A8.pc`, `PC.tunnel_a8`).
 */
class RingRepository(
    val mcpClient: McpClient,
    val router: TransportRouter
) {
    suspend fun callTunnelHub(
        config: RingConfig,
        activePc: ResolvedRoute?,
        toolName: String,
        arguments: JSONObject = JSONObject()
    ): McpCallResult {
        val routes = router.orderedPcRoutes(config, activePc)
        var lastError: McpCallResult? = null
        for (r in routes) {
            val url = router.tunnelHubUrl(r, config)
            val res = mcpClient.callTool(url, toolName, arguments, routeLabel = r.kind.label)
            if (res.success) return res
            lastError = res
        }
        return lastError ?: McpCallResult(
            success = false,
            textContent = "No reachable PC routes for tunnel-hub",
            rawJson = "",
            error = "PC Offline"
        )
    }

    suspend fun callOmarchy(
        config: RingConfig,
        activePc: ResolvedRoute?,
        toolName: String,
        arguments: JSONObject = JSONObject()
    ): McpCallResult {
        val routes = router.orderedPcRoutes(config, activePc)
        var lastError: McpCallResult? = null
        for (r in routes) {
            val url = router.omarchyMcpUrl(r, config)
            val res = mcpClient.callTool(url, toolName, arguments, routeLabel = r.kind.label)
            if (res.success) return res
            lastError = res
        }
        return lastError ?: McpCallResult(
            success = false,
            textContent = "No reachable PC routes for omarchy-mcp",
            rawJson = "",
            error = "PC Offline"
        )
    }

    suspend fun callA8Mcp(
        config: RingConfig,
        activeA8: ResolvedRoute?,
        toolName: String,
        arguments: JSONObject = JSONObject()
    ): McpCallResult {
        val routes = router.orderedA8Routes(config, activeA8)
        var lastError: McpCallResult? = null
        for (r in routes) {
            val url = router.a8McpUrl(r, config)
            val res = mcpClient.callTool(url, toolName, arguments, routeLabel = r.kind.label)
            if (res.success) return res
            lastError = res
        }
        return lastError ?: McpCallResult(
            success = false,
            textContent = "No reachable A8 routes for a8-mcp",
            rawJson = "",
            error = "A8 Offline"
        )
    }

    internal fun parseA8Exit(rawText: String): Pair<Boolean, String> {
        val trimmed = rawText.trimEnd()
        val lines = trimmed.lines()
        val last = lines.lastOrNull()?.trim().orEmpty()
        val match = Regex("""^\[exit\s+(-?\d+)]$""").find(last)
        return if (match != null) {
            val code = match.groupValues[1].toIntOrNull() ?: 1
            val body = lines.dropLast(1).joinToString("\n").trimEnd()
            (code == 0) to body
        } else {
            true to rawText
        }
    }

    /**
     * Runs an unrestricted shell command on PC (`omarchy`).
     * Auto-fails over through PC backup routes via `tunnel_pc_sh` and pivots via A8's `pc` tool if direct PC fails.
     */
    suspend fun runPcShell(
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?,
        command: String,
        forcePivotViaA8: Boolean = false
    ): ShellOutput {
        val start = SystemClock.elapsedRealtime()
        if (!forcePivotViaA8) {
            val direct = callTunnelHub(
                config,
                activePc,
                "tunnel_pc_sh",
                JSONObject().put("command", command)
            )
            if (direct.success) {
                return ShellOutput(
                    success = true,
                    output = direct.textContent,
                    routeUsed = "PC ${direct.routeUsed}",
                    elapsedMs = direct.elapsedMs,
                    base64Image = direct.base64Image
                )
            }
            if (!config.enablePivotBackup && !forcePivotViaA8) {
                return ShellOutput(
                    success = false,
                    output = direct.textContent,
                    routeUsed = "PC ${direct.routeUsed}",
                    elapsedMs = direct.elapsedMs
                )
            }
        }
        // Indirect Pivot: A8 -> PC
        val pivot = callA8Mcp(
            config,
            activeA8,
            "pc",
            JSONObject().put("command", command)
        )
        val (exitOk, cleanText) = if (pivot.success) parseA8Exit(pivot.textContent) else (false to pivot.textContent)
        return ShellOutput(
            success = pivot.success && exitOk,
            output = cleanText,
            routeUsed = "Pivot via A8 (${pivot.routeUsed})",
            elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        )
    }

    /**
     * Runs an unrestricted `/bin/sh -c` command as root on Galaxy A8 (`jackpotlte`).
     * Auto-fails over through A8 backup routes and pivots via PC's `tunnel_a8` if direct A8 fails.
     */
    suspend fun runA8Shell(
        config: RingConfig,
        activeA8: ResolvedRoute?,
        activePc: ResolvedRoute?,
        command: String,
        forcePivotViaPc: Boolean = false
    ): ShellOutput {
        val start = SystemClock.elapsedRealtime()
        if (!forcePivotViaPc) {
            val direct = callA8Mcp(
                config,
                activeA8,
                "sh",
                JSONObject().put("command", command)
            )
            if (direct.success) {
                val (exitOk, cleanText) = parseA8Exit(direct.textContent)
                return ShellOutput(
                    success = exitOk,
                    output = cleanText,
                    routeUsed = "A8 ${direct.routeUsed}",
                    elapsedMs = direct.elapsedMs
                )
            }
            if (!config.enablePivotBackup) {
                return ShellOutput(
                    success = false,
                    output = direct.textContent,
                    routeUsed = "A8 ${direct.routeUsed}",
                    elapsedMs = direct.elapsedMs
                )
            }
        }
        // Indirect Pivot: PC -> A8
        val pivot = callTunnelHub(
            config,
            activePc,
            "tunnel_a8",
            JSONObject()
                .put("action", "sh")
                .put("command", command)
        )
        val rawPivot = runCatching {
            val o = JSONObject(pivot.textContent)
            o.optJSONObject("result")?.optString("output", pivot.textContent) ?: pivot.textContent
        }.getOrDefault(pivot.textContent)
        val (exitOk, cleanPivot) = parseA8Exit(rawPivot)
        return ShellOutput(
            success = pivot.success && exitOk,
            output = cleanPivot,
            routeUsed = "Pivot via PC (${pivot.routeUsed})",
            elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        )
    }

    suspend fun fetchPcHealth(config: RingConfig, activePc: ResolvedRoute?, activeA8: ResolvedRoute?): PcHealthSnapshot =
        withContext(Dispatchers.IO) {
            val snapRes = callTunnelHub(config, activePc, "tunnel_snapshot", JSONObject())
            if (!snapRes.success) {
                // Check Web PTY / pcBridge health directly
                val activeRoute = router.orderedPcRoutes(config, activePc).firstOrNull()
                val ptyOk = activeRoute?.let { router.probeHttp(router.webPtyUrl(it, config) + "healthz").first } ?: false
                return@withContext PcHealthSnapshot(
                    reachable = activePc?.isOnline == true,
                    webPtyHealthy = ptyOk,
                    lastUpdatedMs = System.currentTimeMillis(),
                    error = snapRes.error ?: snapRes.textContent
                )
            }

            val raw = snapRes.textContent
            val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

            val services = parseServices(obj.opt("services"))
            val (ngrokPublicUrl, ngrokTunnels) = parseNgrok(obj.optJSONObject("ngrok"))
            val adbObj = obj.optJSONObject("adb")
            val adbRaw = adbObj?.toString().orEmpty()
            val adbConnected = adbObj?.optBoolean("tailscale_connected", false) == true ||
                adbObj?.optBoolean("connected", false) == true ||
                adbRaw.contains(config.s23TailscaleIp)

            val mcpObj = obj.optJSONObject("mcp")
            val omObj = mcpObj?.optJSONObject("omarchy")
            val thObj = mcpObj?.optJSONObject("tunnel_hub_mcp") ?: mcpObj?.optJSONObject("tunnel_hub")
            val omarchyStatus = omObj?.optString("phase")?.ifBlank { if (omObj.optBoolean("serving")) "listening" else "stopped" }
                ?: "online"
            val omarchyToolsCount = omObj?.optInt("tools", 19) ?: 19
            val hubToolsCount = thObj?.optInt("tools", 17) ?: 17

            val tsObj = obj.optJSONObject("tailscale")
            val tsIps = tsObj?.optJSONArray("ips")
            val tsIp = (if (tsIps != null && tsIps.length() > 0) tsIps.optString(0) else tsObj?.optString("ip").orEmpty())
                .ifBlank { config.pcTailscaleIp }
            val tsState = tsObj?.optString("state")?.ifBlank { tsObj.optString("backend_state") }.orEmpty()

            val sshHosts = mutableListOf<String>()
            val hostsArr = obj.optJSONArray("ssh_hosts")
            if (hostsArr != null) {
                for (i in 0 until hostsArr.length()) {
                    val h = hostsArr.opt(i)
                    val label = if (h is JSONObject) {
                        h.optString("alias").ifBlank { h.optString("hostname", h.optString("name", h.optString("host"))) }
                    } else h.toString()
                    if (label.isNotBlank()) sshHosts += label
                }
            }

            val activeRoute = router.orderedPcRoutes(config, activePc).firstOrNull()
            val ptyHealthy = activeRoute?.let {
                val base = router.webPtyUrl(it, config).trimEnd('/')
                router.probeHttp("$base/healthz").first
            } ?: false
            val bridgeHealthy = activeRoute?.let {
                router.probeHttp(router.pcBridgeUrl(it, config)).first
            } ?: false

            // Grab compact CPU/RAM/disk summary via omarchy_system_status (best-effort)
            val sysSummary = runCatching {
                val s = callOmarchy(config, activePc, "omarchy_system_status", JSONObject())
                if (s.success) s.textContent.take(320) else ""
            }.getOrDefault("")

            PcHealthSnapshot(
                reachable = true,
                services = services,
                ngrokPublicUrl = ngrokPublicUrl.ifBlank { config.pcNgrokUrl },
                ngrokTunnels = ngrokTunnels,
                omarchyMcpStatus = omarchyStatus,
                omarchyMcpToolsCount = omarchyToolsCount,
                tunnelHubToolsCount = hubToolsCount,
                adbDevicesRaw = adbRaw,
                adbS23Connected = adbConnected,
                webPtyHealthy = ptyHealthy,
                pcBridgeHealthy = bridgeHealthy,
                tailscaleIp = tsIp,
                tailscaleStatus = tsState,
                cpuMemDiskSummary = sysSummary,
                sshHosts = sshHosts,
                rawSnapshotJson = raw,
                lastUpdatedMs = System.currentTimeMillis()
            )
        }

    suspend fun fetchA8Health(
        config: RingConfig,
        activeA8: ResolvedRoute?,
        activePc: ResolvedRoute?
    ): A8HealthSnapshot = withContext(Dispatchers.IO) {
        val probeScript = """
            echo "===RING==="
            cat /run/a8-ring.json 2>/dev/null || echo "{}"
            echo "===NGROK==="
            (wget -qO- http://127.0.0.1:4040/api/tunnels 2>/dev/null || curl -s http://127.0.0.1:4040/api/tunnels 2>/dev/null || echo "{}")
            echo "===SYS==="
            echo "UPTIME=$(uptime 2>/dev/null)"
            echo "DISK=$(df -h / | tail -n 1 2>/dev/null)"
            echo "BAT=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null || echo '?')% $(cat /sys/class/power_supply/battery/status 2>/dev/null || echo '')"
            echo "TEMP=$(awk '{printf "%.1fC", $1/1000}' /sys/class/thermal/thermal_zone0/temp 2>/dev/null || echo '?')"
            echo "TS_IP=$(ip -4 addr show tailscale0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -n1)"
            echo "WLAN_IP=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -n1)"
            echo "USB_IP=$(ip -4 addr show usb0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -n1)"
            echo "===PS==="
            ps 2>/dev/null | grep -E 'a8-mcp|a8-ring|a8-tailscale|ngrok|tailscaled|dropbear' | grep -v grep || true
        """.trimIndent()

        val res = runA8Shell(config, activeA8, activePc, probeScript)
        if (!res.success) {
            return@withContext A8HealthSnapshot(
                reachable = false,
                lastUpdatedMs = System.currentTimeMillis(),
                error = res.output
            )
        }

        val text = res.output
        val ringRaw = sectionBetween(text, "===RING===", "===NGROK===").trim()
        val ngrokRaw = sectionBetween(text, "===NGROK===", "===SYS===").trim()
        val sysRaw = sectionBetween(text, "===SYS===", "===PS===").trim()
        val psRaw = text.substringAfter("===PS===", "").trim()

        val ringObj = runCatching { JSONObject(ringRaw) }.getOrElse { JSONObject() }
        val sysMap = mutableMapOf<String, String>()
        sysRaw.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) sysMap[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }

        var dynamicNgrok = ringObj.optString("ngrok_url").ifBlank { ringObj.optString("a8_mcp_url") }
        if (dynamicNgrok.isBlank()) {
            runCatching {
                val nObj = JSONObject(ngrokRaw)
                val tunnels = nObj.optJSONArray("tunnels")
                if (tunnels != null && tunnels.length() > 0) {
                    dynamicNgrok = tunnels.getJSONObject(0).optString("public_url", "")
                }
            }
        }

        val adbDevices = ringObj.opt("adb_devices")?.toString().orEmpty()
        val adbConnected = Regex("""(?:${Regex.escape(config.s23TailscaleIp)}:5555|:5555)\s+device\b""")
            .containsMatchIn(adbDevices) &&
            !adbDevices.contains("offline") && !adbDevices.contains("unauthorized")

        val daemons = listOf("a8-mcp", "a8-ring", "a8-tailscale", "ngrok", "tailscaled").map { d ->
            val running = psRaw.contains(d, ignoreCase = true)
            ServiceStatusItem(name = d, state = if (running) "running" else "stopped")
        }

        A8HealthSnapshot(
            reachable = true,
            viaPivot = res.routeUsed.contains("Pivot", ignoreCase = true),
            tailscaleIp = sysMap["TS_IP"].orEmpty().ifBlank { ringObj.optString("tailscale_ip", config.a8TailscaleIp) },
            wlanIp = sysMap["WLAN_IP"].orEmpty().ifBlank { ringObj.optString("wlan_ip", config.a8LanIp) },
            usbIp = sysMap["USB_IP"].orEmpty().ifBlank { ringObj.optString("usb_ip", config.a8UsbIp) },
            dynamicNgrokUrl = dynamicNgrok.ifBlank { config.a8NgrokUrl },
            pcAddr = ringObj.optString("pc_addr", config.pcTailscaleIp),
            adbDevices = adbDevices,
            adbS23Connected = adbConnected,
            daemons = daemons,
            batterySummary = sysMap["BAT"].orEmpty(),
            tempSummary = sysMap["TEMP"].orEmpty(),
            uptimeSummary = sysMap["UPTIME"].orEmpty(),
            diskSummary = sysMap["DISK"].orEmpty(),
            rawRingJson = ringRaw,
            lastUpdatedMs = System.currentTimeMillis()
        )
    }

    suspend fun verifyTriangle(
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): ShellOutput = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val start = SystemClock.elapsedRealtime()
        sb.appendLine("╔══ 3-NODE RING TRIANGLE VERIFICATION ══╗")

        // 1. S23 -> PC
        val s23Pc = callTunnelHub(config, activePc, "tunnel_adb", JSONObject().put("action", "status"))
        sb.appendLine("1. S23 → PC (tunnel-hub) : ${if (s23Pc.success) "OK [${s23Pc.routeUsed}, ${s23Pc.elapsedMs}ms]" else "FAIL (${s23Pc.error})"}")

        // 2. S23 -> A8
        val s23A8 = callA8Mcp(config, activeA8, "sh", JSONObject().put("command", "echo RING_OK && uname -r"))
        sb.appendLine("2. S23 → A8 (a8-mcp)     : ${if (s23A8.success) "OK [${s23A8.routeUsed}, ${s23A8.elapsedMs}ms] ${s23A8.textContent.replace("\n", " ")}" else "FAIL (${s23A8.error})"}")

        // 3. PC -> A8
        val pcA8 = callTunnelHub(config, activePc, "tunnel_a8", JSONObject().put("action", "sh").put("command", "echo PC_TO_A8_OK"))
        sb.appendLine("3. PC  → A8 (tunnel_a8)  : ${if (pcA8.success) "OK (${pcA8.elapsedMs}ms)" else "FAIL (${pcA8.error})"}")

        // 4. A8 -> PC
        val a8Pc = callA8Mcp(config, activeA8, "pc", JSONObject().put("command", "hostname && echo A8_TO_PC_OK"))
        sb.appendLine("4. A8  → PC (a8-mcp pc)  : ${if (a8Pc.success) "OK (${a8Pc.elapsedMs}ms) ${a8Pc.textContent.replace("\n", " ")}" else "FAIL (${a8Pc.error})"}")

        // 5. PC -> S23 (ADB)
        val pcS23Ok = s23Pc.textContent.contains(config.s23TailscaleIp) || (s23Pc.textContent.contains(":5555") && !s23Pc.textContent.contains("offline"))
        sb.appendLine("5. PC  → S23 (ADB)       : ${if (pcS23Ok) "CONNECTED" else "NOT CONNECTED"}")
        if (s23Pc.textContent.isNotBlank()) sb.appendLine("   ${s23Pc.textContent.trim().replace("\n", "\n   ")}")

        // 6. A8 -> S23 (ADB)
        val a8Adb = runA8Shell(config, activeA8, activePc, "cat /run/a8-ring.json 2>/dev/null || adb devices -l 2>&1")
        val a8S23Ok = a8Adb.output.contains(config.s23TailscaleIp) || (a8Adb.output.contains(":5555") && !a8Adb.output.contains("offline"))
        sb.appendLine("6. A8  → S23 (ADB)       : ${if (a8S23Ok) "CONNECTED" else "CHECK STATUS"}")
        sb.appendLine("╚══════════════════════════════════════╝")

        val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        ShellOutput(
            success = s23Pc.success || s23A8.success,
            output = sb.toString(),
            routeUsed = "Triangle Probe",
            elapsedMs = elapsed
        )
    }

    suspend fun listToolsForServer(url: String): Result<List<McpToolSchema>> =
        mcpClient.listTools(url)

    private fun parseServices(raw: Any?): List<ServiceStatusItem> {
        val list = mutableListOf<ServiceStatusItem>()
        when (raw) {
            is JSONObject -> raw.keys().forEach { key ->
                val v = raw.opt(key)
                when (v) {
                    is JSONObject -> list += ServiceStatusItem(
                        name = key,
                        state = v.optString("active_state", v.optString("state", v.optString("status", "unknown"))),
                        detail = v.optString("sub_state", v.optString("detail", ""))
                    )
                    else -> list += ServiceStatusItem(name = key, state = v?.toString() ?: "unknown")
                }
            }
            is JSONArray -> for (i in 0 until raw.length()) {
                val item = raw.optJSONObject(i) ?: continue
                list += ServiceStatusItem(
                    name = item.optString("id").ifBlank { item.optString("name", item.optString("service", "svc-$i")) },
                    state = item.optString("state", item.optString("status", "unknown")),
                    detail = item.optString("unit", item.optString("detail", ""))
                )
            }
        }
        return list.sortedBy { it.name }
    }

    private fun parseNgrok(obj: JSONObject?): Pair<String, List<NgrokTunnelInfo>> {
        if (obj == null) return "" to emptyList()
        var publicUrl = obj.optString("public_url", obj.optString("url", ""))
        val tunnels = mutableListOf<NgrokTunnelInfo>()
        val arr = obj.optJSONArray("tunnels")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val url = t.optString("public_url", "")
                if (publicUrl.isBlank() && url.isNotBlank()) publicUrl = url
                val cfg = t.optJSONObject("config")
                tunnels += NgrokTunnelInfo(
                    name = t.optString("name", "tunnel-$i"),
                    publicUrl = url,
                    addr = cfg?.optString("addr", t.optString("addr", "")) ?: "",
                    proto = t.optString("proto", "https")
                )
            }
        }
        return publicUrl to tunnels
    }

    private fun sectionBetween(src: String, startTag: String, endTag: String): String {
        val sIdx = src.indexOf(startTag)
        if (sIdx < 0) return ""
        val after = src.substring(sIdx + startTag.length)
        val eIdx = after.indexOf(endTag)
        return if (eIdx >= 0) after.substring(0, eIdx) else after
    }
}
