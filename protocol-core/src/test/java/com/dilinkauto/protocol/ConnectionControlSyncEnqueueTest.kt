package com.dilinkauto.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * issue #363（方向 A1）回归钉子：控制帧必须**同步入队**并真实返回入队成败，
 * 不再经单线程派发器异步消化、调用方无条件拿到 true。
 *
 * 覆盖口径：
 *  1. 写队列已关闭（对端断开竞态窗口）时 `sendControl` 返回 false；
 *  2. 队列满载时 `sendControl` **立即**返回 false，不挂起、不阻塞调用线程；
 *  3. 正常连接下连续控制帧按 FIFO 调用顺序到达；
 *  4. 既有视频 / 音频 / 触摸派发路径由 `:protocol-core:test` 全量回归钉子守护。
 *
 * 一致性口径：返回 true 只代表「已入 FIFO 队列」，不等于对端已收到
 * （writer 写出 / 网络仍可能失败）；本单不测端到端 ack。
 */
class ConnectionControlSyncEnqueueTest {

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun createConnection(scope: CoroutineScope): Connection {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = (server.localAddress as InetSocketAddress).port
        val client = SocketChannel.open()
        client.connect(InetSocketAddress("127.0.0.1", port))
        server.accept()
        server.close()
        return Connection(client, scope)
    }

    /** 反射关闭私有写队列，模拟「连接标志仍为 true、队列已被断开竞态关闭」窗口。 */
    @Suppress("UNCHECKED_CAST")
    private fun closeWriteQueue(conn: Connection) {
        val f = Connection::class.java.getDeclaredField("writeQueue")
        f.isAccessible = true
        val queue = f.get(conn) as kotlinx.coroutines.channels.Channel<FrameCodec.Frame>
        queue.close()
    }

    @Test
    fun `sendControl returns false when write queue closed`() {
        val scope = newScope()
        val conn = createConnection(scope)
        conn.start(enableHeartbeat = false)
        closeWriteQueue(conn)

        val before = conn.pendingSends
        val enqueued = conn.sendControl(ControlMsg.GO_HOME, "closed".toByteArray())

        assertFalse("队列已关闭时 sendControl 必须返回 false", enqueued)
        assertEquals("拒绝路径不得保留未决计数", before, conn.pendingSends)

        scope.cancel()
    }

    @Test
    fun `sendControl returns false immediately when queue saturated without blocking`() = runBlocking {
        val scope = newScope()
        val conn = createConnection(scope)
        // 不启动 writer：写队列只进不出，便于确定性地撑满容量。

        // 同步挂起路径把队列填到容量上限（64 帧占满有界缓冲）。
        val dummy = ByteArray(1024) { 1 }
        repeat(Connection.QUEUE_CAPACITY) {
            conn.sendFrameSuspending(FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, dummy))
        }

        val start = System.nanoTime()
        val enqueued = conn.sendControl(ControlMsg.GO_HOME, "saturated".toByteArray())
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertFalse("写队列满载时 sendControl 必须返回 false", enqueued)
        assertTrue(
            "满载拒绝不得挂起调用线程（实测 ${elapsedMs}ms，阈值 1000ms）",
            elapsedMs < 1000
        )
        assertTrue(
            "拒绝后未决计数不得越过容量（实际 ${conn.pendingSends}）",
            conn.pendingSends <= Connection.QUEUE_CAPACITY
        )

        scope.cancel()
    }

    @Test
    fun `consecutive control frames arrive in FIFO call order`() = runBlocking {
        val clientScope = newScope()
        val serverScope = newScope()
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientConn = Connection(clientSock, clientScope)
        val serverConn = Connection(serverSock, serverScope)

        val received = mutableListOf<String>()
        val latch = CountDownLatch(3)
        serverConn.onFrames(Channel.CONTROL) { frame ->
            synchronized(received) { received.add(String(frame.payload, Charsets.UTF_8)) }
            latch.countDown()
        }

        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        // 连续三条控制帧：上行顺序必须等于调用顺序（c1 → c2 → c3）。
        assertTrue(clientConn.sendControl(ControlMsg.GO_HOME, "c1".toByteArray()))
        assertTrue(clientConn.sendControl(ControlMsg.GO_HOME, "c2".toByteArray()))
        assertTrue(clientConn.sendControl(ControlMsg.GO_HOME, "c3".toByteArray()))

        assertTrue("三帧必须在超时内到达", latch.await(5, TimeUnit.SECONDS))
        assertEquals(
            "连续控制帧必须保持 FIFO 调用顺序",
            listOf("c1", "c2", "c3"),
            synchronized(received) { received.toList() }
        )

        clientConn.disconnect()
        serverConn.disconnect()
        clientScope.cancel()
        serverScope.cancel()
    }
}
