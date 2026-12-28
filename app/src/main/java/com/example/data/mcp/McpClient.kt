package com.example.data.mcp

import android.os.SystemClock
import com.example.data.model.McpCallResult
import com.example.data.model.McpToolParam
import com.example.data.model.McpToolSchema
import com.example.data.network.HttpClients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Native Streamable-HTTP MCP JSON-RPC 2.0 Client.
 * - Sends `Accept: application/json, text/event-stream` and `Content-Type: application/json`.
 * - Persists `Mcp-Session-Id` response header per endpoint URL.
 * - Automatically performs `initialize` + `notifications/initialized` once per session.
 * - Parses both plain `application/json` and Server-Sent Events (`text/event-stream` `data:` frames).
 * - Zero artificial read/write/call timeouts via `HttpClients.commandClient`.
 */
class McpClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val sessions = ConcurrentHashMap<String, String>()
    private val initializedUrls = ConcurrentHashMap.newKeySet<String>()
    private val idGen = AtomicInteger(1)

    fun invalidateSession(url: String) {
        val key = normalizeUrl(url)
        sessions.remove(key)
        initializedUrls.remove(key)
    }

    suspend fun ensureInitialized(url: String): Result<Unit> = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(url)
        if (initializedUrls.contains(normalized)) {
            return@withContext Result.success(Unit)
        }
        runCatching {
            val initPayload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", idGen.getAndIncrement())
                .put("method", "initialize")
                .put(
                    "params",
                    JSONObject()
                        .put("protocolVersion", "2025-03-26")
                        .put("capabilities", JSONObject())
                        .put(
                            "clientInfo",
                            JSONObject()
                                .put("name", "ringhub-s23")
                                .put("version", "1.0")
                        )
                )
            val initResp = postRpc(normalized, initPayload, expectResponseBody = true)
            if (initResp.has("error")) {
                val err = initResp.optJSONObject("error")?.optString("message") ?: initResp.optString("error")
                throw IOException("MCP initialize failed: $err")
            }

            // Send notifications/initialized (best-effort; servers may return 202/204 empty)
            val notifPayload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "notifications/initialized")
            runCatching { postRpc(normalized, notifPayload, expectResponseBody = false) }
            initializedUrls.add(normalized)
            Unit
        }
    }

    suspend fun listTools(url: String): Result<List<McpToolSchema>> = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(url)
        runCatching {
            ensureInitialized(normalized).getOrThrow()
            val payload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", idGen.getAndIncrement())
                .put("method", "tools/list")
                .put("params", JSONObject())

            val resp = executeWithSessionRetry(normalized, payload)
            if (resp.has("error")) {
                throw IOException("tools/list error: ${resp.optJSONObject("error")?.toString() ?: resp.optString("error")}")
            }
            val toolsArr = resp.optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
            val list = mutableListOf<McpToolSchema>()
            for (i in 0 until toolsArr.length()) {
                val toolObj = toolsArr.optJSONObject(i) ?: continue
                val schemaObj = toolObj.optJSONObject("inputSchema") ?: JSONObject()
                list += McpToolSchema(
                    name = toolObj.optString("name", "unknown"),
                    description = toolObj.optString("description", ""),
                    inputSchemaJson = schemaObj.toString(2),
                    properties = extractParams(schemaObj)
                )
            }
            list.sortedBy { it.name }
        }
    }

    suspend fun callTool(
        url: String,
        toolName: String,
        arguments: JSONObject,
        routeLabel: String = ""
    ): McpCallResult = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(url)
        val start = SystemClock.elapsedRealtime()
        try {
            ensureInitialized(normalized).getOrThrow()
            val payload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", idGen.getAndIncrement())
                .put("method", "tools/call")
                .put(
                    "params",
                    JSONObject()
                        .put("name", toolName)
                        .put("arguments", arguments)
                )

            val resp = executeWithSessionRetry(normalized, payload)
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            if (resp.has("error")) {
                val errObj = resp.optJSONObject("error")
                val errMsg = errObj?.optString("message") ?: resp.opt("error").toString()
                return@withContext McpCallResult(
                    success = false,
                    textContent = errMsg,
                    rawJson = resp.toString(2),
                    routeUsed = routeLabel,
                    elapsedMs = elapsed,
                    error = errMsg
                )
            }
            val resultObj = resp.optJSONObject("result")
            val isError = resultObj?.optBoolean("isError", false) ?: false
            val (text, imageB64) = extractContent(resultObj)
            McpCallResult(
                success = !isError,
                textContent = text,
                rawJson = resp.toString(2),
                base64Image = imageB64,
                routeUsed = routeLabel,
                elapsedMs = elapsed,
                error = if (isError) text else null
            )
        } catch (e: Exception) {
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            McpCallResult(
                success = false,
                textContent = e.message ?: e::class.java.simpleName,
                rawJson = "",
                routeUsed = routeLabel,
                elapsedMs = elapsed,
                error = e.message ?: e::class.java.simpleName
            )
        }
    }

    private fun executeWithSessionRetry(url: String, payload: JSONObject): JSONObject {
        return try {
            postRpc(url, payload, expectResponseBody = true)
        } catch (e: SessionExpiredException) {
            invalidateSession(url)
            val initPayload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", idGen.getAndIncrement())
                .put("method", "initialize")
                .put(
                    "params",
                    JSONObject()
                        .put("protocolVersion", "2025-03-26")
                        .put("capabilities", JSONObject())
                        .put("clientInfo", JSONObject().put("name", "ringhub-s23").put("version", "1.0"))
                )
            postRpc(url, initPayload, expectResponseBody = true)
            runCatching {
                postRpc(
                    url,
                    JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"),
                    expectResponseBody = false
                )
            }
            initializedUrls.add(url)
            postRpc(url, payload, expectResponseBody = true)
        }
    }

    private class SessionExpiredException(message: String) : IOException(message)

    private fun postRpc(
        url: String,
        payload: JSONObject,
        expectResponseBody: Boolean
    ): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(payload.toString().toRequestBody(jsonMediaType))

        sessions[url]?.let { sid ->
            if (sid.isNotBlank()) builder.header("Mcp-Session-Id", sid)
        }
        if (url.contains("ngrok", ignoreCase = true)) {
            builder.header("ngrok-skip-browser-warning", "1")
        }

        HttpClients.commandClient.newCall(builder.build()).execute().use { resp ->
            val newSid = resp.header("Mcp-Session-Id") ?: resp.header("mcp-session-id")
            if (!newSid.isNullOrBlank()) {
                sessions[url] = newSid
            }

            if (resp.code == 404 && expectResponseBody && sessions.containsKey(url)) {
                throw SessionExpiredException("MCP session expired (HTTP 404)")
            }

            val bodyStr = resp.body?.string().orEmpty()

            if (!resp.isSuccessful) {
                if (resp.code in listOf(400, 404) && bodyStr.contains("session", ignoreCase = true)) {
                    throw SessionExpiredException("MCP session error (${resp.code}): $bodyStr")
                }
                throw IOException("HTTP ${resp.code}: ${bodyStr.take(600)}")
            }

            if (!expectResponseBody || bodyStr.isBlank()) {
                return JSONObject()
            }

            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            return if (contentType.contains("text/event-stream") || bodyStr.trimStart().startsWith("event:") || bodyStr.trimStart().startsWith("data:")) {
                parseSseJson(bodyStr)
            } else {
                JSONObject(bodyStr)
            }
        }
    }

    /**
     * Parses Server-Sent Events (`text/event-stream`) by collecting lines starting with `data:`
     * and returning the last valid JSON object payload.
     */
    private fun parseSseJson(sseBody: String): JSONObject {
        val dataPayloads = mutableListOf<String>()
        val currentBlock = StringBuilder()

        for (rawLine in sseBody.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            when {
                line.startsWith("data:") -> {
                    val chunk = line.removePrefix("data:").trimStart()
                    if (currentBlock.isNotEmpty()) currentBlock.append('\n')
                    currentBlock.append(chunk)
                }
                line.isBlank() -> {
                    if (currentBlock.isNotEmpty()) {
                        dataPayloads += currentBlock.toString().trim()
                        currentBlock.clear()
                    }
                }
            }
        }
        if (currentBlock.isNotEmpty()) {
            dataPayloads += currentBlock.toString().trim()
        }

        // Prefer the last valid JSON-RPC object payload
        for (candidate in dataPayloads.asReversed()) {
            if (candidate == "[DONE]" || candidate.isBlank()) continue
            val parsed = runCatching { JSONObject(candidate) }.getOrNull()
            if (parsed != null) return parsed
        }
        throw IOException("No valid JSON payload found in SSE stream: ${sseBody.take(300)}")
    }

    private fun extractContent(resultObj: JSONObject?): Pair<String, String?> {
        if (resultObj == null) return "" to null
        val contentArr = resultObj.optJSONArray("content")
        val textParts = mutableListOf<String>()
        var imageB64: String? = null

        if (contentArr != null && contentArr.length() > 0) {
            for (i in 0 until contentArr.length()) {
                val item = contentArr.optJSONObject(i) ?: continue
                when (item.optString("type")) {
                    "text" -> textParts += item.optString("text", "")
                    "image" -> {
                        val data = item.optString("data", "")
                        if (data.isNotBlank()) imageB64 = data
                    }
                    else -> textParts += item.toString()
                }
            }
        } else {
            val structured = resultObj.opt("structuredContent")
            if (structured != null) {
                textParts += structured.toString()
            } else if (resultObj.length() > 0) {
                textParts += resultObj.toString(2)
            }
        }
        val combined = textParts.joinToString("\n")
        // Also detect raw data:image/...;base64,... or JSON containing base64 png inside text
        if (imageB64 == null) {
            val trimmed = combined.trim()
            if (trimmed.startsWith("data:image/") && trimmed.contains("base64,")) {
                imageB64 = trimmed.substringAfter("base64,").trim()
            } else if (trimmed.startsWith("{")) {
                runCatching {
                    val obj = JSONObject(trimmed)
                    val maybeB64 = obj.optString("data", "").ifBlank {
                        obj.optString("image_base64", "").ifBlank {
                            obj.optString("screenshot_base64", "")
                        }
                    }
                    if (maybeB64.length > 200) imageB64 = maybeB64
                }
            }
        }
        return combined to imageB64
    }

    private fun extractParams(schemaObj: JSONObject): List<McpToolParam> {
        val props = schemaObj.optJSONObject("properties") ?: return emptyList()
        val requiredSet = mutableSetOf<String>()
        val reqArr = schemaObj.optJSONArray("required")
        if (reqArr != null) {
            for (i in 0 until reqArr.length()) {
                requiredSet += reqArr.optString(i)
            }
        }
        val list = mutableListOf<McpToolParam>()
        props.keys().forEach { key ->
            val p = props.optJSONObject(key) ?: return@forEach
            val enumArr = p.optJSONArray("enum")
            val enums = if (enumArr != null) {
                (0 until enumArr.length()).map { enumArr.optString(it) }
            } else emptyList()
            list += McpToolParam(
                name = key,
                type = p.optString("type", "string"),
                description = p.optString("description", ""),
                required = requiredSet.contains(key),
                enumValues = enums,
                defaultValue = if (p.has("default") && !p.isNull("default")) p.opt("default").toString() else ""
            )
        }
        return list.sortedWith(compareByDescending<McpToolParam> { it.required }.thenBy { it.name })
    }

    private fun normalizeUrl(raw: String): String = raw.trim()
}
