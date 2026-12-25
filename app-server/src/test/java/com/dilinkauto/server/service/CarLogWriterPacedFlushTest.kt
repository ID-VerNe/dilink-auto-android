package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DataMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 回归与压力测试：验证 [CarLogWriter] 单协程节拍回放（10,000 行满离线缓冲）：
 *  1. 离线回放期间不打满 64 槽写队列，并发 [Connection.sendControl]（HANDSHAKE_REQUEST / DISCONNECT）
 *     全部返回 true（零丢帧），且对端发来的 HEARTBEAT 能及时收到 HEARTBEAT_ACK；
 *  2. 与基线（非挂起 sendData 突发）对比，峰值 pendingSends 显著降低且零控制帧丢失；
 *  3. 回放中途断线能干净停止，未发缓冲受 MAX_BUFFER_LINES 约束且不卡住清理；
 *  4. [CarLogWriter.beginSession] 的 keepMarkers 在重连回放中保持过滤与原单调时间戳。
 */
class CarLogWriterPacedFlushTest {

    private fun <T> getField(obj: Any, name: String): T {
        val f = obj.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return f.get(obj) as T
    }

    private fun bufferedLines(writer: CarLogWriter): Int =
        getField<AtomicInteger>(writer, "bufferCount").get()

    private fun createLoopbackPair(
        clientScope: CoroutineScope,
        serverScope: CoroutineScope,
    ): Pair<Connection, Connection> {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = (server.localAddress as InetSocketAddress).port
        val clientSock = SocketChannel.open()
        clientSock.connect(InetSocketAddress("127.0.0.1", port))
        val serverSock = server.accept()
        server.close()
        return Connection(clientSock, clientScope) to Connection(serverSock, serverScope)
    }

