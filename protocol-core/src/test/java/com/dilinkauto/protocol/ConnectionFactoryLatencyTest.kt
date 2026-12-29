package com.dilinkauto.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.channels.ServerSocketChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 验证 `ConnectionFactory` 与 `VdSessionAuth` 改为 NIO `Selector` 事件驱动等待后的低延迟与及时取消。
 */
class ConnectionFactoryLatencyTest {

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun `loopback accept, connect, and connectAuthenticated complete under 50ms`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val authExecutor = Executors.newSingleThreadExecutor()
        val authServer = ServerSocketChannel.open().apply {
            bind(InetSocketAddress("127.0.0.1", 0))
            configureBlocking(false)
        }
        try {
            val port = findFreePort()
            val acceptedDeferred = async { ConnectionFactory.accept(port, scope) }
            // 给 accept 短暂时间完成 bind 并进入 OP_ACCEPT 等待
            delay(BIND_SETTLE_MS)

            val connectStartNs = System.nanoTime()
            val clientConn = ConnectionFactory.connect("127.0.0.1", port, scope)
            val serverConn = acceptedDeferred.await()
            val plainElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartNs)

            clientConn.disconnect()
            serverConn.disconnect()

            val token = VdSessionAuth.newAuthToken()
            val authPort = (authServer.localAddress as InetSocketAddress).port
            val serverAuthFuture = authExecutor.submit<Boolean> {
                while (true) {
                    val accepted = authServer.accept()
                    if (accepted != null) {
                        accepted.use { ch ->
                            ch.configureBlocking(false)
                            return@submit VdSessionAuth.readAndVerifyServerHandshake(ch, token, timeoutMs = 2_000L)
                        }
                    }
                    Thread.sleep(1)
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }

            val authStartNs = System.nanoTime()
            val authConn = ConnectionFactory.connectAuthenticated("127.0.0.1", authPort, token, scope)
            val authElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - authStartNs)
            val serverOk = serverAuthFuture.get(2, TimeUnit.SECONDS)
            authConn.disconnect()

            assertTrue("服务端认证握手必须通过", serverOk)
            assertTrue(
                "回环 connect+accept 应无 50ms/100ms 轮询延迟 (<${MAX_LOOPBACK_MS}ms)，实际=${plainElapsedMs}ms",
                plainElapsedMs < MAX_LOOPBACK_MS,
            )
            assertTrue(
                "回环 connectAuthenticated 应无轮询延迟 (<${MAX_LOOPBACK_MS}ms)，实际=${authElapsedMs}ms",
                authElapsedMs < MAX_LOOPBACK_MS,
            )
        } finally {
            runCatching { authServer.close() }
            authExecutor.shutdownNow()
            scope.cancel()
        }
    }

    @Test
    fun `idle ConnectionFactory accept cancels immediately via selector wakeup`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val port = findFreePort()
        try {
            var caughtCancellation = false
            val job = launch {
                try {
                    ConnectionFactory.accept(port, scope)
                } catch (_: CancellationException) {
                    caughtCancellation = true
                }
            }
            delay(IDLE_BEFORE_CANCEL_MS)
            val cancelStartNs = System.nanoTime()
            job.cancel()
            job.join()
            val cancelElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStartNs)

            assertTrue("accept 协程取消时应抛出 CancellationException", caughtCancellation)
            assertTrue(
                "accept 阻塞在 Selector 上时取消应立即唤醒 (<${MAX_CANCEL_MS}ms)，实际=${cancelElapsedMs}ms",
                cancelElapsedMs < MAX_CANCEL_MS,
            )
        } finally {
            scope.cancel()
        }
    }

    companion object {
        private const val BIND_SETTLE_MS = 25L
        private const val IDLE_BEFORE_CANCEL_MS = 40L
        private const val MAX_LOOPBACK_MS = 50L
        private const val MAX_CANCEL_MS = 50L
    }
}
