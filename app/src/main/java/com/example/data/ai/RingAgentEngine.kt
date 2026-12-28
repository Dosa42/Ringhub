package com.example.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import com.example.data.mcp.RingRepository
import com.example.data.model.A8HealthSnapshot
import com.example.data.model.AgentBackend
import com.example.data.model.AgentMessage
import com.example.data.model.AgentTraceStep
import com.example.data.model.ClaudeAuthPreference
import com.example.data.model.ClaudeAuthState
import com.example.data.model.DEFAULT_CLAUDE_API_MODEL
import com.example.data.model.DEFAULT_NVIDIA_MODEL
import com.example.data.model.DEFAULT_NVIDIA_MODELS
import com.example.data.model.MacroEntity
import com.example.data.model.NodeId
import com.example.data.model.PcHealthSnapshot
import com.example.data.model.ResolvedRoute
import com.example.data.model.RingConfig
import com.example.data.model.ServerKind
import com.example.data.network.HttpClients
import com.example.data.transfer.FileTransferManager
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val TAG = "RingAgentEngine"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_AGENT_STEPS = 10

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class RingContextSnapshot(
    val config: RingConfig,
    val pcRoute: ResolvedRoute,
    val a8Route: ResolvedRoute,
    val pcHealth: PcHealthSnapshot,
    val a8Health: A8HealthSnapshot,
    val macros: List<MacroEntity>
)

