package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.NodeId
import com.example.data.model.ResolvedRoute
import com.example.data.model.RouteKind
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline

/**
 * Interactive 3-node triangle topology view (`S23 ↔ PC ↔ A8`) drawn with Compose Canvas,
 * technical hairline grid, glowing node vertices, live transport badges, and tap-to-override.
 */
@Composable
fun RingTriangleCard(
    pcRoute: ResolvedRoute,
    a8Route: ResolvedRoute,
    pcToA8Online: Boolean,
    s23AdbFromPc: Boolean,
    s23AdbFromA8: Boolean,
    onSelectNodeRoute: (NodeId) -> Unit,
    modifier: Modifier = Modifier
) {
    val pcEdgeColor = routeColor(pcRoute.activeKind)
    val a8EdgeColor = routeColor(a8Route.activeKind)
    val meshColor = when {
        pcToA8Online -> EmeraldOnline
        pcRoute.isOnline && a8Route.isOnline -> AmberPivot
        else -> CrimsonOffline
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(264.dp)
        ) {
            val w = maxWidth
            val h = maxHeight

            Canvas(modifier = Modifier.fillMaxSize()) {
                val width = size.width
                val height = size.height

                // Subtle precision grid background
                val step = 34.dp.toPx()
                val gridColor = Color(0xFF1A2430).copy(alpha = 0.45f)
                var x = step
                while (x < width) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, height), strokeWidth = 1f)
                    x += step
                }
                var y = step
                while (y < height) {
                    drawLine(gridColor, Offset(0f, y), Offset(width, y), strokeWidth = 1f)
                    y += step
                }

                // Triangle vertex coordinates
                val topPc = Offset(width * 0.50f, height * 0.22f)
                val botS23 = Offset(width * 0.20f, height * 0.74f)
                val botA8 = Offset(width * 0.80f, height * 0.74f)

                // Ambient glow halos behind vertices
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(pcEdgeColor.copy(alpha = 0.28f), Color.Transparent),
                        center = topPc,
                        radius = 74.dp.toPx()
                    ),
                    radius = 74.dp.toPx(),
                    center = topPc
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(CyanLink.copy(alpha = 0.24f), Color.Transparent),
                        center = botS23,
                        radius = 68.dp.toPx()
                    ),
                    radius = 68.dp.toPx(),
                    center = botS23
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(a8EdgeColor.copy(alpha = 0.28f), Color.Transparent),
                        center = botA8,
                        radius = 68.dp.toPx()
                    ),
                    radius = 68.dp.toPx(),
                    center = botA8
                )

                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)

                // Edge S23 <-> PC
                drawLine(
                    color = pcEdgeColor.copy(alpha = if (pcRoute.isOnline) 0.9f else 0.45f),
                    start = botS23,
                    end = topPc,
                    strokeWidth = if (pcRoute.isOnline) 3.5.dp.toPx() else 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = if (pcRoute.isPivot || !pcRoute.isOnline) dashEffect else null
                )

                // Edge PC <-> A8
                drawLine(
                    color = meshColor.copy(alpha = if (pcToA8Online) 0.85f else 0.45f),
                    start = topPc,
                    end = botA8,
                    strokeWidth = if (pcToA8Online) 3.dp.toPx() else 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = if (!pcToA8Online) dashEffect else null
                )

                // Edge S23 <-> A8
                drawLine(
                    color = a8EdgeColor.copy(alpha = if (a8Route.isOnline) 0.9f else 0.45f),
                    start = botS23,
                    end = botA8,
                    strokeWidth = if (a8Route.isOnline) 3.5.dp.toPx() else 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = if (a8Route.isPivot || !a8Route.isOnline) dashEffect else null
                )
            }

            // Vertex 1: PC (omarchy) — Top Center
            TriangleNodeBadge(
                icon = Icons.Rounded.Computer,
                title = "omarchy",
                subtitle = if (s23AdbFromPc) "PC • ADB ✓" else "PC • x86_64",
                accent = pcEdgeColor,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp)
                    .testTag("triangle_node_pc")
                    .clickable { onSelectNodeRoute(NodeId.PC) }
            )

            // Edge Label: S23 <-> PC (Left mid)
            EdgeRoutePill(
                kind = pcRoute.activeKind,
                latencyMs = pcRoute.latencyMs,
                isPinned = pcRoute.isPinned,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 10.dp, bottom = 10.dp)
                    .testTag("edge_pc_badge")
                    .clickable { onSelectNodeRoute(NodeId.PC) }
            )

            // Edge Label: PC <-> A8 (Right mid)
            EdgeRoutePill(
                kind = if (pcToA8Online) RouteKind.TAILSCALE else RouteKind.OFFLINE,
                labelOverride = if (pcToA8Online) "MESH OK" else "MESH ?",
                latencyMs = -1L,
                isPinned = false,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 10.dp, bottom = 10.dp)
                    .testTag("edge_mesh_badge")
            )

            // Vertex 2: S23 Ultra — Bottom Left
            TriangleNodeBadge(
                icon = Icons.Rounded.Smartphone,
                title = "S23 Ultra",
                subtitle = "LOCAL",
                accent = CyanLink,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 18.dp, bottom = 22.dp)
                    .testTag("triangle_node_s23")
            )

            // Edge Label: S23 <-> A8 (Bottom center)
            EdgeRoutePill(
                kind = a8Route.activeKind,
                latencyMs = a8Route.latencyMs,
                isPinned = a8Route.isPinned,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .testTag("edge_a8_badge")
                    .clickable { onSelectNodeRoute(NodeId.A8) }
            )

            // Vertex 3: Galaxy A8 — Bottom Right
            TriangleNodeBadge(
                icon = Icons.Rounded.Memory,
                title = "Galaxy A8",
                subtitle = if (s23AdbFromA8) "A8 • ADB ✓" else "Alpine 3.25",
                accent = a8EdgeColor,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 22.dp)
                    .testTag("triangle_node_a8")
                    .clickable { onSelectNodeRoute(NodeId.A8) }
            )
        }
    }
}

@Composable
private fun TriangleNodeBadge(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
            .border(1.5.dp, accent.copy(alpha = 0.72f), RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(accent.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = accent
        )
    }
}

@Composable
private fun EdgeRoutePill(
    kind: RouteKind,
    latencyMs: Long,
    isPinned: Boolean,
    labelOverride: String? = null,
    modifier: Modifier = Modifier
) {
    val accent = routeColor(kind)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.94f))
            .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(modifier = Modifier.size(6.dp).background(accent, CircleShape))
        Text(
            text = labelOverride ?: buildString {
                append(kind.shortCode)
                if (latencyMs >= 0) append(" ${latencyMs}ms")
                if (isPinned) append(" • PIN")
            },
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = accent
        )
    }
}
