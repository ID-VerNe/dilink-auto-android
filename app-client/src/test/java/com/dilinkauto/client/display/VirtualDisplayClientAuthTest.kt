package com.dilinkauto.client.display

import android.content.ContextWrapper
import com.dilinkauto.protocol.VdLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 生命周期回环通道（127.0.0.1:19647）会话令牌鉴权单测：
 * 验证未鉴权客户端、错误令牌客户端与建连不发字节的卡死客户端都会被拒绝并关闭，
 * 且不会中止 `acceptConnection`，随后持有正确 32 字节令牌的合法客户端能够正常完成握手。
 */
class VirtualDisplayClientAuthTest {

    private class RecordingLog : RelayLog {
        val infos = CopyOnWriteArrayList<String>()
        val warns = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<Pair<String, Throwable>>()

        override fun info(msg: String) {
            infos += msg
        }
        override fun warn(msg: String) {
            warns += msg
        }
        override fun error(msg: String, err: Throwable) {
            errors += msg to err
        }
    }

    private fun buildValidHandshake(token: ByteArray, displayId: Int, directInjection: Boolean): ByteArray {
        val buf = ByteBuffer.allocate(1 + VdLifecycle.AUTH_TOKEN_BYTES + 6)
        buf.put(VdLifecycle.MSG_AUTH)
        buf.put(token)
        buf.put(VdLifecycle.MSG_DISPLAY_READY)
        buf.putInt(displayId)
        buf.put(if (directInjection) 1 else 0)
        return buf.array()
    }

    @Test
    fun `未鉴权直发 MSG_DISPLAY_READY 被拒绝且不中止 accept，随后合法令牌完成握手`() = runBlocking {
        val token = VdLifecycle.generateAuthToken()
        val tokenHex = VdLifecycle.encodeAuthTokenHex(token)
        val log = RecordingLog()
        val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = VirtualDisplayClient(
            scope = clientScope,
            appContext = ContextWrapper(null),
            expectedAuthToken = token,
            candidateHandshakeTimeoutMs = 500L,
            log = log,
        )
        val ready = CompletableDeferred<Unit>()
        client.onDisplayReady = { ready.complete(Unit) }

        try {
            client.startListening(0)
            val port = client.boundPort()
            assertTrue("应绑定到有效临时端口: $port", port > 0)

            val acceptDeferred = async(Dispatchers.IO) {
                client.acceptConnection(port = port, timeoutMs = 5000)
            }

            // 1. 恶意/未鉴权回环客户端直接发送 MSG_DISPLAY_READY（无 MSG_AUTH）
            Socket().use { attacker ->
                attacker.connect(InetSocketAddress("127.0.0.1", port), 1000)
                val legacyReady = ByteBuffer.allocate(6)
                    .put(VdLifecycle.MSG_DISPLAY_READY)
                    .putInt(999)
                    .put(1)
                    .array()
                attacker.getOutputStream().write(legacyReady)
                attacker.getOutputStream().flush()
                attacker.soTimeout = 1000
                // 服务端应拒绝并关闭该候选连接（读到 EOF）
                val eof = attacker.getInputStream().read()
                assertEquals("未鉴权候选连接应被服务端关闭", -1, eof)
            }

            // 2. 真正的 vd-server 携带正确 32 字节会话令牌连入
            Socket().use { legit ->
                legit.connect(InetSocketAddress("127.0.0.1", port), 1000)
                legit.getOutputStream().write(buildValidHandshake(token, displayId = 7, directInjection = true))
                legit.getOutputStream().flush()

                assertTrue("合法客户端应完成握手", acceptDeferred.await())
                ready.await()
                assertTrue(client.isConnected)
                assertEquals(7, client.displayId)
                assertTrue(client.hasDirectInjection)
            }

            assertTrue("拒绝未鉴权连接应记录 W 级告警", log.warns.any { it.contains("Rejected unauthenticated") })
            assertFalse("日志绝不得泄露会话令牌", (log.infos + log.warns).any { it.contains(tokenHex) })
        } finally {
            client.disconnect()
            clientScope.cancel()
        }
    }

    @Test
    fun `错误 32 字节令牌被拒绝且不中止 accept，随后合法令牌完成握手`() = runBlocking {
        val expectedToken = VdLifecycle.generateAuthToken()
        val wrongToken = expectedToken.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        val log = RecordingLog()
        val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = VirtualDisplayClient(
            scope = clientScope,
            appContext = ContextWrapper(null),
            expectedAuthToken = expectedToken,
            candidateHandshakeTimeoutMs = 500L,
            log = log,
        )

        try {
            client.startListening(0)
            val port = client.boundPort()
            val acceptDeferred = async(Dispatchers.IO) {
                client.acceptConnection(port = port, timeoutMs = 5000)
            }

            // 1. 错误令牌客户端
            Socket().use { attacker ->
                attacker.connect(InetSocketAddress("127.0.0.1", port), 1000)
                attacker.getOutputStream().write(buildValidHandshake(wrongToken, displayId = 88, directInjection = false))
                attacker.getOutputStream().flush()
                attacker.soTimeout = 1000
                assertEquals("错误令牌连接应被关闭", -1, attacker.getInputStream().read())
            }

            // 2. 合法令牌客户端
            Socket().use { legit ->
                legit.connect(InetSocketAddress("127.0.0.1", port), 1000)
                legit.getOutputStream().write(buildValidHandshake(expectedToken, displayId = 12, directInjection = false))
                legit.getOutputStream().flush()

                assertTrue("合法客户端应完成握手", acceptDeferred.await())
                assertTrue(client.isConnected)
                assertEquals(12, client.displayId)
                assertFalse(client.hasDirectInjection)
            }

            assertTrue("错误令牌应记录 W 级告警", log.warns.any { it.contains("invalid session token") })
        } finally {
            client.disconnect()
            clientScope.cancel()
        }
    }

    @Test
    fun `回环客户端建连后不发字节在短超时后被踢掉，不阻塞后续合法客户端`() = runBlocking {
        val expectedToken = VdLifecycle.generateAuthToken()
        val log = RecordingLog()
        val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = VirtualDisplayClient(
            scope = clientScope,
            appContext = ContextWrapper(null),
            expectedAuthToken = expectedToken,
            candidateHandshakeTimeoutMs = 250L,
            log = log,
        )

        try {
            client.startListening(0)
            val port = client.boundPort()
            val acceptDeferred = async(Dispatchers.IO) {
                client.acceptConnection(port = port, timeoutMs = 5000)
            }

            // 1. 恶意客户端建连后保持静默，试图卡死 accept 循环
            Socket().use { staller ->
                staller.connect(InetSocketAddress("127.0.0.1", port), 1000)
                staller.soTimeout = 1500
                // 等待短超时将其踢掉并关闭连接
                assertEquals("静默卡死连接应在短超时后被服务端关闭", -1, staller.getInputStream().read())
            }

            // 2. 随后合法客户端仍能顺利完成握手
            Socket().use { legit ->
                legit.connect(InetSocketAddress("127.0.0.1", port), 1000)
                legit.getOutputStream().write(buildValidHandshake(expectedToken, displayId = 21, directInjection = true))
                legit.getOutputStream().flush()

                assertTrue("合法客户端应完成握手", acceptDeferred.await())
                assertTrue(client.isConnected)
                assertEquals(21, client.displayId)
            }

            assertTrue("静默超时应记录 W 级告警", log.warns.any { it.contains("Timed out") })
        } finally {
            client.disconnect()
            clientScope.cancel()
        }
    }
}
