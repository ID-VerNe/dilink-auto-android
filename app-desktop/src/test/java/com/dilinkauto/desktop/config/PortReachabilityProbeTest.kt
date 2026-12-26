package com.dilinkauto.desktop.config

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** [PortReachabilityProbe] 单元测试：真实回环端口可达与不可达路径。 */
class PortReachabilityProbeTest {

    @Test
    fun probe_openLocalPort_returnsReachable() = runBlocking {
        ServerSocket(0).use { server ->
            val result = PortReachabilityProbe.probe(
                host = "127.0.0.1",
                port = server.localPort,
                timeoutMs = 1_500,
            )
            assertTrue("应返回 Reachable，实际为 $result", result is ProbeResult.Reachable)
            val reachable = result as ProbeResult.Reachable
            assertEquals(server.localPort, reachable.port)
            assertTrue("延迟应 >= 0ms", reachable.latencyMs >= 0)
        }
    }

    @Test
    fun probe_closedLocalPort_returnsUnreachable() = runBlocking {
        val unusedPort = ServerSocket(0).use { it.localPort }
        val result = PortReachabilityProbe.probe(
            host = "127.0.0.1",
            port = unusedPort,
            timeoutMs = 1_500,
        )
        assertTrue("无人监听的端口应返回 Unreachable，实际为 $result", result is ProbeResult.Unreachable)
        val unreachable = result as ProbeResult.Unreachable
        assertEquals(unusedPort, unreachable.port)
        assertTrue("不可达原因不应为空", unreachable.reason.isNotBlank())
    }
}
