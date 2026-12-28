package com.example.data.ai

import com.example.data.model.AgentTraceStep
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.util.UUID

/**
 * Streaming SSE & NDJSON parsers shared across Claude API, NVIDIA NIM (OpenAI-compatible),
 * and Claude Code CLI backends so partial text and tool calls render incrementally.
 */
internal object AgentStreamParsers {

    data class ParsedSseResult(
        val assistantContentBlocks: JSONArray,
        val text: String
    )

    data class ParsedOpenAiStreamResult(
        val assistantMessage: JSONObject,
        val text: String,
        val toolCalls: JSONArray
    )

    fun detectImageMimeType(base64: String): String {
        val trimmed = base64.trim()
        if (trimmed.startsWith("data:image/")) {
            val mime = trimmed.substringAfter("data:").substringBefore(";").trim()
            if (mime.isNotBlank()) return mime
        }
        val raw = trimmed.substringAfter("base64,", trimmed)
        return when {
            raw.startsWith("/9j/") -> "image/jpeg"
            raw.startsWith("UklGR") -> "image/webp"
            raw.startsWith("R0lGOD") -> "image/gif"
            else -> "image/png"
        }
    }

    fun stripDataUriPrefix(base64: String): String =
        base64.substringAfter("base64,", base64).trim().replace("\n", "").replace("\r", "")

    fun parseAnthropicSseStream(
        reader: BufferedReader,
        onTextDelta: (String) -> Unit
    ): ParsedSseResult {
        class BlockState(val type: String, val id: String = "", val name: String = "") {
            val textBuf = StringBuilder()
            val jsonBuf = StringBuilder()
        }

        val blocksByIndex = linkedMapOf<Int, BlockState>()
        val textSoFar = StringBuilder()

        reader.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("data:")) return@forEachLine
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEachLine
            val ev = runCatching { JSONObject(payload) }.getOrNull() ?: return@forEachLine