    private fun awaitUntil(what: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        error("等待超时：$what")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `flushing 10000 buffered lines preserves FIFO, writeQueue headroom, control frames, and heartbeat acks`() {
        val clock = AtomicLong(100)
        val conn = AtomicReference<Connection?>(null)
        val writer = CarLogWriter("test-paced", { clock.get() }, { conn.get() })
        writer.setEnabled(true)
        writer.start()

        val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        // Connection 对 Channel.DATA 走 scope.launch 异步派发；用单线程限定视图保证接收回调按读帧顺序记录。
        val serverScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
        val (clientConn, serverConn) = createLoopbackPair(clientScope, serverScope)

        try {
            // 填满离线缓冲（10,000 行）。
            val totalBuffered = 10_000
            for (i in 0 until totalBuffered) {
                writer.send("offline-$i")
                // 避免把 1024 槽 AsyncLogQueue 撑满丢行，小批让 writer 搬进离线 buffer。
                if (i % 512 == 511) {
                    val expected = i + 1
                    awaitUntil("离线缓冲达到 $expected") { bufferedLines(writer) >= expected }
                }
            }
            awaitUntil("离线缓冲达到 $totalBuffered") { bufferedLines(writer) == totalBuffered }

            val receivedLogs = Collections.synchronizedList(ArrayList<String>(totalBuffered + 8))
            val receivedControls = Collections.synchronizedList(ArrayList<Byte>())
            val heartbeatAcks = AtomicInteger(0)
            val allLogsLatch = CountDownLatch(totalBuffered + 1)

            serverConn.onFrames(Channel.DATA) { frame ->
                if (frame.messageType == DataMsg.CAR_LOG) {
                    val line = String(frame.payload, Charsets.UTF_8)
                    receivedLogs.add(line)
                    if (line.contains("offline-") || line.contains("online-trigger")) {
                        allLogsLatch.countDown()
                    }
                }
            }
            serverConn.onFrames(Channel.CONTROL) { frame ->
                if (frame.messageType == ControlMsg.HEARTBEAT_ACK) {
                    heartbeatAcks.incrementAndGet()
                } else {
                    receivedControls.add(frame.messageType)
                }
            }

            clientConn.start(enableHeartbeat = false)
            serverConn.start(enableHeartbeat = false)

            // 后台采样峰值 pendingSends，验证节拍回放留出写队列余量。
            val monitoring = AtomicBoolean(true)
            val peakPending = AtomicInteger(0)
            val monitorThread = thread(isDaemon = true, name = "pending-monitor") {
                while (monitoring.get()) {
                    val cur = clientConn.pendingSends
                    while (true) {
                        val prev = peakPending.get()
                        if (cur <= prev || peakPending.compareAndSet(prev, cur)) break
                    }
                    Thread.yield()
                }
            }

            // 挂接控制连接并触发 10,000 行离线回放。
            conn.set(clientConn)
            clock.set(1_000)
            writer.send("online-trigger")

            // 在离线回放进行期间并发发送 HANDSHAKE_REQUEST / DISCONNECT 以及 HEARTBEAT。
            val controlBursts = 20
            var controlFailures = 0
            var heartbeatsSent = 0
            for (i in 0 until controlBursts) {
                val msgType = if (i % 2 == 0) ControlMsg.HANDSHAKE_REQUEST else ControlMsg.DISCONNECT
                if (!clientConn.sendControl(msgType, "ctrl-$i".toByteArray())) {
                    controlFailures++
                }
                if (i % 4 == 0) {
                    assertTrue(serverConn.sendControl(ControlMsg.HEARTBEAT))
                    heartbeatsSent++
                }
                Thread.sleep(5)
            }

            assertTrue("10,000 行离线日志 + 在线触发行应在 15s 内全部到达", allLogsLatch.await(15, TimeUnit.SECONDS))
            awaitUntil("所有控制帧到达对端") { receivedControls.size >= controlBursts }
            awaitUntil("所有心跳应答返回") { heartbeatAcks.get() >= heartbeatsSent }

            monitoring.set(false)
            monitorThread.join(1000)

            assertEquals("离线回放期间 sendControl 不得丢帧", 0, controlFailures)
            assertEquals("所有发送的 HEARTBEAT 必须收到 HEARTBEAT_ACK", heartbeatsSent, heartbeatAcks.get())
            assertTrue(
                "峰值 pendingSends (${peakPending.get()}) 必须低于 QUEUE_CAPACITY (${Connection.QUEUE_CAPACITY})",
                peakPending.get() < Connection.QUEUE_CAPACITY,
            )

            // 校验 10,000 行 + online-trigger 的严格 FIFO 顺序。
            val dataLines = synchronized(receivedLogs) {
                receivedLogs.filter { it.contains("offline-") || it.contains("online-trigger") }
            }
            assertEquals("日志总行数必须精确匹配", totalBuffered + 1, dataLines.size)
            assertTrue("首行应为 offline-0：${dataLines.first()}", dataLines.first().contains("offline-0"))
            assertTrue("末条离线行应为 offline-9999：${dataLines[totalBuffered - 1]}", dataLines[totalBuffered - 1].contains("offline-9999"))
            assertTrue("最后一行应为 online-trigger：${dataLines.last()}", dataLines.last().contains("online-trigger"))
            for (i in 0 until totalBuffered) {
                assertTrue("第 $i 行必须保持严格 FIFO", dataLines[i].contains("offline-$i [mono=100]"))
            }

            awaitUntil("回放结束后 pendingSends 应归零") { clientConn.pendingSends == 0 }
            assertEquals("pendingSends 不得下溢", 0, clientConn.pendingSends)
        } finally {
            writer.shutdown()
            clientConn.disconnect()
            serverConn.disconnect()
            clientScope.cancel()
            serverScope.cancel()
        }
    }

    @Test
    fun `baseline unthrottled sendData burst saturates queue and drops sendControl while paced flush does not`() = runBlocking {
        // 对比基线（非挂起 sendData 突发，writer 暂停）与修复后的节拍策略：
        // 基线连发 200 帧非挂起 sendData 会把 64 槽写队列打满导致 sendControl 返回 false；
        // 修复后的 CarLogWriter 在 pendingSends >= QUEUE_CAPACITY/2 时让出，sendControl 始终成功。
        val baselineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val pacedScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val (baseClient, baseServer) = createLoopbackPair(baselineScope, baselineScope)
        val (pacedClient, pacedServer) = createLoopbackPair(pacedScope, pacedScope)

        val clock = AtomicLong(0)
        val conn = AtomicReference<Connection?>(null)
        val writer = CarLogWriter("test-compare", { clock.get() }, { conn.get() })
        writer.setEnabled(true)
        writer.start()

        try {
            // 1. 基线：未启动 writer（模拟慢链路），200 次 sendData 扇出把队列撑满并导致 sendControl 丢帧。
            repeat(200) { i ->
                baseClient.sendData(DataMsg.CAR_LOG, "baseline-$i".toByteArray())
            }
            awaitUntil("基线 sendData 扇出撑满写队列") { baseClient.pendingSends >= Connection.QUEUE_CAPACITY }
            val baselinePeak = baseClient.pendingSends
            val baselineControlOk = baseClient.sendControl(ControlMsg.HANDSHAKE_REQUEST, "base".toByteArray())
            assertFalse("基线非节拍突发撑满队列后 sendControl 必然失败", baselineControlOk)

            // 2. 修复后：离线缓冲 200 行，同样未启动 writer（最坏慢链路），触发回放后停在半水位。
            repeat(200) { i -> writer.send("paced-$i") }
            awaitUntil("200 行进入离线缓冲") { bufferedLines(writer) == 200 }
            conn.set(pacedClient)
            writer.send("paced-trigger")

            awaitUntil("节拍回放推进到高水位") { pacedClient.pendingSends >= Connection.QUEUE_CAPACITY / 2 }
            Thread.sleep(50) // 给足时间确认不会继续突破高水位
            val pacedPeak = pacedClient.pendingSends
            val pacedControlOk = pacedClient.sendControl(ControlMsg.HANDSHAKE_REQUEST, "paced".toByteArray())

            assertTrue("修复后节拍回放期间 sendControl 必须成功", pacedControlOk)
            assertTrue(
                "修复后峰值 pendingSends ($pacedPeak) 必须显著低于基线 ($baselinePeak)",
                pacedPeak < baselinePeak && pacedPeak < Connection.QUEUE_CAPACITY,
            )
        } finally {
            writer.shutdown()
            baseClient.disconnect()
            baseServer.disconnect()
            pacedClient.disconnect()
            pacedServer.disconnect()
            baselineScope.cancel()
            pacedScope.cancel()
        }
    }

    @Test
    fun `disconnect mid-flush stops cleanly and keeps unsent buffer bounded`() {
        val clock = AtomicLong(0)
        val conn = AtomicReference<Connection?>(null)
        val writer = CarLogWriter("test-disconnect", { clock.get() }, { conn.get() })
        writer.setEnabled(true)
        writer.start()

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val (clientConn, serverConn) = createLoopbackPair(scope, scope)

        try {
            // 放入 1000 行离线日志，但不启动 writer，使回放停在高水位等待处。
            repeat(1000) { i -> writer.send("mid-$i") }
            awaitUntil("1000 行进入离线缓冲") { bufferedLines(writer) == 1000 }

            conn.set(clientConn)
            writer.send("trigger-mid")
            awaitUntil("回放达到高水位暂停") { clientConn.pendingSends >= Connection.QUEUE_CAPACITY / 2 }

            // 回放途中立即断开连接：flushBuffer 必须干净退出，不卡住后续离线日志写入与 shutdown。
            clientConn.disconnect()
            writer.send("after-disconnect")
            awaitUntil("断线后新日志写入离线缓冲") {
                val remaining = bufferedLines(writer)
                remaining in 1..10_000
            }
            val remaining = bufferedLines(writer)
            assertTrue("未发缓冲应保持有界且非空（实际 $remaining）", remaining in 900..10_000)
        } finally {
            writer.shutdown()
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `beginSession preserves keep-marker lines across reconnects`() {
        val clock = AtomicLong(42)
        val conn = AtomicReference<Connection?>(null)
        val writer = CarLogWriter("test-keep", { clock.get() }, { conn.get() })
        writer.setEnabled(true)
        writer.start()

        val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val serverScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
        val (clientConn, serverConn) = createLoopbackPair(clientScope, serverScope)

        try {
            writer.send("normal-drop-1")
            writer.send("[Connect] user requested reconnect")
            writer.send("normal-drop-2")
            writer.send("[BydProbe] skipped=no-service")
            awaitUntil("4 行进入离线缓冲") { bufferedLines(writer) == 4 }

            writer.beginSession("[Connect]", "[BydProbe]")
            assertEquals("beginSession 后应仅保留 2 条命中 keepMarkers 的行", 2, bufferedLines(writer))

            val received = Collections.synchronizedList(ArrayList<String>())
            val latch = CountDownLatch(3)
            serverConn.onFrames(Channel.DATA) { frame ->
                if (frame.messageType == DataMsg.CAR_LOG) {
                    received.add(String(frame.payload, Charsets.UTF_8))
                    latch.countDown()
                }
            }
            clientConn.start(enableHeartbeat = false)
            serverConn.start(enableHeartbeat = false)

            conn.set(clientConn)
            clock.set(500)
            writer.send("new-session-online")

            assertTrue("保留的 2 行 + 新会话行应在超时内到达", latch.await(5, TimeUnit.SECONDS))
            val lines = synchronized(received) { received.toList() }
            assertTrue("应保留 [Connect] 行且带原 mono=42：$lines", lines[0].contains("[Connect]") && lines[0].endsWith("[mono=42]"))
            assertTrue("应保留 [BydProbe] 行且带原 mono=42：$lines", lines[1].contains("[BydProbe]") && lines[1].endsWith("[mono=42]"))
            assertTrue("新会话在线行排在最后且带 mono=500：$lines", lines[2].contains("new-session-online") && lines[2].endsWith("[mono=500]"))
        } finally {
            writer.shutdown()
            clientConn.disconnect()
            serverConn.disconnect()
            clientScope.cancel()
            serverScope.cancel()
        }
    }
}
