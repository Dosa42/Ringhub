package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.data.ai.ClaudeOAuthManager
import com.example.data.ai.RingAgentEngine
import com.example.data.mcp.McpClient
import com.example.data.mcp.RingRepository
import com.example.data.model.ClaudeAuthPreference
import com.example.data.model.ClaudeOAuthCredentials
import com.example.data.model.ClaudeOAuthSource
import com.example.data.model.RingConfig
import com.example.data.network.TransportRouter
import com.example.data.store.RingConfigStore
import com.example.data.transfer.FileTransferManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
  fun `manifest omits MANAGE_EXTERNAL_STORAGE`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    @Suppress("DEPRECATION")
    val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
      )
    } else {
      context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
    }
    val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
    assertFalse("MANAGE_EXTERNAL_STORAGE must not be requested", Manifest.permission.MANAGE_EXTERNAL_STORAGE in requested)
  }

  @Test
  fun `ringConfig json roundTrip preserves routes, ports, and decoupled auth flags`() {
    val cfg = RingConfig(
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
    assertEquals(7682, roundTrip.a8McpPort)
    assertEquals(cfg.claudeApiModelId, roundTrip.claudeApiModelId)
    assertEquals(FileTransferManager.APP_DOWNLOADS_ALIAS, roundTrip.defaultS23DownloadDir)
    assertEquals(ClaudeAuthPreference.API_KEY_ONLY, roundTrip.claudeAuthPreference)
    assertFalse(roundTrip.claudeCliHeadersEnabled)
    assertFalse(roundTrip.claudeSkipPermissions)
    assertEquals("https://gateway.example.com/anthropic", roundTrip.anthropicApiBaseUrl)
    assertFalse(roundTrip.allowBuildConfigSecretsFallback)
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
}
