package com.dilinkauto.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

/**
 * NioReader 改造前后对比基准测试：
 * 对比基线（每次分片无条件 compact + growIfNeeded 扩容 + shrinkIfOversized 缩容）
 * 与改造后（尾部就地追加 + 大载荷直读目标数组）在 1 MB（64 x 16 KB）与 4 MB（256 x 16 KB）帧上的耗时与缓冲区重分配次数。
 */
class NioReaderBenchmarkTest {

    private data class BenchmarkResult(
        val elapsedNanos: Long,
        val reallocations: Long,
        val maxCapacity: Int,
        val compactions: Long,
    )

    private class ChannelPair(val ch: SocketChannel, val peer: Socket) : AutoCloseable {
        override fun close() {
            runCatching { ch.close() }
            runCatching { peer.close() }
        }
    }

    /**
     * 复现改造前 NioReader 的读缓冲行为（无条件 buf.compact() + growIfNeeded + shrinkIfOversized），
     * 用于在同一套回环分片负载下产出可复现的基线对照数据。
     */
    private class LegacyBufferedReader(private val channel: SocketChannel) {
        private val selector: Selector = Selector.open()
        private val selectionKey: SelectionKey = channel.register(selector, SelectionKey.OP_READ)
        private var buf: ByteBuffer = ByteBuffer.allocate(NioReader.DEFAULT_CAPACITY).apply {
            order(ByteOrder.BIG_ENDIAN)
            flip()
        }
        var reallocationCount: Long = 0L
            private set
        var maxCapacity: Int = NioReader.DEFAULT_CAPACITY
            private set
        var compactionCount: Long = 0L
            private set

        fun readFrame(): FrameCodec.Frame {
            val frameLength = readInt()
            val payloadSize = frameLength - HEADER_META_BYTES
            val ch = readByte()
            val type = readByte()
            val payload = ByteArray(payloadSize)
            readFully(payload)
            maybeShrink()
            return FrameCodec.Frame(ch, type, payload)
        }

        private fun readByte(): Byte {
            fill(1)
            return buf.get()
        }

        private fun readInt(): Int {
            fill(INT_BYTES)
            return buf.getInt()
        }

        private fun readFully(dst: ByteArray) {
            fill(dst.size)
            buf.get(dst, 0, dst.size)
        }

        private fun fill(needed: Int) {
            if (needed > buf.capacity()) {
                val newBuf = ByteBuffer.allocate(minOf(needed + GROW_PADDING, NioReader.MAX_READ_UNIT))
                newBuf.order(ByteOrder.BIG_ENDIAN)
                newBuf.put(buf)
                newBuf.flip()
                buf = newBuf
                reallocationCount++
                if (buf.capacity() > maxCapacity) {
                    maxCapacity = buf.capacity()
                }
            }
            while (buf.remaining() < needed) {
                buf.compact()
                compactionCount++
                val n = channel.read(buf)
                buf.flip()
                if (n == 0) {
                    selector.select(SELECT_TIMEOUT_MS)
                    selector.selectedKeys().clear()
                }
            }
        }

        private fun maybeShrink() {
            if (buf.capacity() > NioReader.DEFAULT_CAPACITY * SHRINK_MULTIPLIER && buf.remaining() == 0) {
                buf = ByteBuffer.allocate(NioReader.DEFAULT_CAPACITY).apply {
                    order(ByteOrder.BIG_ENDIAN)
                    flip()
                }
                reallocationCount++
            }
        }

        fun close() {
            runCatching { selectionKey.cancel() }
            runCatching { selector.close() }
        }
    }

    private fun testPairWithSmallRcvBuf(): ChannelPair {
        ServerSocket(0).use { server ->
            val ch = SocketChannel.open()
            // 约束单次 socket 可读窗口接近 16 KB，确保多 chunk 读取路径稳定复现
            ch.socket().receiveBufferSize = CHUNK_16_KB
            ch.connect(InetSocketAddress("127.0.0.1", server.localPort))
            val peer = server.accept()
            peer.tcpNoDelay = true
            peer.sendBufferSize = CHUNK_16_KB
            ch.configureBlocking(false)
            return ChannelPair(ch, peer)
        }
    }

    @Test
    fun benchmarkOneMbAndFourMbFramesBaselineVsPatched() = runBlocking {
        val oneMbPayload = ByteArray(ONE_MB_BYTES) { (it and BYTE_MASK).toByte() }
        val fourMbPayload = ByteArray(FOUR_MB_BYTES) { ((it * PAYLOAD_STEP) and BYTE_MASK).toByte() }

        // 预热 JIT，减少冷启动噪声
        runPatchedBenchmark(oneMbPayload, WARMUP_FRAMES)
        runBaselineBenchmark(oneMbPayload, WARMUP_FRAMES)

        val baseline1Mb = runBaselineBenchmark(oneMbPayload, ONE_MB_FRAMES)
        val patched1Mb = runPatchedBenchmark(oneMbPayload, ONE_MB_FRAMES)

        val baseline4Mb = runBaselineBenchmark(fourMbPayload, FOUR_MB_FRAMES)
        val patched4Mb = runPatchedBenchmark(fourMbPayload, FOUR_MB_FRAMES)

        printSummary("1 MB (64 x 16 KB)", ONE_MB_FRAMES, baseline1Mb, patched1Mb)
        printSummary("4 MB (256 x 16 KB)", FOUR_MB_FRAMES, baseline4Mb, patched4Mb)

        // 核心回归断言：改造后 1 MB 与 4 MB 均零重分配、缓冲区保持默认容量
        assertTrue("基线 1 MB 应产生缓冲区重分配", baseline1Mb.reallocations > 0L)
        assertTrue("基线 4 MB 应产生缓冲区重分配", baseline4Mb.reallocations > 0L)
        assertEquals("改造后 1 MB 不应发生缓冲区重分配", 0L, patched1Mb.reallocations)
        assertEquals("改造后 4 MB 不应发生缓冲区重分配", 0L, patched4Mb.reallocations)
        assertEquals(NioReader.DEFAULT_CAPACITY, patched1Mb.maxCapacity)
        assertEquals(NioReader.DEFAULT_CAPACITY, patched4Mb.maxCapacity)
    }

