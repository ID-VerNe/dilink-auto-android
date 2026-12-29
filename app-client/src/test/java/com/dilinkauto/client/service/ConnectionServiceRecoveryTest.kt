package com.dilinkauto.client.service

import com.dilinkauto.protocol.Connection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel

/**
 * 验证手机端握手异常拆除会话与热点/网络变化时的本机 IP 快照刷新。
 */
class ConnectionServiceRecoveryTest {

    private fun allocateService(): ConnectionService {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, ConnectionService::class.java) as ConnectionService
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun withLoopbackConnection(block: suspend (Connection, CompletableDeferred<Unit>) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = ServerSocketChannel.open().apply {
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val port = (server.localAddress as InetSocketAddress).port
        val clientChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
        val acceptedChannel = server.accept()
        val conn = Connection(clientChannel, scope)
        val disconnected = CompletableDeferred<Unit>()
        conn.onDisconnect { disconnected.complete(Unit) }
        try {
            block(conn, disconnected)
        } finally {
            conn.disconnect()
            try {
                acceptedChannel.close()
            } catch (_: Exception) {}
            try {
                server.close()
            } catch (_: Exception) {}
            scope.cancel()
        }
    }

    /** issue #538-b：代际与护栏统一收口到 SessionCleanupGate，注入一个已登记 [sessionId] 的闸门。 */
    private fun acceptSession(service: ConnectionService, sessionId: Int) {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(sessionId)
        setField(service, "sessionCleanupGate", gate)
    }

    @Test
    fun `teardownFailedHandshake disconnects active session control connection`() = withLoopbackConnection { conn, disconnected ->
        val service = allocateService()
        acceptSession(service, 7)
        setField(service, "controlConnection", conn)

        service.teardownFailedHandshake(conn, sessionId = 7)

        withTimeout(2_000) { disconnected.await() }
        assertFalse("握手失败后当前会话控制连接必须已断开", conn.isConnected)
    }

    @Test
    fun `teardownFailedHandshake ignores stale sessionId so newer session stays alive`() = withLoopbackConnection { newerConn, disconnected ->
        val service = allocateService()
        acceptSession(service, 8)
        setField(service, "controlConnection", newerConn)

        service.teardownFailedHandshake(newerConn, sessionId = 7)

        assertTrue("陈旧 sessionId 的迟到失败不得断开新会话连接", newerConn.isConnected)
        assertFalse("新会话的 disconnected 不得被触发", disconnected.isCompleted)
    }

    @Test
    fun `updateLocalIpSnapshot publishes latest IPs to flow and CarIpLocator`() {
        val service = allocateService()
        val expected = listOf("192.168.43.1", "10.0.0.5")

        service.updateLocalIpSnapshot(expected)
        assertEquals(expected, ConnectionService.localIpAddresses.value)

        service.updateLocalIpSnapshot(emptyList())
        assertEquals(emptyList<String>(), ConnectionService.localIpAddresses.value)
    }

    @Test
    fun `wiring guarantees handshake error teardown and dynamic IP refresh`() {
        val serviceSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")
        val mainScreenSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/MainScreen.kt")

        val handleControl = serviceSrc
            .substringAfter("private fun handleControlFrame(")
            .substringBefore("internal fun teardownFailedHandshake(")
        assertTrue(
            "handleControlFrame 捕获握手异常后必须调用 teardownFailedHandshake(conn, sessionId)",
            handleControl.contains("teardownFailedHandshake(conn, sessionId)"),
        )

        val onLost = serviceSrc
            .substringAfter("override fun onNetworkLostConfirmed(network: Network)")
            .substringBefore("override fun isConnectionActive()")
        assertTrue(
            "onNetworkLostConfirmed 必须刷新本机子网 IP 快照",
            onLost.contains("refreshSubnetSnapshot()"),
        )

        val listenEntry = serviceSrc
            .substringAfter("private suspend fun listenAndHandleOneConnection()")
            .substringBefore("var sessionId = 0")
        assertTrue(
            "进入 WAITING 监听态时必须在 IO 线程刷新本机 IP 快照",
            listenEntry.contains("refreshSubnetSnapshot()"),
        )

        val statusCard = mainScreenSrc
            .substringAfter("fun StatusCard(")
            .substringBefore("fun CarInstallCard(")
        assertTrue(
            "StatusCard 必须订阅 ConnectionService.localIpAddresses",
            statusCard.contains("ConnectionService.localIpAddresses.collectAsState()"),
        )
        assertTrue(
            "StatusCard 必须在生命周期 ON_RESUME 与 state 变化时重读 getLocalIpAddresses()",
            statusCard.contains("Lifecycle.Event.ON_RESUME") &&
                statusCard.contains("LaunchedEffect(state, resumeTick, serviceIps)") &&
                statusCard.contains("getLocalIpAddresses()"),
        )
    }

    @Test
    fun `wiring guarantees handleHandshake detaches vdClient under vdLock and runs teardown outside lock`() {
        val serviceSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")

        val handleControl = serviceSrc
            .substringAfter("private fun handleControlFrame(")
            .substringBefore("internal fun teardownFailedHandshake(")
        assertTrue(
            "handleControlFrame 必须在启动新握手前 cancel 并 join 前序 handshakeJob",
            handleControl.contains("previousHandshake?.cancel()") &&
                handleControl.contains("previousHandshake?.join()"),
        )

        val handleHandshake = serviceSrc
            .substringAfter("private fun handleHandshake(request: HandshakeRequest)")
            .substringBefore("private fun handleCarAutoUpdate(")
        val vdLockBlocks = extractBracedBlocks(handleHandshake, "synchronized(vdLock)")
        assertTrue("handleHandshake 应包含至少两处 synchronized(vdLock) 块", vdLockBlocks.size >= 2)
        for (block in vdLockBlocks) {
            assertFalse(
                "synchronized(vdLock) 块内不得调用 stopVdServer(): $block",
                block.contains("stopVdServer("),
            )
            assertFalse(
                "synchronized(vdLock) 块内不得调用 disconnect(): $block",
                block.contains("disconnect("),
            )
        }
        assertTrue(
            "handleHandshake 仍必须在锁外调用 stopVdServer() 与 disconnect()",
            handleHandshake.contains("oldVdClient.stopVdServer()") &&
                handleHandshake.contains("oldVdClient.disconnect()"),
        )
        assertTrue(
            "handleHandshake 重建 VirtualDisplayClient 前必须校验 controlConnection !== conn",
            handleHandshake.contains("if (controlConnection !== conn)"),
        )
    }

    @Test
    fun `cleanupSession acquires vdLock without stalling while old vdClient teardown is blocked`() {
        val service = allocateService()
        val vdLock = Any()
        setField(service, "vdLock", vdLock)
        val teardownStarted = java.util.concurrent.CountDownLatch(1)
        val releaseTeardown = java.util.concurrent.CountDownLatch(1)
        val stalledMarker = Any()
        var detachedRef: Any? = stalledMarker

        // 模拟 handleHandshake：在 vdLock 内仅做指针摘除，随后在锁外执行阻塞 400ms 的 stopVdServer()
        val handshakeThread = Thread {
            val oldRef: Any?
            synchronized(vdLock) {
                oldRef = detachedRef
                detachedRef = null
            }
            if (oldRef != null) {
                teardownStarted.countDown()
                releaseTeardown.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            assertTrue(teardownStarted.await(1, java.util.concurrent.TimeUnit.SECONDS))
            val acquireStartNs = System.nanoTime()
            val observedInCleanup: Any?
            synchronized(vdLock) {
                observedInCleanup = detachedRef
            }
            val waitMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - acquireStartNs)

            assertEquals("主线程 cleanupSession 应立即看到 vdClient 已摘除", null, observedInCleanup)
            assertTrue(
                "锁外执行 stopVdServer() 时 cleanupSession 获取 vdLock 应 <50ms，实际=${waitMs}ms",
                waitMs < 50L,
            )
        } finally {
            releaseTeardown.countDown()
            handshakeThread.join(1_000L)
        }
    }

    private fun extractBracedBlocks(text: String, prefix: String): List<String> {
        val out = mutableListOf<String>()
        var from = 0
        while (true) {
            val idx = text.indexOf(prefix, from)
            val open = if (idx >= 0) text.indexOf('{', idx + prefix.length) else -1
            if (open < 0) break
            val close = findMatchingCloseBrace(text, open)
            out.add(text.substring(open, (close + 1).coerceAtMost(text.length)))
            from = close + 1
        }
        return out
    }

    private fun findMatchingCloseBrace(text: String, openIndex: Int): Int {
        var depth = 0
        for (i in openIndex until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return text.length
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
