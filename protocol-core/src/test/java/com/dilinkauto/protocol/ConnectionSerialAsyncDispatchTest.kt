package com.dilinkauto.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * issue #536（第二代）回归墓碑：非内联通道（AUDIO / DATA）listener 必须串行、按到达顺序、
 * 不重叠执行；reader 不被慢 listener 阻塞；不继承调用方 Main scope dispatcher；disconnect 后不再派发。
 */
class ConnectionSerialAsyncDispatchTest {

    @Test
    fun `DATA listener is serial ordered non overlapping and does not block VIDEO`() {
        assertSerialNonBlocking(Channel.DATA, DataMsg.MEDIA_METADATA)
    }

    @Test
    fun `AUDIO listener on 9640 connection is serial ordered non overlapping and does not block reader`() {
        assertSerialNonBlocking(Channel.AUDIO, AudioMsg.FRAME)
    }

    @Test
    fun `disconnect drops queued async frames without residual dispatch`() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverConn = Connection(serverSock, serverScope)
        val releaseGate = CountDownLatch(1)
        val firstEntered = CountDownLatch(1)
        val afterGate = AtomicInteger(0)
        val isFirst = java.util.concurrent.atomic.AtomicBoolean(true)

        serverConn.onFrames(Channel.DATA) {
            if (isFirst.getAndSet(false)) firstEntered.countDown()
            releaseGate.await(GATE_TIMEOUT_S, TimeUnit.SECONDS)
            afterGate.incrementAndGet()
        }
        serverConn.start(enableHeartbeat = false)

