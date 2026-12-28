package com.example.ui.macros

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.MacroEntity
import com.example.data.model.RingConfig
import com.example.state.MacroDeckState
import com.example.ui.components.MonospaceOutputBox
import com.example.ui.components.ParseHexColor
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont

@Composable
fun MacrosScreen(
    macros: List<MacroEntity>,
    deckState: MacroDeckState,
    config: RingConfig,
    onRunMacro: (MacroEntity) -> Unit,
    onSaveMacro: (String, String, String, Boolean) -> Unit,
    onDeleteMacro: (MacroEntity) -> Unit,
    onDismissDrawer: () -> Unit,
    onWritePcClipboard: (String) -> Unit,
    onOpenAskRing: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var confirmMacro by remember { mutableStateOf<MacroEntity?>(null) }
    var showClipboardWrite by remember { mutableStateOf(false) }
    var filterCat by remember { mutableStateOf("ALL") }

    val visibleMacros = remember(macros, filterCat) {
        if (filterCat == "ALL") macros else macros.filter { it.category == filterCat }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Macro Deck", style = MaterialTheme.typography.headlineMedium)
                        Text("One-tap unrestricted ring actions", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onOpenAskRing,
                            modifier = Modifier.testTag("macros_ask_ring_button")
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = "Ask Ring Agent", tint = EmeraldOnline)
                        }
                        TextButton(onClick = { showClipboardWrite = true }) {
                            Text("Push Clipboard", color = CyanLink)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ALL", "PC", "A8", "SYNC", "CUSTOM").forEach { cat ->
                        FilterChip(
                            selected = filterCat == cat,
                            onClick = { filterCat = cat },
                            label = { Text(cat, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            // Grid of Macro Tiles
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = if (deckState.drawerExpanded) 280.dp else 90.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                // Hero Verify 3-Node Triangle spanning full width
                val triangle = visibleMacros.firstOrNull { it.specialAction == "TRIANGLE" }
                if (triangle != null) {
                    item(span = { GridItemSpan(2) }) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("macro_verify_triangle")
                                .clickable { onRunMacro(triangle) },
                            shape = RoundedCornerShape(16.dp),
                            color = EmeraldOnline.copy(alpha = 0.14f),
                            border = BorderStroke(1.5.dp, EmeraldOnline.copy(alpha = 0.7f))
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Rounded.Hub, contentDescription = null, tint = EmeraldOnline, modifier = Modifier.size(28.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(triangle.title, style = MaterialTheme.typography.titleMedium, color = EmeraldOnline)
                                    Text(
                                        "Verifies S23→PC, S23→A8, PC→A8, A8→PC, PC→S23, A8→S23",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run", tint = EmeraldOnline)
                            }
                        }
                    }
                }

                items(visibleMacros.filterNot { it.specialAction == "TRIANGLE" }, key = { it.id }) { macro ->
                    MacroTile(
                        macro = macro,
                        onRun = {
                            if (macro.confirmBeforeRun && config.confirmRebootActions) {
                                confirmMacro = macro
                            } else {
                                onRunMacro(macro)
                            }
                        },
                        onDelete = if (!macro.isPreset) ({ onDeleteMacro(macro) }) else null
                    )
                }
            }
        }

        // Expandable Live Output Drawer
        AnimatedVisibility(
            visible = deckState.drawerExpanded,
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (deckState.isRunning) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = EmeraldOnline)
                            } else {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = EmeraldOnline, modifier = Modifier.size(18.dp))
                            }
                            Text(
                                deckState.lastMacroTitle.ifBlank { "Output" },
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        IconButton(onClick = onDismissDrawer) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss output")
                        }
                    }
                    val out = deckState.lastOutput
                    if (out != null && !deckState.isRunning) {
                        MonospaceOutputBox(
                            title = if (out.success) "SUCCESS" else "ERROR",
                            text = out.output,
                            base64Image = out.base64Image,
                            isError = !out.success,
                            routeUsed = out.routeUsed,
                            elapsedMs = out.elapsedMs,
                            maxHeight = 200.dp
                        )
                    } else if (deckState.isRunning) {
                        Text(
                            "Executing command (no timeout cap)...",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanLink
                        )
                    }
                }
            }
        }

        // FAB: + New Macro
        if (!deckState.drawerExpanded) {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = EmeraldOnline,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(18.dp)
                    .testTag("fab_new_macro")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "New Macro")
            }
        }
    }

    if (showCreateDialog) {
        NewMacroDialog(
            onDismiss = { showCreateDialog = false },
            onSave = { title, target, cmd, confirm ->
                onSaveMacro(title, target, cmd, confirm)
                showCreateDialog = false
            }
        )
    }

    confirmMacro?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmMacro = null },
            title = { Text("Confirm ${m.title}") },
            text = { Text("Target: ${m.target}\nCommand: ${m.command}", style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont)) },
            confirmButton = {
                Button(onClick = {
                    onRunMacro(m)
                    confirmMacro = null
                }) { Text("Run Now") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMacro = null }) { Text("Cancel") }
            }
        )
    }

    if (showClipboardWrite) {
        var clipText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showClipboardWrite = false },
            title = { Text("Write PC Clipboard") },
            text = {
                OutlinedTextField(
                    value = clipText,
                    onValueChange = { clipText = it },
                    label = { Text("Text for omarchy clipboard") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onWritePcClipboard(clipText)
                    showClipboardWrite = false
                }) { Text("Push") }
            },
            dismissButton = {
                TextButton(onClick = { showClipboardWrite = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MacroTile(
    macro: MacroEntity,
    onRun: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val accent = ParseHexColor(macro.accentHex, EmeraldOnline)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("macro_tile_${macro.id}")
            .clickable(onClick = onRun),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = macro.target.replace("_", " "),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = accent
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete macro", tint = CrimsonOffline, modifier = Modifier.size(16.dp))
                    }
                } else {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                text = macro.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (macro.command.isNotBlank()) {
                Text(
                    text = macro.command,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun NewMacroDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String, Boolean) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("PC") }
    var command by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Macro") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PC", "A8", "PC_VIA_A8", "A8_VIA_PC").forEach { t ->
                        FilterChip(
                            selected = target == t,
                            onClick = { target = t },
                            label = { Text(t.replace("_", " "), style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("Shell command") },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Confirm before run", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = confirm, onCheckedChange = { confirm = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank() && command.isNotBlank()) {
                        onSave(title, target, command, confirm)
                    }
                }
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
