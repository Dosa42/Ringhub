package com.example.data.network

import com.example.data.model.PtyHostOption
import com.example.data.model.RingConfig
import com.example.data.model.WsPtyStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Native OkHttp WebSocket client for RingHub Web PTY (`WS /ws/pty`)
 * acting as a rock-solid fallback alongside the xterm.js WebView.
 */
class WsPtyClient {
    private val ansiRegex = Regex("""\u001B\[[0-9;?]*[A-Za-z]|\u001B\][^\u0007]*\u0007|\u001B[()][A-Za-z0-9]|\r""")
    private val maxBufferChars = 48_000

    private var socket: WebSocket? = null

    private val _status = MutableStateFlow(WsPtyStatus.DISCONNECTED)
    val status: StateFlow<WsPtyStatus> = _status.asStateFlow()

    private val _outputBuffer = MutableStateFlow("")
    val outputBuffer: StateFlow<String> = _outputBuffer.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _activeEndpoint = MutableStateFlow("")
    val activeEndpoint: StateFlow<String> = _activeEndpoint.asStateFlow()

    fun buildWsUrl(
        baseHttpUrl: String,
        hostOption: PtyHostOption,
        cols: Int = 80,
        rows: Int = 28
    ): String {
        val cleanBase = baseHttpUrl.trim().trimEnd('/')
        val wsBase = when {
            cleanBase.startsWith("https://") -> "wss://" + cleanBase.removePrefix("https://")
            cleanBase.startsWith("http://") -> "ws://" + cleanBase.removePrefix("http://")
            cleanBase.startsWith("ws://") || cleanBase.startsWith("wss://") -> cleanBase
            else -> "ws://$cleanBase"
        }
        val path = if (wsBase.endsWith("/ws/pty")) "" else "/ws/pty"
        return if (hostOption.mode == "ssh" && hostOption.target.isNotBlank()) {
            val encodedTarget = URLEncoder.encode(hostOption.target, "UTF-8")
            "$wsBase$path?mode=ssh&target=$encodedTarget&port=${hostOption.port}&cols=$cols&rows=$rows"
        } else {
            "$wsBase$path?mode=local&cols=$cols&rows=$rows"
        }
    }

    fun connect(
        baseHttpUrl: String,
        hostOption: PtyHostOption,
        cols: Int = 80,
        rows: Int = 28
    ) {
        disconnect()
        val wsUrl = buildWsUrl(baseHttpUrl, hostOption, cols, rows)
        _activeEndpoint.value = wsUrl
        _errorMessage.value = null
        _status.value = WsPtyStatus.CONNECTING
        appendOutput("[Connecting to $wsUrl]\n")

        val req = Request.Builder().url(wsUrl).build()
        socket = HttpClients.commandClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _status.value = WsPtyStatus.CONNECTED
                _errorMessage.value = null
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val payload = extractFrameText(text)
                if (payload.isNotEmpty()) {
                    appendOutput(stripAnsi(payload))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                _status.value = WsPtyStatus.DISCONNECTED
                appendOutput("\n[PTY closed: $code $reason]\n")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _status.value = WsPtyStatus.ERROR
                val msg = t.message ?: response?.message ?: "WebSocket connection failed"
                _errorMessage.value = msg
                appendOutput("\n[PTY error: $msg]\n")
            }
        })
    }

    fun disconnect() {
        socket?.close(1000, "Client disconnected")
        socket = null
        if (_status.value != WsPtyStatus.DISCONNECTED) {
            _status.value = WsPtyStatus.DISCONNECTED
        }
    }

    fun sendInput(raw: String): Boolean {
        val ws = socket ?: return false
        return ws.send(raw)
    }

    fun clearBuffer() {
        _outputBuffer.value = ""
    }

    suspend fun fetchHosts(baseHttpUrl: String, config: RingConfig): List<PtyHostOption> = withContext(Dispatchers.IO) {
        val defaults = mutableListOf(
            PtyHostOption("local", "local bash", "local"),
            PtyHostOption("jackpotlte", "ssh jackpotlte", "ssh", config.a8TailscaleIp, 22),
            PtyHostOption("omarchy", "ssh omarchy", "ssh", config.pcTailscaleIp, 22)
        )
        config.sshAliases.forEach { (alias, targetPort) ->
            if (defaults.none { it.id == alias }) {
                val host = targetPort.substringBefore(":")
                val port = targetPort.substringAfter(":", "22").toIntOrNull() ?: 22
                defaults += PtyHostOption(alias, "ssh $alias", "ssh", host, port)
            }
        }
        runCatching {
            val url = "${baseHttpUrl.trimEnd('/')}/api/hosts"
            val req = Request.Builder().url(url).get().build()
            HttpClients.probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use defaults
                val body = resp.body?.string().orEmpty()
                val arr = if (body.trimStart().startsWith("[")) {
                    JSONArray(body)
                } else {
                    JSONObject(body).optJSONArray("hosts") ?: JSONArray()
                }
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    val (alias, target, port) = when (item) {
                        is JSONObject -> Triple(
                            item.optString("alias").ifBlank { item.optString("name", item.optString("host")) },
                            item.optString("host").ifBlank { item.optString("ip", item.optString("target")) },
                            item.optInt("port", 22)
                        )
                        else -> Triple(item.toString(), item.toString(), 22)
                    }
                    if (alias.isNotBlank() && defaults.none { it.id == alias }) {
                        defaults += PtyHostOption(alias, "ssh $alias", "ssh", target.ifBlank { alias }, port)
                    }
                }
                defaults
            }
        }.getOrDefault(defaults)
    }

    private fun extractFrameText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            val parsed = runCatching {
                val obj = JSONObject(trimmed)
                obj.optString("data").ifBlank { obj.optString("output") }
            }.getOrNull()
            if (!parsed.isNullOrEmpty()) return parsed
        }
        return raw
    }

    private fun stripAnsi(s: String): String = ansiRegex.replace(s, "")

    private fun appendOutput(chunk: String) {
        val combined = _outputBuffer.value + chunk
        _outputBuffer.value = if (combined.length > maxBufferChars) {
            combined.takeLast(maxBufferChars)
        } else {
            combined
        }
    }
}
