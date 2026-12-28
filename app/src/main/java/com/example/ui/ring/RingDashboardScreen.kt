package com.example.ui.ring

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.NodeId
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.RouteKind
import com.example.data.model.ServiceStatusItem
import com.example.state.RingDashboardState
import com.example.ui.components.KeyValueMonoRow
import com.example.ui.components.RingPanel
import com.example.ui.components.RingTriangleCard
import com.example.ui.components.StatusDot
import com.example.ui.components.TransportBadge
import com.example.ui.components.formatTimestampAgo
import com.example.ui.components.routeColor
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont

@Composable
fun RingDashboardScreen(
    state: RingDashboardState,
    config: RingConfig,
    onRefresh: () -> Unit,
    onOverrideRoute: (NodeId, String?) -> Unit,
    onReconnectAdb: () -> Unit,
    onReconcileA8: () -> Unit,
    onControlPcService: (String, String) -> Unit,
    onTailscaleServe: (String) -> Unit,
    onControlNgrok: (Boolean) -> Unit,
    onControlA8Daemon: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var routeDialogNode by remember { mutableStateOf<NodeId?>(null) }

    val onlineCount = 1 +
        (if (state.pcRoute.isOnline) 1 else 0) +
        (if (state.a8Route.isOnline) 1 else 0)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RingHub",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "$onlineCount/3 NODES ACTIVE • ${formatTimestampAgo(state.lastProbeAtMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (onlineCount == 3) EmeraldOnline else AmberPivot
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("ring_refresh_button")
                ) {
                    if (state.isProbing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = EmeraldOnline
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Re-probe ring",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Interactive 3-Node Triangle Diagram
        item {
            RingTriangleCard(
                pcRoute = state.pcRoute,
                a8Route = state.a8Route,
                pcToA8Online = state.pcHealth.reachable && state.a8Health.reachable,
                s23AdbFromPc = state.pcHealth.adbS23Connected,
                s23AdbFromA8 = state.a8Health.adbS23Connected,
                onSelectNodeRoute = { node -> routeDialogNode = node }
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Tap PC or Galaxy A8 on the triangle to pin a transport or revert to Auto Failover.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // Quick Ring Actions Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onReconnectAdb,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_reconnect_s23_adb"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = EmeraldOnline
                    ),
                    border = BorderStroke(1.dp, EmeraldOnline.copy(alpha = 0.5f))
                ) {
                    Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reconnect ADB", style = MaterialTheme.typography.labelLarge)
                }
                FilledTonalButton(
                    onClick = onReconcileA8,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_reconcile_a8_ring"),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = CyanLink
                    )
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reconcile A8", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // 1. S23 Ultra Local Node Card
        item {
            RingPanel(borderColor = CyanLink.copy(alpha = 0.4f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Smartphone, contentDescription = null, tint = CyanLink, modifier = Modifier.size(20.dp))
                        Text("S23 Ultra (Local)", style = MaterialTheme.typography.titleMedium)
                    }
                    TransportBadge(RouteKind.LAN, isPinned = false)
                }
                KeyValueMonoRow("Device", "${state.s23Info.model} • ${state.s23Info.androidVersion}")
                KeyValueMonoRow("Transports", state.s23Info.activeTransports.joinToString(", "))
                KeyValueMonoRow(
                    "Tailscale IP",
                    state.s23Info.detectedTailscaleIp.ifBlank { config.s23TailscaleIp },
                    valueColor = EmeraldOnline
                )
                if (state.s23Info.detectedLanIp.isNotBlank()) {
                    KeyValueMonoRow("Wi-Fi / LAN", state.s23Info.detectedLanIp, valueColor = CyanLink)
                }
                if (state.s23Info.interfaces.isNotEmpty()) {
                    KeyValueMonoRow(
                        "Interfaces",
                        state.s23Info.interfaces.joinToString("\n") { "${it.first}: ${it.second}" }
                    )
                }
                KeyValueMonoRow(
                    "ADB (from PC)",
                    if (state.pcHealth.adbS23Connected) "CONNECTED :${config.s23AdbPort}" else "DISCONNECTED / UNKNOWN",
                    valueColor = if (state.pcHealth.adbS23Connected) EmeraldOnline else AmberPivot
                )
                KeyValueMonoRow(
                    "ADB (from A8)",
                    if (state.a8Health.adbS23Connected) "CONNECTED :${config.s23AdbPort}" else "DISCONNECTED / UNKNOWN",
                    valueColor = if (state.a8Health.adbS23Connected) EmeraldOnline else AmberPivot
                )
            }
        }

        // 2. PC (omarchy) Node Card
        item {
            val pcAccent = routeColor(state.pcRoute.activeKind)
            RingPanel(borderColor = pcAccent.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Computer, contentDescription = null, tint = pcAccent, modifier = Modifier.size(20.dp))
                        Column {
                            Text("omarchy (PC)", style = MaterialTheme.typography.titleMedium)
                            Text("Arch Linux x86_64", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    TransportBadge(
                        kind = state.pcRoute.activeKind,
                        latencyMs = state.pcRoute.latencyMs,
                        isPinned = state.pcRoute.isPinned,
                        modifier = Modifier.clickable { routeDialogNode = NodeId.PC }
                    )
                }

                if (state.pcHealth.error != null && !state.pcHealth.reachable) {
                    Text(
                        text = state.pcHealth.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonOffline
                    )
                }

                KeyValueMonoRow("Active Route", state.pcRoute.baseHostOrUrl ?: "Offline", valueColor = pcAccent)
                KeyValueMonoRow("Tunnel-Hub MCP", ":${config.pcTunnelHubPort} (${state.pcHealth.tunnelHubToolsCount} tools)")
                KeyValueMonoRow(
                    "Omarchy MCP",
                    ":${config.pcOmarchyPort} • ${state.pcHealth.omarchyMcpStatus} (${state.pcHealth.omarchyMcpToolsCount} tools)"
                )
                KeyValueMonoRow(
                    "Web PTY (:7681)",
                    if (state.pcHealth.webPtyHealthy) "HEALTHY" else "CHECK / OFFLINE",
                    valueColor = if (state.pcHealth.webPtyHealthy) EmeraldOnline else AmberPivot
                )
                KeyValueMonoRow(
                    "PC Bridge (:8799)",
                    if (state.pcHealth.pcBridgeHealthy) "ONLINE" else "ON-DEMAND / OFF",
                    valueColor = if (state.pcHealth.pcBridgeHealthy) EmeraldOnline else MaterialTheme.colorScheme.onSurfaceVariant
                )
                KeyValueMonoRow(
                    "ngrok Gateway",
                    state.pcHealth.ngrokPublicUrl.ifBlank { config.pcNgrokUrl },
                    valueColor = AmberPivot
                )

                if (state.pcHealth.cpuMemDiskSummary.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(8.dp)
                    ) {
                        Text(
                            text = state.pcHealth.cpuMemDiskSummary,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Active ngrok tunnels list
                if (state.pcHealth.ngrokTunnels.isNotEmpty()) {
                    Text("ACTIVE NGROK TUNNELS", style = MaterialTheme.typography.labelSmall, color = AmberPivot)
                    state.pcHealth.ngrokTunnels.forEach { t ->
                        KeyValueMonoRow(t.name, "${t.publicUrl} → ${t.addr}", valueColor = AmberPivot)
                    }
                }

                // Systemd services controls
                val servicesToShow = if (state.pcHealth.services.isNotEmpty()) {
                    state.pcHealth.services
                } else {
                    listOf(
                        ServiceStatusItem("web-pty-terminal", "unknown"),
                        ServiceStatusItem("sshd", "unknown"),
                        ServiceStatusItem("tailscaled", "unknown")
                    )
                }

                Text("SYSTEMD SERVICES", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                servicesToShow.forEach { svc ->
                    ServiceControlRow(
                        name = svc.name,
                        state = svc.state,
                        isActive = svc.isActive,
                        onStart = { onControlPcService(svc.name, "start") },
                        onRestart = { onControlPcService(svc.name, "restart") },
                        onStop = { onControlPcService(svc.name, "stop") }
                    )
                }

                // Quick Gateway Buttons (ngrok + Tailscale Serve/Funnel)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { onControlNgrok(true) }) {
                        Text("Start ngrok", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = { onControlNgrok(false) }) {
                        Text("Stop ngrok", style = MaterialTheme.typography.labelMedium, color = CrimsonOffline)
                    }
                    OutlinedButton(onClick = { onTailscaleServe("serve") }) {
                        Text("TS Serve", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = { onTailscaleServe("funnel") }) {
                        Text("TS Funnel", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = { onTailscaleServe("off") }) {
                        Text("TS Off", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // 3. Galaxy A8 Edge Node Card
        item {
            val a8Accent = routeColor(state.a8Route.activeKind)
            RingPanel(borderColor = a8Accent.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = a8Accent, modifier = Modifier.size(20.dp))
                        Column {
                            Text("Galaxy A8 (jackpotlte)", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Alpine Linux 3.25.1 aarch64" + if (state.a8Health.viaPivot) " • VIA PIVOT" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.a8Health.viaPivot) AmberPivot else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TransportBadge(
                        kind = state.a8Route.activeKind,
                        latencyMs = state.a8Route.latencyMs,
                        isPinned = state.a8Route.isPinned,
                        modifier = Modifier.clickable { routeDialogNode = NodeId.A8 }
                    )
                }

                if (state.a8Health.error != null && !state.a8Health.reachable) {
                    Text(state.a8Health.error, style = MaterialTheme.typography.bodySmall, color = CrimsonOffline)
                }

                KeyValueMonoRow("Tailscale", state.a8Health.tailscaleIp.ifBlank { config.a8TailscaleIp }, valueColor = EmeraldOnline)
                KeyValueMonoRow("WLAN Wi-Fi", state.a8Health.wlanIp.ifBlank { config.a8LanIp }, valueColor = CyanLink)
                KeyValueMonoRow("USB CDC-ECM", state.a8Health.usbIp.ifBlank { config.a8UsbIp })
                KeyValueMonoRow(
                    "Live ngrok URL",
                    state.a8Health.dynamicNgrokUrl.ifBlank { config.a8NgrokUrl },
                    valueColor = AmberPivot
                )
                KeyValueMonoRow("pc_addr", state.a8Health.pcAddr.ifBlank { config.pcTailscaleIp })
                if (state.a8Health.batterySummary.isNotBlank()) {
                    KeyValueMonoRow("Battery", state.a8Health.batterySummary, valueColor = EmeraldOnline)
                }
                if (state.a8Health.tempSummary.isNotBlank()) {
                    KeyValueMonoRow("Thermal", state.a8Health.tempSummary)
                }
                if (state.a8Health.uptimeSummary.isNotBlank()) {
                    KeyValueMonoRow("Uptime", state.a8Health.uptimeSummary)
                }
                if (state.a8Health.diskSummary.isNotBlank()) {
                    KeyValueMonoRow("Disk (/)", state.a8Health.diskSummary)
                }

                if (state.a8Health.daemons.isNotEmpty()) {
                    Text("A8 DAEMONS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.a8Health.daemons.forEach { d ->
                        ServiceControlRow(
                            name = d.name,
                            state = d.state,
                            isActive = d.isActive,
                            onStart = { onControlA8Daemon(d.name, "start") },
                            onRestart = { onControlA8Daemon(d.name, "restart") },
                            onStop = { onControlA8Daemon(d.name, "stop") }
                        )
                    }
                }
            }
        }
    }

    routeDialogNode?.let { node ->
        val resolved = if (node == NodeId.PC) state.pcRoute else state.a8Route
        val routes = if (node == NodeId.PC) config.pcRoutes else config.a8Routes
        val pinned = if (node == NodeId.PC) config.pinnedPcRouteId else config.pinnedA8RouteId
        RouteOverrideDialog(
            node = node,
            resolved = resolved,
            configuredRoutes = routes.map { it.id to "${it.kind.label} (${it.host})" },
            currentPinned = pinned,
            onDismiss = { routeDialogNode = null },
            onSelect = { id ->
                onOverrideRoute(node, id)
                routeDialogNode = null
            }
        )
    }
}

@Composable
private fun ServiceControlRow(
    name: String,
    state: String,
    isActive: Boolean,
    onStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit
) {
    val dotColor = if (isActive) EmeraldOnline else if (state == "unknown") AmberPivot else CrimsonOffline
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            StatusDot(dotColor, size = 7.dp)
            Column {
                Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(state.uppercase(), style = MaterialTheme.typography.labelSmall, color = dotColor)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onStart) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Start $name", tint = EmeraldOnline, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onRestart) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = "Restart $name", tint = AmberPivot, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onStop) {
                Icon(Icons.Rounded.Stop, contentDescription = "Stop $name", tint = CrimsonOffline, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun RouteOverrideDialog(
    node: NodeId,
    resolved: ResolvedRoute,
    configuredRoutes: List<Pair<String, String>>,
    currentPinned: String?,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("${node.displayName} Route Override", style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RouteChoiceRow(
                    label = "Auto Failover (Priority Order)",
                    sub = "Currently: ${resolved.activeKind.label}",
                    selected = currentPinned == null,
                    onClick = { onSelect(null) }
                )
                configuredRoutes.forEach { (id, label) ->
                    val probe = resolved.allProbes.firstOrNull { it.routeId == id }
                    val sub = when {
                        probe == null -> "Not probed yet"
                        probe.reachable -> "Reachable • ${probe.latencyMs}ms"
                        else -> "Offline • ${probe.detail.take(40)}"
                    }
                    RouteChoiceRow(
                        label = label,
                        sub = sub,
                        selected = currentPinned == id,
                        onClick = { onSelect(id) }
                    )
                }
                RouteChoiceRow(
                    label = if (node == NodeId.PC) "Indirect Pivot via Galaxy A8" else "Indirect Pivot via omarchy PC",
                    sub = if (node == NodeId.PC) "Routes calls through a8-mcp pc" else "Routes calls through tunnel_a8",
                    selected = currentPinned == "PIVOT",
                    onClick = { onSelect("PIVOT") }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun RouteChoiceRow(
    label: String,
    sub: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val accent = if (selected) EmeraldOnline else MaterialTheme.colorScheme.outline
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) EmeraldOnline.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, accent)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected", tint = EmeraldOnline, modifier = Modifier.size(18.dp))
            }
        }
    }
}
