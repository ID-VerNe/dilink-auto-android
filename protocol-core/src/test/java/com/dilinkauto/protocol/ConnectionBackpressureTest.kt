package com.dilinkauto.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConnectionBackpressureTest {

    @Test
    fun sendFrameAppliesBackpressureWhenQueueFull() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        try {
            clientSock.socket().sendBufferSize = 16 * 1024
            serverSock.socket().receiveBufferSize = 16 * 1024

            val clientConn = Connection(clientSock, clientScope)
            clientConn.start(enableHeartbeat = false)

            var acceptedCount = 0
            var rejectedCount = 0
            val dummyPayload = ByteArray(1024) { 1 }

            for (i in 0 until 200) {
                val accepted = clientConn.sendVideo(VideoMsg.FRAME, dummyPayload)
                if (accepted) {
                    acceptedCount++
                } else {
                    rejectedCount++
                }
            }

            assertTrue("At least some video frames must be rejected by backpressure", rejectedCount > 0)
            assertTrue("Accepted count must be positive", acceptedCount > 0)
            assertTrue("pendingSends must be bounded by QUEUE_CAPACITY", clientConn.pendingSends <= Connection.QUEUE_CAPACITY)
        } finally {
            clientScope.cancel()
            serverScope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }

    /**
     * issue #245-A：`sendData` 对 DATA 恒返回 true（失败在派发器里被吞掉），
     * 电量上报需要一个**同步**能拿到真实入队结果的口子。这里在同等背压条件下
     * 把写队列塞满，验证 [Connection.trySendData] 会返回 false 而不是假成功。
     */
    @Test
    fun trySendDataReportsRejectionWhenWriteQueueIsSaturated() {
        val (clientSock, serverSock) = TestSockets.createConnectedSockets()
        val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        try {
            clientSock.socket().sendBufferSize = 16 * 1024
            serverSock.socket().receiveBufferSize = 16 * 1024

            val clientConn = Connection(clientSock, clientScope)
            clientConn.start(enableHeartbeat = false)

            var accepted = 0
            var rejected = 0
            val dummyPayload = ByteArray(1024) { 1 }
            repeat(400) {
                if (clientConn.trySendData(DataMsg.PHONE_STATUS, dummyPayload)) accepted++ else rejected++
            }

            assertTrue("前若干帧应成功入队", accepted > 0)
            assertTrue("写队列塞满后 trySendData 必须返回 false", rejected > 0)
            // writer 在出队后才扣减 pendingSendCount（Connection.kt），生产者可能观察到
            // QUEUE_CAPACITY + 1 的在途窗口；先有界等待计数收敛，再钉住「拒绝路径必须回滚」契约（issue #472）。
            val settleDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (clientConn.pendingSends > Connection.QUEUE_CAPACITY && System.nanoTime() < settleDeadline) {
                Thread.sleep(5)
            }
            assertTrue(
                "pendingSends 不得超过 QUEUE_CAPACITY，实际 ${clientConn.pendingSends}",
                clientConn.pendingSends <= Connection.QUEUE_CAPACITY,
            )
        } finally {
            clientScope.cancel()
            serverScope.cancel()
            runCatching { clientSock.close() }
            runCatching { serverSock.close() }
        }
    }
}