    private fun runBaselineBenchmark(payload: ByteArray, frameCount: Int): BenchmarkResult {
        val frame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, payload)
        val wireBytes = encodeSingleFrame(frame)
        testPairWithSmallRcvBuf().use { p ->
            val reader = LegacyBufferedReader(p.ch)
            try {
                val writer = startChunkedWriter(p.peer, wireBytes, frameCount)
                val startNs = System.nanoTime()
                repeat(frameCount) {
                    val decoded = reader.readFrame()
                    assertArrayEquals(payload, decoded.payload)
                }
                val elapsedNs = System.nanoTime() - startNs
                writer.join()
                return BenchmarkResult(
                    elapsedNanos = elapsedNs,
                    reallocations = reader.reallocationCount,
                    maxCapacity = reader.maxCapacity,
                    compactions = reader.compactionCount,
                )
            } finally {
                reader.close()
            }
        }
    }

    private suspend fun runPatchedBenchmark(payload: ByteArray, frameCount: Int): BenchmarkResult {
        val frame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, payload)
        val wireBytes = encodeSingleFrame(frame)
        testPairWithSmallRcvBuf().use { p ->
            val reader = NioReader(p.ch)
            try {
                val writer = startChunkedWriter(p.peer, wireBytes, frameCount)
                var maxCap = reader.bufferCapacity
                val startNs = System.nanoTime()
                repeat(frameCount) {
                    val decoded = FrameCodec.readFrame(reader)
                    assertNotNull(decoded)
                    assertArrayEquals(payload, decoded!!.payload)
                    if (reader.bufferCapacity > maxCap) {
                        maxCap = reader.bufferCapacity
                    }
                }
                val elapsedNs = System.nanoTime() - startNs
                writer.join()
                return BenchmarkResult(
                    elapsedNanos = elapsedNs,
                    reallocations = reader.reallocationCount,
                    maxCapacity = maxCap,
                    compactions = reader.compactionCount,
                )
            } finally {
                reader.close()
            }
        }
    }

    private fun encodeSingleFrame(frame: FrameCodec.Frame): ByteArray {
        val baos = ByteArrayOutputStream(FrameCodec.HEADER_SIZE + frame.payload.size)
        FrameCodec.writeFrame(baos, frame)
        return baos.toByteArray()
    }

    private fun startChunkedWriter(peer: Socket, wireBytes: ByteArray, frameCount: Int): Thread =
        Thread {
            val out = peer.getOutputStream()
            repeat(frameCount) {
                var offset = 0
                while (offset < wireBytes.size) {
                    val len = minOf(CHUNK_16_KB, wireBytes.size - offset)
                    out.write(wireBytes, offset, len)
                    offset += len
                }
                out.flush()
            }
        }.apply { start() }

    private fun printSummary(
        label: String,
        frames: Int,
        baseline: BenchmarkResult,
        patched: BenchmarkResult,
    ) {
        val baseMs = baseline.elapsedNanos / NANOS_PER_MS
        val patchMs = patched.elapsedNanos / NANOS_PER_MS
        val speedup = if (patched.elapsedNanos > 0L) {
            baseline.elapsedNanos.toDouble() / patched.elapsedNanos.toDouble()
        } else {
            1.0
        }
        val summary = String.format(
            java.util.Locale.US,
            "[NioReaderBenchmark] %s x%d: baseline=%.2fms (reallocs=%d, maxCap=%d, compacts=%d) | " +
                "patched=%.2fms (reallocs=%d, maxCap=%d, compacts=%d) | speedup=%.2fx",
            label,
            frames,
            baseMs,
            baseline.reallocations,
            baseline.maxCapacity,
            baseline.compactions,
            patchMs,
            patched.reallocations,
            patched.maxCapacity,
            patched.compactions,
            speedup,
        )
        println(summary)
    }

    companion object {
        private const val HEADER_META_BYTES = 2
        private const val INT_BYTES = 4
        private const val BYTE_MASK = 0xFF
        private const val PAYLOAD_STEP = 13
        private const val CHUNK_16_KB = 16 * 1024
        private const val ONE_MB_BYTES = 1024 * 1024
        private const val FOUR_MB_BYTES = 4 * 1024 * 1024
        private const val GROW_PADDING = 4096
        private const val SHRINK_MULTIPLIER = 4
        private const val SELECT_TIMEOUT_MS = 50L
        private const val WARMUP_FRAMES = 2
        private const val ONE_MB_FRAMES = 8
        private const val FOUR_MB_FRAMES = 4
        private const val NANOS_PER_MS = 1_000_000.0
    }
}
