package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.DataMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * issue #537：离线积压超过 5s 阈值的回放截断（行为级）。
 *
 * 现场 `client.log:277` 车机 7 条 `[Connect] start (trigger=service retry)` 在重连后以
 * `CarLog backlog=7 delay=55270ms` 一次性回灌，把手机日志时间线直接带偏。修复后：
 * 回放时队首滞留 >5s 只保留最新 N 条（N=5），其余丢弃并先打一行 `droppedBacklog=K`；
 * 未超阈值（含恰好 5000ms）仍全量回放，保持 issue #266 既有行为。
 *
 * 时钟由构造参数注入，不真的 sleep 55 秒。
 */
class CarLogWriterReplayTruncationTest {

    private fun <T> getField(obj: Any, name: String): T {
        val f = obj.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return f.get(obj) as T
    }

    private fun bufferedLines(writer: CarLogWriter): Int =
        getField<AtomicInteger>(writer, "bufferCount").get()

    private fun createLoopbackConnection(): Pair<Connection, SocketChannel> {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val client = SocketChannel.open()
        client.connect(InetSocketAddress("127.0.0.1", (server.localAddress as InetSocketAddress).port))
        val accepted = server.accept()
        server.close()
        val connection = Connection(client, CoroutineScope(Dispatchers.IO + SupervisorJob()))
        connection.start(enableHeartbeat = false)
        return connection to accepted
    }

    private class FrameCollector(accepted: SocketChannel) {
        private val bytes = ByteArrayOutputStream()
        private val reader = thread(isDaemon = true, name = "test-537-reader") {
            val buf = ByteBuffer.allocate(8192)
            try {
                while (true) {
                    buf.clear()
                    val n = accepted.read(buf)
                    if (n < 0) break
                    buf.flip()
                    synchronized(bytes) { bytes.write(buf.array(), 0, buf.remaining()) }
                }
            } catch (_: Exception) {
                // socket torn down by the test
            }
        }

        fun carLogLines(): List<String> = synchronized(bytes) {
            val bb = ByteBuffer.wrap(bytes.toByteArray())
            val out = ArrayList<String>()
            while (bb.remaining() >= 6) {
                val len = bb.int
                if (len < 2 || bb.remaining() < len) break
                val channel = bb.get()
                val type = bb.get()
                if (channel == Channel.DATA && type == DataMsg.CAR_LOG) {
                    val payload = ByteArray(len - 2)
                    bb.get(payload)
                    out.add(String(payload, Charsets.UTF_8))
                } else {
                    bb.position(bb.position() + len - 2)
                }
            }
            out
        }

        fun stop() = reader.interrupt()
    }

