package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.NodeId
import com.example.data.model.RingConfig
import com.example.ui.theme.AmberPivot
import com.example.ui.theme.CyanLink
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MonoFont
import com.example.ui.theme.RingHubTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as RingHubApp
        val container = app.container

        val sharedUris = extractSharedUris(intent)
        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)

        setContent {
            var config by remember { mutableStateOf(RingConfig()) }
            val scope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                config = container.configStore.configFlow.first()
            }

            RingHubTheme(amoledMode = config.amoledDarkMode, darkTheme = config.useDarkTheme) {
                ShareSheetContent(
                    sharedUris = sharedUris,
                    sharedText = sharedText,
                    config = config,
                    onDismiss = { finish() },
                    onSendToNodes = { targets, pcDir, a8Dir ->
                        scope.launch {
                            val (pcRoute, a8Route) = container.transportRouter.resolveAll(config)
                            if (sharedUris.isNotEmpty()) {
                                sharedUris.forEach { uri ->
                                    if (targets.contains(NodeId.PC)) {
                                        container.transferManager.sendUriToNode(uri, NodeId.PC, pcDir, config, pcRoute, a8Route)
                                    }
                                    if (targets.contains(NodeId.A8)) {
                                        container.transferManager.sendUriToNode(uri, NodeId.A8, a8Dir, config, pcRoute, a8Route)
                                    }
                                }
                                Toast.makeText(
                                    this@ShareReceiverActivity,
                                    "Queued ${sharedUris.size} file(s) → ${targets.joinToString("+") { it.shortLabel }}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else if (!sharedText.isNullOrBlank()) {
                                val escaped = sharedText.replace("'", "'\"'\"'")
                                if (targets.contains(NodeId.PC)) {
                                    container.ringRepository.callOmarchy(
                                        config, pcRoute, "omarchy_clipboard_write",
                                        JSONObject().put("text", sharedText)
                                    )
                                }
                                if (targets.contains(NodeId.A8)) {
                                    container.ringRepository.runA8Shell(
                                        config, a8Route, pcRoute,
                                        "printf '%s\\n' '$escaped' > ${a8Dir.trimEnd('/')}/shared_text.txt"
                                    )
                                }
                                Toast.makeText(this@ShareReceiverActivity, "Sent text into Ring", Toast.LENGTH_SHORT).show()
                            }
                            finish()
                        }
                    },
                    onSendClipboardOnly = {
                        if (!sharedText.isNullOrBlank()) {
                            scope.launch {
                                val (pcRoute, _) = container.transportRouter.resolveAll(config)
                                val r = container.ringRepository.callOmarchy(
                                    config, pcRoute, "omarchy_clipboard_write",
                                    JSONObject().put("text", sharedText)
                                )
                                Toast.makeText(
                                    this@ShareReceiverActivity,
                                    if (r.success) "Copied to PC clipboard" else "Clipboard failed: ${r.textContent}",
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }
                        }
                    }
                )
            }
        }
    }

    private fun extractSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list.orEmpty()
            }
            else -> emptyList()
        }
    }
}

@Composable
private fun ShareSheetContent(
    sharedUris: List<Uri>,
    sharedText: String?,
    config: RingConfig,
    onDismiss: () -> Unit,
    onSendToNodes: (List<NodeId>, String, String) -> Unit,
    onSendClipboardOnly: () -> Unit
) {
    var mode by remember { mutableStateOf("BOTH") } // PC, A8, BOTH
    var pcDir by remember(config.defaultPcDownloadDir) { mutableStateOf(config.defaultPcDownloadDir) }
    var a8Dir by remember(config.defaultA8DownloadDir) { mutableStateOf(config.defaultA8DownloadDir) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, EmeraldOnline.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Send into Ring", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            text = when {
                                sharedUris.isNotEmpty() -> "${sharedUris.size} shared file(s) ready"
                                !sharedText.isNullOrBlank() -> "Shared text / URL"
                                else -> "Nothing to share"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanLink
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                if (!sharedText.isNullOrBlank() && sharedUris.isEmpty()) {
                    Text(
                        text = sharedText,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("PC" to "omarchy PC", "A8" to "Galaxy A8", "BOTH" to "Both").forEach { (id, label) ->
                        FilterChip(
                            selected = mode == id,
                            onClick = { mode = id },
                            label = { Text(label) }
                        )
                    }
                }

                if (mode == "PC" || mode == "BOTH") {
                    OutlinedTextField(
                        value = pcDir,
                        onValueChange = { pcDir = it },
                        label = { Text("PC destination folder") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (mode == "A8" || mode == "BOTH") {
                    OutlinedTextField(
                        value = a8Dir,
                        onValueChange = { a8Dir = it },
                        label = { Text("A8 destination folder") },
                        textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFont),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!sharedText.isNullOrBlank() && sharedUris.isEmpty()) {
                        OutlinedButton(
                            onClick = onSendClipboardOnly,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("PC Clipboard")
                        }
                    }
                    Button(
                        onClick = {
                            val targets = when (mode) {
                                "PC" -> listOf(NodeId.PC)
                                "A8" -> listOf(NodeId.A8)
                                else -> listOf(NodeId.PC, NodeId.A8)
                            }
                            onSendToNodes(targets, pcDir, a8Dir)
                        },
                        enabled = sharedUris.isNotEmpty() || !sharedText.isNullOrBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldOnline),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send Now", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
