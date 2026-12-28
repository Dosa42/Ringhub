package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ClaudeOAuthCredentials
import com.example.data.model.ClaudeOAuthSource
import com.example.data.model.RingConfig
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
  fun `ringConfig json roundTrip preserves routes and ports`() {
    val cfg = RingConfig()
    val roundTrip = RingConfig.fromJsonString(cfg.toJsonString())
    assertEquals(cfg.pcRoutes.size, roundTrip.pcRoutes.size)
    assertEquals(cfg.a8Routes.size, roundTrip.a8Routes.size)
    assertEquals(8766, roundTrip.pcTunnelHubPort)
    assertEquals(7682, roundTrip.a8McpPort)
    assertEquals(cfg.claudeApiModelId, roundTrip.claudeApiModelId)
  }

  @Test
  fun `claudeOAuth parser handles nested credentials and expiry helpers`() {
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
    assertEquals(ClaudeOAuthSource.SECRETS, rawTokenParsed.source)

    val b64 = android.util.Base64.encodeToString(exported.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    val b64Parsed = ClaudeOAuthCredentials.parseFlexible(b64, ClaudeOAuthSource.SECRETS).getOrThrow()
    assertEquals(parsed.accessToken, b64Parsed.accessToken)
    assertEquals(parsed.refreshToken, b64Parsed.refreshToken)
  }
}
