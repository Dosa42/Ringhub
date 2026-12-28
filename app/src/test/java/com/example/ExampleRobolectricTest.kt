package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.ai.AgentStreamParsers
import com.example.data.ai.ClaudeOAuthManager
import com.example.data.ai.RingAgentEngine
import com.example.data.mcp.McpClient
import com.example.data.mcp.RingRepository
import com.example.data.model.AgentTraceStep
import com.example.data.model.ClaudeAuthPreference
import com.example.data.model.ClaudeOAuthCredentials
import com.example.data.model.ClaudeOAuthSource
import com.example.data.model.NodeId
import com.example.data.model.RingConfig
import com.example.data.model.RouteKind
import com.example.data.model.TransferStatus
import com.example.data.model.TransferTask
import com.example.data.model.TransferTaskEntity
import com.example.data.model.TransportRoute
import com.example.data.network.TransportRouter
import com.example.data.store.RingConfigStore
import com.example.data.store.RingDatabase
import com.example.data.transfer.FileTransferManager
import com.example.data.transfer.TransferForegroundService
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `manifest omits MANAGE_EXTERNAL_STORAGE and declares dataSync foreground service`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    @Suppress("DEPRECATION")
    val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.PackageInfoFlags.of((PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES).toLong())
      )
    } else {
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
      )
    }
    val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
    assertFalse("MANAGE_EXTERNAL_STORAGE must not be requested", Manifest.permission.MANAGE_EXTERNAL_STORAGE in requested)
    assertTrue(Manifest.permission.FOREGROUND_SERVICE in requested)
    assertTrue(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC in requested)

    val fgs = pkgInfo.services?.firstOrNull { it.name == TransferForegroundService::class.java.name }
    assertNotNull("TransferForegroundService must be declared", fgs)
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, fgs!!.foregroundServiceType)
  }

  @Test
  fun `ringConfig json roundTrip preserves routes, ports, AI models, overrides, and auth flags`() {
    val cfg = RingConfig(
      pcBridgePort = 9877,
      pcTunnelHubUrlOverride = "https://hub.custom.dev",
      pcOmarchyMcpUrlOverride = "https://omarchy.custom.dev/custom/mcp",
      pcWebPtyUrlOverride = "https://pty.custom.dev",
      pcBridgeUrlOverride = "https://bridge.custom.dev",
      a8McpUrlOverride = "https://a8.custom.dev",
      geminiPrimaryModel = "gemini-3.8-flash",
      geminiFallbackModel = "gemini-3.5-flash-lite",
      maxAgentSteps = 24,
      claudeAuthPreference = ClaudeAuthPreference.API_KEY_ONLY,
      claudeCliHeadersEnabled = false,
      claudeSkipPermissions = false,
      anthropicApiBaseUrl = "https://gateway.example.com/anthropic",
      allowBuildConfigSecretsFallback = false
    )
    val roundTrip = RingConfig.fromJsonString(cfg.toJsonString())
    assertEquals(cfg.pcRoutes.size, roundTrip.pcRoutes.size)
    assertEquals(cfg.a8Routes.size, roundTrip.a8Routes.size)
    assertEquals(8766, roundTrip.pcTunnelHubPort)
    assertEquals(9877, roundTrip.pcBridgePort)
    assertEquals(7682, roundTrip.a8McpPort)
    assertEquals("https://hub.custom.dev", roundTrip.pcTunnelHubUrlOverride)
    assertEquals("https://omarchy.custom.dev/custom/mcp", roundTrip.pcOmarchyMcpUrlOverride)
    assertEquals("https://pty.custom.dev", roundTrip.pcWebPtyUrlOverride)
    assertEquals("https://bridge.custom.dev", roundTrip.pcBridgeUrlOverride)
    assertEquals("https://a8.custom.dev", roundTrip.a8McpUrlOverride)
    assertEquals("gemini-3.8-flash", roundTrip.geminiPrimaryModel)
    assertEquals("gemini-3.5-flash-lite", roundTrip.geminiFallbackModel)
    assertEquals(24, roundTrip.maxAgentSteps)
    assertEquals(cfg.claudeApiModelId, roundTrip.claudeApiModelId)
    assertEquals(FileTransferManager.APP_DOWNLOADS_ALIAS, roundTrip.defaultS23DownloadDir)
    assertEquals(ClaudeAuthPreference.API_KEY_ONLY, roundTrip.claudeAuthPreference)
    assertFalse(roundTrip.claudeCliHeadersEnabled)
    assertFalse(roundTrip.claudeSkipPermissions)
    assertEquals("https://gateway.example.com/anthropic", roundTrip.anthropicApiBaseUrl)
    assertFalse(roundTrip.allowBuildConfigSecretsFallback)
  }

  @Test
  fun `transportRouter honors split-host URL overrides and preserves single-host fallback`() {
    val router = TransportRouter()
    val ngrokRoute = TransportRoute("pc_ngk", RouteKind.NGROK, "https://single.ngrok-free.dev", true, 3)
    val lanRoute = TransportRoute("pc_lan", RouteKind.LAN, "192.168.1.14", true, 1)

    val defaultCfg = RingConfig(pcBridgePort = 9001)
    assertEquals("https://single.ngrok-free.dev/mcp", router.tunnelHubUrl(ngrokRoute, defaultCfg))
    assertEquals("https://single.ngrok-free.dev/omarchy/mcp", router.omarchyMcpUrl(ngrokRoute, defaultCfg))
    assertEquals("https://single.ngrok-free.dev/pty/", router.webPtyUrl(ngrokRoute, defaultCfg))
    assertEquals("https://single.ngrok-free.dev/bridge/", router.pcBridgeUrl(ngrokRoute, defaultCfg))
    assertEquals("http://192.168.1.14:9001/", router.pcBridgeUrl(lanRoute, defaultCfg))

    val overrideCfg = RingConfig(
      pcTunnelHubUrlOverride = "https://hub.ngrok.dev",
      pcOmarchyMcpUrlOverride = "https://omarchy.ngrok.dev/v2/mcp",
      pcWebPtyUrlOverride = "https://pty.ngrok.dev",
      pcBridgeUrlOverride = "https://bridge.ngrok.dev",
      a8McpUrlOverride = "https://a8.ngrok.dev"
    )
    assertEquals("https://hub.ngrok.dev/mcp", router.tunnelHubUrl(ngrokRoute, overrideCfg))
    assertEquals("https://omarchy.ngrok.dev/v2/mcp", router.omarchyMcpUrl(ngrokRoute, overrideCfg))
    assertEquals("https://pty.ngrok.dev/", router.webPtyUrl(ngrokRoute, overrideCfg))
    assertEquals("https://bridge.ngrok.dev/", router.pcBridgeUrl(ngrokRoute, overrideCfg))
    assertEquals("https://a8.ngrok.dev/mcp", router.a8McpUrl(ngrokRoute, overrideCfg))
    // Direct LAN route ignores HTTPS overrides
    assertEquals("http://192.168.1.14:8766/mcp", router.tunnelHubUrl(lanRoute, overrideCfg))
  }

  @Test
  fun `room migration 1 to 2 preserves macros and shell history while persisting transfer tasks`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "test_migration_v1_v2.db"
    context.deleteDatabase(dbName)
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()

    // Seed a v1 SQLite database matching the original schema
    SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1 ->
      v1.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `macros` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `title` TEXT NOT NULL,
          `target` TEXT NOT NULL,
          `command` TEXT NOT NULL,
          `category` TEXT NOT NULL,
          `accentHex` TEXT NOT NULL,
          `isPreset` INTEGER NOT NULL,
          `confirmBeforeRun` INTEGER NOT NULL,
          `specialAction` TEXT NOT NULL
        )
        """.trimIndent()
      )
      v1.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `shell_history` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `target` TEXT NOT NULL,
          `command` TEXT NOT NULL,
          `outputPreview` TEXT NOT NULL,
          `exitCode` INTEGER NOT NULL,
          `routeUsed` TEXT NOT NULL,
          `timestampMs` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      v1.execSQL("INSERT INTO macros (title, target, command, category, accentHex, isPreset, confirmBeforeRun, specialAction) VALUES ('Keep Me', 'PC', 'uptime', 'CUSTOM', '#10B981', 0, 0, '')")
      v1.execSQL("INSERT INTO shell_history (target, command, outputPreview, exitCode, routeUsed, timestampMs) VALUES ('PC', 'uname -a', 'Linux', 0, 'LAN', 123456)")
      v1.version = 1
    }

    val migratedDb = Room.databaseBuilder(context, RingDatabase::class.java, dbName)
      .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
      .addMigrations(RingDatabase.MIGRATION_1_2)
      .allowMainThreadQueries()
      .build()

    try {
      val macros = migratedDb.macroDao().observeAll().first()
      assertEquals(1, macros.size)
      assertEquals("Keep Me", macros.first().title)

      val history = migratedDb.shellHistoryDao().observeRecent().first()
      assertEquals(1, history.size)
      assertEquals("uname -a", history.first().command)

      val dao = migratedDb.transferTaskDao()
      val task = TransferTask(
        id = "tx-1",
        fileName = "archive.tar.gz",
        sourceNode = NodeId.PC,
        sourcePath = "/home/dosa/archive.tar.gz",
        targetNode = NodeId.S23,
        targetPath = "app://downloads/archive.tar.gz",
        targetDir = "app://downloads",
        totalBytes = 1024L,
        transferredBytes = 256L,
        status = TransferStatus.RUNNING
      )
      dao.upsert(TransferTaskEntity.fromDomain(task))
      dao.markInterruptedRunningAsFailed()
      val reloaded = dao.getAllSnapshot().first().toDomain()
      assertEquals(TransferStatus.FAILED, reloaded.status)
      assertTrue(reloaded.canRetry)
      assertEquals("archive.tar.gz", reloaded.fileName)
    } finally {
      migratedDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `fileTransferManager text guard truncates oversized files and rejects binary payloads`() {
    val small = FileTransferManager.inspectTextBytes("hello ringhub".toByteArray(Charsets.UTF_8), 13L, maxBytes = 64)
    assertEquals("hello ringhub", small)

    val bigBytes = ByteArray(100) { 'A'.code.toByte() }
    val preview = FileTransferManager.inspectTextBytes(bigBytes, 500_000L, maxBytes = 32)
    assertTrue(preview.startsWith("A".repeat(32)))
    assertTrue(preview.contains("Truncated preview"))

    val binaryBytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x00, 0x02)
    val rejected = runCatching { FileTransferManager.inspectTextBytes(binaryBytes, 6L) }
    assertTrue(rejected.isFailure)
    assertTrue(rejected.exceptionOrNull()?.message.orEmpty().contains("Binary file"))
  }

  @Test
  fun `thinkingLevelForGeminiModel avoids MINIMAL on hydrogen and 3_8 flash`() {
    assertEquals(ThinkingLevel.LOW, RingAgentEngine.thinkingLevelForGeminiModel("gemini-4-hydrogen"))
    assertEquals(ThinkingLevel.LOW, RingAgentEngine.thinkingLevelForGeminiModel("gemini-3.8-flash"))
    assertEquals(ThinkingLevel.MINIMAL, RingAgentEngine.thinkingLevelForGeminiModel("gemini-3.5-flash-lite"))
  }

  @Test
  fun `agentStreamParsers decode Anthropic SSE, OpenAI SSE, image mime, and Claude CLI NDJSON`() {
    val anthropicStream = """
      data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}
      data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Checking "}}
      data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"PC..."}}
      data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu_1","name":"run_pc_shell","input":{}}}
      data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"command\":\"up"}}
      data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"time\"}"}}
      data: {"type":"message_stop"}
    """.trimIndent()
    val aDeltas = mutableListOf<String>()
    val aParsed = AgentStreamParsers.parseAnthropicSseStream(BufferedReader(StringReader(anthropicStream))) { aDeltas.add(it) }
    assertEquals("Checking PC...", aParsed.text)
    assertEquals(listOf("Checking ", "Checking PC..."), aDeltas)
    assertEquals(2, aParsed.assistantContentBlocks.length())
    val toolBlock = aParsed.assistantContentBlocks.getJSONObject(1)
    assertEquals("run_pc_shell", toolBlock.getString("name"))
    assertEquals("uptime", toolBlock.getJSONObject("input").getString("command"))

    val openAiStream = """
      data: {"choices":[{"delta":{"content":"On "}}]}
      data: {"choices":[{"delta":{"content":"it"}}]}
      data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_9","function":{"name":"list_files","arguments":"{\"node\":\"PC\","}}]}}]}
      data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"path\":\"/tmp\"}"}}]}}]}
      data: [DONE]
    """.trimIndent()
    val oDeltas = mutableListOf<String>()
    val oParsed = AgentStreamParsers.parseOpenAiSseStream(BufferedReader(StringReader(openAiStream))) { oDeltas.add(it) }
    assertEquals("On it", oParsed.text)
    assertEquals(1, oParsed.toolCalls.length())
    assertEquals("list_files", oParsed.toolCalls.getJSONObject(0).getJSONObject("function").getString("name"))
    assertEquals("{\"node\":\"PC\",\"path\":\"/tmp\"}", oParsed.toolCalls.getJSONObject(0).getJSONObject("function").getString("arguments"))

    assertEquals("image/jpeg", AgentStreamParsers.detectImageMimeType("/9j/4AAQSkZJRg=="))
    assertEquals("image/png", AgentStreamParsers.detectImageMimeType("iVBORw0KGgo="))
    assertEquals("image/webp", AgentStreamParsers.detectImageMimeType("data:image/webp;base64,UklGR"))

    val cliSteps = mutableListOf<AgentTraceStep>()
    val cliText = StringBuilder()
    var (model, resText) = AgentStreamParsers.applyClaudeCliNdjsonLine(
      """{"type":"assistant","message":{"model":"claude-sonnet-4-6","content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls"}}]}}""",
      "Tailscale", cliSteps, cliText, "claude-code", ""
    )
    assertEquals("claude-sonnet-4-6", model)
    assertEquals(1, cliSteps.size)
    assertTrue(cliSteps[0].isRunning)
    val afterResult = AgentStreamParsers.applyClaudeCliNdjsonLine(
      """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t1","is_error":false,"content":"ok"}]}}""",
      "Tailscale", cliSteps, cliText, model, resText
    )
    assertFalse(cliSteps[0].isRunning)
    assertEquals("ok", cliSteps[0].outputPreview)
    model = afterResult.first
    resText = afterResult.second
    assertEquals("claude-sonnet-4-6", model)
    assertEquals("", resText)
  }

  @Test
  fun `fileTransferManager resolves app downloads alias to writable scoped directory`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val transferManager = FileTransferManager(context, RingRepository(McpClient(), TransportRouter()))
    val resolved = transferManager.resolveS23Path(FileTransferManager.APP_DOWNLOADS_ALIAS)
    assertEquals(transferManager.appDownloadsDir().absolutePath, resolved)
    assertTrue("Scoped app downloads dir should exist", transferManager.appDownloadsDir().exists())
    assertTrue("Scoped app downloads dir should be a directory", transferManager.appDownloadsDir().isDirectory)
  }

  @Test
  fun `nvidia key selection prefers runtime key and honors BuildConfig opt-out`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val store = RingConfigStore(context)
    val repo = RingRepository(McpClient(), TransportRouter())
    val tm = FileTransferManager(context, repo)
    val engine = RingAgentEngine(repo, tm, ClaudeOAuthManager(store, repo))

    assertEquals("nvapi-runtime-test", engine.getNvidiaApiKey("  nvapi-runtime-test  ", allowBuildConfigFallback = false))
    assertEquals("", engine.getNvidiaApiKey("", allowBuildConfigFallback = false))
    assertFalse(engine.isNvidiaKeyConfigured("", allowBuildConfigFallback = false))
    assertTrue(engine.isNvidiaKeyConfigured("nvapi-runtime-test", allowBuildConfigFallback = false))
  }

  @Test
  fun `claudeOAuth parser handles nested credentials, raw access-only tokens, and expiry helpers`() {
    val sampleJson = """
      {
        "claudeAiOauth": {
          "accessToken": "sk-ant-oat01-test-access",
          "refreshToken": "sk-ant-ort01-test-refresh",
          "expiresAt": 2000000000000,
          "refreshTokenExpiresAt": 2005000000000,
          "scopes": ["user:inference", "user:profile"],
          "subscriptionType": "max",
          "rateLimitTier": "default_claude_max_20x"
        }
      }
    """.trimIndent()

    val parsed = ClaudeOAuthCredentials.parseFlexible(sampleJson, ClaudeOAuthSource.IMPORTED).getOrThrow()
    assertEquals("sk-ant-oat01-test-access", parsed.accessToken)
    assertEquals("sk-ant-ort01-test-refresh", parsed.refreshToken)
    assertTrue(parsed.canAutoRefresh)
    assertEquals("Claude Max 20x", parsed.tierDisplayLabel())
    assertFalse(parsed.isExpired(1999999000000L))
    assertTrue(parsed.needsRefresh(1999999800000L))
    assertTrue(parsed.isExpired(2000000000001L))

    val exported = parsed.toCredentialsFileJson()
    val roundTrip = ClaudeOAuthCredentials.parseFlexible(exported, ClaudeOAuthSource.PC_SYNC).getOrThrow()
    assertEquals(parsed.accessToken, roundTrip.accessToken)
    assertEquals(parsed.refreshToken, roundTrip.refreshToken)
    assertEquals(listOf("user:inference", "user:profile"), roundTrip.scopes)

    val rawTokenParsed = ClaudeOAuthCredentials.parseFlexible("sk-ant-oat01-raw-secret", ClaudeOAuthSource.SECRETS).getOrThrow()
    assertEquals("sk-ant-oat01-raw-secret", rawTokenParsed.accessToken)
    assertFalse(rawTokenParsed.canAutoRefresh)
    assertTrue(rawTokenParsed.expirySummary().contains("no auto-refresh"))
    assertEquals(ClaudeOAuthSource.SECRETS, rawTokenParsed.source)

    val b64 = android.util.Base64.encodeToString(exported.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    val b64Parsed = ClaudeOAuthCredentials.parseFlexible(b64, ClaudeOAuthSource.SECRETS).getOrThrow()
    assertEquals(parsed.accessToken, b64Parsed.accessToken)
    assertEquals(parsed.refreshToken, b64Parsed.refreshToken)
  }

  @Test
  fun `anthropic models parser sorts newest first, deduplicates, and falls back when empty`() {
    val livePayload = """
      {
        "data": [
          {"id": "claude-3-5-haiku-20241022", "created_at": "2024-10-22T00:00:00Z"},
          {"id": "claude-sonnet-4-6", "created_at": "2026-02-17T00:00:00Z"},
          {"id": "claude-opus-4-6", "created_at": "2026-02-05T00:00:00Z"},
          {"id": "claude-sonnet-4-6", "created_at": "2026-02-17T00:00:00Z"},
          {"id": "   ", "created_at": "2027-01-01T00:00:00Z"}
        ]
      }
    """.trimIndent()
    val parsed = RingAgentEngine.parseAnthropicModelsResponse(livePayload)
    assertEquals(
      listOf("claude-sonnet-4-6", "claude-opus-4-6", "claude-3-5-haiku-20241022"),
      parsed
    )

    val emptyParsed = RingAgentEngine.parseAnthropicModelsResponse("""{"data":[]}""")
    assertTrue(emptyParsed.isNotEmpty())
  }

  @Test
  fun `claudeOAuth PC sync guards prevent downgrading newer PC tokens and mismatched auto-sync`() {
    val olderLocal = ClaudeOAuthCredentials(
      accessToken = "old-access",
      refreshToken = "old-refresh",
      expiresAtMs = 1_000_000L
    )
    val newerLocal = olderLocal.copy(expiresAtMs = 3_000_000L)
    val remoteNewer = olderLocal.copy(refreshToken = "remote-other-refresh", expiresAtMs = 2_000_000L)
    val remoteMatching = olderLocal.copy(refreshToken = "old-refresh", expiresAtMs = 1_000_000L)

    assertFalse(ClaudeOAuthManager.shouldOverwritePcCredentials(olderLocal, remoteExpiresAtMs = 2_000_000L, forceOverwrite = false))
    assertTrue(ClaudeOAuthManager.shouldOverwritePcCredentials(olderLocal, remoteExpiresAtMs = 2_000_000L, forceOverwrite = true))
    assertTrue(ClaudeOAuthManager.shouldOverwritePcCredentials(newerLocal, remoteExpiresAtMs = 2_000_000L, forceOverwrite = false))
    assertTrue(ClaudeOAuthManager.shouldOverwritePcCredentials(olderLocal, remoteExpiresAtMs = 0L, forceOverwrite = false))

    assertFalse(ClaudeOAuthManager.shouldAutoSyncRotatedToken("old-refresh", remoteNewer))
    assertFalse(ClaudeOAuthManager.shouldAutoSyncRotatedToken("old-refresh", null))
    assertFalse(ClaudeOAuthManager.shouldAutoSyncRotatedToken("", remoteMatching))
    assertTrue(ClaudeOAuthManager.shouldAutoSyncRotatedToken("old-refresh", remoteMatching))
  }
}
