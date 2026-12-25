package com.dilinkauto.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 验证 [Connection.sendFrameSuspending] 与心跳应答路径对 [Connection.pendingSends] 的精确记账：
 *  1. 挂起入队会递增 pendingSends，writer 写出后精确归零、绝不下溢；
 *  2. 队列已关闭或连接已断开时失败回滚 pendingSends；
 *  3. HEARTBEAT -> HEARTBEAT_ACK 往返不会导致 pendingSends 漂移为负数。
 */
class ConnectionSendFrameSuspendingTest {

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Suppress("UNCHECKED_CAST")
    private fun closeWriteQueue(conn: Connection) {
        val f = Connection::class.java.getDeclaredField("writeQueue")
        f.isAccessible = true
        val queue = f.get(conn) as kotlinx.coroutines.channels.Channel<FrameCodec.Frame>
        queue.close()
    }

    @Test
    fun `sendFrameSuspending tracks pendingSends and drains to zero without underflow`() = runBlocking {
        val clientScope = newScope()
        val serverScope = newScope()
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientConn = Connection(clientSock, clientScope)
        val serverConn = Connection(serverSock, serverScope)

        val count = 16
        val latch = CountDownLatch(count)
        serverConn.onFrames(Channel.DATA) { latch.countDown() }

        // 先不启动 writer，验证入队后 pendingSends 精确等于入队数量。
        repeat(count) { i ->
            clientConn.sendFrameSuspending(
                FrameCodec.Frame(Channel.DATA, DataMsg.CAR_LOG, "line-$i".toByteArray(Charsets.UTF_8)),
            )
        }
        assertEquals("未启动 writer 时 pendingSends 必须等于已入队帧数", count, clientConn.pendingSends)

        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        assertTrue("16 帧应在超时内全部到达对端", latch.await(5, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 2000
        while (clientConn.pendingSends != 0 && System.currentTimeMillis() < deadline) {
            delay(10)
        }
        assertEquals("全部写出后 pendingSends 必须归零且不得下溢", 0, clientConn.pendingSends)

        clientConn.disconnect()
        serverConn.disconnect()
        clientScope.cancel()
        serverScope.cancel()
    }

    @Test
    fun `sendFrameSuspending rolls back pendingSends on closed queue and disconnected connection`() = runBlocking {
        val scope = newScope()
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val conn = Connection(clientSock, scope)

        closeWriteQueue(conn)
        try {
            conn.sendFrameSuspending(FrameCodec.Frame(Channel.DATA, DataMsg.CAR_LOG, "closed".toByteArray()))
            fail("队列已关闭时 sendFrameSuspending 应抛 ClosedSendChannelException")
        } catch (_: ClosedSendChannelException) {
            // expected
        }
        assertEquals("写队列关闭失败后 pendingSends 必须回滚为 0", 0, conn.pendingSends)

        conn.disconnect()
        try {
            conn.sendFrameSuspending(FrameCodec.Frame(Channel.DATA, DataMsg.CAR_LOG, "disconnected".toByteArray()))
            fail("连接已断开时 sendFrameSuspending 应抛 IOException")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("断开连接失败后 pendingSends 必须保持为 0", 0, conn.pendingSends)

        try {
            serverSock.close()
        } catch (_: Exception) {}
        scope.cancel()
    }

    @Test
    fun `heartbeat ack replies keep pendingSends non-negative`() = runBlocking {
        val clientScope = newScope()
        val serverScope = newScope()
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientConn = Connection(clientSock, clientScope)
        val serverConn = Connection(serverSock, serverScope)

        val ackCount = 10
        val ackLatch = CountDownLatch(ackCount)
        serverConn.onFrames(Channel.CONTROL) { frame ->
            if (frame.messageType == ControlMsg.HEARTBEAT_ACK) {
                ackLatch.countDown()
            }
        }

        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        repeat(ackCount) {
            assertTrue(serverConn.sendControl(ControlMsg.HEARTBEAT))
        }
        assertTrue("10 次心跳应答应在超时内返回", ackLatch.await(5, TimeUnit.SECONDS))
        delay(50)
        assertEquals("心跳应答完成后 pendingSends 必须为 0（无下溢）", 0, clientConn.pendingSends)

        clientConn.disconnect()
        serverConn.disconnect()
        clientScope.cancel()
        serverScope.cancel()
    }
}