        try {
            // 使用慢 listener 占住首帧，再发一批帧积压在队列里
            writeSeq(clientSock, Channel.DATA, DataMsg.MEDIA_METADATA, 0)
            assertTrue(firstEntered.await(WAIT_S, TimeUnit.SECONDS))
            for (i in 1 until BACKLOG_FRAMES) {
                writeSeq(clientSock, Channel.DATA, DataMsg.MEDIA_METADATA, i)
            }
            Thread.sleep(SETTLE_MS)
            serverConn.disconnect()
            releaseGate.countDown()
            Thread.sleep(POST_RELEASE_MS)
            assertEquals("断开后只有已在执行的 1 帧可完成，队列中的帧不得再被派发", 1, afterGate.get())
        } finally {
            releaseGate.countDown()
            runCatching { clientSock.close() }
            serverConn.disconnect()
            serverScope.cancel()
        }
    }

    @Test
    fun `async listener runs off caller Main-like scope dispatcher`() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, MAIN_THREAD_NAME) }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val serverScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val serverConn = Connection(serverSock, serverScope)
        val threadNames = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)

        serverConn.onFrames(Channel.AUDIO) {
            threadNames.add(Thread.currentThread().name)
            latch.countDown()
        }
        serverConn.start(enableHeartbeat = false)

        try {
            writeSeq(clientSock, Channel.AUDIO, AudioMsg.FRAME, 0)
            assertTrue("异步 listener 未在超时内执行", latch.await(WAIT_S, TimeUnit.SECONDS))
            assertFalse(
                "异步 listener 不得跑在传入 scope 的主线程 dispatcher 上（issue #536）: $threadNames",
                threadNames.any { it.startsWith(MAIN_THREAD_NAME) },
            )
        } finally {
            runCatching { clientSock.close() }
            serverConn.disconnect()
            serverScope.cancel()
            mainDispatcher.close()
        }
    }

    @Test
    fun `async listener Throwable disconnects connection and records reason`() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverConn = Connection(serverSock, serverScope)
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val disconnected = CountDownLatch(1)

        serverConn.onLog { logs.add(it) }
        serverConn.onDisconnect { disconnected.countDown() }
        serverConn.onFrames(Channel.DATA) { throw IllegalStateException(BOOM_MESSAGE) }
        serverConn.start(enableHeartbeat = false)

        try {
            writeSeq(clientSock, Channel.DATA, DataMsg.MEDIA_METADATA, 1)
            assertTrue("listener 抛异常后应触发 disconnect", disconnected.await(WAIT_S, TimeUnit.SECONDS))
            assertFalse(serverConn.isConnected)
            assertTrue(
                "disconnectReason 日志缺失: $logs",
                logs.any { it.contains("frame handler") && it.contains(BOOM_MESSAGE) },
            )
        } finally {
            runCatching { clientSock.close() }
            serverConn.disconnect()
            serverScope.cancel()
        }
    }

    @Test
    fun `backlog above threshold emits throttled diagnostic log without dropping frames`() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverConn = Connection(serverSock, serverScope)
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val done = CountDownLatch(BACKLOG_FRAMES)

        serverConn.onLog { logs.add(it) }
        serverConn.onFrames(Channel.AUDIO) {
            started.countDown()
            release.await(GATE_TIMEOUT_S, TimeUnit.SECONDS)
            done.countDown()
        }
        serverConn.start(enableHeartbeat = false)

        try {
            repeat(BACKLOG_FRAMES) { writeSeq(clientSock, Channel.AUDIO, AudioMsg.FRAME, it) }
            assertTrue(started.await(WAIT_S, TimeUnit.SECONDS))
            Thread.sleep(SETTLE_MS)
            release.countDown()
            assertTrue("积压帧不得被静默丢弃", done.await(WAIT_S, TimeUnit.SECONDS))
            assertTrue("积压超阈值应打限流诊断日志: $logs", logs.any { it.contains("async frame dispatch backlog=") })
        } finally {
            release.countDown()
            runCatching { clientSock.close() }
            serverConn.disconnect()
            serverScope.cancel()
        }
    }

    private fun assertSerialNonBlocking(asyncCh: Byte, msgType: Byte) {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverConn = Connection(serverSock, serverScope)
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val allDone = CountDownLatch(ASYNC_COUNT)
        val videoDone = CountDownLatch(VIDEO_COUNT)

        serverConn.onFrames(asyncCh) { frame ->
            val id = ByteBuffer.wrap(frame.payload).int
            val nowActive = active.incrementAndGet()
            maxConcurrent.updateAndGet { prev -> maxOf(prev, nowActive) }
            order.add(id)
            if (id == 0) {
                firstStarted.countDown()
                releaseFirst.await(GATE_TIMEOUT_S, TimeUnit.SECONDS)
            } else {
                Thread.sleep(SLOW_LISTENER_MS)
            }
            active.decrementAndGet()
            allDone.countDown()
        }
        serverConn.onFrames(Channel.VIDEO) { videoDone.countDown() }
        serverConn.start(enableHeartbeat = false)

        try {
            writeSeq(clientSock, asyncCh, msgType, 0)
            assertTrue("首帧慢 listener 未开始", firstStarted.await(WAIT_S, TimeUnit.SECONDS))
            for (i in 1 until ASYNC_COUNT) {
                writeSeq(clientSock, asyncCh, msgType, i)
                if ((i + 1) % VIDEO_STRIDE == 0) {
                    FrameCodec.writeFrameToChannel(clientSock, FrameCodec.Frame(Channel.VIDEO, 1, byteArrayOf(1)))
                }
            }
            assertTrue("慢 listener 阻塞期间 VIDEO 未全部处理，reader 被阻塞", videoDone.await(WAIT_S, TimeUnit.SECONDS))
            releaseFirst.countDown()
            assertTrue("异步帧未全部完成", allDone.await(WAIT_S, TimeUnit.SECONDS))
            assertEquals("listener 最大并发数必须为 1（不得并发重叠）", 1, maxConcurrent.get())
            assertEquals("listener 调用顺序必须与 socket 到达顺序一致", (0 until ASYNC_COUNT).toList(), order.toList())
        } finally {
            releaseFirst.countDown()
            runCatching { clientSock.close() }
            serverConn.disconnect()
            serverScope.cancel()
        }
    }

    private fun writeSeq(sock: SocketChannel, channelId: Byte, msgType: Byte, seq: Int) {
        val payload = ByteBuffer.allocate(PAYLOAD_BYTES).putInt(seq).array()
        FrameCodec.writeFrameToChannel(sock, FrameCodec.Frame(channelId, msgType, payload))
    }

    private companion object {
        const val ASYNC_COUNT = 40
        const val VIDEO_COUNT = 8
        const val VIDEO_STRIDE = 5
        const val BACKLOG_FRAMES = 45
        const val PAYLOAD_BYTES = 4
        const val WAIT_S = 5L
        const val GATE_TIMEOUT_S = 5L
        const val SLOW_LISTENER_MS = 15L
        const val SETTLE_MS = 200L
        const val POST_RELEASE_MS = 400L
        const val MAIN_THREAD_NAME = "fake-main-thread"
        const val BOOM_MESSAGE = "boom-536"
    }
}
