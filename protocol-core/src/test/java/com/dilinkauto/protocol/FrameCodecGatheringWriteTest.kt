package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketOption
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.channels.spi.SelectorProvider

/**
 * 回归测试：钉住 [FrameCodec.writeFrameToChannel] 对非空帧必须只发起一次 gathering write，
 * 若退回为 header + payload 两次单缓冲区写，此测试必红。
 */
class FrameCodecGatheringWriteTest {

    /**
     * 计数型 [SocketChannel] 替身：分别统计单缓冲区写与 gathering write 的调用次数，
     * 并记录实际写出的字节序列。
     */
    private class CountingChannel(
        private val maxBytesPerCall: Int = Int.MAX_VALUE,
    ) : SocketChannel(SelectorProvider.provider()) {

        var singleWriteCalls = 0
        var gatheringWriteCalls = 0
        val totalWriteCalls: Int get() = singleWriteCalls + gatheringWriteCalls
        private val out = ByteArrayOutputStream()

        fun writtenBytes(): ByteArray = out.toByteArray()

        override fun write(src: ByteBuffer): Int {
            singleWriteCalls++
            val n = minOf(maxBytesPerCall, src.remaining())
            if (n > 0) {
                val tmp = ByteArray(n)
                src.get(tmp)
                out.write(tmp)
            }
            return n
        }

        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long {
            gatheringWriteCalls++
            var budget = maxBytesPerCall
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

    @Test
    fun writeFrameToChannelUsesSingleGatheringWriteForNonEmptyFrame() {
        val channel = CountingChannel()
        val payload = ByteArray(512) { (it * 7 + 3).toByte() }
        val frame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, payload)

        FrameCodec.writeFrameToChannel(channel, frame)

        assertEquals("非空帧必须且只能发起 1 次底层写调用", 1, channel.totalWriteCalls)
        assertEquals("非空帧应走 gathering write", 1, channel.gatheringWriteCalls)
        assertEquals("非空帧不应退回单缓冲区写", 0, channel.singleWriteCalls)

        val wire = channel.writtenBytes()
        assertEquals(FrameCodec.HEADER_SIZE + payload.size, wire.size)
        // 验证 6 字节大端头：frameLength = 2 + 512 = 514 (0x00000202)
        assertEquals(0x00.toByte(), wire[0])
        assertEquals(0x00.toByte(), wire[1])
        assertEquals(0x02.toByte(), wire[2])
        assertEquals(0x02.toByte(), wire[3])
        assertEquals(Channel.VIDEO, wire[4])
        assertEquals(VideoMsg.FRAME, wire[5])
        assertArrayEquals(payload, wire.copyOfRange(FrameCodec.HEADER_SIZE, wire.size))
    }

    @Test
    fun writeFrameToChannelUsesSingleBufferWriteForEmptyPayload() {
        val channel = CountingChannel()
        val frame = FrameCodec.Frame(Channel.AUDIO, 0x01.toByte(), ByteArray(0))

        FrameCodec.writeFrameToChannel(channel, frame)

        assertEquals("空载荷帧只应发起 1 次写调用", 1, channel.totalWriteCalls)
        assertEquals("空载荷帧应走单缓冲区重载", 1, channel.singleWriteCalls)
        assertEquals("空载荷帧不需要 gathering write", 0, channel.gatheringWriteCalls)

        val wire = channel.writtenBytes()
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x02, Channel.AUDIO, 0x01),
            wire,
        )
    }

    @Test
    fun writeFrameToChannelPartialGatheringWriteRoundTripsIdentically() {
        // 每次最多收 4 字节，强迫跨 6 字节头与 payload 边界多次分片写入
        val channel = CountingChannel(maxBytesPerCall = 4)
        val payload = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90)
        val frame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.CONFIG, payload)

        FrameCodec.writeFrameToChannel(channel, frame)

        assertEquals(0, channel.singleWriteCalls)
        assertTrue("分片写应触发多次 gathering write", channel.gatheringWriteCalls > 1)

        val decoded = FrameCodec.readFrame(ByteArrayInputStream(channel.writtenBytes()))
        assertEquals(frame, decoded)
    }

    @Test
    fun writeFrameToChannelRejectsOversizedPayloadWithoutWriting() {
        val channel = CountingChannel()
        val oversized = FrameCodec.Frame(
            Channel.VIDEO,
            VideoMsg.FRAME,
            ByteArray(FrameCodec.MAX_PAYLOAD_SIZE + 1),
        )

        var threw = false
        try {
            FrameCodec.writeFrameToChannel(channel, oversized)
        } catch (e: IllegalArgumentException) {
            threw = true
            assertTrue(e.message.orEmpty().contains("Payload too large"))
        }
        assertTrue("超长载荷必须抛 IllegalArgumentException", threw)
        assertEquals("校验失败前不得写入 socket", 0, channel.totalWriteCalls)
    }
}
