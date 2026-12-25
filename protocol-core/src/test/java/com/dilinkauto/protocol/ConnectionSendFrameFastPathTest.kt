package com.dilinkauto.protocol

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel as CoroutineChannel

/**
 * `Connection.sendFrame` 同步 `writeQueue.trySend` 快路径与有序回退回归测试：
 *  1. 队列有空闲且无挂起回退协程时，同步入队且不经过 `sendDispatcher` / `sendMutex`；
 *  2. 队列满载转空闲过程中，持续 `sendInput` 严格保持 FIFO 到达顺序（新帧不得插队绕过回退积压）；
 *  3. 断开竞态下（快路径与回退路径）`pendingSends` 准确归零且无未捕获协程异常；
 *  4. VIDEO / AUDIO 可丢弃背压上限保持在 `QUEUE_CAPACITY`。
 */
class ConnectionSendFrameFastPathTest {

    private fun newScope(handler: CoroutineExceptionHandler? = null): CoroutineScope {
        val ctx = Dispatchers.IO + SupervisorJob()
        return CoroutineScope(if (handler != null) ctx + handler else ctx)
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWriteQueue(conn: Connection): CoroutineChannel<FrameCodec.Frame> {
        val field = Connection::class.java.getDeclaredField("writeQueue")
        field.isAccessible = true
        return field.get(conn) as CoroutineChannel<FrameCodec.Frame>
    }

    private fun getSendMutex(conn: Connection): Mutex {
        val field = Connection::class.java.getDeclaredField("sendMutex")
        field.isAccessible = true
        return field.get(conn) as Mutex
    }

    /**
     * 回归钉子：若 `sendFrame` 回退为对空闲队列无条件 `scope.launch(sendDispatcher)` + `sendMutex.withLock`，
     * 在 `sendMutex` 被占用期间，本测试会立即失败。
     */
    @Test
    fun `sendFrame enqueues synchronously without sendDispatcher or sendMutex when queue has space`() = runBlocking {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val scope = newScope()
        try {
            val conn = Connection(clientSock, scope)
            // 不启动 writer，保证写队列只进不出且有 64 个空闲槽位。
            val sendMutex = getSendMutex(conn)
            val writeQueue = getWriteQueue(conn)

            // 先占住 sendMutex：若 sendFrame 仍无条件走 sendDispatcher + sendMutex，则帧无法入队。
            sendMutex.lock()
            try {
                val payload = "touch-down-1".toByteArray(Charsets.UTF_8)
                val accepted = conn.sendInput(InputMsg.TOUCH_DOWN, payload)
                assertTrue("空闲队列下 sendInput 必须返回 true", accepted)
                assertEquals("同步入队后 pendingSends 应立即为 1", 1, conn.pendingSends)
                assertEquals("稳态快路径不得触发回退协程派发", 0L, conn.fallbackDispatchCount.get())

                val queued = writeQueue.tryReceive().getOrNull()
                assertNotNull(
                    "队列有空闲时 sendFrame 必须同步 trySend 入队，不得依赖 sendDispatcher/sendMutex",
                    queued,
                )
                assertEquals(Channel.INPUT, queued!!.channel)
                assertEquals(InputMsg.TOUCH_DOWN, queued.messageType)
                assertEquals("touch-down-1", String(queued.payload, Charsets.UTF_8))
            } finally {
                sendMutex.unlock()
            }
        } finally {
            scope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }

    /**
     * 并发有序性测试：写队列从满载过渡到可用期间，持续提交 `TOUCH_DOWN` / `TOUCH_MOVE_BATCH` /
     * `TOUCH_UP` / `TEXT_COMMIT`，验证对端收到的帧严格保持 FIFO 顺序，后发帧不会通过 `trySend` 插队。
     */
    @Test
    fun `sendInput preserves strict FIFO order across full-to-available queue transition`() = runBlocking {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientScope = newScope()
        val serverScope = newScope()
        try {
            val clientConn = Connection(clientSock, clientScope)
            val serverConn = Connection(serverSock, serverScope)

            val totalFrames = Connection.QUEUE_CAPACITY + 160
            val receivedSeqs = CopyOnWriteArrayList<Int>()
            val receivedTypes = CopyOnWriteArrayList<Byte>()
            val latch = CountDownLatch(totalFrames)

            serverConn.onFrames(Channel.INPUT) { frame ->
                val seq = ByteBuffer.wrap(frame.payload).int
                receivedSeqs.add(seq)
                receivedTypes.add(frame.messageType)
                latch.countDown()
            }

            serverConn.start(enableHeartbeat = false)
            // 先不启动 clientConn.start()，确保前 64 帧填满写队列，后续帧进入有序回退队列。
            val msgTypes = byteArrayOf(
                InputMsg.TOUCH_DOWN,
                InputMsg.TOUCH_MOVE_BATCH,
                InputMsg.TOUCH_UP,
                InputMsg.TEXT_COMMIT,
            )

            val preStartCount = Connection.QUEUE_CAPACITY + 40
            for (seq in 0 until preStartCount) {
                val payload = ByteBuffer.allocate(4).putInt(seq).array()
                assertTrue(clientConn.sendInput(msgTypes[seq % msgTypes.size], payload))
            }

            // 启动 writer 开始排空队列，同时持续发送剩余帧，覆盖「满载 → 回退排空 → 恢复快路径」全过程。
            clientConn.start(enableHeartbeat = false)
            for (seq in preStartCount until totalFrames) {
                val payload = ByteBuffer.allocate(4).putInt(seq).array()
                assertTrue(clientConn.sendInput(msgTypes[seq % msgTypes.size], payload))
                if (seq % 16 == 0) {
                    delay(1)
                }
            }

            assertTrue(
                "所有 $totalFrames 帧必须在超时内送达，实际收到 ${receivedSeqs.size}",
                latch.await(10, TimeUnit.SECONDS),
            )
            assertTrue("满载溢出阶段必须触发有序回退路径", clientConn.fallbackDispatchCount.get() > 0L)
            val expectedSeqs = (0 until totalFrames).toList()
            assertEquals("满载转可用过程中帧顺序必须严格 FIFO", expectedSeqs, receivedSeqs.toList())
            val expectedTypes = (0 until totalFrames).map { msgTypes[it % msgTypes.size] }
            assertEquals("消息类型顺序必须与调用顺序完全一致", expectedTypes, receivedTypes.toList())

            clientConn.disconnect()
            serverConn.disconnect()
        } finally {
            clientScope.cancel()
            serverScope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }

    /**
     * 断开竞态测试（快路径）：`connected` 仍为 true 但 `writeQueue` 已被并发关闭时，
     * `sendFrame` 必须回滚 `pendingSends` 为 0 且不抛出未捕获异常。
     */
    @Test
    fun `disconnect race on fast path rolls back pendingSends without unhandled exception`() = runBlocking {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val uncaughtCount = AtomicInteger(0)
        val handler = CoroutineExceptionHandler { _, _ -> uncaughtCount.incrementAndGet() }
        val scope = newScope(handler)
        try {
            val conn = Connection(clientSock, scope)
            conn.start(enableHeartbeat = false)
            getWriteQueue(conn).close()

            val result = conn.sendInput(InputMsg.TOUCH_DOWN, "race".toByteArray(Charsets.UTF_8))
            assertFalse("写队列已关闭时快路径应返回 false", result)
            assertEquals("快路径遇关闭队列必须回滚 pendingSends 为 0", 0, conn.pendingSends)
            assertEquals("队列已关闭时不得启动回退协程", 0L, conn.fallbackDispatchCount.get())
            assertEquals("不得产生未捕获协程异常", 0, uncaughtCount.get())

            conn.disconnect()
        } finally {
            scope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }

    /**
     * 断开竞态测试（回退路径）：写队列满载且有大量回退协程挂起等待时并发 `disconnect()`，
     * 验证 `pendingSends` 最终归零且无未捕获协程异常逃逸。
     */
    @Test
    fun `disconnect race with pending fallback coroutines drains pendingSends to zero without unhandled exception`() = runBlocking {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val uncaughtCount = AtomicInteger(0)
        val handler = CoroutineExceptionHandler { _, _ -> uncaughtCount.incrementAndGet() }
        val scope = newScope(handler)
        try {
            val conn = Connection(clientSock, scope)
            // 不启动 writer，填满 64 槽位并额外压入 40 条回退帧。
            val payload = ByteArray(32) { 7 }
            repeat(Connection.QUEUE_CAPACITY + 40) {
                conn.sendInput(InputMsg.TOUCH_MOVE_BATCH, payload)
            }
            assertTrue("压入回退帧后 pendingSends 应大于容量", conn.pendingSends > Connection.QUEUE_CAPACITY)

            // 并发断开：关闭写队列并唤醒挂起中的回退协程。
            conn.disconnect()

            // 等待所有回退协程走完 finally 回滚 pendingSendCount。
            val deadline = System.currentTimeMillis() + 5_000L
            while (conn.pendingSends != 0 && System.currentTimeMillis() < deadline) {
                delay(10)
            }

            assertEquals("断开后所有挂起回退协程必须回滚，pendingSends 归零", 0, conn.pendingSends)
            assertEquals("断开竞态不得产生未捕获协程异常", 0, uncaughtCount.get())
        } finally {
            scope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }

    /**
     * 可丢弃背压测试：VIDEO / AUDIO 在队列满载时仍按 `QUEUE_CAPACITY` 丢弃，
     * 保持 `pendingSends` 有界。
     */
    @Test
    fun `droppable video and audio frames remain bounded by QUEUE_CAPACITY`() = runBlocking {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val scope = newScope()
        try {
            val conn = Connection(clientSock, scope)
            // 不启动 writer，确保确定性填满队列。
            val payload = ByteArray(128) { 3 }

            var accepted = 0
            var dropped = 0
            repeat(Connection.QUEUE_CAPACITY + 50) { i ->
                val ok = if (i % 2 == 0) {
                    conn.sendVideo(VideoMsg.FRAME, payload)
                } else {
                    conn.sendAudio(AudioMsg.FRAME, payload)
                }
                if (ok) accepted++ else dropped++
            }

            assertEquals("前 QUEUE_CAPACITY 帧应全部接收", Connection.QUEUE_CAPACITY, accepted)
            assertEquals("超出容量的可丢弃帧应全部拒绝", 50, dropped)
            assertEquals("pendingSends 必须停在 QUEUE_CAPACITY", Connection.QUEUE_CAPACITY, conn.pendingSends)

            conn.disconnect()
        } finally {
            scope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }
}
