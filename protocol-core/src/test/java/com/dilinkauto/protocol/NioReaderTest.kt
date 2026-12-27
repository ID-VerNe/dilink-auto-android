package com.dilinkauto.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NioReaderTest {

    private class ChannelPair(val ch: SocketChannel, val peer: Socket) : AutoCloseable {
        override fun close() {
            runCatching { ch.close() }
            runCatching { peer.close() }
        }
    }

    private fun testPair(): ChannelPair {
        ServerSocket(0).use { server ->
            val ch = SocketChannel.open(InetSocketAddress("127.0.0.1", server.localPort))
            val peer = server.accept()
            ch.configureBlocking(false)
            return ChannelPair(ch, peer)
        }
    }

    @Test
    fun shrinkIfOversizedFlipsBufferForSubsequentReadBlocking() {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            val largeSize = NioReader.DEFAULT_CAPACITY * 4 + 8192 // > 512KB triggers shrink
            val largeData = ByteArray(largeSize) { (it % 127).toByte() }

            // Write large payload from peer in background thread to avoid socket buffer deadlock
            val writerThread = Thread {
                p.peer.getOutputStream().write(largeData)
                p.peer.getOutputStream().flush()
            }
            writerThread.start()

            val readBuf = ByteArray(largeSize)
            reader.readFullyBlocking(readBuf)
            writerThread.join()

            // Trigger shrink after large frame is fully consumed
            reader.maybeShrink()

            // Write a subsequent int from peer
            val expectedInt = 0x12345678
            val intBytes = byteArrayOf(0x12, 0x34, 0x56, 0x78)
            p.peer.getOutputStream().write(intBytes)
            p.peer.getOutputStream().flush()

            // If shrink didn't flip, remaining() is 128KB of zeros, so readIntBlocking returns 0 instead of reading channel
            val actualInt = reader.readIntBlocking()
            assertEquals("Subsequent int must be read from channel after shrink", expectedInt, actualInt)
        }
    }

    @Test
    fun shrinkIfOversizedFlipsBufferForSubsequentReadCoroutine() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            val largeSize = NioReader.DEFAULT_CAPACITY * 4 + 8192
            val largeData = ByteArray(largeSize) { (it % 127).toByte() }

            val writerThread = Thread {
                p.peer.getOutputStream().write(largeData)
                p.peer.getOutputStream().flush()
            }
            writerThread.start()

            val readBuf = ByteArray(largeSize)
            reader.readFully(readBuf)
            writerThread.join()

            reader.maybeShrink()

            val expectedInt = 0x12345678
            val intBytes = byteArrayOf(0x12, 0x34, 0x56, 0x78)
            p.peer.getOutputStream().write(intBytes)
            p.peer.getOutputStream().flush()

            val actualInt = reader.readInt()
            assertEquals("Subsequent int must be read from channel after shrink in coroutine", expectedInt, actualInt)
        }
    }

    @Test
    fun pipelinedSmallThenOneMbFrameThenIntDecodeIdenticallySuspend() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            try {
                val smallPayload = ByteArray(SMALL_FRAME_BYTES) { ((it * PRIME_STEP) and BYTE_MASK).toByte() }
                val largePayload = ByteArray(ONE_MB_BYTES) { ((it * LARGE_STEP + OFFSET_BIAS) and BYTE_MASK).toByte() }
                val smallFrame = FrameCodec.Frame(Channel.CONTROL, ControlMsg.HEARTBEAT, smallPayload)
                val largeFrame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, largePayload)

                val wireBytes = encodePipelinedStream(smallFrame, largeFrame, TRAILING_MAGIC_INT)
                val writerThread = Thread {
                    writeInChunks(p.peer, wireBytes, CHUNK_16_KB)
                }
                writerThread.start()

                val decodedSmall = FrameCodec.readFrame(reader)
                val decodedLarge = FrameCodec.readFrame(reader)
                val trailingInt = reader.readInt()
                writerThread.join()

                assertNotNull("小帧解码结果不能为空", decodedSmall)
                assertNotNull("1 MB 大帧解码结果不能为空", decodedLarge)
                assertEquals(smallFrame, decodedSmall)
                assertEquals(largeFrame, decodedLarge)
                assertEquals("直读后不能越界吞掉后续 int 字节", TRAILING_MAGIC_INT, trailingInt)
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun pipelinedSmallThenOneMbFrameThenIntDecodeIdenticallyBlocking() {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            try {
                val smallPayload = ByteArray(SMALL_FRAME_BYTES) { ((it * PRIME_STEP) and BYTE_MASK).toByte() }
                val largePayload = ByteArray(ONE_MB_BYTES) { ((it * LARGE_STEP + OFFSET_BIAS) and BYTE_MASK).toByte() }
                val smallFrame = FrameCodec.Frame(Channel.CONTROL, ControlMsg.HEARTBEAT, smallPayload)
                val largeFrame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, largePayload)

                val wireBytes = encodePipelinedStream(smallFrame, largeFrame, TRAILING_MAGIC_INT)
                val writerThread = Thread {
                    writeInChunks(p.peer, wireBytes, CHUNK_16_KB)
                }
                writerThread.start()

                val decodedSmall = FrameCodec.readFrameBlocking(reader)
                val decodedLarge = FrameCodec.readFrameBlocking(reader)
                val trailingInt = reader.readIntBlocking()
                writerThread.join()

                assertNotNull("小帧解码结果不能为空", decodedSmall)
                assertNotNull("1 MB 大帧解码结果不能为空", decodedLarge)
                assertEquals(smallFrame, decodedSmall)
                assertEquals(largeFrame, decodedLarge)
                assertEquals("阻塞直读后不能越界吞掉后续 int 字节", TRAILING_MAGIC_INT, trailingInt)
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun directReadMidFrameStallThrowsIoExceptionSuspend() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(
                channel = p.ch,
                selectTimeoutMs = SHORT_SELECT_TIMEOUT_MS,
                readStallTimeoutMs = STALL_TIMEOUT_MS,
            )
            try {
                // 先发送部分大载荷字节，随后对端静默，触发直读路径的帧中停滞超时
                val partialChunk = ByteArray(PARTIAL_STALL_BYTES) { PARTIAL_FILL_BYTE }
                p.peer.getOutputStream().write(partialChunk)
                p.peer.getOutputStream().flush()

                val dst = ByteArray(ONE_MB_BYTES)
                try {
                    reader.readFully(dst)
                    fail("直读路径帧中停滞超过 readStallTimeoutMs 后必须抛出 IOException")
                } catch (e: IOException) {
                    assertTrue(
                        "异常消息应包含帧中停滞诊断信息，实际为: ${e.message}",
                        e.message?.contains("Peer stalled mid-frame") == true,
                    )
                }
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun directReadMidFrameStallThrowsIoExceptionBlocking() {
        testPair().use { p ->
            val reader = NioReader(
                channel = p.ch,
                selectTimeoutMs = SHORT_SELECT_TIMEOUT_MS,
                readStallTimeoutMs = STALL_TIMEOUT_MS,
            )
            try {
                val partialChunk = ByteArray(PARTIAL_STALL_BYTES) { PARTIAL_FILL_BYTE }
                p.peer.getOutputStream().write(partialChunk)
                p.peer.getOutputStream().flush()

                val dst = ByteArray(ONE_MB_BYTES)
                try {
                    reader.readFullyBlocking(dst)
                    fail("阻塞直读路径帧中停滞超过 readStallTimeoutMs 后必须抛出 IOException")
                } catch (e: IOException) {
                    assertTrue(
                        "异常消息应包含帧中停滞诊断信息，实际为: ${e.message}",
                        e.message?.contains("Peer stalled mid-frame") == true,
                    )
                }
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun idleFrameBoundaryWaitDoesNotTriggerStallTimeout() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(
                channel = p.ch,
                selectTimeoutMs = SHORT_SELECT_TIMEOUT_MS,
                readStallTimeoutMs = STALL_TIMEOUT_MS,
            )
            try {
                val sent = CountDownLatch(1)
                val writerThread = Thread {
                    // 故意在帧边界空闲等待超过 readStallTimeoutMs 再发送数据
                    Thread.sleep(IDLE_BOUNDARY_WAIT_MS)
                    p.peer.getOutputStream().write(intToBytes(TRAILING_MAGIC_INT))
                    p.peer.getOutputStream().flush()
                    sent.countDown()
                }
                writerThread.start()

                val value = reader.readIntOrNull()
                assertTrue("后台发送线程应在超时前完成", sent.await(WAIT_JOIN_SECONDS, TimeUnit.SECONDS))
                writerThread.join()

                assertEquals("帧边界正常空闲等待不应触发停滞超时", TRAILING_MAGIC_INT, value)
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun oneMbFrameIn16KbChunksKeepsDefaultCapacityAndAtMostOneCompaction() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            try {
                val payload = ByteArray(ONE_MB_BYTES) { (it and BYTE_MASK).toByte() }
                val frame = FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, payload)
                val baos = ByteArrayOutputStream(FrameCodec.HEADER_SIZE + ONE_MB_BYTES)
                FrameCodec.writeFrame(baos, frame)
                val wireBytes = baos.toByteArray()

                val writerThread = Thread {
                    writeInChunks(p.peer, wireBytes, CHUNK_16_KB)
                }
                writerThread.start()

                val decoded = FrameCodec.readFrame(reader)
                writerThread.join()

                assertNotNull(decoded)
                assertArrayEquals(payload, decoded!!.payload)
                assertEquals(
                    "读取 1 MB 帧不应扩容超过 DEFAULT_CAPACITY",
                    NioReader.DEFAULT_CAPACITY,
                    reader.bufferCapacity,
                )
                assertEquals("读取 1 MB 帧不应触发任何缓冲区重分配", 0L, reader.reallocationCount)
                assertTrue(
                    "读取 1 MB 帧最多触发一次 compact，实际为 ${reader.compactionCount}",
                    reader.compactionCount <= 1L,
                )
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun readFullyRejectsOversizedMaxReadUnitOnBothApis() = runBlocking {
        testPair().use { p ->
            val reader = NioReader(p.ch)
            try {
                val oversized = NioReader.MAX_READ_UNIT + 1
                val dummy = ByteArray(1)

                try {
                    reader.readFully(dummy, offset = 0, length = oversized)
                    fail("协程版 readFully 必须拒绝超过 MAX_READ_UNIT 的长度")
                } catch (e: IOException) {
                    assertTrue(e.message?.contains("Read unit too large") == true)
                }

                try {
                    reader.readFullyBlocking(dummy, offset = 0, length = oversized)
                    fail("阻塞版 readFullyBlocking 必须拒绝超过 MAX_READ_UNIT 的长度")
                } catch (e: IOException) {
                    assertTrue(e.message?.contains("Read unit too large") == true)
                }
            } finally {
                reader.close()
            }
        }
    }

    private fun encodePipelinedStream(
        first: FrameCodec.Frame,
        second: FrameCodec.Frame,
        trailingInt: Int,
    ): ByteArray {
        val baos = ByteArrayOutputStream(
            FrameCodec.HEADER_SIZE * 2 + first.payload.size + second.payload.size + INT_BYTES,
        )
        FrameCodec.writeFrame(baos, first)
        FrameCodec.writeFrame(baos, second)
        baos.write(intToBytes(trailingInt))
        return baos.toByteArray()
    }

    private fun writeInChunks(peer: Socket, data: ByteArray, chunkSize: Int) {
        val out = peer.getOutputStream()
        var offset = 0
        while (offset < data.size) {
            val len = minOf(chunkSize, data.size - offset)
            out.write(data, offset, len)
            out.flush()
            offset += len
        }
    }

    private fun intToBytes(value: Int): ByteArray =
        ByteBuffer.allocate(INT_BYTES).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

    companion object {
        private const val INT_BYTES = 4
        private const val BYTE_MASK = 0xFF
        private const val PRIME_STEP = 31
        private const val LARGE_STEP = 17
        private const val OFFSET_BIAS = 7
        private const val SMALL_FRAME_BYTES = 256
        private const val CHUNK_16_KB = 16 * 1024
        private const val ONE_MB_BYTES = 1024 * 1024
        private const val PARTIAL_STALL_BYTES = 32 * 1024
        private const val PARTIAL_FILL_BYTE: Byte = 0x5A
        private const val TRAILING_MAGIC_INT = 0x5A3C_96A5
        private const val SHORT_SELECT_TIMEOUT_MS = 25L
        private const val STALL_TIMEOUT_MS = 120L
        private const val IDLE_BOUNDARY_WAIT_MS = 260L
        private const val WAIT_JOIN_SECONDS = 5L
    }
}