class RingAgentEngine(
    private val repository: RingRepository,
    private val transferManager: FileTransferManager,
    private val claudeOAuthManager: ClaudeOAuthManager
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val toolNames = listOf(
        "get_ring_status",
        "run_pc_shell",
        "run_a8_shell",
        "list_mcp_tools",
        "call_mcp_tool",
        "list_files",
        "read_file",
        "transfer_file",
        "run_macro"
    )

    private val plannerSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "decision" to Schema.enumeration(
                    values = listOf("CALL_TOOLS", "READY_TO_ANSWER"),
                    description = "Choose CALL_TOOLS to invoke one or more RingHub tools, or READY_TO_ANSWER once you have enough information to answer the user."
                ),
                "thought" to Schema.string(
                    description = "Brief reasoning for this step."
                ),
                "tool_calls" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "tool_name" to Schema.enumeration(
                                values = toolNames,
                                description = "Exact RingHub tool to execute."
                            ),
                            "arguments_json" to Schema.string(
                                description = "Valid JSON object string of arguments for the tool."
                            )
                        )
                    ),
                    description = "Tools to run in sequence for this step (empty if READY_TO_ANSWER)."
                )
            ),
            optionalProperties = listOf("tool_calls")
        )
    }

    private fun plannerConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = plannerSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun responderConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryPlannerModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = plannerConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackPlannerModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = plannerConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val primaryResponderModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = responderConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackResponderModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = responderConfig(ThinkingLevel.MINIMAL)
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                val diag = AppCheckStatusHolder.current
                val msg = e.message.orEmpty()
                if (diag.isPlaceholderFirebase || "app check" in msg.lowercase() || "403" in msg) {
                    throw IllegalStateException(
                        "Gemini request blocked (${diag.detail}). Underlying error: ${msg.take(260)}",
                        e
                    )
                }
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun checkClaudeAuth(ctx: RingContextSnapshot): ClaudeAuthState = withContext(Dispatchers.IO) {
        val cmd = """
            if ! command -v claude >/dev/null 2>&1; then
                echo "__NO_CLAUDE__"
                exit 0
            fi
            claude --version 2>&1 || true
            if claude auth status 2>&1; then
                echo "__AUTH_OK__"
            else
                echo "__AUTH_REQUIRED__"
            fi
        """.trimIndent()
        val out = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
        if (!out.success && out.output.contains("offline", ignoreCase = true)) {
            return@withContext ClaudeAuthState(
                checked = true,
                cliInstalled = false,
                authenticated = false,
                statusText = "PC offline (${out.routeUsed})"
            )
        }
        val text = out.output
        when {
            text.contains("__NO_CLAUDE__") -> ClaudeAuthState(
                checked = true,
                cliInstalled = false,
                authenticated = false,
                statusText = "claude CLI not installed on omarchy"
            )
            text.contains("__AUTH_OK__") || text.contains("loggedIn\": true", ignoreCase = true) || text.contains("authenticated", ignoreCase = true) -> {
                val summary = text.lineSequence()
                    .filterNot { it.startsWith("__") }
                    .take(2)
                    .joinToString(" • ")
                    .ifBlank { "Signed in on omarchy" }
                ClaudeAuthState(
                    checked = true,
                    cliInstalled = true,
                    authenticated = true,
                    statusText = summary
                )
            }
            else -> ClaudeAuthState(
                checked = true,
                cliInstalled = true,
                authenticated = false,
                statusText = "Sign-in required on omarchy (claude auth login)"
            )
        }
    }

    fun getSecretsNvidiaApiKey(): String {
        val raw = BuildConfig.NVIDIA_API_KEY.trim()
        return if (raw.isBlank() || raw == "NVIDIA_API_KEY_DEFAULT_VALUE") "" else raw
    }

    fun hasBuildConfigNvidiaKey(): Boolean = getSecretsNvidiaApiKey().isNotEmpty()

    fun getNvidiaApiKey(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): String {
        val trimmedRuntime = runtimeKey.trim()
        if (trimmedRuntime.isNotEmpty()) return trimmedRuntime
        return if (allowBuildConfigFallback) getSecretsNvidiaApiKey() else ""
    }

    fun isNvidiaKeyConfigured(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): Boolean = getNvidiaApiKey(runtimeKey, allowBuildConfigFallback).isNotEmpty()

    suspend fun fetchNvidiaModels(
        runtimeKey: String = "",
        allowBuildConfigFallback: Boolean = true
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = getNvidiaApiKey(runtimeKey, allowBuildConfigFallback)
            if (apiKey.isEmpty()) {
                throw IllegalStateException("NVIDIA API key is missing. Add it in Routes & Settings (or AI Studio Secrets).")
            }
            val req = Request.Builder()
                .url("https://integrate.api.nvidia.com/v1/models")
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .get()
                .build()
            val json = HttpClients.commandClient.newCall(req).execute().use { resp ->
                val str = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("NVIDIA /models HTTP ${resp.code}: ${str.take(280)}")
                }
                JSONObject(str)
            }
            val data = json.optJSONArray("data") ?: JSONArray()
            val remoteIds = (0 until data.length())
                .mapNotNull { data.optJSONObject(it)?.optString("id")?.trim() }
                .filter { it.isNotBlank() }
                .sorted()
            if (remoteIds.isEmpty()) {
                DEFAULT_NVIDIA_MODELS
            } else {
                (DEFAULT_NVIDIA_MODELS.filter { it in remoteIds } + remoteIds).distinct()
            }
        }
    }

    suspend fun runTurn(
        backend: AgentBackend,
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        anthropicApiKey: String,
        runtimeNvidiaApiKey: String = "",
        nvidiaModelId: String = DEFAULT_NVIDIA_MODEL,
        claudeApiModelId: String = DEFAULT_CLAUDE_API_MODEL,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        return when (backend) {
            AgentBackend.GEMINI -> runGeminiLoop(userPrompt, history, ctx, onStepUpdate, onTextDelta)
            AgentBackend.NVIDIA -> runNvidiaLoop(userPrompt, history, ctx, runtimeNvidiaApiKey, nvidiaModelId, onStepUpdate, onTextDelta)
            AgentBackend.CLAUDE_CODE -> runClaudeCodeCli(userPrompt, ctx, onStepUpdate, onTextDelta)
            AgentBackend.CLAUDE_API -> runClaudeApiLoop(userPrompt, history, ctx, anthropicApiKey, claudeApiModelId, onStepUpdate, onTextDelta)
        }
    }

    private suspend fun runGeminiLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        val steps = mutableListOf<AgentTraceStep>()
        val transcript = StringBuilder()
        var latestBitmap: Bitmap? = null
        var modelUsedLabel = "gemini-4-hydrogen"

        val recentHistory = history.takeLast(6).joinToString("\n") { m ->
            "${m.role.uppercase()}: ${m.text.take(600)}"
        }

        val systemContext = buildSystemPrompt(ctx)

        for (stepIdx in 0 until MAX_AGENT_STEPS) {
            currentCoroutineContext().ensureActive()

            val plannerPromptText = buildString {
                appendLine(systemContext)
                if (recentHistory.isNotBlank()) {
                    appendLine("\nRECENT CHAT:")
                    appendLine(recentHistory)
                }
                appendLine("\nUSER GOAL:")
                appendLine(userPrompt)
                if (transcript.isNotEmpty()) {
                    appendLine("\nTOOL OBSERVATIONS SO FAR:")
                    appendLine(transcript.toString())
                }
                appendLine("\nDecide next action (step ${stepIdx + 1}/$MAX_AGENT_STEPS). Use CALL_TOOLS to inspect or act, or READY_TO_ANSWER when done.")
            }

            val plannerContent: Content = content {
                if (latestBitmap != null) {
                    image(latestBitmap!!)
                }
                text(plannerPromptText)
            }

            val rawPlanJson = runWithFallback(primaryPlannerModel, fallbackPlannerModel) { model ->
                if (model == fallbackPlannerModel) modelUsedLabel = "gemini-3.5-flash-lite"
                val buf = StringBuilder()
                model.generateContentStream(plannerContent).collect { chunk ->
                    buf.append(chunk.text.orEmpty())
                }
                buf.toString()
            }

            if (rawPlanJson.isBlank()) {
                throw IllegalStateException("Gemini planner returned an empty response.")
            }

            val planObj = JSONObject(rawPlanJson)
            val decision = planObj.optString("decision", "READY_TO_ANSWER")
            val callsArr = planObj.optJSONArray("tool_calls") ?: JSONArray()

            if (decision == "READY_TO_ANSWER" || callsArr.length() == 0) {
                break
            }

            for (i in 0 until callsArr.length()) {
                currentCoroutineContext().ensureActive()
                val callObj = callsArr.optJSONObject(i) ?: continue
                val toolName = callObj.optString("tool_name", "")
                val argsRaw = callObj.optString("arguments_json", "{}")
                if (toolName.isBlank()) continue

                val stepId = UUID.randomUUID().toString()
                val pendingStep = AgentTraceStep(
                    id = stepId,
                    toolName = toolName,
                    nodeLabel = inferNodeLabel(toolName, argsRaw),
                    argsSummary = argsRaw.take(180),
                    isRunning = true
                )
                steps.add(pendingStep)
                onStepUpdate(steps.toList())

                val executed = executeTool(toolName, argsRaw, ctx)
                val finishedStep = pendingStep.copy(
                    routeUsed = executed.routeUsed,
                    outputPreview = executed.output.take(1200),
                    base64Image = executed.base64Image,
                    elapsedMs = executed.elapsedMs,
                    success = executed.success,
                    isRunning = false
                )
                val idx = steps.indexOfFirst { it.id == stepId }
                if (idx >= 0) steps[idx] = finishedStep
                onStepUpdate(steps.toList())

                if (!executed.base64Image.isNullOrBlank()) {
                    decodeBitmap(executed.base64Image)?.let { latestBitmap = it }
                }

                transcript.appendLine("--- TOOL: $toolName args=$argsRaw ---")
                transcript.appendLine("success=${executed.success} route=${executed.routeUsed} elapsed=${executed.elapsedMs}ms")
                transcript.appendLine(executed.output.take(3500))
                if (!executed.base64Image.isNullOrBlank()) {
                    transcript.appendLine("[Image attached for multimodal inspection]")
                }
            }
        }

        val finalPromptText = buildString {
            appendLine(systemContext)
            if (recentHistory.isNotBlank()) {
                appendLine("\nRECENT CHAT:")
                appendLine(recentHistory)
            }
            appendLine("\nUSER GOAL:")
            appendLine(userPrompt)
            if (transcript.isNotEmpty()) {
                appendLine("\nEXECUTED TOOL RESULTS:")
                appendLine(transcript.toString())
            }
            appendLine("\nProvide a clear, concise, technical final response summarizing what you checked, what actions ran, which transport route was used, and exact outputs or next steps.")
        }

        val finalContent: Content = content {
            latestBitmap?.let { image(it) }
            text(finalPromptText)
        }

        val fullReply = runWithFallback(primaryResponderModel, fallbackResponderModel) { model ->
            if (model == fallbackResponderModel) modelUsedLabel = "gemini-3.5-flash-lite"
            val acc = StringBuilder()
            model.generateContentStream(finalContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    acc.append(delta)
                    onTextDelta(acc.toString())
                }
            }
            acc.toString()
        }

        if (fullReply.isBlank()) {
            throw IllegalStateException("Gemini returned an empty final response.")
        }
        return fullReply to modelUsedLabel
    }

    private suspend fun runClaudeCodeCli(
        userPrompt: String,
        ctx: RingContextSnapshot,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> {
        val workDir = ctx.config.claudeWorkDir.ifBlank { "/home/dosa" }
        val stepId = UUID.randomUUID().toString()
        val runningStep = AgentTraceStep(
            id = stepId,
            toolName = "claude -p (omarchy)",
            nodeLabel = "PC",
            argsSummary = "workdir=$workDir",
            isRunning = true
        )
        val steps = mutableListOf(runningStep)
        onStepUpdate(steps.toList())

        val permFlag = if (ctx.config.claudeSkipPermissions) " --dangerously-skip-permissions" else ""
        val cmd = """
            if ! command -v claude >/dev/null 2>&1; then
                echo "__CLAUDE_MISSING__"
                exit 127
            fi
            cd ${FileTransferManager.shellQuote(workDir)} 2>/dev/null || cd /home/dosa
            claude -p ${FileTransferManager.shellQuote(userPrompt)} --output-format stream-json --verbose$permFlag 2>&1
        """.trimIndent()

        var shellOut = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
        var raw = shellOut.output

        if (raw.contains("__CLAUDE_MISSING__")) {
            steps[0] = runningStep.copy(
                routeUsed = shellOut.routeUsed,
                outputPreview = "claude CLI not found on omarchy",
                elapsedMs = shellOut.elapsedMs,
                success = false,
                isRunning = false
            )
            onStepUpdate(steps.toList())
            throw IllegalStateException("Claude Code CLI (`claude`) is not installed or not in PATH on omarchy.")
        }

        val needsCliLogin = raw.contains("not logged in", ignoreCase = true) ||
            raw.contains("please run claude login", ignoreCase = true) ||
            (raw.contains("authentication", ignoreCase = true) && !shellOut.success)

        if (needsCliLogin) {
            val syncedRetry = claudeOAuthManager.seedFromSecretsIfNeeded()?.let {
                claudeOAuthManager.pushToPc(ctx).isSuccess
            } ?: false
            if (syncedRetry) {
                shellOut = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd)
                raw = shellOut.output
            }
        }

        if (raw.contains("not logged in", ignoreCase = true) ||
            raw.contains("please run claude login", ignoreCase = true) ||
            (raw.contains("authentication", ignoreCase = true) && !shellOut.success)
        ) {
            steps[0] = runningStep.copy(
                routeUsed = shellOut.routeUsed,
                outputPreview = raw.take(600),
                elapsedMs = shellOut.elapsedMs,
                success = false,
                isRunning = false
            )
            onStepUpdate(steps.toList())
            throw IllegalStateException("Claude Code requires sign-in on omarchy. Tap 'Sync OAuth to PC' or 'Sign In via PTY' above.")
        }

        // Parse NDJSON stream-json events from Claude Code
        val parsedSteps = mutableListOf<AgentTraceStep>()
        val finalText = StringBuilder()
        var sessionResultText = ""
        var claudeModel = "claude-code"

        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) return@forEach
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return@forEach
            when (obj.optString("type")) {
                "system" -> {
                    val m = obj.optString("model")
                    if (m.isNotBlank()) claudeModel = m
                }
                "assistant" -> {
                    val msg = obj.optJSONObject("message")
                    val m = msg?.optString("model").orEmpty()
                    if (m.isNotBlank()) claudeModel = m
                    val contentArr = msg?.optJSONArray("content")
                    if (contentArr != null) {
                        for (i in 0 until contentArr.length()) {
                            val block = contentArr.optJSONObject(i) ?: continue
                            when (block.optString("type")) {
                                "text" -> {
                                    val t = block.optString("text")
                                    if (t.isNotBlank()) {
                                        if (finalText.isNotEmpty()) finalText.append("\n")
                                        finalText.append(t)
                                    }
                                }
                                "tool_use" -> {
                                    val tName = block.optString("name", "tool")
                                    val tId = block.optString("id", UUID.randomUUID().toString())
                                    val inputStr = block.optJSONObject("input")?.toString() ?: "{}"
                                    parsedSteps += AgentTraceStep(
                                        id = tId,
                                        toolName = "claude:$tName",
                                        nodeLabel = "PC",
                                        routeUsed = shellOut.routeUsed,
                                        argsSummary = inputStr.take(180),
                                        isRunning = false,
                                        success = true
                                    )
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
                                        outputPreview = outText.take(800),
                                        success = !isErr
                                    )
                                }
                            }
                        }
                    }
                }
                "result" -> {
                    val r = obj.optString("result")
                    if (r.isNotBlank()) sessionResultText = r
                }
            }
        }

        val finalSteps = if (parsedSteps.isNotEmpty()) {
            parsedSteps
        } else {
            listOf(
                runningStep.copy(
                    routeUsed = shellOut.routeUsed,
                    outputPreview = raw.take(600),
                    elapsedMs = shellOut.elapsedMs,
                    success = shellOut.success,
                    isRunning = false
                )
            )
        }
        onStepUpdate(finalSteps)

        val reply = sessionResultText.ifBlank { finalText.toString() }.ifBlank { raw }
        if (!shellOut.success && reply.isBlank()) {
            throw IllegalStateException("Claude Code failed (${shellOut.routeUsed})")
        }
        onTextDelta(reply)
        return reply to "$claudeModel (${shellOut.routeUsed})"
    }

    private suspend fun runClaudeApiLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        apiKey: String,
        claudeApiModelId: String,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val manualCleanKey = apiKey.trim()
        val manualIsOAuth = manualCleanKey.startsWith("sk-ant-oat")
        val manualStandardApiKey = manualCleanKey.takeIf { it.isNotBlank() && !manualIsOAuth }
        val authPref = ctx.config.claudeAuthPreference

        val oauthResult = if (authPref != ClaudeAuthPreference.API_KEY_ONLY &&
            claudeOAuthManager.seedFromSecretsIfNeeded() != null
        ) {
            claudeOAuthManager.ensureFreshCredentials(forceRefresh = false)
        } else {
            null
        }

        var activeOAuthToken: String? = when (authPref) {
            ClaudeAuthPreference.API_KEY_ONLY -> if (manualIsOAuth) manualCleanKey else null
            ClaudeAuthPreference.OAUTH_FIRST, ClaudeAuthPreference.AUTO -> {
                oauthResult?.getOrNull()?.accessToken ?: if (manualIsOAuth) manualCleanKey else null
            }
        }
        val oauthError = oauthResult?.exceptionOrNull()

        if (authPref == ClaudeAuthPreference.API_KEY_ONLY && manualCleanKey.isBlank()) {
            throw IllegalStateException(
                "Claude Auth is set to 'Standard API Key Only', but no API key is saved in Routes & Settings."
            )
        }
        if (authPref == ClaudeAuthPreference.OAUTH_FIRST && activeOAuthToken.isNullOrBlank()) {
            val detail = oauthError?.message?.let { " ($it)" }.orEmpty()
            throw IllegalStateException(
                "Claude Auth is set to 'OAuth Bearer Only', but no OAuth session is ready$detail."
            )
        }
        if (activeOAuthToken.isNullOrBlank() && manualCleanKey.isBlank()) {
            val detail = oauthError?.message?.let { " ($it)" }.orEmpty()
            throw IllegalStateException(
                "No Claude OAuth session or Anthropic API key configured$detail. Import .credentials.json or add an API key in Routes & Settings."
            )
        }

        var usingOAuth = !activeOAuthToken.isNullOrBlank()
        var authUsedLabel = if (usingOAuth) {
            oauthResult?.getOrNull()?.tierDisplayLabel() ?: "Claude OAuth"
        } else {
            "API Key"
        }

        val steps = mutableListOf<AgentTraceStep>()
        val messagesArr = JSONArray()
        history.takeLast(6).forEach { m ->
            if (m.role == "user" || m.role == "assistant") {
                messagesArr.put(
                    JSONObject()
                        .put("role", m.role)
                        .put("content", m.text)
                )
            }
        }
        messagesArr.put(
            JSONObject()
                .put("role", "user")
                .put("content", userPrompt)
        )

        val toolsArr = buildAnthropicToolsSchema()
        val systemPrompt = buildSystemPrompt(ctx)
        var finalReply = ""
        val modelId = claudeApiModelId.trim().ifBlank { DEFAULT_CLAUDE_API_MODEL }
        val baseUrl = ctx.config.anthropicApiBaseUrl.trim().trimEnd('/').ifBlank { "https://api.anthropic.com" }
        val messagesUrl = if (baseUrl.endsWith("/v1/messages")) baseUrl else "$baseUrl/v1/messages"
        val useCliHeaders = ctx.config.claudeCliHeadersEnabled

        for (stepIdx in 0 until MAX_AGENT_STEPS) {
            currentCoroutineContext().ensureActive()

            fun buildPayloadJson(forOAuth: Boolean): JSONObject {
                return JSONObject()
                    .put("model", modelId)
                    .put("max_tokens", 4096)
                    .put("tools", toolsArr)
                    .put("messages", messagesArr)
                    .apply {
                        if (forOAuth && useCliHeaders) {
                            put(
                                "system",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("type", "text")
                                            .put("text", "You are Claude Code, Anthropic's official CLI for Claude.")
                                    )
                                    .put(
                                        JSONObject()
                                            .put("type", "text")
                                            .put("text", systemPrompt)
                                    )
                            )
                        } else {
                            put("system", systemPrompt)
                        }
                    }
            }

            fun buildMessagesRequest(bearerToken: String?, xApiKey: String): Request {
                val payload = buildPayloadJson(forOAuth = !bearerToken.isNullOrBlank())
                val builder = Request.Builder()
                    .url(messagesUrl)
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                if (!bearerToken.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $bearerToken")
                    if (useCliHeaders) {
                        builder
                            .header("anthropic-beta", "claude-code-20250219,oauth-2025-04-20")
                            .header("user-agent", "claude-cli/2.1.2")
                    }
                } else {
                    builder.header("x-api-key", xApiKey)
                }
                return builder
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()
            }

            var (httpCode, respStr) = HttpClients.commandClient.newCall(
                buildMessagesRequest(if (usingOAuth) activeOAuthToken else null, manualCleanKey)
            ).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }

            if (httpCode == 401 && usingOAuth && !manualIsOAuth) {
                val refreshed = claudeOAuthManager.ensureFreshCredentials(forceRefresh = true)
                val newAccess = refreshed.getOrNull()?.accessToken
                if (!newAccess.isNullOrBlank()) {
                    activeOAuthToken = newAccess
                    val retryResult = HttpClients.commandClient.newCall(
                        buildMessagesRequest(activeOAuthToken, manualCleanKey)
                    ).execute().use { resp ->
                        resp.code to resp.body?.string().orEmpty()
                    }
                    httpCode = retryResult.first
                    respStr = retryResult.second
                }
            }

            // If OAuth/CLI-header flow is rejected (401/403) and a standard x-api-key exists in AUTO mode, fall back cleanly.
            if ((httpCode == 401 || httpCode == 403) &&
                usingOAuth &&
                authPref == ClaudeAuthPreference.AUTO &&
                !manualStandardApiKey.isNullOrBlank()
            ) {
                usingOAuth = false
                authUsedLabel = "API Key (OAuth fallback)"
                val fallbackResult = HttpClients.commandClient.newCall(
                    buildMessagesRequest(null, manualStandardApiKey)
                ).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
                httpCode = fallbackResult.first
                respStr = fallbackResult.second
            }

            if (httpCode !in 200..299) {
                val hint = if (usingOAuth && (httpCode == 401 || httpCode == 403)) {
                    " (OAuth rejected by endpoint — re-import ~/.claude/.credentials.json, toggle CLI OAuth headers, or set an Anthropic API key fallback)"
                } else ""
                throw IllegalStateException("Claude API HTTP $httpCode$hint: ${respStr.take(360)}")
            }
            val respJson = JSONObject(respStr)

            val contentArr = respJson.optJSONArray("content") ?: JSONArray()
            messagesArr.put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", contentArr)
            )

            val toolResultsArr = JSONArray()
            val textParts = mutableListOf<String>()

            for (i in 0 until contentArr.length()) {
                val block = contentArr.optJSONObject(i) ?: continue
                when (block.optString("type")) {
                    "text" -> {
                        val t = block.optString("text")
                        if (t.isNotBlank()) textParts += t
                    }
                    "tool_use" -> {
                        val toolUseId = block.optString("id", UUID.randomUUID().toString())
                        val toolName = block.optString("name", "")
                        val inputObj = block.optJSONObject("input") ?: JSONObject()
                        val argsStr = inputObj.toString()

                        val stepId = UUID.randomUUID().toString()
                        val pending = AgentTraceStep(
                            id = stepId,
                            toolName = toolName,
                            nodeLabel = inferNodeLabel(toolName, argsStr),
                            argsSummary = argsStr.take(180),
                            isRunning = true
                        )
                        steps.add(pending)
                        onStepUpdate(steps.toList())

                        val executed = executeTool(toolName, argsStr, ctx)
                        val done = pending.copy(
                            routeUsed = executed.routeUsed,
                            outputPreview = executed.output.take(1200),
                            base64Image = executed.base64Image,
                            elapsedMs = executed.elapsedMs,
                            success = executed.success,
                            isRunning = false
                        )
                        val idx = steps.indexOfFirst { it.id == stepId }
                        if (idx >= 0) steps[idx] = done
                        onStepUpdate(steps.toList())

                        toolResultsArr.put(
                            JSONObject()
                                .put("type", "tool_result")
                                .put("tool_use_id", toolUseId)
                                .put("is_error", !executed.success)
                                .put("content", executed.output.take(4000))
                        )
                    }
                }
            }

            if (textParts.isNotEmpty()) {
                finalReply = textParts.joinToString("\n\n")
                onTextDelta(finalReply)
            }

            if (toolResultsArr.length() == 0) {
                break
            }

            messagesArr.put(
                JSONObject()
                    .put("role", "user")
                    .put("content", toolResultsArr)
            )
        }

        if (finalReply.isBlank()) {
            finalReply = "Completed ${steps.size} tool step(s)."
            onTextDelta(finalReply)
        }
        finalReply to "$modelId • $authUsedLabel"
    }

    private suspend fun runNvidiaLoop(
        userPrompt: String,
        history: List<AgentMessage>,
        ctx: RingContextSnapshot,
        runtimeNvidiaApiKey: String,
        modelId: String,
        onStepUpdate: (List<AgentTraceStep>) -> Unit,
        onTextDelta: (String) -> Unit
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val apiKey = getNvidiaApiKey(runtimeNvidiaApiKey, ctx.config.allowBuildConfigSecretsFallback)
        if (apiKey.isEmpty()) {
            throw IllegalStateException(
                "NVIDIA API key is not configured. Enter your key in Routes & Settings (or add NVIDIA_API_KEY in AI Studio Secrets)."
            )
        }

        val activeModel = modelId.trim().ifBlank { DEFAULT_NVIDIA_MODEL }
        val steps = mutableListOf<AgentTraceStep>()
        val messagesArr = JSONArray().apply {
            put(
                JSONObject()
                    .put("role", "system")
                    .put("content", buildSystemPrompt(ctx))
            )
            history.takeLast(6).forEach { m ->
                if (m.role == "user" || m.role == "assistant") {
                    put(
                        JSONObject()
                            .put("role", m.role)
                            .put("content", m.text)
                    )
                }
            }
            put(
                JSONObject()
                    .put("role", "user")
                    .put("content", userPrompt)
            )
        }

        val openAiTools = buildOpenAiToolsSchema()
        var toolsSupported = true
        var finalReply = ""

        for (stepIdx in 0 until MAX_AGENT_STEPS) {
            currentCoroutineContext().ensureActive()

            val bodyJson = JSONObject()
                .put("model", activeModel)
                .put("messages", messagesArr)
                .put("temperature", 0.2)
                .put("max_tokens", 4096)

            if (toolsSupported) {
                bodyJson.put("tools", openAiTools)
                bodyJson.put("tool_choice", "auto")
            }

            val req = Request.Builder()
                .url("https://integrate.api.nvidia.com/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            val (httpCode, rawResp) = HttpClients.commandClient.newCall(req).execute().use { resp ->
                resp.code to (resp.body?.string().orEmpty())
            }

            if (httpCode !in 200..299) {
                // Some NVIDIA NIM reasoning/chat models reject `tools` — retry once without tools.
                if (toolsSupported && (httpCode == 400 || httpCode == 422) &&
                    (rawResp.contains("tool", ignoreCase = true) || rawResp.contains("function", ignoreCase = true))
                ) {
                    toolsSupported = false
                    continue
                }
                throw IllegalStateException("NVIDIA NIM HTTP $httpCode: ${rawResp.take(400)}")
            }

            val respJson = JSONObject(rawResp)
            val choiceMsg = respJson.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?: throw IllegalStateException("NVIDIA NIM returned empty choices")

            val assistantContent = choiceMsg.optString("content", "").takeIf { it != "null" }.orEmpty()
            val toolCalls = choiceMsg.optJSONArray("tool_calls")

            messagesArr.put(choiceMsg)

            if (assistantContent.isNotBlank()) {
                finalReply = assistantContent
                onTextDelta(finalReply)
            }

            if (toolCalls == null || toolCalls.length() == 0) {
                break
            }

            for (i in 0 until toolCalls.length()) {
                currentCoroutineContext().ensureActive()
                val tc = toolCalls.optJSONObject(i) ?: continue
                val tcId = tc.optString("id", UUID.randomUUID().toString())
                val fn = tc.optJSONObject("function") ?: continue
                val toolName = fn.optString("name", "")
                val argsStr = fn.optString("arguments", "{}")

                val stepId = UUID.randomUUID().toString()
                val pending = AgentTraceStep(
                    id = stepId,
                    toolName = toolName,
                    nodeLabel = inferNodeLabel(toolName, argsStr),
                    argsSummary = argsStr.take(180),
                    isRunning = true
                )
                steps.add(pending)
                onStepUpdate(steps.toList())

                val executed = executeTool(toolName, argsStr, ctx)
                val done = pending.copy(
                    routeUsed = executed.routeUsed,
                    outputPreview = executed.output.take(1200),
                    base64Image = executed.base64Image,
                    elapsedMs = executed.elapsedMs,
                    success = executed.success,
                    isRunning = false
                )
                val idx = steps.indexOfFirst { it.id == stepId }
                if (idx >= 0) steps[idx] = done
                onStepUpdate(steps.toList())

                messagesArr.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tcId)
                        .put("content", executed.output.take(4000))
                )
            }
        }

        if (finalReply.isBlank()) {
            finalReply = "Completed ${steps.size} tool step(s) on $activeModel."
            onTextDelta(finalReply)
        }
        finalReply to activeModel
    }

    private data class ToolExecOutcome(
        val success: Boolean,
        val output: String,
        val routeUsed: String,
        val elapsedMs: Long,
        val base64Image: String? = null
    )

    private suspend fun executeTool(
        toolName: String,
        argsRaw: String,
        ctx: RingContextSnapshot
    ): ToolExecOutcome {
        val start = SystemClock.elapsedRealtime()
        val args = runCatching { JSONObject(argsRaw.ifBlank { "{}" }) }.getOrElse { JSONObject() }

        return try {
            when (toolName) {
                "get_ring_status" -> {
                    val pcSnap = repository.fetchPcHealth(ctx.config, ctx.pcRoute, ctx.a8Route)
                    val a8Snap = repository.fetchA8Health(ctx.config, ctx.a8Route, ctx.pcRoute)
                    val summary = buildString {
                        appendLine("PC Route: ${ctx.pcRoute.activeKind.label} (${ctx.pcRoute.baseHostOrUrl ?: "Offline"}, ${ctx.pcRoute.latencyMs}ms)")
                        appendLine("PC Reachable: ${pcSnap.reachable}, ADB S23: ${pcSnap.adbS23Connected}, WebPTY: ${pcSnap.webPtyHealthy}, Bridge: ${pcSnap.pcBridgeHealthy}")
                        if (pcSnap.cpuMemDiskSummary.isNotBlank()) appendLine("PC Sys: ${pcSnap.cpuMemDiskSummary}")
                        if (pcSnap.services.isNotEmpty()) {
                            appendLine("PC Services: " + pcSnap.services.joinToString { "${it.name}=${it.state}" })
                        }
                        appendLine("A8 Route: ${ctx.a8Route.activeKind.label} (${ctx.a8Route.baseHostOrUrl ?: "Offline"}, ${ctx.a8Route.latencyMs}ms)")
                        appendLine("A8 Reachable: ${a8Snap.reachable}, viaPivot: ${a8Snap.viaPivot}, ADB S23: ${a8Snap.adbS23Connected}, Battery: ${a8Snap.batterySummary}, Temp: ${a8Snap.tempSummary}")
                        if (a8Snap.daemons.isNotEmpty()) {
                            appendLine("A8 Daemons: " + a8Snap.daemons.joinToString { "${it.name}=${it.state}" })
                        }
                    }
                    ToolExecOutcome(
                        success = true,
                        output = summary,
                        routeUsed = "Ring Probe",
                        elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                "run_pc_shell" -> {
                    val cmd = args.optString("command", "")
                    val pivot = args.optBoolean("force_pivot_via_a8", false)
                    val res = repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, cmd, pivot)
                    ToolExecOutcome(res.success, res.output.ifBlank { "(empty output)" }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "run_a8_shell" -> {
                    val cmd = args.optString("command", "")
                    val pivot = args.optBoolean("force_pivot_via_pc", false)
                    val res = repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, cmd, pivot)
                    ToolExecOutcome(res.success, res.output.ifBlank { "(empty output)" }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "list_mcp_tools" -> {
                    val serverStr = args.optString("server", "TUNNEL_HUB")
                    val url = resolveMcpUrl(serverStr, ctx)
                    val res = repository.listToolsForServer(url)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { tools ->
                            val out = tools.joinToString("\n") { "${it.name}: ${it.description.take(90)}" }
                            ToolExecOutcome(true, out.ifBlank { "No tools found" }, url, elapsed)
                        },
                        onFailure = { e ->
                            ToolExecOutcome(false, e.message ?: "tools/list failed", url, elapsed)
                        }
                    )
                }

                "call_mcp_tool" -> {
                    val serverStr = args.optString("server", "TUNNEL_HUB")
                    val targetTool = args.optString("tool_name", "")
                    val toolArgs = args.optJSONObject("arguments") ?: runCatching {
                        JSONObject(args.optString("arguments_json", "{}"))
                    }.getOrDefault(JSONObject())
                    val res = when (serverStr.uppercase()) {
                        "OMARCHY" -> repository.callOmarchy(ctx.config, ctx.pcRoute, targetTool, toolArgs)
                        "A8_MCP", "A8" -> repository.callA8Mcp(ctx.config, ctx.a8Route, targetTool, toolArgs)
                        "TUNNEL_HUB" -> repository.callTunnelHub(ctx.config, ctx.pcRoute, targetTool, toolArgs)
                        else -> repository.mcpClient.callTool(resolveMcpUrl(serverStr, ctx), targetTool, toolArgs, serverStr)
                    }
                    ToolExecOutcome(res.success, res.textContent.ifBlank { res.rawJson }, res.routeUsed, res.elapsedMs, res.base64Image)
                }

                "list_files" -> {
                    val node = parseNodeId(args.optString("node", "PC"))
                    val path = args.optString("path", when (node) {
                        NodeId.S23 -> ctx.config.defaultS23DownloadDir
                        NodeId.PC -> "/home/dosa"
                        NodeId.A8 -> "/root"
                    })
                    val res = transferManager.listDirectory(node, path, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { list ->
                            val out = list.take(60).joinToString("\n") { e ->
                                "${if (e.isDirectory) "DIR " else "FILE"} ${e.name} (${e.sizeBytes}B) ${e.permissions}"
                            }
                            ToolExecOutcome(true, out.ifBlank { "(empty directory)" }, node.shortLabel, elapsed)
                        },
                        onFailure = { e -> ToolExecOutcome(false, e.message ?: "list failed", node.shortLabel, elapsed) }
                    )
                }

                "read_file" -> {
                    val node = parseNodeId(args.optString("node", "PC"))
                    val path = args.optString("path", "")
                    val entry = com.example.data.model.FileEntry(node, path.substringAfterLast('/'), path, false)
                    val res = transferManager.readTextFile(entry, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    res.fold(
                        onSuccess = { text -> ToolExecOutcome(true, text.take(6000), node.shortLabel, elapsed) },
                        onFailure = { e -> ToolExecOutcome(false, e.message ?: "read failed", node.shortLabel, elapsed) }
                    )
                }

                "transfer_file" -> {
                    val srcNode = parseNodeId(args.optString("source_node", "PC"))
                    val srcPath = args.optString("source_path", "")
                    val dstNode = parseNodeId(args.optString("target_node", "S23"))
                    val dstDir = args.optString("target_dir", "").ifBlank {
                        when (dstNode) {
                            NodeId.S23 -> ctx.config.defaultS23DownloadDir
                            NodeId.PC -> ctx.config.defaultPcDownloadDir
                            NodeId.A8 -> ctx.config.defaultA8DownloadDir
                        }
                    }
                    val entry = com.example.data.model.FileEntry(srcNode, srcPath.substringAfterLast('/'), srcPath, false)
                    val taskId = transferManager.startTransfer(entry, dstNode, dstDir, ctx.config, ctx.pcRoute, ctx.a8Route)
                    val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    ToolExecOutcome(true, "Queued transfer $taskId: ${srcNode.shortLabel}:$srcPath -> ${dstNode.shortLabel}:$dstDir", "${srcNode.shortLabel}→${dstNode.shortLabel}", elapsed)
                }

                "run_macro" -> {
                    val query = args.optString("title_or_action", "")
                    val macro = ctx.macros.firstOrNull {
                        it.title.equals(query, ignoreCase = true) ||
                            it.specialAction.equals(query, ignoreCase = true) ||
                            it.title.contains(query, ignoreCase = true)
                    }
                    if (macro == null) {
                        val available = ctx.macros.joinToString(", ") { it.title }
                        ToolExecOutcome(false, "Macro '$query' not found. Available: $available", "Macros", 1L)
                    } else {
                        val out = when (macro.specialAction) {
                            "TRIANGLE" -> repository.verifyTriangle(ctx.config, ctx.pcRoute, ctx.a8Route)
                            "PC_SYSTEM_STATUS" -> {
                                val r = repository.callOmarchy(ctx.config, ctx.pcRoute, "omarchy_system_status", JSONObject())
                                com.example.data.model.ShellOutput(r.success, r.textContent, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                            }
                            "PC_SCREENSHOT" -> {
                                val r = repository.callOmarchy(ctx.config, ctx.pcRoute, "omarchy_screenshot", JSONObject())
                                com.example.data.model.ShellOutput(r.success, r.textContent.ifBlank { "Screenshot captured" }, "PC ${r.routeUsed}", r.elapsedMs, r.base64Image)
                            }
                            else -> when (macro.target) {
                                "A8" -> repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, macro.command)
                                "PC_VIA_A8" -> repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, macro.command, forcePivotViaA8 = true)
                                "A8_VIA_PC" -> repository.runA8Shell(ctx.config, ctx.a8Route, ctx.pcRoute, macro.command, forcePivotViaPc = true)
                                else -> repository.runPcShell(ctx.config, ctx.pcRoute, ctx.a8Route, macro.command)
                            }
                        }
                        ToolExecOutcome(out.success, out.output, out.routeUsed, out.elapsedMs, out.base64Image)
                    }
                }

                else -> ToolExecOutcome(false, "Unknown tool: $toolName", "Agent", 1L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ToolExecOutcome(
                success = false,
                output = e.message ?: "Tool execution error",
                routeUsed = "Agent",
                elapsedMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            )
        }
    }

    private fun resolveMcpUrl(server: String, ctx: RingContextSnapshot): String {
        val router = repository.router
        return when (server.uppercase()) {
            "TUNNEL_HUB" -> {
                val r = router.orderedPcRoutes(ctx.config, ctx.pcRoute).firstOrNull()
                if (r != null) router.tunnelHubUrl(r, ctx.config) else "http://${ctx.config.pcTailscaleIp}:${ctx.config.pcTunnelHubPort}/mcp"
            }
            "OMARCHY" -> {
                val r = router.orderedPcRoutes(ctx.config, ctx.pcRoute).firstOrNull()
                if (r != null) router.omarchyMcpUrl(r, ctx.config) else "http://${ctx.config.pcTailscaleIp}:${ctx.config.pcOmarchyPort}/mcp"
            }
            "A8_MCP", "A8" -> {
                val r = router.orderedA8Routes(ctx.config, ctx.a8Route).firstOrNull()
                if (r != null) router.a8McpUrl(r, ctx.config) else "http://${ctx.config.a8TailscaleIp}:${ctx.config.a8McpPort}/mcp"
            }
            else -> {
                if (server.startsWith("http://") || server.startsWith("https://")) server
                else ctx.config.customEndpoints.firstOrNull { it.name.equals(server, ignoreCase = true) }?.url
                    ?: server
            }
        }
    }

    private fun parseNodeId(raw: String): NodeId = when (raw.uppercase()) {
        "S23" -> NodeId.S23
        "A8" -> NodeId.A8
        else -> NodeId.PC
    }

    private fun inferNodeLabel(toolName: String, argsRaw: String): String {
        return when (toolName) {
            "run_pc_shell" -> "PC"
            "run_a8_shell" -> "A8"
            "get_ring_status" -> "RING"
            else -> runCatching {
                val o = JSONObject(argsRaw)
                o.optString("node").ifBlank { o.optString("server") }.ifBlank { "RING" }
            }.getOrDefault("RING")
        }
    }

    private fun decodeBitmap(b64: String): Bitmap? = runCatching {
        val clean = b64.substringAfter("base64,", b64).trim()
        val bytes = Base64.decode(clean, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun buildSystemPrompt(ctx: RingContextSnapshot): String {
        val macroNames = ctx.macros.joinToString(", ") { it.title }
        return """
            You are RingHub Agent, an autonomous personal connectivity & systems engineer running on Samsung S23 Ultra uniting three nodes:
            1. S23 Ultra (local Android device, Tailscale ${ctx.config.s23TailscaleIp}:${ctx.config.s23AdbPort})
            2. omarchy PC (Arch Linux x86_64) — active route: ${ctx.pcRoute.activeKind.label} (${ctx.pcRoute.baseHostOrUrl ?: "Offline"}, ${ctx.pcRoute.latencyMs}ms)
            3. Galaxy A8 (jackpotlte, Alpine Linux aarch64) — active route: ${ctx.a8Route.activeKind.label} (${ctx.a8Route.baseHostOrUrl ?: "Offline"}, ${ctx.a8Route.latencyMs}ms)

            Tools available:
            - get_ring_status {} : Live probe & health across S23, PC, and A8.
            - run_pc_shell {"command": "...", "force_pivot_via_a8": false} : Unrestricted bash on omarchy (auto-fails over & pivots via A8).
            - run_a8_shell {"command": "...", "force_pivot_via_pc": false} : Unrestricted sh as root on Galaxy A8.
            - list_mcp_tools {"server": "TUNNEL_HUB|OMARCHY|A8_MCP|<url>"}
            - call_mcp_tool {"server": "TUNNEL_HUB|OMARCHY|A8_MCP|<url>", "tool_name": "...", "arguments": {...}}
              (Notable tools: tunnel_adb, tunnel_a8, tunnel_service_control, tunnel_ngrok_start/stop, tunnel_tailscale_serve, omarchy_screenshot, omarchy_system_status, omarchy_clipboard_read/write, omarchy_notify)
            - list_files {"node": "S23|PC|A8", "path": "..."}
            - read_file {"node": "S23|PC|A8", "path": "..."}
            - transfer_file {"source_node": "S23|PC|A8", "source_path": "...", "target_node": "S23|PC|A8", "target_dir": "..."}
            - run_macro {"title_or_action": "..."} (Available macros: $macroNames)

            Act autonomously: inspect real state before claiming facts, recover from failed routes using backup/pivot flags, and report exact commands/outputs cleanly.
        """.trimIndent()
    }

    private fun buildAnthropicToolsSchema(): JSONArray {
        fun toolObj(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()): JSONObject {
            return JSONObject()
                .put("name", name)
                .put("description", desc)
                .put(
                    "input_schema",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", props)
                        .put("required", JSONArray(required))
                )
        }

        return JSONArray().apply {
            put(toolObj("get_ring_status", "Fetch live PC, A8, and S23 connectivity & health snapshot.", JSONObject()))
            put(
                toolObj(
                    "run_pc_shell",
                    "Run unrestricted bash command on omarchy PC.",
                    JSONObject()
                        .put("command", JSONObject().put("type", "string"))
                        .put("force_pivot_via_a8", JSONObject().put("type", "boolean")),
                    listOf("command")
                )
            )
            put(
                toolObj(
                    "run_a8_shell",
                    "Run unrestricted sh command as root on Galaxy A8.",
                    JSONObject()
                        .put("command", JSONObject().put("type", "string"))
                        .put("force_pivot_via_pc", JSONObject().put("type", "boolean")),
                    listOf("command")
                )
            )
            put(
                toolObj(
                    "list_mcp_tools",
                    "List tools on TUNNEL_HUB, OMARCHY, A8_MCP, or a custom URL.",
                    JSONObject().put("server", JSONObject().put("type", "string")),
                    listOf("server")
                )
            )
            put(
                toolObj(
                    "call_mcp_tool",
                    "Invoke an MCP tool on TUNNEL_HUB, OMARCHY, A8_MCP, or custom URL.",
                    JSONObject()
                        .put("server", JSONObject().put("type", "string"))
                        .put("tool_name", JSONObject().put("type", "string"))
                        .put("arguments", JSONObject().put("type", "object")),
                    listOf("server", "tool_name")
                )
            )
            put(
                toolObj(
                    "list_files",
                    "List directory entries on S23, PC, or A8.",
                    JSONObject()
                        .put("node", JSONObject().put("type", "string"))
                        .put("path", JSONObject().put("type", "string")),
                    listOf("node", "path")
                )
            )
            put(
                toolObj(
                    "read_file",
                    "Read a text file from S23, PC, or A8.",
                    JSONObject()
                        .put("node", JSONObject().put("type", "string"))
                        .put("path", JSONObject().put("type", "string")),
                    listOf("node", "path")
                )
            )
            put(
                toolObj(
                    "transfer_file",
                    "Transfer a file between S23, PC, and A8.",
                    JSONObject()
                        .put("source_node", JSONObject().put("type", "string"))
                        .put("source_path", JSONObject().put("type", "string"))
                        .put("target_node", JSONObject().put("type", "string"))
                        .put("target_dir", JSONObject().put("type", "string")),
                    listOf("source_node", "source_path", "target_node")
                )
            )
            put(
                toolObj(
                    "run_macro",
                    "Run a RingHub macro by title or specialAction.",
                    JSONObject().put("title_or_action", JSONObject().put("type", "string")),
                    listOf("title_or_action")
                )
            )
        }
    }

    private fun buildOpenAiToolsSchema(): JSONArray {
        val anthropicTools = buildAnthropicToolsSchema()
        val openAiArr = JSONArray()
        for (i in 0 until anthropicTools.length()) {
            val item = anthropicTools.optJSONObject(i) ?: continue
            openAiArr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", item.optString("name"))
                            .put("description", item.optString("description"))
                            .put("parameters", item.optJSONObject("input_schema") ?: JSONObject())
                    )
            )
        }
        return openAiArr
    }
}