            when (ev.optString("type")) {
                "content_block_start" -> {
                    val idx = ev.optInt("index", blocksByIndex.size)
                    val cb = ev.optJSONObject("content_block") ?: return@forEachLine
                    val cbType = cb.optString("type")
                    val state = BlockState(
                        type = cbType,
                        id = cb.optString("id"),
                        name = cb.optString("name")
                    )
                    if (cbType == "text") {
                        val initial = cb.optString("text")
                        if (initial.isNotEmpty()) {
                            state.textBuf.append(initial)
                            textSoFar.append(initial)
                            onTextDelta(textSoFar.toString())
                        }
                    } else if (cbType == "tool_use") {
                        cb.optJSONObject("input")?.takeIf { it.length() > 0 }?.let {
                            state.jsonBuf.append(it.toString())
                        }
                    }
                    blocksByIndex[idx] = state
                }
                "content_block_delta" -> {
                    val idx = ev.optInt("index", -1)
                    val delta = ev.optJSONObject("delta") ?: return@forEachLine
                    val state = blocksByIndex[idx] ?: return@forEachLine
                    when (delta.optString("type")) {
                        "text_delta" -> {
                            val t = delta.optString("text")
                            if (t.isNotEmpty()) {
                                state.textBuf.append(t)
                                textSoFar.append(t)
                                onTextDelta(textSoFar.toString())
                            }
                        }
                        "input_json_delta" -> {
                            state.jsonBuf.append(delta.optString("partial_json"))
                        }
                    }
                }
                "error" -> {
                    val errMsg = ev.optJSONObject("error")?.optString("message") ?: ev.toString()
                    throw IllegalStateException("Claude SSE error: $errMsg")
                }
            }
        }

        val contentArr = JSONArray()
        blocksByIndex.entries.sortedBy { it.key }.forEach { (_, state) ->
            when (state.type) {
                "text" -> {
                    contentArr.put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", state.textBuf.toString())
                    )
                }
                "tool_use" -> {
                    val inputObj = runCatching {
                        val raw = state.jsonBuf.toString().trim()
                        if (raw.isEmpty()) JSONObject() else JSONObject(raw)
                    }.getOrDefault(JSONObject())
                    contentArr.put(
                        JSONObject()
                            .put("type", "tool_use")
                            .put("id", state.id.ifBlank { UUID.randomUUID().toString() })
                            .put("name", state.name)
                            .put("input", inputObj)
                    )
                }
            }
        }
        return ParsedSseResult(contentArr, textSoFar.toString())
    }

    fun parseOpenAiSseStream(
        reader: BufferedReader,
        onTextDelta: (String) -> Unit
    ): ParsedOpenAiStreamResult {
        class ToolAcc(var id: String = "", var name: String = "") {
            val args = StringBuilder()
        }

        val textBuf = StringBuilder()
        val toolCallsByIndex = linkedMapOf<Int, ToolAcc>()

        reader.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("data:")) return@forEachLine
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEachLine
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@forEachLine
            val choices = obj.optJSONArray("choices") ?: return@forEachLine
            val choice = choices.optJSONObject(0) ?: return@forEachLine
            val delta = choice.optJSONObject("delta") ?: return@forEachLine

            val content = delta.optString("content", "").takeIf { it != "null" && delta.has("content") }
            if (!content.isNullOrEmpty()) {
                textBuf.append(content)
                onTextDelta(textBuf.toString())
            }

            val deltaTools = delta.optJSONArray("tool_calls")
            if (deltaTools != null) {
                for (i in 0 until deltaTools.length()) {
                    val tc = deltaTools.optJSONObject(i) ?: continue
                    val idx = tc.optInt("index", i)
                    val acc = toolCallsByIndex.getOrPut(idx) { ToolAcc() }
                    tc.optString("id").takeIf { it.isNotBlank() && it != "null" }?.let { acc.id = it }
                    val fn = tc.optJSONObject("function")
                    if (fn != null) {
                        fn.optString("name").takeIf { it.isNotBlank() && it != "null" }?.let { acc.name += it }
                        fn.optString("arguments").takeIf { it != "null" && fn.has("arguments") }?.let { acc.args.append(it) }
                    }
                }
            }
        }

        val toolCallsArr = JSONArray()
        toolCallsByIndex.entries.sortedBy { it.key }.forEach { (_, acc) ->
            if (acc.name.isNotBlank()) {
                toolCallsArr.put(
                    JSONObject()
                        .put("id", acc.id.ifBlank { UUID.randomUUID().toString() })
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", acc.name)
                                .put("arguments", acc.args.toString().ifBlank { "{}" })
                        )
                )
            }
        }

        val assistantMsg = JSONObject()
            .put("role", "assistant")
            .put("content", if (textBuf.isNotEmpty()) textBuf.toString() else JSONObject.NULL)
        if (toolCallsArr.length() > 0) {
            assistantMsg.put("tool_calls", toolCallsArr)
        }
        return ParsedOpenAiStreamResult(assistantMsg, textBuf.toString(), toolCallsArr)
    }

    /**
     * Parses a single NDJSON line emitted by `claude -p --output-format stream-json --verbose`,
     * mutating live trace steps & text buffers for incremental UI updates.
     */
    fun applyClaudeCliNdjsonLine(
        line: String,
        routeUsed: String,
        parsedSteps: MutableList<AgentTraceStep>,
        liveText: StringBuilder,
        currentModel: String,
        currentResult: String
    ): Pair<String, String> {
        var model = currentModel
        var resultText = currentResult
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return model to resultText
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return model to resultText

        when (obj.optString("type")) {
            "system" -> {
                val m = obj.optString("model")
                if (m.isNotBlank()) model = m
            }
            "assistant" -> {
                val msg = obj.optJSONObject("message")
                val m = msg?.optString("model").orEmpty()
                if (m.isNotBlank()) model = m
                val contentArr = msg?.optJSONArray("content")
                if (contentArr != null) {
                    for (i in 0 until contentArr.length()) {
                        val block = contentArr.optJSONObject(i) ?: continue
                        when (block.optString("type")) {
                            "text" -> {
                                val t = block.optString("text")
                                if (t.isNotBlank()) {
                                    if (liveText.isNotEmpty()) liveText.append("\n")
                                    liveText.append(t)
                                }
                            }
                            "tool_use" -> {
                                val tName = block.optString("name", "tool")
                                val tId = block.optString("id", UUID.randomUUID().toString())
                                val inputStr = block.optJSONObject("input")?.toString() ?: "{}"
                                if (parsedSteps.none { it.id == tId }) {
                                    parsedSteps += AgentTraceStep(
                                        id = tId,
                                        toolName = "claude:$tName",
                                        nodeLabel = "PC",
                                        routeUsed = routeUsed,
                                        argsSummary = inputStr.take(180),
                                        isRunning = true,
                                        success = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
            "user" -> {
                val msg = obj.optJSONObject("message")
                val contentArr = msg?.optJSONArray("content")
                if (contentArr != null) {
                    for (i in 0 until contentArr.length()) {
                        val block = contentArr.optJSONObject(i) ?: continue
                        if (block.optString("type") == "tool_result") {
                            val useId = block.optString("tool_use_id")
                            val isErr = block.optBoolean("is_error", false)
                            val outText = block.opt("content")?.toString().orEmpty()
                            val idx = parsedSteps.indexOfFirst { it.id == useId }
                            if (idx >= 0) {
                                parsedSteps[idx] = parsedSteps[idx].copy(
                                    outputPreview = outText.take(1200),
                                    success = !isErr,
                                    isRunning = false
                                )
                            }
                        }
                    }
                }
            }
            "result" -> {
                val r = obj.optString("result")
                if (r.isNotBlank()) resultText = r
            }
        }
        return model to resultText
    }
}
