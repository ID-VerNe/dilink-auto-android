package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.InputMsg
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.TouchEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CarTouchSenderTest {

    private fun createConnectedSockets(): Pair<SocketChannel, SocketChannel> {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val client = SocketChannel.open(server.localAddress)
        val accepted = server.accept()
        server.close()
        return Pair(client, accepted)
    }

    @Test
    fun testDropCountIncrementsWhenConnectionNull() {
        val sender = CarTouchSender(
            inputConnectionProvider = { null },
            stateProvider = { CarConnectionService.State.CONNECTED },
            log = { _, _ -> },
        )

        assertEquals(0L, sender.getDropCount())
        sender.sendTouchEvent(TouchEvent(0, 0, 100f, 100f, 1f, 1000L))
        assertEquals(1L, sender.getDropCount())
        sender.sendTouchBatch(listOf(TouchEvent(2, 0, 100f, 100f, 1f, 1000L)))
        assertEquals(2L, sender.getDropCount())

        sender.resetCounters()
        assertEquals(0L, sender.getDropCount())
        sender.shutdown()
    }

    @Test
    fun testSendCountAndMultiBatchIncrements() {
        val (clientSock, serverSock) = createConnectedSockets()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val conn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        conn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        val latch = CountDownLatch(2)
        serverConn.onFrames(Channel.INPUT) {
            latch.countDown()
        }

        val sender = CarTouchSender(
            inputConnectionProvider = { conn },
            stateProvider = { CarConnectionService.State.CONNECTED },
            log = { _, _ -> },
        )

        sender.sendTouchEvent(TouchEvent(0, 0, 100f, 100f, 1f, 1000L))
        sender.sendTouchBatch(
            listOf(
                TouchEvent(2, 0, 100f, 100f, 1f, 1000L),
                TouchEvent(2, 1, 200f, 200f, 1f, 1000L),
            ),
        )

        assertTrue("Frames received within timeout", latch.await(3, TimeUnit.SECONDS))
        val counterDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (
            (sender.getSendCount() < 2L || sender.getMultiBatchCount() < 1L) &&
            System.nanoTime() < counterDeadline
        ) {
            Thread.sleep(10)
        }
        assertEquals(2L, sender.getSendCount())
        assertEquals(1L, sender.getMultiBatchCount())

        sender.resetCounters()
        assertEquals(0L, sender.getSendCount())
        assertEquals(0L, sender.getMultiBatchCount())
        sender.shutdown()
        conn.disconnect()
        serverConn.disconnect()
        scope.cancel()
    }

    // ─── 文本输入桥（issue #337）───

    @Test
    fun testTextSendersReturnFalseAndDropWhenConnectionNull() {
        val sender = CarTouchSender(
            inputConnectionProvider = { null },
            stateProvider = { CarConnectionService.State.CONNECTED },
            log = { _, _ -> },
        )
        assertFalse(sender.sendTextCommit("你好"))
        assertFalse(sender.sendTextDelete(1))
        assertFalse(sender.sendTextEditorAction(3))
        assertEquals(3L, sender.getDropCount())
        assertEquals(0L, sender.getSendCount())
        sender.shutdown()
    }

    @Test
    fun testTextSendersDeliverTypedFrames() {
        val (clientSock, serverSock) = createConnectedSockets()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val conn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        conn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        val latch = CountDownLatch(3)
        val received = java.util.concurrent.CopyOnWriteArrayList<Pair<Byte, ByteArray>>()
        serverConn.onFrames(Channel.INPUT) { frame ->
            received.add(frame.messageType to frame.payload)
            latch.countDown()
        }

        val sender = CarTouchSender(
            inputConnectionProvider = { conn },
            stateProvider = { CarConnectionService.State.CONNECTED },
            log = { _, _ -> },
        )

        val text = "中文测试🎉"
        assertTrue(sender.sendTextCommit(text))
        assertTrue(sender.sendTextDelete(64))
        assertTrue(sender.sendTextEditorAction(3))

        assertTrue("Text frames received within timeout", latch.await(3, TimeUnit.SECONDS))
        // sendTextFrame 先写帧、后递增 sendCount：服务端收到帧触发 latch 时计数可能尚未更新，
        // 有界等待计数落定再断言（与 testSendCountAndMultiBatchIncrements 同一写法，issue #472）。
        val countDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (sender.getSendCount() < 3L && System.nanoTime() < countDeadline) {
            Thread.sleep(10)
        }
        assertEquals(3L, sender.getSendCount())

        val byType = received.associate { it.first to it.second }
        assertArrayEquals(text.toByteArray(Charsets.UTF_8), byType[InputMsg.TEXT_COMMIT])
        assertArrayEquals(byteArrayOf(0, 0, 0, 64), byType[InputMsg.TEXT_DELETE])
        assertArrayEquals(byteArrayOf(0, 0, 0, 3), byType[InputMsg.TEXT_EDITOR_ACTION])

        sender.shutdown()
        conn.disconnect()
        serverConn.disconnect()
        scope.cancel()
    }

    @Test
    fun testTextSendersRejectInvalidPayloadWithoutEnqueue() {
        val (clientSock, serverSock) = createConnectedSockets()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val conn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        conn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        val frames = java.util.concurrent.atomic.AtomicInteger(0)
        serverConn.onFrames(Channel.INPUT) { frames.incrementAndGet() }

        val sender = CarTouchSender(
            inputConnectionProvider = { conn },
            stateProvider = { CarConnectionService.State.CONNECTED },
            log = { _, _ -> },
        )
        assertFalse(sender.sendTextCommit(""))
        assertFalse(sender.sendTextCommit("a".repeat(TextInput.MAX_TEXT_BYTES + 1)))
        assertFalse(sender.sendTextDelete(0))
        assertFalse(sender.sendTextDelete(65))
        assertFalse(sender.sendTextEditorAction(0))
        assertFalse(sender.sendTextEditorAction(8))
        Thread.sleep(200)
        assertEquals(0, frames.get())
        assertEquals(0L, sender.getSendCount())
        assertEquals(0L, sender.getDropCount())

        sender.shutdown()
        conn.disconnect()
        serverConn.disconnect()
        scope.cancel()
    }
}
