package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketOption
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.channels.spi.SelectorProvider

/**
 * 钉住 issue #70 的写侧语义：`FrameCodec.writeAll` 只在「连续 timeoutNs 零进展」时才判死，
 * 只要还在推进就不抛。这条判据直接决定引擎会不会被误判成断链而整条会话重建
 * （2.5h 导航日志里的 4 次 `Write timed out` 都是整链重建的起点）。
 *
 * 两个用例分工：
 * - [noProgressBeyondDeadlineThrows]：真实 loopback socket，对端完全不读 → 真堵死必抛；
 * - [slowButSteadyProgressDoesNotThrow]：脚本化通道，进展间隔 < deadline、总时长 > deadline → 不抛。
 *
 * issue #290：原 `slowButSteadyProgressDoesNotThrow` 靠「另一条读线程每 20ms 收一块」喂进展，
 * 本机杀软扫描把读线程饿过 100ms deadline 时，写侧就被误判成零进展抛 `Write timed out` 而假红
 * （探针复现原文：`Write timed out: 1703939 bytes remaining, send buffer full for 100ms`）。
 * 现在进展节奏由脚本化通道在**写线程自己**身上产生，不再依赖第二条线程被调度。
 *
 * 注意：**payload 必须远大于管道容量**。Windows loopback 的默认缓冲/窗口比 Linux 大得多，
 * 早期版本的 128KB payload 会被内核整个吞下，`write` 全程不阻塞，测试因而假失败。
 */
class FrameCodecWriteTimeoutTest {

    private class ChannelPair(val ch: SocketChannel, val peer: Socket)

    private fun stuckPair(): ChannelPair {
        ServerSocket(0).use { server ->
            val ch = SocketChannel.open(InetSocketAddress("127.0.0.1", server.localPort))
            val peer = server.accept()
            ch.configureBlocking(false)
            // 收发缓冲固定 64KB：对端不读时，飞行中的数据最多约 128KB，2MB payload 一定堵住。
            ch.socket().sendBufferSize = CHUNK_BYTES
            peer.receiveBufferSize = CHUNK_BYTES
            return ChannelPair(ch, peer)
        }
    }

