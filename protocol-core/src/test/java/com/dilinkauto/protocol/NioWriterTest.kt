package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketOption
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.SocketChannel
import java.nio.channels.spi.SelectorProvider
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class NioWriterTest {

    private class ChannelPair(val ch: SocketChannel, val peer: Socket)

    private fun stuckPair(): ChannelPair {
        ServerSocket(0).use { server ->
            val ch = SocketChannel.open(InetSocketAddress("127.0.0.1", server.localPort))
            val peer = server.accept()
            ch.configureBlocking(false)
            ch.socket().sendBufferSize = CHUNK_BYTES
            peer.receiveBufferSize = CHUNK_BYTES
            return ChannelPair(ch, peer)
        }
    }

    @Test
    fun writeAllSuccessOnAvailableBuffer() {
        val p = stuckPair()
        try {
            val data = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            NioWriter.writeAll(p.ch, ByteBuffer.wrap(data), DEADLINE_NS)
            val readBuf = ByteArray(data.size)
            var totalRead = 0
            while (totalRead < data.size) {
                val n = p.peer.getInputStream().read(readBuf, totalRead, data.size - totalRead)
                if (n < 0) break
                totalRead += n
            }
            assertEquals(data.size, totalRead)
            for (i in data.indices) {
                assertEquals(data[i], readBuf[i])
            }
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun noProgressBeyondDeadlineThrows() {
        val p = stuckPair()
        try {
            var threw = false
            try {
                NioWriter.writeAll(p.ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), DEADLINE_NS)
            } catch (e: IOException) {
                threw = true
                assertTrue("异常应包含超时说明: ${e.message}", e.message.orEmpty().contains("Write timed out"))
            }
            assertTrue("零进展时 writeAll 必须抛 Write timed out", threw)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun writeAllGatheringWritesMultipleBuffersInOrder() {
        val p = stuckPair()
        try {
            val header = byteArrayOf(0x00, 0x00, 0x00, 0x0A, 0x01, 0x02)
            val payload = byteArrayOf(11, 22, 33, 44, 55, 66, 77, 88)
            val expected = header + payload

            NioWriter.writeAll(p.ch, arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)), DEADLINE_NS)

            val received = ByteArray(expected.size)
            var totalRead = 0
            while (totalRead < expected.size) {
                val n = p.peer.getInputStream().read(received, totalRead, expected.size - totalRead)
                if (n < 0) break
                totalRead += n
            }
            assertEquals(expected.size, totalRead)
            assertArrayEquals(expected, received)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun writeAllGatheringHandlesPartialWritesAcrossHeaderAndPayload() {
        // 依次模拟：半个 header(4B) → 零进展(0B) → 跨边界(5B = 剩余2B header + 前3B payload) → 剩余 payload(5B)
        val channel = ScriptedGatheringChannel(listOf(4, 0, 5, 5))
        val header = byteArrayOf(1, 2, 3, 4, 5, 6)
        val payload = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80)

        NioWriter.writeAll(channel, arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)), DEADLINE_NS)

        assertArrayEquals(header + payload, channel.writtenBytes())
        // 确认第 4 次调用时已推进 offset=1, length=1，不再重复传递已排空的 header buffer
        assertEquals(listOf(0 to 2, 0 to 2, 0 to 2, 1 to 1), channel.recordedRanges)
    }

    @Test
    fun writeAllGatheringHandlesEmptyPayloadAndEmptyBuffers() {
        val channel = ScriptedGatheringChannel(listOf(Int.MAX_VALUE))
        val header = byteArrayOf(0, 0, 0, 2, 1, 1)

        // 空数组不触发写调用
        NioWriter.writeAll(channel, emptyArray(), DEADLINE_NS)
        assertEquals(0, channel.recordedRanges.size)

        // 前置与后置空缓冲区应被跳过，完整写出非空字节
        NioWriter.writeAll(
            channel,
            arrayOf(ByteBuffer.allocate(0), ByteBuffer.wrap(header), ByteBuffer.allocate(0)),
            DEADLINE_NS,
        )
        assertArrayEquals(header, channel.writtenBytes())
        assertEquals(listOf(1 to 2), channel.recordedRanges)
    }

    @Test
    fun writeAllGatheringNoProgressBeyondDeadlineThrowsTotalRemaining() {
        // 首调用接收 2 字节（header 剩 4 字节，payload 剩 10 字节，总剩余 14 字节），之后持续零进展
        val channel = ScriptedGatheringChannel(listOf(2))
        val header = ByteArray(6) { 1 }
        val payload = ByteArray(10) { 2 }

        var threw = false
        try {
            NioWriter.writeAll(channel, arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)), DEADLINE_NS)
        } catch (e: IOException) {
            threw = true
            val msg = e.message.orEmpty()
            assertTrue("异常应包含超时说明: $msg", msg.contains("Write timed out"))
            assertTrue("异常应报告跨缓冲区总剩余字节数 14: $msg", msg.contains("14 bytes remaining"))
        }
        assertTrue("gathering write 零进展时必须抛 Write timed out", threw)
    }

    @Test
    fun writeAllGatheringStuckSocketThrows() {
        val p = stuckPair()
        try {
            val header = ByteArray(FrameCodec.HEADER_SIZE)
            val payload = ByteArray(PAYLOAD_BYTES)
            var threw = false
            try {
                NioWriter.writeAll(p.ch, arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)), DEADLINE_NS)
            } catch (e: IOException) {
                threw = true
                assertTrue("异常应包含超时说明: ${e.message}", e.message.orEmpty().contains("Write timed out"))
            }
            assertTrue("对端不读时 gathering write 必须抛 Write timed out", threw)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun stalledLoopbackWakesUpAndCompletesWhenPeerDrains() {
        val p = stuckPair()
        try {
            val payload = ByteArray(PAYLOAD_BYTES) { (it * 31 + 7).toByte() }
            val waitsBefore = NioWriter.zeroWriteWaitCount.get()
            val error = AtomicReference<Throwable?>()
            val writer = Thread {
                try {
                    NioWriter.writeAll(p.ch, ByteBuffer.wrap(payload), DRAIN_DEADLINE_NS)
                } catch (t: Throwable) {
                    error.set(t)
                }
            }.apply { start() }

            awaitZeroWriteStall(waitsBefore)

            val received = readExact(p.peer, payload.size)
            writer.join(JOIN_TIMEOUT_MS)

            assertTrue("对端开始读取后写线程应立即完成", !writer.isAlive)
            assertNull("背压恢复后不应抛异常", error.get())
            assertArrayEquals("对端收到的全部字节必须与发送完全一致", payload, received)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun stalledLoopbackGatheringWakesUpAndCompletesWhenPeerDrains() {
        val p = stuckPair()
        try {
            val header = ByteArray(FrameCodec.HEADER_SIZE) { (it + 1).toByte() }
            val payload = ByteArray(PAYLOAD_BYTES) { (it * 17 + 3).toByte() }
            val expected = header + payload
            val waitsBefore = NioWriter.zeroWriteWaitCount.get()
            val error = AtomicReference<Throwable?>()
            val writer = Thread {
                try {
                    NioWriter.writeAll(
                        p.ch,
                        arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)),
                        DRAIN_DEADLINE_NS,
                    )
                } catch (t: Throwable) {
                    error.set(t)
                }
            }.apply { start() }

            awaitZeroWriteStall(waitsBefore)

            val received = readExact(p.peer, expected.size)
            writer.join(JOIN_TIMEOUT_MS)

            assertTrue("对端开始读取后 gathering 写线程应立即完成", !writer.isAlive)
            assertNull("背压恢复后 gathering write 不应抛异常", error.get())
            assertArrayEquals("gathering write 字节顺序必须与发送一致", expected, received)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun closingChannelDuringStallExitsPromptlyWithClosedChannelException() {
        val p = stuckPair()
        try {
            val waitsBefore = NioWriter.zeroWriteWaitCount.get()
            val error = AtomicReference<Throwable?>()
            val finishedAt = AtomicLong(0L)
            val writer = Thread {
                try {
                    NioWriter.writeAll(p.ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), LONG_DEADLINE_NS)
                } catch (t: Throwable) {
                    error.set(t)
                } finally {
                    finishedAt.set(System.nanoTime())
                }
            }.apply { start() }

            awaitZeroWriteStall(waitsBefore)

            val closeStartedAt = System.nanoTime()
            p.ch.close()
            writer.join(JOIN_TIMEOUT_MS)

            assertTrue("关闭通道后写线程必须退出", !writer.isAlive)
            assertTrue("应抛出 ClosedChannelException，实测 ${error.get()}", error.get() is ClosedChannelException)
            val exitMs = (finishedAt.get() - closeStartedAt) / NANOS_PER_MS
            assertTrue("关闭通道后应在 ${MAX_EXIT_MS}ms 内退出，实测 ${exitMs}ms", exitMs < MAX_EXIT_MS)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun interruptingWriterThreadDuringStallExitsPromptlyWithClosedChannelException() {
        val p = stuckPair()
        try {
            val waitsBefore = NioWriter.zeroWriteWaitCount.get()
            val error = AtomicReference<Throwable?>()
            val finishedAt = AtomicLong(0L)
            val writer = Thread {
                try {
                    NioWriter.writeAll(p.ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), LONG_DEADLINE_NS)
                } catch (t: Throwable) {
                    error.set(t)
                } finally {
                    finishedAt.set(System.nanoTime())
                }
            }.apply { start() }

            awaitZeroWriteStall(waitsBefore)

            val interruptStartedAt = System.nanoTime()
            writer.interrupt()
            writer.join(JOIN_TIMEOUT_MS)

            assertTrue("中断写线程后必须退出", !writer.isAlive)
            assertTrue("应抛出 ClosedChannelException，实测 ${error.get()}", error.get() is ClosedChannelException)
            val exitMs = (finishedAt.get() - interruptStartedAt) / NANOS_PER_MS
            assertTrue("中断写线程后应在 ${MAX_EXIT_MS}ms 内退出，实测 ${exitMs}ms", exitMs < MAX_EXIT_MS)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun stalledLoopbackDoesNotBusySpin() {
        val p = stuckPair()
        try {
            val singleBefore = NioWriter.zeroWriteWaitCount.get()
            var singleThrew = false
            try {
                NioWriter.writeAll(p.ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), REGRESSION_DEADLINE_NS)
            } catch (e: IOException) {
                singleThrew = true
                assertTrue("异常应包含超时说明: ${e.message}", e.message.orEmpty().contains("Write timed out"))
            }
            val singleWaits = NioWriter.zeroWriteWaitCount.get() - singleBefore
            assertTrue("单缓冲区背压超时必须抛 IOException", singleThrew)
            assertTrue(
                "单缓冲区 200ms 背压等待次数应 < $MAX_STALL_WAITS（避免自旋），实测 $singleWaits",
                singleWaits in 1 until MAX_STALL_WAITS,
            )

            val gatheringBefore = NioWriter.zeroWriteWaitCount.get()
            var gatheringThrew = false
            try {
                NioWriter.writeAll(
                    p.ch,
                    arrayOf(
                        ByteBuffer.wrap(ByteArray(FrameCodec.HEADER_SIZE)),
                        ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)),
                    ),
                    REGRESSION_DEADLINE_NS,
                )
            } catch (e: IOException) {
                gatheringThrew = true
                assertTrue("异常应包含超时说明: ${e.message}", e.message.orEmpty().contains("Write timed out"))
            }
            val gatheringWaits = NioWriter.zeroWriteWaitCount.get() - gatheringBefore
            assertTrue("gathering 背压超时必须抛 IOException", gatheringThrew)
            assertTrue(
                "gathering 200ms 背压等待次数应 < $MAX_STALL_WAITS（避免自旋），实测 $gatheringWaits",
                gatheringWaits in 1 until MAX_STALL_WAITS,
            )
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    @Test
    fun nonBlockingScriptedChannelFallsBackGracefully() {
        // 显式置为非阻塞后 register() 会抛 IllegalSelectorException，应降级退避而非报错
        val channel = ScriptedGatheringChannel(listOf(4, 0, 10))
        channel.configureBlocking(false)
        val header = byteArrayOf(1, 2, 3, 4, 5, 6)
        val payload = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80)

        NioWriter.writeAll(channel, arrayOf(ByteBuffer.wrap(header), ByteBuffer.wrap(payload)), DEADLINE_NS)

        assertArrayEquals(header + payload, channel.writtenBytes())
    }

    private fun awaitZeroWriteStall(waitsBefore: Long) {
        val deadline = System.nanoTime() + JOIN_TIMEOUT_MS * NANOS_PER_MS
        while (NioWriter.zeroWriteWaitCount.get() <= waitsBefore && System.nanoTime() < deadline) {
            Thread.sleep(POLL_WAIT_MS)
        }
        assertTrue("写线程应在超时前进入零进展背压等待", NioWriter.zeroWriteWaitCount.get() > waitsBefore)
        // 留出极短窗口让写线程进入 Selector.select 阻塞态
        Thread.sleep(SETTLE_WAIT_MS)
    }

    private fun readExact(peer: Socket, expectedSize: Int): ByteArray {
        val received = ByteArray(expectedSize)
        val input = peer.getInputStream()
        var totalRead = 0
        while (totalRead < expectedSize) {
            val n = input.read(received, totalRead, expectedSize - totalRead)
            if (n < 0) break
            totalRead += n
        }
        assertEquals("对端应读满全部字节", expectedSize, totalRead)
        return received
    }

    /**
     * 按预设分片大小执行 gathering write 的测试用 [SocketChannel]；
     * 列表耗尽后返回 0（模拟 send buffer 满、零进展）。
     */
    private class ScriptedGatheringChannel(
        private val limits: List<Int>,
    ) : SocketChannel(SelectorProvider.provider()) {

        private var callIndex = 0
        private val out = ByteArrayOutputStream()
        val recordedRanges = mutableListOf<Pair<Int, Int>>()

        fun writtenBytes(): ByteArray = out.toByteArray()

        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long {
            recordedRanges.add(offset to length)
            val limit = if (callIndex < limits.size) limits[callIndex++] else 0
            if (limit <= 0) return 0L
            var budget = limit
            var written = 0L
            for (i in offset until offset + length) {
                if (budget <= 0) break
                val src = srcs[i]
                val n = minOf(budget, src.remaining())
                if (n > 0) {
                    val tmp = ByteArray(n)
                    src.get(tmp)
                    out.write(tmp)
                    budget -= n
                    written += n
                }
            }
            return written
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException("应走 gathering write")
        override fun read(dst: ByteBuffer): Int = 0
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = 0L
        override fun socket(): Socket = throw UnsupportedOperationException()
        override fun isConnected(): Boolean = true
        override fun isConnectionPending(): Boolean = false
        override fun bind(local: SocketAddress): SocketChannel = throw UnsupportedOperationException()
        override fun connect(remote: SocketAddress): Boolean = throw UnsupportedOperationException()
        override fun finishConnect(): Boolean = throw UnsupportedOperationException()
        override fun getRemoteAddress(): SocketAddress? = null
        override fun getLocalAddress(): SocketAddress? = null
        override fun shutdownInput(): SocketChannel = throw UnsupportedOperationException()
        override fun shutdownOutput(): SocketChannel = throw UnsupportedOperationException()
        override fun <T : Any?> setOption(name: SocketOption<T>, value: T): SocketChannel =
            throw UnsupportedOperationException()
        override fun <T : Any?> getOption(name: SocketOption<T>): T = throw UnsupportedOperationException()
        override fun supportedOptions(): Set<SocketOption<*>> = emptySet()
        override fun implCloseSelectableChannel() = Unit
        override fun implConfigureBlocking(block: Boolean) = Unit
    }

    private companion object {
        const val PAYLOAD_BYTES = 2 * 1024 * 1024
        const val CHUNK_BYTES = 64 * 1024
        const val DEADLINE_NS = 100_000_000L
        const val REGRESSION_DEADLINE_NS = 200_000_000L
        const val DRAIN_DEADLINE_NS = 2_000_000_000L
        const val LONG_DEADLINE_NS = 5_000_000_000L
        const val NANOS_PER_MS = 1_000_000L
        const val JOIN_TIMEOUT_MS = 2_000L
        const val MAX_EXIT_MS = 50L
        const val MAX_STALL_WAITS = 10L
        const val POLL_WAIT_MS = 2L
        const val SETTLE_WAIT_MS = 10L
    }
}