    private fun <T> awaitUntil(what: String, timeoutMs: Long = 4000, probe: () -> T?): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            probe()?.let { return it }
            Thread.sleep(25)
        }
        error("等待超时：$what")
    }

    @Test
    fun `stale offline replay keeps only newest five lines and reports droppedBacklog`() {
        val clock = AtomicLong(0)
        var conn: Connection? = null
        val writer = CarLogWriter("test-537", { clock.get() }, { conn })
        writer.setEnabled(true)
        writer.start()

        var collector: FrameCollector? = null
        try {
            for (i in 1..7) writer.send("retry-$i")
            awaitUntil("7 行重试日志进入离线缓冲") { (bufferedLines(writer) == 7).takeIf { it } }

            val pair = createLoopbackConnection()
            collector = FrameCollector(pair.second)
            conn = pair.first

            // 离线滞留 55.27s（假时钟）后重连并触发回放。
            clock.set(55_270)
            writer.send("online-trigger")

            val lines = awaitUntil("收到重放行 + online-trigger") {
                collector!!.carLogLines().takeIf { list -> list.any { it.contains("online-trigger") } }
            }
            // 给同批回放留一点落盘时间，避免只读到触发行的瞬间。
            Thread.sleep(100)
            val all = collector.carLogLines()

            val marker = all.firstOrNull { it.contains("droppedBacklog=") }
                ?: error("超过 5s 阈值的回放必须打 droppedBacklog 标记：$all")
            assertTrue("标记必须报告丢弃的 2 条最旧行（droppedBacklog=2）：$marker", marker.contains("droppedBacklog=2"))
            assertTrue("标记必须保留最旧滞留时长 55270ms：$marker", marker.contains("delay=55270ms"))

            assertFalse("最旧的 retry-1 必须被截断：$all", all.any { it.contains("retry-1") })
            assertFalse("最旧的 retry-2 必须被截断：$all", all.any { it.contains("retry-2") })
            for (i in 3..7) {
                val kept = all.firstOrNull { it.contains("retry-$i") }
                    ?: error("最新 5 条中的 retry-$i 必须保留：$all")
                assertTrue("保留行必须保持原产生时刻 mono=0：$kept", kept.endsWith("[mono=0]"))
            }
            val keptIndexes = (3..7).map { i -> all.indexOfFirst { it.contains("retry-$i") } }
            assertEquals("保留行必须按 FIFO 顺序：$keptIndexes", keptIndexes.sorted(), keptIndexes)
            val markerIndex = all.indexOfFirst { it.contains("droppedBacklog=") }
            assertTrue(
                "droppedBacklog 标记必须先于被保留的离线行：marker=$markerIndex kept=$keptIndexes",
                markerIndex in 0 until keptIndexes.first(),
            )
            assertTrue("重连后的在线行仍要送达", all.any { it.contains("online-trigger") && it.endsWith("[mono=55270]") })
            assertTrue("仅收到 ${lines.size} 行时不应漏掉保留行", all.size >= 7)
        } finally {
            writer.shutdown()
            conn?.disconnect()
            collector?.stop()
        }
    }

    @Test
    fun `replay at exactly five seconds is not truncated`() {
        val clock = AtomicLong(0)
        var conn: Connection? = null
        val writer = CarLogWriter("test-537-edge", { clock.get() }, { conn })
        writer.setEnabled(true)
        writer.start()

        var collector: FrameCollector? = null
        try {
            for (i in 1..7) writer.send("edge-$i")
            awaitUntil("7 行进入离线缓冲") { (bufferedLines(writer) == 7).takeIf { it } }

            val pair = createLoopbackConnection()
            collector = FrameCollector(pair.second)
            conn = pair.first

            // 恰好 5000ms = 阈值，不算「超过」，一行不丢（保护 #266 既有断言）。
            clock.set(5_000)
            writer.send("online-edge")

            awaitUntil("收到 7 行 + 触发行") {
                collector!!.carLogLines().takeIf { list -> list.any { it.contains("online-edge") } }
            }
            Thread.sleep(100)
            val all = collector.carLogLines()
            assertFalse("恰好 5000ms 不得触发截断：$all", all.any { it.contains("droppedBacklog=") })
            for (i in 1..7) {
                assertTrue("edge-$i 必须送达：$all", all.any { it.contains("edge-$i") })
            }
        } finally {
            writer.shutdown()
            conn?.disconnect()
            collector?.stop()
        }
    }

    @Test
    fun `stale replay with fewer lines than keep limit drops nothing`() {
        val clock = AtomicLong(0)
        var conn: Connection? = null
        val writer = CarLogWriter("test-537-few", { clock.get() }, { conn })
        writer.setEnabled(true)
        writer.start()

        var collector: FrameCollector? = null
        try {
            for (i in 1..3) writer.send("few-$i")
            awaitUntil("3 行进入离线缓冲") { (bufferedLines(writer) == 3).takeIf { it } }

            val pair = createLoopbackConnection()
            collector = FrameCollector(pair.second)
            conn = pair.first

            clock.set(55_000)
            writer.send("online-few")
            awaitUntil("收到 3 行 + 触发行") {
                collector!!.carLogLines().takeIf { list -> list.any { it.contains("online-few") } }
            }
            Thread.sleep(100)
            val all = collector.carLogLines()
            assertFalse("不足 5 条时无可丢弃，不应打 droppedBacklog：$all", all.any { it.contains("droppedBacklog=") })
            for (i in 1..3) {
                assertTrue("few-$i 必须送达：$all", all.any { it.contains("few-$i") })
            }
        } finally {
            writer.shutdown()
            conn?.disconnect()
            collector?.stop()
        }
    }
}
