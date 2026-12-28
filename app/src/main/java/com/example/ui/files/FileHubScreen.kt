package com.example.ui.files

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.FileEntry
import com.example.data.model.NodeId
import com.example.data.model.RingConfig
import com.example.data.model.TransferStatus
import com.example.data.model.TransferTask
import com.example.data.transfer.FileTransferManager
import com.example.state.FileBrowserState
import com.example.ui.components.MonospaceOutputBox
import com.example.ui.components.formatBytes
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CrimsonOffline
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileHubScreen(
    state: FileBrowserState,
    transfers: List<TransferTask>,
    config: RingConfig,
    safTreeUri: String?,
    onSelectNode: (NodeId) -> Unit,
    onLoadPath: (NodeId, String) -> Unit,
    onNavigateUp: () -> Unit,
    onSetSafTree: (String?) -> Unit,
    onOpenEditor: (FileEntry) -> Unit,
    onEditorTextChange: (String) -> Unit,
    onSaveEditor: () -> Unit,
    onCloseEditor: () -> Unit,
    onInspectChecksums: (FileEntry) -> Unit,
    onCloseChecksums: () -> Unit,
    onDelete: (FileEntry) -> Unit,
    onRename: (FileEntry, String) -> Unit,
    onCreateFolder: (NodeId, String) -> Unit,
    onTransfer: (FileEntry, NodeId, String?) -> Unit,
    onPullAndShare: (FileEntry, Boolean) -> Unit,
    onUploadUri: (Uri, NodeId) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRetryTransfer: (String) -> Unit,
    onClearFinishedTransfers: () -> Unit,
    onOpenAskRing: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentNode = state.currentNode
    val currentPath = state.paths[currentNode] ?: defaultPath(currentNode)
    val items = state.entries[currentNode].orEmpty()

    var pathDraft by remember(currentNode, currentPath) { mutableStateOf(currentPath) }
    var showMkdirDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var transferTarget by remember { mutableStateOf<FileEntry?>(null) }
    var showQueueSheet by remember { mutableStateOf(false) }

    LaunchedEffect(currentNode) {
        if (state.entries[currentNode] == null && !state.loading) {
            onLoadPath(currentNode, currentPath)
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onSetSafTree(uri.toString())
        }
    }

    val pickUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val dest = if (currentNode == NodeId.S23) NodeId.PC else currentNode
            onUploadUri(uri, dest)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header + Node Switcher Tabs
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("File Hub", style = MaterialTheme.typography.headlineMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenAskRing,
                        modifier = Modifier.testTag("files_ask_ring_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = "Ask Ring Agent", tint = EmeraldOnline)
                    }
                    IconButton(
                        onClick = { showQueueSheet = true },
                        modifier = Modifier.testTag("file_queue_button")
                    ) {
                        Icon(Icons.Rounded.Queue, contentDescription = "Open transfer queue", tint = AmberPivot)
                    }
                    IconButton(
                        onClick = { pickUploadLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag("file_upload_button")
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = "Pick & upload file", tint = CyanLink)
                    }
                    IconButton(
                        onClick = { showMkdirDialog = true },
                        modifier = Modifier.testTag("file_mkdir_button")
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder", tint = EmeraldOnline)
                    }
                    IconButton(
                        onClick = { onLoadPath(currentNode, currentPath) },
                        modifier = Modifier.testTag("file_refresh_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reload directory")
                    }
                }
            }

            // 3-Node Tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NodeId.entries.forEach { node ->
                    val selected = node == currentNode
                    val accent = when (node) {
                        NodeId.S23 -> CyanLink
                        NodeId.PC -> EmeraldOnline
                        NodeId.A8 -> AmberPivot
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectNode(node) },
                        label = {
                            Text(
                                text = node.displayName,
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("file_tab_${node.shortLabel.lowercase()}"),
                        border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outline)
                    )
                }
            }

            // Path Bar + Up Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onNavigateUp) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Parent folder")
                }
                OutlinedTextField(
                    value = pathDraft,
                    onValueChange = { pathDraft = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("/path") }
                )
                TextButton(onClick = { onLoadPath(currentNode, pathDraft.trim()) }) {
                    Text("GO", style = MaterialTheme.typography.labelLarge, color = EmeraldOnline)
                }
            }

            // Quick Path Bookmarks + Storage Access
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                bookmarksFor(currentNode).forEach { bm ->
                    val label = if (bm == FileTransferManager.APP_DOWNLOADS_ALIAS) "App Downloads" else bm
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { onLoadPath(currentNode, bm) },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                if (currentNode == NodeId.S23) {
                    if (!safTreeUri.isNullOrBlank()) {
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { onLoadPath(NodeId.S23, safTreeUri) }
                                .testTag("file_saf_saved_chip"),
                            shape = RoundedCornerShape(8.dp),
                            color = EmeraldOnline.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, EmeraldOnline.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = "SAF Folder",
                                style = MaterialTheme.typography.labelSmall,
                                color = EmeraldOnline,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { safLauncher.launch(null) }
                            .testTag("file_saf_picker_chip"),
                        shape = RoundedCornerShape(8.dp),
                        color = CyanLink.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, CyanLink.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = CyanLink, modifier = Modifier.size(14.dp))
                            Text("SAF Picker", style = MaterialTheme.typography.labelSmall, color = CyanLink)
                        }
                    }
                }
            }
        }

        // Inline Transfer Queue Strip (top 3) + Queue Drawer button
        AnimatedVisibility(visible = transfers.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "TRANSFERS (${transfers.count { it.status == TransferStatus.RUNNING }} active / ${transfers.size} total)",
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldOnline
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { showQueueSheet = true },
                            modifier = Modifier.testTag("open_full_queue_button")
                        ) {
                            Text("Queue (${transfers.size})", style = MaterialTheme.typography.labelSmall, color = CyanLink)
                        }
                        TextButton(onClick = onClearFinishedTransfers) {
                            Text("Clear Done", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                transfers.take(3).forEach { task ->
                    TransferRow(
                        task = task,
                        onCancel = { onCancelTransfer(task.id) },
                        onRetry = { onRetryTransfer(task.id) },
                        onShareLocal = if (task.status == TransferStatus.COMPLETED && task.targetNode == NodeId.S23) {
                            {
                                val isSafOut = task.targetPath.startsWith("content://")
                                val localEntry = FileEntry(
                                    node = NodeId.S23,
                                    name = task.fileName,
                                    fullPath = task.targetPath,
                                    isDirectory = false,
                                    sizeBytes = task.totalBytes,
                                    isSaf = isSafOut,
                                    safUriString = if (isSafOut) task.targetPath else null
                                )
                                onPullAndShare(localEntry, false)
                            }
                        } else null,
                        onOpenLocal = if (task.status == TransferStatus.COMPLETED && task.targetNode == NodeId.S23) {
                            {
                                val isSafOut = task.targetPath.startsWith("content://")
                                val localEntry = FileEntry(
                                    node = NodeId.S23,
                                    name = task.fileName,
                                    fullPath = task.targetPath,
                                    isDirectory = false,
                                    sizeBytes = task.totalBytes,
                                    isSaf = isSafOut,
                                    safUriString = if (isSafOut) task.targetPath else null
                                )
                                onPullAndShare(localEntry, true)
                            }
                        } else null
                    )
                }
            }
        }

        // File List Body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = EmeraldOnline)
                    }
                }
                state.error != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(state.error, style = MaterialTheme.typography.bodyMedium, color = CrimsonOffline)
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { onLoadPath(currentNode, currentPath) }) {
                                Text("Retry")
                            }
                            if (currentNode == NodeId.S23) {
                                Button(onClick = { safLauncher.launch(null) }) {
                                    Text("Pick SAF Folder")
                                }
                            }
                        }
                    }
                }
                items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                            Text("Directory is empty", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(items, key = { "${it.node.name}:${it.fullPath}" }) { entry ->
                            FileEntryRow(
                                entry = entry,
                                onOpenDir = { onLoadPath(entry.node, entry.fullPath) },
                                onViewEdit = { onOpenEditor(entry) },
                                onTransfer = { transferTarget = entry },
                                onChecksum = { onInspectChecksums(entry) },
                                onShare = { onPullAndShare(entry, false) },
                                onOpenWith = { onPullAndShare(entry, true) },
                                onRename = { renameTarget = entry },
                                onDelete = { onDelete(entry) }
                            )
                        }
                    }
                }
            }
        }
    }

    // Full Transfer Queue Modal Drawer
    if (showQueueSheet) {
        BackHandler { showQueueSheet = false }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showQueueSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.75f)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Transfer Queue (${transfers.size})", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${transfers.count { it.status == TransferStatus.RUNNING }} active • ${transfers.count { it.canRetry }} retryable",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onClearFinishedTransfers,
                            enabled = transfers.any { it.status != TransferStatus.RUNNING },
                            modifier = Modifier.testTag("queue_clear_done_button")
                        ) {
                            Text("Clear Done")
                        }
                        IconButton(onClick = { showQueueSheet = false }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close queue")
                        }
                    }
                }

                if (transfers.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "No transfers in queue yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(transfers, key = { it.id }) { task ->
                            TransferRow(
                                task = task,
                                onCancel = { onCancelTransfer(task.id) },
                                onRetry = { onRetryTransfer(task.id) },
                                onShareLocal = if (task.status == TransferStatus.COMPLETED && task.targetNode == NodeId.S23) {
                                    {
                                        val isSafOut = task.targetPath.startsWith("content://")
                                        val localEntry = FileEntry(
                                            node = NodeId.S23,
                                            name = task.fileName,
                                            fullPath = task.targetPath,
                                            isDirectory = false,
                                            sizeBytes = task.totalBytes,
                                            isSaf = isSafOut,
                                            safUriString = if (isSafOut) task.targetPath else null
                                        )
                                        onPullAndShare(localEntry, false)
                                    }
                                } else null,
                                onOpenLocal = if (task.status == TransferStatus.COMPLETED && task.targetNode == NodeId.S23) {
                                    {
                                        val isSafOut = task.targetPath.startsWith("content://")
                                        val localEntry = FileEntry(
                                            node = NodeId.S23,
                                            name = task.fileName,
                                            fullPath = task.targetPath,
                                            isDirectory = false,
                                            sizeBytes = task.totalBytes,
                                            isSaf = isSafOut,
                                            safUriString = if (isSafOut) task.targetPath else null
                                        )
                                        onPullAndShare(localEntry, true)
                                    }
                                } else null
                            )
                        }
                    }
                }
            }
        }
    }

    // Inline Text Viewer / Editor Dialog
    state.activeEditorEntry?.let { entry ->
        Dialog(
            onDismissRequest = onCloseEditor,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${entry.node.shortLabel}:${entry.fullPath}", style = MaterialTheme.typography.labelSmall, color = CyanLink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = onSaveEditor) {
                            Icon(Icons.Rounded.Save, contentDescription = "Save file", tint = EmeraldOnline)
                        }
                        IconButton(onClick = onCloseEditor) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close editor")
                        }
                    }
                    if (state.editorLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = EmeraldOnline)
                    }
                    OutlinedTextField(
                        value = state.editorContent,
                        onValueChange = onEditorTextChange,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = MonoFont,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        ),
                        placeholder = { Text("File contents...") }
                    )
                }
            }
        }
    }

    // Checksums Modal
    state.checksumEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = onCloseChecksums,
            title = { Text("Checksums • ${entry.name}", style = MaterialTheme.typography.titleMedium) },
            text = {
                MonospaceOutputBox(
                    title = "${entry.node.shortLabel}:${entry.fullPath}",
                    text = state.checksumOutput.orEmpty()
                )
            },
            confirmButton = {
                TextButton(onClick = onCloseChecksums) { Text("Close") }
            }
        )
    }

    // Create Folder Dialog
    if (showMkdirDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMkdirDialog = false },
            title = { Text("New Folder on ${currentNode.shortLabel}") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank()) {
                        onCreateFolder(currentNode, name.trim())
                        showMkdirDialog = false
                    }
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showMkdirDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Rename Dialog
    renameTarget?.let { entry ->
        var newName by remember { mutableStateOf(entry.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${entry.name}") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (newName.isNotBlank() && newName != entry.name) {
                        onRename(entry, newName.trim())
                    }
                    renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Cross-Node Transfer Picker Dialog
    transferTarget?.let { entry ->
        val destinations = NodeId.entries.filter { it != entry.node }
        var targetNode by remember { mutableStateOf(destinations.first()) }
        var targetDir by remember(targetNode) {
            mutableStateOf(
                when (targetNode) {
                    NodeId.S23 -> config.defaultS23DownloadDir
                    NodeId.PC -> config.defaultPcDownloadDir
                    NodeId.A8 -> config.defaultA8DownloadDir
                }
            )
        }
        AlertDialog(
            onDismissRequest = { transferTarget = null },
            title = { Text("Send ${entry.name}", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "From ${entry.node.shortLabel}:${entry.fullPath} (${formatBytes(entry.sizeBytes)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        destinations.forEach { d ->
                            FilterChip(
                                selected = d == targetNode,
                                onClick = { targetNode = d },
                                label = { Text(d.displayName) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = targetDir,
                        onValueChange = { targetDir = it },
                        label = { Text("Destination folder") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont)
                    )
                    if (entry.node != NodeId.S23 && targetNode != NodeId.S23) {
                        Text(
                            "Direct PC ↔ A8 pipe used so large bytes bypass S23 battery & bandwidth.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EmeraldOnline
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onTransfer(entry, targetNode, targetDir)
                    transferTarget = null
                }) { Text("Start Transfer") }
            },
            dismissButton = {
                TextButton(onClick = { transferTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun FileEntryRow(
    entry: FileEntry,
    onOpenDir: () -> Unit,
    onViewEdit: () -> Unit,
    onTransfer: () -> Unit,
    onChecksum: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (entry.isDirectory) onOpenDir() else onViewEdit()
            },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                contentDescription = if (entry.isDirectory) "Directory" else "File",
                tint = if (entry.isDirectory) AmberPivot else CyanLink,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (!entry.isDirectory) append(formatBytes(entry.sizeBytes)).append(" • ")
                        if (entry.permissions.isNotBlank()) append(entry.permissions).append(" • ")
                        append(entry.modified)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFont),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!entry.isDirectory) {
                IconButton(onClick = onTransfer) {
                    Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = "Transfer to node", tint = EmeraldOnline, modifier = Modifier.size(19.dp))
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "File actions", modifier = Modifier.size(19.dp))
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    if (!entry.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("View / Edit") },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                            onClick = { menuExpanded = false; onViewEdit() }
                        )
                        DropdownMenuItem(
                            text = { Text("Send to Node...") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, null) },
                            onClick = { menuExpanded = false; onTransfer() }
                        )
                        DropdownMenuItem(
                            text = { Text("MD5 / SHA256") },
                            leadingIcon = { Icon(Icons.Rounded.Fingerprint, null) },
                            onClick = { menuExpanded = false; onChecksum() }
                        )
                        DropdownMenuItem(
                            text = { Text("Share (FileProvider)") },
                            leadingIcon = { Icon(Icons.Rounded.Share, null) },
                            onClick = { menuExpanded = false; onShare() }
                        )
                        DropdownMenuItem(
                            text = { Text("Open / Install APK") },
                            leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
                            onClick = { menuExpanded = false; onOpenWith() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
                        onClick = { menuExpanded = false; onRename() }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = CrimsonOffline) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = CrimsonOffline) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferRow(
    task: TransferTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onShareLocal: (() -> Unit)? = null,
    onOpenLocal: (() -> Unit)? = null
) {
    val accent = when (task.status) {
        TransferStatus.RUNNING -> CyanLink
        TransferStatus.COMPLETED -> EmeraldOnline
        TransferStatus.FAILED -> CrimsonOffline
        TransferStatus.CANCELLED -> AmberPivot
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(task.fileName, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = "${task.routeUsed} • ${formatBytes(task.transferredBytes)}/${formatBytes(task.totalBytes)}" +
                        if (task.speedMBps > 0.0) String.format(Locale.US, " • %.2f MB/s", task.speedMBps) else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (task.status == TransferStatus.RUNNING) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel transfer", tint = CrimsonOffline, modifier = Modifier.size(18.dp))
                    }
                } else if (task.canRetry) {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag("retry_transfer_${task.id}")
                    ) {
                        Icon(Icons.Rounded.Replay, contentDescription = "Retry transfer", tint = AmberPivot, modifier = Modifier.size(18.dp))
                    }
                }
                if (onOpenLocal != null) {
                    IconButton(onClick = onOpenLocal) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = "Open downloaded file", tint = CyanLink, modifier = Modifier.size(18.dp))
                    }
                }
                if (onShareLocal != null) {
                    IconButton(onClick = onShareLocal) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share downloaded file", tint = EmeraldOnline, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        if (task.status == TransferStatus.RUNNING) {
            LinearProgressIndicator(
                progress = { task.progress },
                modifier = Modifier.fillMaxWidth(),
                color = accent
            )
        } else if (task.message.isNotBlank()) {
            Text(task.message, style = MaterialTheme.typography.labelSmall, color = accent, maxLines = 2)
        }
    }
}

private fun defaultPath(node: NodeId): String = when (node) {
    NodeId.S23 -> FileTransferManager.APP_DOWNLOADS_ALIAS
    NodeId.PC -> "/home/dosa"
    NodeId.A8 -> "/root"
}

private fun bookmarksFor(node: NodeId): List<String> = when (node) {
    NodeId.S23 -> listOf(FileTransferManager.APP_DOWNLOADS_ALIAS, "/sdcard/Download")
    NodeId.PC -> listOf("/home/dosa", "/home/dosa/Downloads", "/root", "/tmp", "/")
    NodeId.A8 -> listOf("/root", "/etc/a8-ring", "/var/log", "/tmp", "/")
}
