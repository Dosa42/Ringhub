package com.example.data.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.data.mcp.RingRepository
import com.example.data.model.FileEntry
import com.example.data.model.NodeId
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.TransferStatus
import com.example.data.model.TransferTask
import com.example.data.model.TransferTaskEntity
import com.example.data.network.HttpClients
import com.example.data.store.TransferTaskDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

class FileTransferManager(
    private val context: Context,
    private val repository: RingRepository,
    private val transferDao: TransferTaskDao? = null
) {
    private val chunkSize = 512 * 1024 // 512 KiB chunks as specified
    private val transferScope = CoroutineScope(Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val lastDbPersistMs = ConcurrentHashMap<String, Long>()
    private val lastNotifUpdateMs = AtomicInteger(0)

    private val _transfers = MutableStateFlow<List<TransferTask>>(emptyList())
    val transfers: StateFlow<List<TransferTask>> = _transfers.asStateFlow()

    init {
        transferScope.launch {
            runCatching { cleanupStaleStageFiles() }
            transferDao?.let { dao ->
                runCatching {
                    dao.markInterruptedRunningAsFailed()
                    val restored = dao.getAllSnapshot().map { it.toDomain() }
                    if (restored.isNotEmpty()) {
                        val existingIds = _transfers.value.mapTo(HashSet()) { it.id }
                        _transfers.value = _transfers.value + restored.filter { it.id !in existingIds }
                    }
                }
            }
        }
    }

    private fun cleanupStaleStageFiles() {
        val activeIds = activeJobs.keys.toSet()
        context.cacheDir.listFiles()?.forEach { f ->
            if (f.name.startsWith("saf_stage_") && activeIds.none { id -> f.name.startsWith("saf_stage_${id}_") }) {
                f.delete()
            }
        }
    }

    fun cancelTransfer(id: String) {
        activeJobs.remove(id)?.cancel()
        updateTask(id, forcePersist = true) { it.copy(status = TransferStatus.CANCELLED, message = "Cancelled") }
        syncForegroundService(force = true)
    }

    fun clearFinishedTransfers() {
        _transfers.value = _transfers.value.filter { it.status == TransferStatus.RUNNING }
        transferDao?.let { dao ->
            transferScope.launch { runCatching { dao.deleteFinished() } }
        }
    }

    fun retryTransfer(
        taskId: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?,
        onComplete: ((File?) -> Unit)? = null
    ) {
        val task = _transfers.value.firstOrNull { it.id == taskId } ?: return
        if (task.status == TransferStatus.RUNNING) return
        val dir = task.targetDir.ifBlank {
            task.targetPath.substringBeforeLast('/', "/")
        }
        if (task.isUriUpload) {
            sendUriToNode(
                uri = Uri.parse(task.sourcePath),
                targetNode = task.targetNode,
                targetDir = dir,
                config = config,
                activePc = activePc,
                activeA8 = activeA8,
                customFileName = task.fileName
            )
        } else {
            val entry = FileEntry(
                node = task.sourceNode,
                name = task.fileName,
                fullPath = task.sourcePath,
                isDirectory = false,
                sizeBytes = task.totalBytes,
                isSaf = task.isSaf,
                safUriString = task.safUriString
            )
            startTransfer(
                source = entry,
                targetNode = task.targetNode,
                targetDir = dir,
                config = config,
                activePc = activePc,
                activeA8 = activeA8,
                onComplete = onComplete
            )
        }
    }

    private fun addTask(task: TransferTask) {
        _transfers.value = listOf(task) + _transfers.value
        persistTask(task, force = true)
        syncForegroundService(force = true)
    }

    private fun updateTask(id: String, forcePersist: Boolean = false, transform: (TransferTask) -> TransferTask) {
        var updated: TransferTask? = null
        _transfers.value = _transfers.value.map {
            if (it.id == id) {
                transform(it).also { next -> updated = next }
            } else it
        }
        updated?.let { task ->
            val terminal = task.status != TransferStatus.RUNNING
            persistTask(task, force = forcePersist || terminal)
            syncForegroundService(force = terminal)
        }
    }

    private fun persistTask(task: TransferTask, force: Boolean) {
        val dao = transferDao ?: return
        val now = SystemClock.elapsedRealtime()
        val last = lastDbPersistMs[task.id] ?: 0L
        if (!force && now - last < 500L) return
        lastDbPersistMs[task.id] = now
        if (task.status != TransferStatus.RUNNING) {
            lastDbPersistMs.remove(task.id)
        }
        transferScope.launch {
            runCatching { dao.upsert(TransferTaskEntity.fromDomain(task)) }
        }
    }

    private fun syncForegroundService(force: Boolean) {
        val running = _transfers.value.filter { it.status == TransferStatus.RUNNING }
        val nowSec = (SystemClock.elapsedRealtime() / 1000L).toInt()
        val prevSec = lastNotifUpdateMs.get()
        if (!force && running.isNotEmpty() && nowSec == prevSec) return
        lastNotifUpdateMs.set(nowSec)
        val summary = if (running.size == 1) {
            val t = running[0]
            val pct = if (t.totalBytes > 0) " (${(t.progress * 100).toInt()}%)" else ""
            "${t.fileName}$pct • ${t.routeUsed}"
        } else {
            "${running.size} transfers active"
        }
        TransferForegroundService.update(context, running.size, summary)
    }

    // ─── Directory Listing ───────────────────────────────────────────────────

    suspend fun listDirectory(
        node: NodeId,
        path: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            when (node) {
                NodeId.S23 -> listLocalS23(path)
                NodeId.PC -> listRemotePosix(NodeId.PC, path, config, activePc, activeA8)
                NodeId.A8 -> listRemotePosix(NodeId.A8, path, config, activePc, activeA8)
            }
        }
    }

    fun appDownloadsDir(): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun resolveS23Path(path: String): String {
        val trimmed = path.trim()
        return if (trimmed.isEmpty() || trimmed.equals(APP_DOWNLOADS_ALIAS, ignoreCase = true)) {
            appDownloadsDir().absolutePath
        } else {
            trimmed
        }
    }

    private fun listLocalS23(path: String): List<FileEntry> {
        val resolved = resolveS23Path(path)
        if (resolved.startsWith("content://")) {
            return listSafDirectory(Uri.parse(resolved))
        }
        val dir = File(resolved)
        if (!dir.exists() || !dir.isDirectory) {
            throw IllegalStateException("Cannot access $resolved under Scoped Storage — use 'App Downloads' or pick a SAF folder.")
        }
        val children = dir.listFiles()
            ?: throw IllegalStateException("Folder $resolved is restricted by Android Scoped Storage — tap 'Pick SAF Folder' or 'App Downloads'.")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return children.map { f ->
            FileEntry(
                node = NodeId.S23,
                name = f.name,
                fullPath = f.absolutePath,
                isDirectory = f.isDirectory,
                sizeBytes = if (f.isDirectory) 0L else f.length(),
                permissions = buildString {
                    append(if (f.isDirectory) 'd' else '-')
                    append(if (f.canRead()) 'r' else '-')
                    append(if (f.canWrite()) 'w' else '-')
                    append(if (f.canExecute()) 'x' else '-')
                },
                modified = fmt.format(Date(f.lastModified()))
            )
        }.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private fun listSafDirectory(treeUri: Uri): List<FileEntry> {
        val docId = if (DocumentsContract.isDocumentUri(context, treeUri)) {
            DocumentsContract.getDocumentId(treeUri)
        } else {
            DocumentsContract.getTreeDocumentId(treeUri)
        }
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val entries = mutableListOf<FileEntry>()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val childId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: childId
                val mime = cursor.getString(2) ?: ""
                val size = cursor.getLong(3)
                val lastMod = cursor.getLong(4)
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                entries += FileEntry(
                    node = NodeId.S23,
                    name = name,
                    fullPath = docUri.toString(),
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else size,
                    permissions = if (isDir) "drwx" else "-rw-",
                    modified = if (lastMod > 0) fmt.format(Date(lastMod)) else "",
                    isSaf = true,
                    safUriString = docUri.toString()
                )
            }
        }
        return entries.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private suspend fun listRemotePosix(
        node: NodeId,
        path: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): List<FileEntry> {
        val safePath = shellQuote(path)
        // BusyBox + GNU compatible ls -la listing with fallback parsing
        val cmd = """
            if [ ! -d $safePath ]; then echo "__NOT_DIR__"; exit 1; fi
            ls -la $safePath 2>&1
        """.trimIndent()
        val res = if (node == NodeId.PC) {
            repository.runPcShell(config, activePc, activeA8, cmd)
        } else {
            repository.runA8Shell(config, activeA8, activePc, cmd)
        }
        if (!res.success) throw IllegalStateException(res.output.ifBlank { "Remote listing failed" })
        if (res.output.contains("__NOT_DIR__")) throw IllegalStateException("Not a directory: $path")

        val entries = mutableListOf<FileEntry>()
        val lsRegex = Regex("""^([dlcbps\-][rwxstST\-]{9})\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+\s+\S+\s+\S+)\s+(.+)$""")
        val busyboxRegex = Regex("""^([dlcbps\-][rwxstST\-]{9})\s+\d+\s+\S+\s+\S+\s+(\d+)\s+([A-Za-z]{3}\s+\d+\s+[\d:]+)\s+(.+)$""")

        res.output.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("total ")) return@forEach
            val match = busyboxRegex.find(line) ?: lsRegex.find(line) ?: return@forEach
            val perms = match.groupValues[1]
            val size = match.groupValues[2].toLongOrNull() ?: 0L
            val mod = match.groupValues[3]
            var name = match.groupValues[4].trim()
            if (name.contains(" -> ")) {
                name = name.substringBefore(" -> ")
            }
            if (name == "." || name == "..") return@forEach
            val isDir = perms.startsWith("d")
            val full = if (path == "/") "/$name" else "${path.trimEnd('/')}/$name"
            entries += FileEntry(
                node = node,
                name = name,
                fullPath = full,
                isDirectory = isDir,
                sizeBytes = if (isDir) 0L else size,
                permissions = perms,
                modified = mod
            )
        }
        return entries.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    // ─── Text View / Edit / Hash / CRUD ──────────────────────────────────────

    suspend fun readTextFile(
        entry: FileEntry,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (entry.node) {
                NodeId.S23 -> {
                    val stream: InputStream = if (entry.isSaf) {
                        context.contentResolver.openInputStream(Uri.parse(entry.fullPath))
                            ?: throw IllegalStateException("Cannot open SAF URI")
                    } else {
                        val file = File(entry.fullPath)
                        if (!file.exists()) throw IllegalStateException("File not found: ${entry.fullPath}")
                        FileInputStream(file)
                    }
                    val totalSize = if (!entry.isSaf) File(entry.fullPath).length() else entry.sizeBytes
                    val bytes = stream.use { readBoundedBytes(it, MAX_TEXT_READ_BYTES + 1) }
                    inspectTextBytes(bytes, totalSize)
                }
                NodeId.PC -> {
                    val cmd = buildBoundedReadShellCmd(entry.fullPath, MAX_TEXT_READ_BYTES)
                    val res = repository.runPcShell(config, activePc, activeA8, cmd)
                    if (!res.success) throw IllegalStateException(res.output)
                    formatRemoteBoundedRead(res.output, entry.fullPath, MAX_TEXT_READ_BYTES)
                }
                NodeId.A8 -> {
                    val cmd = buildBoundedReadShellCmd(entry.fullPath, MAX_TEXT_READ_BYTES)
                    val res = repository.runA8Shell(config, activeA8, activePc, cmd)
                    if (!res.success) throw IllegalStateException(res.output)
                    formatRemoteBoundedRead(res.output, entry.fullPath, MAX_TEXT_READ_BYTES)
                }
            }
        }
    }

    private fun readBoundedBytes(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var remaining = limit
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read <= 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun buildBoundedReadShellCmd(path: String, maxBytes: Int): String {
        val q = shellQuote(path)
        return """
            if [ ! -f $q ]; then echo "__NOT_FILE__"; exit 1; fi
            SZ=$(wc -c < $q 2>/dev/null | tr -d ' ')
            echo "__RING_SIZE__:${'$'}SZ"
            NULS=$(head -c 4096 $q | tr -dc '\000' | wc -c | tr -d ' ')
            if [ "${'$'}NULS" -gt 0 ] 2>/dev/null; then
                echo "__RING_BINARY__"
                exit 0
            fi
            head -c $maxBytes $q
        """.trimIndent()
    }

    private fun formatRemoteBoundedRead(raw: String, path: String, maxBytes: Int): String {
        if (raw.contains("__NOT_FILE__")) throw IllegalStateException("Not a regular file: $path")
        val sizeLine = raw.lineSequence().firstOrNull { it.startsWith("__RING_SIZE__:") }
        val totalSize = sizeLine?.substringAfter(":")?.trim()?.toLongOrNull() ?: 0L
        val body = if (sizeLine != null) raw.substringAfter('\n', "") else raw
        if (body.trimStart().startsWith("__RING_BINARY__")) {
            throw IllegalStateException("Binary file detected (${totalSize}B). Download or Share it instead of opening as text.")
        }
        return if (totalSize > maxBytes) {
            body + "\n\n[Truncated preview: showing first ${maxBytes / 1024} KiB of ${totalSize / 1024} KiB. Download to view full file.]"
        } else {
            body
        }
    }

    suspend fun writeTextFile(
        entry: FileEntry,
        content: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (entry.node) {
                NodeId.S23 -> {
                    if (entry.isSaf) {
                        context.contentResolver.openOutputStream(Uri.parse(entry.fullPath), "wt")?.bufferedWriter()?.use {
                            it.write(content)
                        } ?: throw IllegalStateException("Cannot write SAF URI")
                    } else {
                        File(entry.fullPath).writeText(content)
                    }
                    "Saved ${content.length} chars locally"
                }
                NodeId.PC -> {
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    uploadBytesToPc(bytes, entry.fullPath, config, activePc, activeA8)
                    "Saved ${bytes.size} bytes to PC:${entry.fullPath}"
                }
                NodeId.A8 -> {
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    uploadBytesToA8(bytes, entry.fullPath, config, activeA8, activePc)
                    "Saved ${bytes.size} bytes to A8:${entry.fullPath}"
                }
            }
        }
    }

    suspend fun computeChecksums(
        entry: FileEntry,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (entry.node) {
                NodeId.S23 -> {
                    val input: InputStream = if (entry.isSaf) {
                        context.contentResolver.openInputStream(Uri.parse(entry.fullPath))
                            ?: throw IllegalStateException("Cannot open stream")
                    } else FileInputStream(File(entry.fullPath))
                    input.use { stream ->
                        val md5 = MessageDigest.getInstance("MD5")
                        val sha = MessageDigest.getInstance("SHA-256")
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        while (stream.read(buf).also { read = it } != -1) {
                            md5.update(buf, 0, read)
                            sha.update(buf, 0, read)
                        }
                        "MD5:    ${md5.digest().toHex()}\nSHA256: ${sha.digest().toHex()}"
                    }
                }
                NodeId.PC -> {
                    val q = shellQuote(entry.fullPath)
                    val res = repository.runPcShell(
                        config, activePc, activeA8,
                        "echo \"MD5:    \$(md5sum $q | awk '{print \$1}')\"; echo \"SHA256: \$(sha256sum $q | awk '{print \$1}')\""
                    )
                    if (!res.success) throw IllegalStateException(res.output)
                    res.output
                }
                NodeId.A8 -> {
                    val q = shellQuote(entry.fullPath)
                    val res = repository.runA8Shell(
                        config, activeA8, activePc,
                        "echo \"MD5:    \$(md5sum $q | awk '{print \$1}')\"; echo \"SHA256: \$(sha256sum $q | awk '{print \$1}')\""
                    )
                    if (!res.success) throw IllegalStateException(res.output)
                    res.output
                }
            }
        }
    }

    suspend fun deleteEntry(
        entry: FileEntry,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            when (entry.node) {
                NodeId.S23 -> {
                    if (entry.isSaf) {
                        DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(entry.fullPath))
                    } else {
                        val f = File(entry.fullPath)
                        if (f.isDirectory) f.deleteRecursively() else f.delete()
                    }
                    Unit
                }
                NodeId.PC -> {
                    val res = repository.runPcShell(config, activePc, activeA8, "rm -rf ${shellQuote(entry.fullPath)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
                NodeId.A8 -> {
                    val res = repository.runA8Shell(config, activeA8, activePc, "rm -rf ${shellQuote(entry.fullPath)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
            }
        }
    }

    suspend fun renameEntry(
        entry: FileEntry,
        newName: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            when (entry.node) {
                NodeId.S23 -> {
                    if (entry.isSaf) {
                        DocumentsContract.renameDocument(context.contentResolver, Uri.parse(entry.fullPath), newName)
                    } else {
                        val f = File(entry.fullPath)
                        val dest = File(f.parentFile, newName)
                        if (!f.renameTo(dest)) throw IllegalStateException("Rename failed")
                    }
                    Unit
                }
                NodeId.PC -> {
                    val parent = entry.fullPath.substringBeforeLast('/', "/")
                    val dest = if (parent == "/") "/$newName" else "$parent/$newName"
                    val res = repository.runPcShell(config, activePc, activeA8, "mv ${shellQuote(entry.fullPath)} ${shellQuote(dest)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
                NodeId.A8 -> {
                    val parent = entry.fullPath.substringBeforeLast('/', "/")
                    val dest = if (parent == "/") "/$newName" else "$parent/$newName"
                    val res = repository.runA8Shell(config, activeA8, activePc, "mv ${shellQuote(entry.fullPath)} ${shellQuote(dest)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
            }
        }
    }

    suspend fun createDirectory(
        node: NodeId,
        parentPath: String,
        dirName: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val full = if (parentPath == "/") "/$dirName" else "${parentPath.trimEnd('/')}/$dirName"
            when (node) {
                NodeId.S23 -> {
                    val resolvedParent = resolveS23Path(parentPath)
                    if (resolvedParent.startsWith("content://")) {
                        val parentUri = Uri.parse(resolvedParent)
                        val targetDocUri = if (DocumentsContract.isDocumentUri(context, parentUri)) {
                            parentUri
                        } else {
                            DocumentsContract.buildDocumentUriUsingTree(
                                parentUri,
                                DocumentsContract.getTreeDocumentId(parentUri)
                            )
                        }
                        DocumentsContract.createDocument(
                            context.contentResolver,
                            targetDocUri,
                            DocumentsContract.Document.MIME_TYPE_DIR,
                            dirName
                        ) ?: throw IllegalStateException("SAF folder creation failed")
                    } else {
                        val f = File(resolvedParent, dirName)
                        if (!f.mkdirs() && !f.exists()) throw IllegalStateException("mkdir failed")
                    }
                    Unit
                }
                NodeId.PC -> {
                    val res = repository.runPcShell(config, activePc, activeA8, "mkdir -p ${shellQuote(full)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
                NodeId.A8 -> {
                    val res = repository.runA8Shell(config, activeA8, activePc, "mkdir -p ${shellQuote(full)}")
                    if (!res.success) throw IllegalStateException(res.output)
                }
            }
        }
    }

    // ─── Any-to-Any Chunked Transfers ────────────────────────────────────────

    fun startTransfer(
        source: FileEntry,
        targetNode: NodeId,
        targetDir: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?,
        onComplete: ((File?) -> Unit)? = null
    ): String {
        val resolvedTargetDir = if (targetNode == NodeId.S23) resolveS23Path(targetDir) else targetDir
        val isSafDest = targetNode == NodeId.S23 && resolvedTargetDir.startsWith("content://")
        val targetPath = when {
            isSafDest -> "$resolvedTargetDir/${source.name}"
            resolvedTargetDir == "/" -> "/${source.name}"
            else -> "${resolvedTargetDir.trimEnd('/')}/${source.name}"
        }
        val id = UUID.randomUUID().toString()
        val task = TransferTask(
            id = id,
            fileName = source.name,
            sourceNode = source.node,
            sourcePath = source.fullPath,
            targetNode = targetNode,
            targetPath = targetPath,
            targetDir = targetDir,
            totalBytes = source.sizeBytes,
            routeUsed = "${source.node.shortLabel} → ${targetNode.shortLabel}",
            isSaf = source.isSaf || isSafDest,
            safUriString = source.safUriString,
            isUriUpload = false
        )
        addTask(task)

        val job = transferScope.launch {
            var stagedTemp: File? = null
            try {
                var finalTargetPath = targetPath
                var finalSafUri: String? = null
                val pulledLocal: File? = when {
                    source.node == NodeId.S23 && targetNode == NodeId.A8 -> {
                        val stream = openS23Input(source)
                        stream.use { sendStreamToA8(id, it, source.sizeBytes, targetPath, config, activeA8, activePc) }
                        null
                    }
                    source.node == NodeId.A8 && targetNode == NodeId.S23 -> {
                        val dest = if (isSafDest) {
                            File(context.cacheDir, "saf_stage_${id}_${source.name}").also { stagedTemp = it }
                        } else {
                            File(resolvedTargetDir, source.name)
                        }
                        dest.parentFile?.mkdirs()
                        pullFromA8ToFile(id, source.fullPath, source.sizeBytes, dest, config, activeA8, activePc)
                        if (isSafDest) {
                            val safUri = writeFileToSafTree(Uri.parse(resolvedTargetDir), source.name, dest)
                            finalTargetPath = safUri.toString()
                            finalSafUri = safUri.toString()
                        }
                        if (isSafDest && onComplete == null) null else dest
                    }
                    source.node == NodeId.S23 && targetNode == NodeId.PC -> {
                        val uploadedViaBridge = trySendViaPcBridge(
                            taskId = id,
                            openStream = { openS23Input(source) },
                            totalBytes = source.sizeBytes,
                            remotePath = targetPath,
                            config = config,
                            activePc = activePc
                        )
                        if (!uploadedViaBridge) {
                            val stream = openS23Input(source)
                            stream.use { sendStreamToPc(id, it, source.sizeBytes, targetPath, config, activePc, activeA8) }
                        }
                        null
                    }
                    source.node == NodeId.PC && targetNode == NodeId.S23 -> {
                        val dest = if (isSafDest) {
                            File(context.cacheDir, "saf_stage_${id}_${source.name}").also { stagedTemp = it }
                        } else {
                            File(resolvedTargetDir, source.name)
                        }
                        dest.parentFile?.mkdirs()
                        val pulledViaBridge = tryPullViaPcBridge(id, source.fullPath, source.sizeBytes, dest, config, activePc)
                        if (!pulledViaBridge) {
                            pullFromPcToFile(id, source.fullPath, source.sizeBytes, dest, config, activePc, activeA8)
                        }
                        if (isSafDest) {
                            val safUri = writeFileToSafTree(Uri.parse(resolvedTargetDir), source.name, dest)
                            finalTargetPath = safUri.toString()
                            finalSafUri = safUri.toString()
                        }
                        if (isSafDest && onComplete == null) null else dest
                    }
                    source.node == NodeId.PC && targetNode == NodeId.A8 -> {
                        transferPcToA8Direct(id, source.fullPath, targetPath, config, activePc, activeA8)
                        null
                    }
                    source.node == NodeId.A8 && targetNode == NodeId.PC -> {
                        transferA8ToPcDirect(id, source.fullPath, targetPath, config, activePc, activeA8)
                        null
                    }
                    else -> null
                }
                updateTask(id) {
                    it.copy(
                        status = TransferStatus.COMPLETED,
                        targetPath = finalTargetPath,
                        safUriString = finalSafUri ?: it.safUriString,
                        transferredBytes = if (it.totalBytes > 0) it.totalBytes else it.transferredBytes,
                        message = if (isSafDest) "Saved to SAF folder" else "Done → $finalTargetPath"
                    )
                }
                onComplete?.invoke(pulledLocal)
            } catch (ce: CancellationException) {
                updateTask(id) { it.copy(status = TransferStatus.CANCELLED, message = "Cancelled") }
                throw ce
            } catch (e: Exception) {
                updateTask(id) { it.copy(status = TransferStatus.FAILED, message = e.message ?: "Transfer failed") }
            } finally {
                if (isSafDest && onComplete == null) {
                    stagedTemp?.delete()
                }
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
        return id
    }

    /**
     * Transfers an Android content URI (from ShareReceiverActivity or SAF picker) straight
     * to PC or Galaxy A8 using zero-timeout chunked streaming.
     */
    fun sendUriToNode(
        uri: Uri,
        targetNode: NodeId,
        targetDir: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?,
        customFileName: String? = null
    ): String {
        val (name, size) = queryUriMeta(uri)
        val finalName = customFileName?.ifBlank { name } ?: name
        val targetPath = if (targetDir == "/") "/$finalName" else "${targetDir.trimEnd('/')}/$finalName"
        val id = UUID.randomUUID().toString()
        addTask(
            TransferTask(
                id = id,
                fileName = finalName,
                sourceNode = NodeId.S23,
                sourcePath = uri.toString(),
                targetNode = targetNode,
                targetPath = targetPath,
                targetDir = targetDir,
                totalBytes = size,
                routeUsed = "Share → ${targetNode.shortLabel}",
                isSaf = true,
                safUriString = uri.toString(),
                isUriUpload = true
            )
        )
        val job = transferScope.launch {
            try {
                if (targetNode == NodeId.PC) {
                    val bridgeOk = trySendViaPcBridge(
                        taskId = id,
                        openStream = {
                            context.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("Unable to open shared content stream")
                        },
                        totalBytes = size,
                        remotePath = targetPath,
                        config = config,
                        activePc = activePc
                    )
                    if (bridgeOk) {
                        updateTask(id) {
                            it.copy(
                                status = TransferStatus.COMPLETED,
                                transferredBytes = if (it.totalBytes > 0) it.totalBytes else it.transferredBytes,
                                message = "Sent via PC Bridge → $targetPath"
                            )
                        }
                        return@launch
                    }
                }
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to open shared content stream")
                input.use { stream ->
                    if (targetNode == NodeId.A8) {
                        sendStreamToA8(id, stream, size, targetPath, config, activeA8, activePc)
                    } else {
                        sendStreamToPc(id, stream, size, targetPath, config, activePc, activeA8)
                    }
                }
                updateTask(id) {
                    it.copy(
                        status = TransferStatus.COMPLETED,
                        transferredBytes = if (it.totalBytes > 0) it.totalBytes else it.transferredBytes,
                        message = "Sent → $targetPath"
                    )
                }
            } catch (ce: CancellationException) {
                updateTask(id) { it.copy(status = TransferStatus.CANCELLED, message = "Cancelled") }
                throw ce
            } catch (e: Exception) {
                updateTask(id) { it.copy(status = TransferStatus.FAILED, message = e.message ?: "Share failed") }
            } finally {
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
        return id
    }

    private suspend fun sendStreamToA8(
        taskId: String,
        stream: InputStream,
        totalBytes: Long,
        remotePath: String,
        config: RingConfig,
        activeA8: ResolvedRoute?,
        activePc: ResolvedRoute?
    ) {
        val buf = ByteArray(chunkSize)
        var sent = 0L
        var chunkIndex = 0
        val startMs = SystemClock.elapsedRealtime()

        while (true) {
            coroutineContext.ensureActive()
            val read = readFullChunk(stream, buf)
            if (read <= 0) {
                if (chunkIndex == 0) {
                    // Empty file creation
                    repository.callA8Mcp(
                        config, activeA8, "put",
                        JSONObject().put("path", remotePath).put("data_b64", "").put("append", false)
                    )
                }
                break
            }
            val slice = if (read == buf.size) buf else buf.copyOf(read)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            val append = chunkIndex > 0
            val res = repository.callA8Mcp(
                config,
                activeA8,
                "put",
                JSONObject()
                    .put("path", remotePath)
                    .put("data_b64", b64)
                    .put("append", append)
            )
            if (!res.success) {
                // Pivot fallback via PC tunnel_a8 base64 write
                val op = if (append) ">>" else ">"
                val pRes = repository.runA8Shell(
                    config, activeA8, activePc,
                    "printf '%s' '$b64' | base64 -d $op ${shellQuote(remotePath)}",
                    forcePivotViaPc = true
                )
                if (!pRes.success) throw IllegalStateException("A8 put failed: ${res.textContent}")
            }
            sent += read
            chunkIndex++
            val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000.0).coerceAtLeast(0.05)
            updateTask(taskId) {
                it.copy(
                    transferredBytes = sent,
                    totalBytes = totalBytes.coerceAtLeast(sent),
                    speedMBps = (sent / (1024.0 * 1024.0)) / elapsedSec,
                    routeUsed = if (res.success) "a8-mcp put (${res.routeUsed})" else "Pivot via PC"
                )
            }
        }
    }

    private suspend fun pullFromA8ToFile(
        taskId: String,
        remotePath: String,
        totalBytes: Long,
        localDest: File,
        config: RingConfig,
        activeA8: ResolvedRoute?,
        activePc: ResolvedRoute?
    ) {
        var offset = 0L
        val startMs = SystemClock.elapsedRealtime()
        FileOutputStream(localDest, false).use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val res = repository.callA8Mcp(
                    config,
                    activeA8,
                    "get",
                    JSONObject()
                        .put("path", remotePath)
                        .put("offset", offset)
                        .put("length", chunkSize)
                )
                val raw = if (res.success) {
                    extractBase64FromResponse(res.textContent)
                } else {
                    // Pivot fallback: read chunk via PC -> A8 dd + base64
                    val pRes = repository.runA8Shell(
                        config, activeA8, activePc,
                        "dd if=${shellQuote(remotePath)} bs=$chunkSize skip=${offset / chunkSize} count=1 2>/dev/null | base64",
                        forcePivotViaPc = true
                    )
                    if (!pRes.success) throw IllegalStateException("A8 get failed: ${res.textContent}")
                    pRes.output.replace("\n", "").replace("\r", "").trim()
                }
                if (raw.isEmpty()) break
                val decoded = Base64.decode(raw, Base64.DEFAULT)
                if (decoded.isEmpty()) break
                out.write(decoded)
                offset += decoded.size
                val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000.0).coerceAtLeast(0.05)
                updateTask(taskId) {
                    it.copy(
                        transferredBytes = offset,
                        totalBytes = totalBytes.coerceAtLeast(offset),
                        speedMBps = (offset / (1024.0 * 1024.0)) / elapsedSec,
                        routeUsed = if (res.success) "a8-mcp get (${res.routeUsed})" else "Pivot via PC"
                    )
                }
                if (decoded.size < chunkSize) break
            }
        }
    }

    private suspend fun sendStreamToPc(
        taskId: String,
        stream: InputStream,
        totalBytes: Long,
        remotePath: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ) {
        val buf = ByteArray(chunkSize)
        var sent = 0L
        var chunkIndex = 0
        val startMs = SystemClock.elapsedRealtime()
        val quoted = shellQuote(remotePath)

        while (true) {
            coroutineContext.ensureActive()
            val read = readFullChunk(stream, buf)
            if (read <= 0) {
                if (chunkIndex == 0) {
                    val emptyPut = repository.callTunnelHub(
                        config, activePc, "tunnel_pc_put",
                        JSONObject().put("path", remotePath).put("data_b64", "").put("append", false)
                    )
                    if (!emptyPut.success) repository.runPcShell(config, activePc, activeA8, ": > $quoted")
                }
                break
            }
            val slice = if (read == buf.size) buf else buf.copyOf(read)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            val append = chunkIndex > 0
            val res = repository.callTunnelHub(
                config,
                activePc,
                "tunnel_pc_put",
                JSONObject()
                    .put("path", remotePath)
                    .put("data_b64", b64)
                    .put("append", append)
            )
            var routeLabel = "tunnel_pc_put (${res.routeUsed})"
            if (!res.success) {
                // Pivot fallback via A8 -> PC shell
                val op = if (append) ">>" else ">"
                val cmd = "mkdir -p \"\$(dirname $quoted)\" && printf '%s' '$b64' | base64 -d $op $quoted"
                val fallback = repository.runPcShell(config, activePc, activeA8, cmd, forcePivotViaA8 = true)
                if (!fallback.success) throw IllegalStateException("PC write failed: ${res.textContent}")
                routeLabel = fallback.routeUsed
            }
            sent += read
            chunkIndex++
            val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000.0).coerceAtLeast(0.05)
            updateTask(taskId) {
                it.copy(
                    transferredBytes = sent,
                    totalBytes = totalBytes.coerceAtLeast(sent),
                    speedMBps = (sent / (1024.0 * 1024.0)) / elapsedSec,
                    routeUsed = routeLabel
                )
            }
        }
    }

    private suspend fun pullFromPcToFile(
        taskId: String,
        remotePath: String,
        totalBytes: Long,
        localDest: File,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ) {
        var offset = 0L
        var chunkIndex = 0L
        val startMs = SystemClock.elapsedRealtime()
        val quoted = shellQuote(remotePath)

        FileOutputStream(localDest, false).use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val res = repository.callTunnelHub(
                    config,
                    activePc,
                    "tunnel_pc_get",
                    JSONObject()
                        .put("path", remotePath)
                        .put("offset", offset)
                        .put("length", chunkSize)
                )
                val raw: String
                val routeLabel: String
                if (res.success) {
                    raw = extractBase64FromResponse(res.textContent)
                    routeLabel = "tunnel_pc_get (${res.routeUsed})"
                } else {
                    val cmd = "dd if=$quoted bs=$chunkSize skip=$chunkIndex count=1 2>/dev/null | base64 -w 0"
                    val fallback = repository.runPcShell(config, activePc, activeA8, cmd, forcePivotViaA8 = true)
                    if (!fallback.success) throw IllegalStateException("PC read failed: ${res.textContent}")
                    raw = fallback.output.trim().replace("\n", "").replace("\r", "")
                    routeLabel = fallback.routeUsed
                }
                if (raw.isEmpty()) break
                val decoded = Base64.decode(raw, Base64.DEFAULT)
                if (decoded.isEmpty()) break
                out.write(decoded)
                offset += decoded.size
                chunkIndex++
                val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000.0).coerceAtLeast(0.05)
                updateTask(taskId) {
                    it.copy(
                        transferredBytes = offset,
                        totalBytes = totalBytes.coerceAtLeast(offset),
                        speedMBps = (offset / (1024.0 * 1024.0)) / elapsedSec,
                        routeUsed = routeLabel
                    )
                }
                if (decoded.size < chunkSize) break
            }
        }
    }

    /**
     * Direct binary HTTP PUT via PC Bridge (:8799 or /bridge/) when active, bypassing base64 overhead.
     */
    private suspend fun trySendViaPcBridge(
        taskId: String,
        openStream: () -> InputStream,
        totalBytes: Long,
        remotePath: String,
        config: RingConfig,
        activePc: ResolvedRoute?
    ): Boolean {
        val router = repository.router
        val routes = router.orderedPcRoutes(config, activePc)
        val encodedPath = URLEncoder.encode(remotePath, "UTF-8")
        for (r in routes) {
            val base = router.pcBridgeUrl(r, config).trimEnd('/')
            val (healthy, _) = router.probeHttp("$base/")
            if (!healthy) continue

            val ok = runCatching {
                val writeAttempt = AtomicInteger(0)
                val body = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength(): Long = if (totalBytes > 0) totalBytes else -1L
                    override fun writeTo(sink: BufferedSink) {
                        val attempt = writeAttempt.incrementAndGet()
                        val attemptStartMs = SystemClock.elapsedRealtime()
                        var lastUiUpdateMs = 0L
                        var sent = 0L
                        openStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                if (activeJobs[taskId]?.isActive == false) {
                                    throw CancellationException("Transfer cancelled")
                                }
                                sink.write(buf, 0, read)
                                sent += read
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastUiUpdateMs >= 150L || (totalBytes > 0 && sent >= totalBytes)) {
                                    lastUiUpdateMs = now
                                    val elapsedSec = ((now - attemptStartMs) / 1000.0).coerceAtLeast(0.05)
                                    val retryNote = if (attempt > 1) " • retry #$attempt" else ""
                                    updateTask(taskId) {
                                        it.copy(
                                            transferredBytes = sent,
                                            totalBytes = totalBytes.coerceAtLeast(sent),
                                            speedMBps = (sent / (1024.0 * 1024.0)) / elapsedSec,
                                            routeUsed = "PC Bridge HTTP (${r.kind.label})$retryNote"
                                        )
                                    }
                                }
                            }
                        }
                        val elapsedSec = ((SystemClock.elapsedRealtime() - attemptStartMs) / 1000.0).coerceAtLeast(0.05)
                        updateTask(taskId) {
                            it.copy(
                                transferredBytes = sent,
                                totalBytes = totalBytes.coerceAtLeast(sent),
                                speedMBps = (sent / (1024.0 * 1024.0)) / elapsedSec,
                                routeUsed = "PC Bridge HTTP (${r.kind.label})"
                            )
                        }
                    }
                }
                val req = Request.Builder()
                    .url("$base/file?path=$encodedPath")
                    .header("X-Target-Path", remotePath)
                    .put(body)
                    .build()
                HttpClients.commandClient.newCall(req).execute().use { resp ->
                    resp.isSuccessful
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /**
     * Direct binary HTTP GET via PC Bridge (:8799 or /bridge/) when active, bypassing base64 overhead.
     */
    private suspend fun tryPullViaPcBridge(
        taskId: String,
        remotePath: String,
        totalBytes: Long,
        localDest: File,
        config: RingConfig,
        activePc: ResolvedRoute?
    ): Boolean {
        val router = repository.router
        val routes = router.orderedPcRoutes(config, activePc)
        val encodedPath = URLEncoder.encode(remotePath, "UTF-8")
        for (r in routes) {
            val base = router.pcBridgeUrl(r, config).trimEnd('/')
            val (healthy, _) = router.probeHttp("$base/")
            if (!healthy) continue

            val ok = runCatching {
                val startMs = SystemClock.elapsedRealtime()
                val req = Request.Builder()
                    .url("$base/file?path=$encodedPath")
                    .header("X-Source-Path", remotePath)
                    .get()
                    .build()
                HttpClients.commandClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = resp.body ?: return@use false
                    val contentLen = body.contentLength().takeIf { it > 0 } ?: totalBytes
                    FileOutputStream(localDest, false).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var received = 0L
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                coroutineContext.ensureActive()
                                out.write(buf, 0, read)
                                received += read
                                val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000.0).coerceAtLeast(0.05)
                                updateTask(taskId) {
                                    it.copy(
                                        transferredBytes = received,
                                        totalBytes = contentLen.coerceAtLeast(received),
                                        speedMBps = (received / (1024.0 * 1024.0)) / elapsedSec,
                                        routeUsed = "PC Bridge HTTP (${r.kind.label})"
                                    )
                                }
                            }
                        }
                    }
                    true
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /**
     * Direct PC -> A8 pipe triggered on PC without bouncing bytes through S23.
     */
    private suspend fun transferPcToA8Direct(
        taskId: String,
        pcPath: String,
        a8Path: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ) {
        updateTask(taskId) { it.copy(routeUsed = "Direct PC → A8 pipe", message = "Piping directly...") }
        val cmd = """
            SRC=${shellQuote(pcPath)}
            DST=${shellQuote(a8Path)}
            if scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "${'$'}SRC" "root@${config.a8TailscaleIp}:${'$'}DST" 2>&1; then
                echo "DIRECT_SCP_OK"
            elif scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "${'$'}SRC" "root@${config.a8LanIp}:${'$'}DST" 2>&1; then
                echo "DIRECT_SCP_LAN_OK"
            else
                scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "${'$'}SRC" "root@${config.a8UsbIp}:${'$'}DST" 2>&1 && echo "DIRECT_SCP_USB_OK"
            fi
        """.trimIndent()
        val res = repository.runPcShell(config, activePc, activeA8, cmd)
        if (!res.success || (!res.output.contains("DIRECT_SCP_OK") && !res.output.contains("DIRECT_SCP_LAN_OK") && !res.output.contains("DIRECT_SCP_USB_OK"))) {
            throw IllegalStateException("Direct PC→A8 pipe failed: ${res.output}")
        }
    }

    /**
     * Direct A8 -> PC pipe triggered on PC via scp pull so large files bypass S23.
     */
    private suspend fun transferA8ToPcDirect(
        taskId: String,
        a8Path: String,
        pcPath: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ) {
        updateTask(taskId) { it.copy(routeUsed = "Direct A8 → PC pipe", message = "Pulling directly...") }
        val cmd = """
            SRC=${shellQuote(a8Path)}
            DST=${shellQuote(pcPath)}
            if scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "root@${config.a8TailscaleIp}:${'$'}SRC" "${'$'}DST" 2>&1; then
                echo "DIRECT_PULL_OK"
            elif scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "root@${config.a8LanIp}:${'$'}SRC" "${'$'}DST" 2>&1; then
                echo "DIRECT_PULL_LAN_OK"
            else
                scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=4 "root@${config.a8UsbIp}:${'$'}SRC" "${'$'}DST" 2>&1 && echo "DIRECT_PULL_USB_OK"
            fi
        """.trimIndent()
        val res = repository.runPcShell(config, activePc, activeA8, cmd)
        if (!res.success || (!res.output.contains("DIRECT_PULL_OK") && !res.output.contains("DIRECT_PULL_LAN_OK") && !res.output.contains("DIRECT_PULL_USB_OK"))) {
            throw IllegalStateException("Direct A8→PC pipe failed: ${res.output}")
        }
    }

    private suspend fun uploadBytesToPc(
        bytes: ByteArray,
        remotePath: String,
        config: RingConfig,
        activePc: ResolvedRoute?,
        activeA8: ResolvedRoute?
    ) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val res = repository.callTunnelHub(
            config, activePc, "tunnel_pc_put",
            JSONObject().put("path", remotePath).put("data_b64", b64).put("append", false)
        )
        if (!res.success) {
            val q = shellQuote(remotePath)
            val fallback = repository.runPcShell(config, activePc, activeA8, "printf '%s' '$b64' | base64 -d > $q")
            if (!fallback.success) throw IllegalStateException(res.textContent)
        }
    }

    private suspend fun uploadBytesToA8(
        bytes: ByteArray,
        remotePath: String,
        config: RingConfig,
        activeA8: ResolvedRoute?,
        activePc: ResolvedRoute?
    ) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val res = repository.callA8Mcp(
            config, activeA8, "put",
            JSONObject().put("path", remotePath).put("data_b64", b64).put("append", false)
        )
        if (!res.success) {
            val pRes = repository.runA8Shell(
                config, activeA8, activePc,
                "printf '%s' '$b64' | base64 -d > ${shellQuote(remotePath)}",
                forcePivotViaPc = true
            )
            if (!pRes.success) throw IllegalStateException(res.textContent)
        }
    }

    // ─── Android Outgoing FileProvider / SAF Share & Open ────────────────────

    fun shareLocalFile(file: File, chooserTitle: String = "Share from RingHub") {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        shareLocalUri(uri, file.name, chooserTitle)
    }

    fun openLocalFile(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        openLocalUri(uri, file.name)
    }

    fun shareLocalUri(uri: Uri, name: String, chooserTitle: String = "Share from RingHub") {
        val mime = guessMime(name)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun openLocalUri(uri: Uri, name: String) {
        val mime = guessMime(name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private fun writeFileToSafTree(treeOrDocUri: Uri, fileName: String, sourceFile: File): Uri {
        val parentUri = if (DocumentsContract.isDocumentUri(context, treeOrDocUri)) {
            treeOrDocUri
        } else {
            DocumentsContract.buildDocumentUriUsingTree(
                treeOrDocUri,
                DocumentsContract.getTreeDocumentId(treeOrDocUri)
            )
        }
        val mime = guessMime(fileName).let { if (it == "*/*") "application/octet-stream" else it }
        val existingUri = runCatching {
            listSafDirectory(treeOrDocUri).firstOrNull { !it.isDirectory && it.name == fileName }?.fullPath?.let(Uri::parse)
        }.getOrNull()
        val destUri = existingUri
            ?: DocumentsContract.createDocument(context.contentResolver, parentUri, mime, fileName)
            ?: throw IllegalStateException("Unable to create document '$fileName' in SAF folder")
        val out = context.contentResolver.openOutputStream(destUri, "wt")
            ?: context.contentResolver.openOutputStream(destUri, "w")
            ?: throw IllegalStateException("Unable to write SAF output stream")
        out.use { output ->
            FileInputStream(sourceFile).use { input ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        return destUri
    }

    private fun openS23Input(entry: FileEntry): InputStream {
        return if (entry.isSaf) {
            context.contentResolver.openInputStream(Uri.parse(entry.fullPath))
                ?: throw IllegalStateException("Cannot open SAF file")
        } else {
            FileInputStream(File(entry.fullPath))
        }
    }

    fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = "shared_${System.currentTimeMillis()}"
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                    size = c.getLong(1)
                }
            }
        }
        return name to size
    }

    private fun readFullChunk(stream: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val r = stream.read(buf, total, buf.size - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    private fun extractBase64FromResponse(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = JSONObject(trimmed)
                return obj.optString("data_b64", obj.optString("data", obj.optString("content", ""))).trim()
            }
        }
        return trimmed.replace("\n", "").replace("\r", "")
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext == "apk") return "application/vnd.android.package-archive"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        const val APP_DOWNLOADS_ALIAS = "app://downloads"
        const val MAX_TEXT_READ_BYTES = 1_048_576 // 1 MiB safe text viewer cap

        fun shellQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

        internal fun inspectTextBytes(
            bytes: ByteArray,
            reportedTotalSize: Long = bytes.size.toLong(),
            maxBytes: Int = MAX_TEXT_READ_BYTES
        ): String {
            val sampleLen = minOf(bytes.size, 8192)
            for (i in 0 until sampleLen) {
                if (bytes[i] == 0.toByte()) {
                    throw IllegalStateException(
                        "Binary file detected (${maxOf(reportedTotalSize, bytes.size.toLong())}B). Open externally or share instead."
                    )
                }
            }
            val truncated = bytes.size > maxBytes || reportedTotalSize > maxBytes
            val textBytes = if (bytes.size > maxBytes) bytes.copyOf(maxBytes) else bytes
            val decoded = String(textBytes, Charsets.UTF_8)
            return if (truncated) {
                val totalLabel = maxOf(reportedTotalSize, bytes.size.toLong()) / 1024L
                "$decoded\n\n[Truncated preview: showing first ${maxBytes / 1024} KiB of ~${totalLabel} KiB. Download to view full file.]"
            } else {
                decoded
            }
        }
    }
}
