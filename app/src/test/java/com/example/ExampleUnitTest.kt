package com.example

import com.example.data.mcp.McpClient
import com.example.data.mcp.RingRepository
import com.example.data.model.DEFAULT_CLAUDE_API_MODEL
import com.example.data.model.RingConfig
import com.example.data.network.TransportRouter
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {
  @Test
  fun defaultConfig_hasAllThreeNodesAndFailoverRoutes() {
    val cfg = RingConfig()
    assertEquals("100.75.185.36", cfg.s23TailscaleIp)
    assertEquals(4, cfg.pcRoutes.size)
    assertEquals(4, cfg.a8Routes.size)
    assertEquals("100.106.181.1", cfg.pcRoutes[0].host)
    assertEquals("https://qualifier-sly-dingo.ngrok-free.dev", cfg.pcRoutes[3].host)
    assertEquals("100.119.161.87", cfg.a8Routes[0].host)
    assertEquals("https://hexagon-caddie-scarf.ngrok-free.dev", cfg.a8Routes[3].host)
    assertEquals(DEFAULT_CLAUDE_API_MODEL, cfg.claudeApiModelId)
  }

  @Test
  fun a8ExitParser_detectsNonZeroExitAndStripsTrailer() {
    val repo = RingRepository(McpClient(), TransportRouter())
    val (ok0, txt0) = repo.parseA8Exit("hello\nworld\n[exit 0]\n")
    assertTrue(ok0)
    assertEquals("hello\nworld", txt0)

    val (ok1, txt1) = repo.parseA8Exit("err\n[exit 1]")
    assertFalse(ok1)
    assertEquals("err", txt1)
  }
}