    /** 对端完全不读：payload 远大于管道容量 → 零进展 → 超过 deadline 抛 IOException。 */
    @Test
    fun noProgressBeyondDeadlineThrows() {
        val p = stuckPair()
        try {
            val startedAt = System.nanoTime()
            var threw = false
            try {
                FrameCodec.writeAll(p.ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), DEADLINE_NS)
            } catch (e: IOException) {
                threw = true
                assertTrue("异常应说明是写超时: ${e.message}", e.message.orEmpty().contains("Write timed out"))
            }
            assertTrue("零进展时 writeAll 必须抛 Write timed out", threw)
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            // 前半段证明 payload 确实把管道堵住了（没有整块被内核吞掉）。
            assertTrue("应在 deadline 附近抛出，实测 ${elapsedMs}ms", elapsedMs >= DEADLINE_NS / 1_000_000 / 2)
            assertTrue("不应远超 deadline，实测 ${elapsedMs}ms", elapsedMs < 3000)
        } finally {
            runCatching { p.ch.close() }
            runCatching { p.peer.close() }
        }
    }

    /**
     * 慢但有进展：每次进展间隔远小于 deadline、总时长超过 deadline → 不抛。
     *
     * 用 [ScriptedChannel] 把进展节奏放在写线程自身（issue #290），断言语义保持不变：
     * 总耗时必须超过 deadline（证明 deadline 被进展重置过），且全部字节写出。
     */
    @Test
    fun slowButSteadyProgressDoesNotThrow() {
        val ch = ScriptedChannel(PAYLOAD_BYTES, CHUNK_BYTES, PACE_MS)
        val startedAt = System.nanoTime()
        FrameCodec.writeAll(ch, ByteBuffer.wrap(ByteArray(PAYLOAD_BYTES)), DEADLINE_NS)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        // 总耗时超过 deadline 却成功返回 = deadline 确实抓到进展就重置了。
        assertTrue("总耗时 ${elapsedMs}ms 应超过 ${DEADLINE_NS / 1_000_000}ms deadline", elapsedMs >= DEADLINE_NS / 1_000_000)
        // 写侧返回即代表全部字节都已写出（脚本通道记录了自己「收下」的字节数）。
        assertEquals("应写出全部 payload", PAYLOAD_BYTES, ch.writtenBytes)
    }

    /**
     * gathering write 版本的慢但有进展测试：header + payload 组合写入时，
     * 每次进展间隔远小于 deadline、总时长超过 deadline → 进展重置 deadline 且不抛异常。
     */
    @Test
    fun slowButSteadyGatheringProgressDoesNotThrow() {
        val headerBytes = ByteArray(FrameCodec.HEADER_SIZE) { it.toByte() }
        val payloadBytes = ByteArray(PAYLOAD_BYTES) { (it and 0xFF).toByte() }
        val totalExpected = headerBytes.size + payloadBytes.size
        val ch = ScriptedChannel(totalExpected, CHUNK_BYTES, PACE_MS)

        val startedAt = System.nanoTime()
        NioWriter.writeAll(
            ch,
            arrayOf(ByteBuffer.wrap(headerBytes), ByteBuffer.wrap(payloadBytes)),
            DEADLINE_NS,
        )
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertTrue("总耗时 ${elapsedMs}ms 应超过 ${DEADLINE_NS / 1_000_000}ms deadline", elapsedMs >= DEADLINE_NS / 1_000_000)
        assertEquals("应写出全部 header + payload", totalExpected, ch.writtenBytes)
    }

    /**
     * 脚本化 [SocketChannel]（仅测试用）：`write` 按时间片返回「零进展」或一批进展，
     * 由调用 `writeAll` 的写线程自己产生进展节奏，因此不依赖任何辅助线程被调度。
     *
     * @param totalBytes 通道总共愿意接收的字节数
     * @param chunkBytes 单次进展最多接收的字节数
     * @param gapMs 两次进展之间的间隔（必须远小于被测 deadline）
     */
    private class ScriptedChannel(
        private val totalBytes: Int,
        private val chunkBytes: Int,
        private val gapMs: Long,
    ) : SocketChannel(SelectorProvider.provider()) {

        private var written = 0
        private var nextProgressAt = System.nanoTime() + gapMs * 1_000_000L

        /** 已「收下」的字节数，等价于原用例里对端 `drained` 的计数。 */
        val writtenBytes: Int get() = written

        override fun write(src: ByteBuffer): Int {
            if (written >= totalBytes) return 0
            // 进展间隔未到：模拟接收窗口还没腾出来（零进展，writeAll 会退避重试）。
            // 线程即使在这里被调度走，回来时也只是「间隔已过、立刻产出进展」，不会误判超时。
            if (System.nanoTime() < nextProgressAt) return 0
            val n = minOf(chunkBytes, src.remaining(), totalBytes - written)
            src.position(src.position() + n)
            written += n
            nextProgressAt = System.nanoTime() + gapMs * 1_000_000L
            return n
        }

        override fun read(dst: ByteBuffer): Int = 0

        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = 0L

        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long {
            if (written >= totalBytes) return 0L
            if (System.nanoTime() < nextProgressAt) return 0L
            var budget = minOf(chunkBytes, totalBytes - written)
            var totalWrittenThisCall = 0L
            for (i in offset until offset + length) {
                if (budget <= 0) break
                val src = srcs[i]
                val n = minOf(budget, src.remaining())
                if (n > 0) {
                    src.position(src.position() + n)
                    budget -= n
                    totalWrittenThisCall += n
                }
            }
            if (totalWrittenThisCall > 0L) {
                written += totalWrittenThisCall.toInt()
                nextProgressAt = System.nanoTime() + gapMs * 1_000_000L
            }
            return totalWrittenThisCall
        }

        override fun socket(): Socket = throw UnsupportedOperationException("脚本化通道不支持真实 socket")

        override fun isConnected(): Boolean = true

        override fun isConnectionPending(): Boolean = false

        override fun bind(local: SocketAddress): SocketChannel =
            throw UnsupportedOperationException("脚本化通道不支持 bind")

        override fun connect(remote: SocketAddress): Boolean =
            throw UnsupportedOperationException("脚本化通道不支持 connect")

        override fun finishConnect(): Boolean =
            throw UnsupportedOperationException("脚本化通道不支持 connect")

        override fun getRemoteAddress(): SocketAddress? = null

        override fun getLocalAddress(): SocketAddress? = null

        override fun shutdownInput(): SocketChannel =
            throw UnsupportedOperationException("脚本化通道不支持 shutdown")

        override fun shutdownOutput(): SocketChannel =
            throw UnsupportedOperationException("脚本化通道不支持 shutdown")

        override fun <T : Any?> setOption(name: SocketOption<T>, value: T): SocketChannel =
            throw UnsupportedOperationException("脚本化通道不支持 setOption")

        override fun <T : Any?> getOption(name: SocketOption<T>): T =
            throw UnsupportedOperationException("脚本化通道不支持 getOption")

        override fun supportedOptions(): Set<SocketOption<*>> = emptySet()

        override fun implCloseSelectableChannel() = Unit

        override fun implConfigureBlocking(block: Boolean) = Unit
    }

    private companion object {
        const val PAYLOAD_BYTES = 2 * 1024 * 1024 // 2MB，远大于 64KB+64KB 的管道容量
        const val CHUNK_BYTES = 64 * 1024
        const val PACE_MS = 20L
        const val DEADLINE_NS = 100_000_000L // 100ms
    }
}
