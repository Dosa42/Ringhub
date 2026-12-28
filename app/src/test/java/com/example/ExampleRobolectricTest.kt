package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.RingConfig
import org.junit.Assert.assertEquals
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
  }
}
