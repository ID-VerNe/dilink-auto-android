package com.dilinkauto.protocol

import kotlinx.coroutines.isActive
import kotlinx.coroutines.yield
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.ClosedSelectorException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import kotlin.Throws
import kotlin.coroutines.coroutineContext

/**
 * Non-blocking buffered reader for a NIO SocketChannel.
 * Accumulates data from non-blocking reads and provides typed read methods.
 *
 * Uses a Selector for zero-latency wakeup when data arrives — no polling delay.
 * Cooperates with coroutine cancellation via periodic isActive checks.
 */
class NioReader(
    private val channel: SocketChannel,
    initialCapacity: Int = DEFAULT_CAPACITY,
    private val selectTimeoutMs: Long = 500, // reduced from 16ms — select() wakes on data anyway
    /**
     * Fail a read that stalls *mid-frame*: partial bytes already arrived, then the
     * peer went silent (half-open TCP, killed app). A clean wait at a frame
     * boundary (touch link with an idle user, no partial data) is NOT timed out —
     * that is normal and must not tear down a live session.
     * 0 disables the deadline.
     */
    private val readStallTimeoutMs: Long = 0,
) {

    init {
        require(!channel.isBlocking) { "Channel must be in non-blocking mode" }
    }

    private val selector: Selector = Selector.open()
    private val selectionKey: SelectionKey = channel.register(selector, SelectionKey.OP_READ)

    private var buf: ByteBuffer = ByteBuffer.allocate(initialCapacity).apply {
        order(ByteOrder.BIG_ENDIAN)
        flip() // empty, ready for reading
    }

    suspend fun readByte(): Byte {
        ensureAvailable(1)
        return buf.get()
    }
    suspend fun readInt(): Int {
        ensureAvailable(4)
        return buf.getInt()
    }

    suspend fun readFully(dst: ByteArray, offset: Int = 0, length: Int = dst.size) {
        checkMaxReadUnit(length)
        if (length == 0) return

        // 先排空内部缓冲区中已有的未读字节，再决定走直读还是缓冲路径
        val buffered = minOf(buf.remaining(), length)
        if (buffered > 0) {
            buf.get(dst, offset, buffered)
        }
        val remaining = length - buffered
        if (remaining > 0) {
            if (remaining >= buf.capacity()) {
                readDirectIntoArray(
                    dst = dst,
                    offset = offset + buffered,
                    length = remaining,
                    totalNeeded = length,
                    alreadyRead = buffered,
                )
            } else {
                ensureAvailable(remaining, alreadyRead = buffered)
                buf.get(dst, offset + buffered, remaining)
            }
        }
    }

    /**
     * Read a byte, returning null on EOF. Use at message boundaries
     * to distinguish clean disconnect from mid-message EOF.
     */
    suspend fun readByteOrNull(): Byte? {
        if (!fillOrEof(1)) return null
        return buf.get()
    }

    /** Read an int, returning null on EOF. */
    suspend fun readIntOrNull(): Int? {
        if (!fillOrEof(4)) return null
        return buf.getInt()
    }

    /**
     * Ensures at least [count] bytes are available for reading.
     * Grows the internal buffer if necessary.
     * @throws IOException on EOF.
     */
    private suspend fun ensureAvailable(count: Int, alreadyRead: Int = 0) {
        if (!fillOrEof(count, alreadyRead)) {
            throw IOException("Channel closed: expected ${alreadyRead + count} bytes")
        }
    }

    /**
     * Fill the buffer until at least [needed] bytes are available.
     * Returns false on EOF, true when enough data is ready.
     *
     * Coroutine variant of the shared fill loop: same read/wait primitives as
     * [fillOrEofBlocking], plus periodic logging and cooperative cancellation
     * ([yield] + isActive check) around the selector wait.
     */
    private suspend fun fillOrEof(needed: Int, alreadyRead: Int = 0): Boolean {
        growIfNeeded(needed)
        var eof = false
        while (!eof && buf.remaining() < needed) {
            val n = readIntoBuffer(needed)
            if (n == -1) {
                eof = true
            } else if (n == 0) {
                val totalNeeded = alreadyRead + needed
                val totalBuffered = alreadyRead + buf.remaining()
                checkStallDeadline(totalNeeded, totalBuffered)
                logNoData(totalNeeded, totalBuffered)
                yield() // cooperate with coroutine cancellation
                if (!coroutineContext.isActive || !awaitReadable()) {
                    eof = true
                }
            } else {
                lastReadAt = System.currentTimeMillis()
            }
        }
        return !eof
    }

    /**
     * 大载荷直读路径（协程版）：排空 [buf] 后剩余字节数达到 [buf].capacity() 时，
     * 直接从 [channel] 读入调用方目标数组，避免二次拷贝与临时大缓冲区扩容。
     */
    private suspend fun readDirectIntoArray(
        dst: ByteArray,
        offset: Int,
        length: Int,
        totalNeeded: Int,
        alreadyRead: Int,
    ) {
        val target = ByteBuffer.wrap(dst, offset, length)
        while (target.hasRemaining()) {
            val n = channel.read(target)
            if (n == -1) {
                throw IOException("Channel closed: expected $totalNeeded bytes")
            }
            if (n == 0) {
                val totalBuffered = alreadyRead + (length - target.remaining())
                checkStallDeadline(totalNeeded, totalBuffered)
                logNoData(totalNeeded, totalBuffered)
                yield() // cooperate with coroutine cancellation
                if (!coroutineContext.isActive || !awaitReadable()) {
                    throw IOException("Channel closed: expected $totalNeeded bytes")
                }
            } else {
                lastReadAt = System.currentTimeMillis()
            }
        }
    }

    /**
     * Drop back to the default buffer once a large frame has been fully consumed.
     * Called at frame boundaries by the codec paths via [maybeShrink]; without it
     * one large frame pins its buffer for the rest of the session.
     */
    internal fun maybeShrink() = shrinkIfOversized()

    /** 当前内部缓冲区的容量（仅供测试与基准断言观测，不改变公开契约）。 */
    internal val bufferCapacity: Int
        get() = buf.capacity()

    /** 累计触发 buf.compact() 的次数（仅供测试与基准断言观测）。 */
    internal var compactionCount: Long = 0L
        private set

    /** 累计触发内部缓冲区扩容/缩容重分配的次数（仅供测试与基准断言观测）。 */
    internal var reallocationCount: Long = 0L
        private set

    // ── Blocking read API (for non-coroutine callers like vd-server) ──

    @Throws(IOException::class)
    fun readByteBlocking(): Byte {
        ensureAvailableBlocking(1)
        return buf.get()
    }

    @Throws(IOException::class)
    fun readIntBlocking(): Int {
        ensureAvailableBlocking(4)
        return buf.getInt()
    }

    @Throws(IOException::class)
    fun readFullyBlocking(dst: ByteArray, offset: Int = 0, length: Int = dst.size) {
        checkMaxReadUnit(length)
        if (length == 0) return

        // 先排空内部缓冲区中已有的未读字节，再决定走直读还是缓冲路径
        val buffered = minOf(buf.remaining(), length)
        if (buffered > 0) {
            buf.get(dst, offset, buffered)
        }
        val remaining = length - buffered
        if (remaining > 0) {
            if (remaining >= buf.capacity()) {
                readDirectIntoArrayBlocking(
                    dst = dst,
                    offset = offset + buffered,
                    length = remaining,
                    totalNeeded = length,
                    alreadyRead = buffered,
                )
            } else {
                ensureAvailableBlocking(remaining, alreadyRead = buffered)
                buf.get(dst, offset + buffered, remaining)
            }
        }
    }

    /** Blocking read — returns null on EOF, the int value if available. */
    @Throws(IOException::class)
    fun readIntOrNullBlocking(): Int? {
        if (!fillOrEofBlocking(4)) return null
        return buf.getInt()
    }

    private fun ensureAvailableBlocking(count: Int, alreadyRead: Int = 0) {
        if (!fillOrEofBlocking(count, alreadyRead)) {
            throw IOException("Channel closed: expected ${alreadyRead + count} bytes")
        }
    }

    private fun fillOrEofBlocking(needed: Int, alreadyRead: Int = 0): Boolean {
        growIfNeeded(needed)
        var eof = false
        while (!eof && buf.remaining() < needed) {
            val n = readIntoBuffer(needed)
            if (n == -1) {
                eof = true
            } else if (n == 0) {
                if (!awaitReadable()) {
                    eof = true
                } else {
                    checkStallDeadline(alreadyRead + needed, alreadyRead + buf.remaining())
                }
            } else {
                lastReadAt = System.currentTimeMillis()
            }
        }
        return !eof
    }

    /**
     * 大载荷直读路径（阻塞版）：与 [readDirectIntoArray] 对称，供 vd-server 等非协程调用方使用。
     */
    private fun readDirectIntoArrayBlocking(
        dst: ByteArray,
        offset: Int,
        length: Int,
        totalNeeded: Int,
        alreadyRead: Int,
    ) {
        val target = ByteBuffer.wrap(dst, offset, length)
        while (target.hasRemaining()) {
            val n = channel.read(target)
            if (n == -1) {
                throw IOException("Channel closed: expected $totalNeeded bytes")
            }
            if (n == 0) {
                if (!awaitReadable()) {
                    throw IOException("Channel closed: expected $totalNeeded bytes")
                }
                val totalBuffered = alreadyRead + (length - target.remaining())
                checkStallDeadline(totalNeeded, totalBuffered)
            } else {
                lastReadAt = System.currentTimeMillis()
            }
        }
    }

    /**
     * Mid-frame stall detection: only fires when partial frame bytes are buffered
     * and no new data arrived for [readStallTimeoutMs]. A peer waiting at a clean
     * frame boundary (touch link, idle user) keeps its session — see the KDoc on
     * [readStallTimeoutMs].
     */
    private fun checkStallDeadline(needed: Int, buffered: Int = buf.remaining()) {
        if (readStallTimeoutMs <= 0) return
        if (buffered == 0) {
            lastReadAt = 0L // at a frame boundary: normal idle, arm nothing
            return
        }
        val now = System.currentTimeMillis()
        if (lastReadAt == 0L) {
            lastReadAt = now
        } else if (now - lastReadAt > readStallTimeoutMs) {
            throw IOException(
                "Peer stalled mid-frame: $buffered buffered of $needed, " +
                    "no data for ${now - lastReadAt}ms (timeout=${readStallTimeoutMs}ms)",
            )
        }
    }

    // ── Shared fill primitives (used by both the coroutine and blocking loops) ──

    private fun logNoData(needed: Int, buffered: Int) {
        noDataCount++
        if (noDataCount % NO_DATA_LOG_INTERVAL == 1L) {
            PlatformLog.d(
                "NioReader",
                "no data #$noDataCount: needed=$needed remaining=$buffered capacity=${buf.capacity()}",
            )
        }
    }

    /**
     * 单次非阻塞读入内部缓冲区，优先就地追加到尾部空闲空间 [limit, capacity)，
     * 避免每次分片到达都触发无条件 compact() 造成二次方自拷贝。
     * Returns bytes read, 0 when no data is pending, -1 on EOF.
     */
    private fun readIntoBuffer(needed: Int): Int {
        if (buf.remaining() == 0) {
            buf.clear()
            buf.limit(0)
        } else {
            val tailSpace = buf.capacity() - buf.limit()
            val deficit = needed - buf.remaining()
            if (buf.position() > 0 && tailSpace < deficit) {
                buf.compact()
                buf.flip()
                compactionCount++
            }
        }
        val savedPos = buf.position()
        val savedLim = buf.limit()
        buf.position(savedLim)
        buf.limit(buf.capacity())
        var n = 0
        try {
            n = channel.read(buf)
        } finally {
            // 即使 channel.read 抛出 IOException，也保证 position/limit 恢复到一致的可读状态
            val newLim = if (n > 0) savedLim + n else savedLim
            buf.position(savedPos)
            buf.limit(newLim)
        }
        return n
    }

    /**
     * Block the calling thread on the selector until data arrives (or the
     * select timeout expires). Returns false when the selector was closed —
     * i.e. [close]/disconnect ran concurrently, which counts as EOF.
     */
    private fun awaitReadable(): Boolean {
        return try {
            if (!selector.isOpen) return false
            selector.select(selectTimeoutMs) // blocks thread until data or timeout
            if (selector.isOpen) selector.selectedKeys().clear()
            true
        } catch (_: ClosedSelectorException) {
            false
        }
    }

    private fun checkMaxReadUnit(needed: Int) {
        if (needed > MAX_READ_UNIT) {
            throw IOException("Read unit too large: $needed > $MAX_READ_UNIT")
        }
    }

    /**
     * Grow the internal buffer if a single read unit exceeds capacity.
     * Shared by [fillOrEof] and [fillOrEofBlocking] so the grow policy lives
     * in one place — previously the same 5-line block was duplicated.
     *
     * [MAX_READ_UNIT] is a hard ceiling: without it a single (possibly hostile)
     * declared frame length allocates a buffer of that exact size, and the buffer
     * was never shrunk afterwards, inflating the reader for the whole session.
     * A legitimate read unit never exceeds [FrameCodec.MAX_PAYLOAD_SIZE] plus
     * the 6-byte header. Callers (FrameCodec) reject oversized frames before
     * this point; this is the backstop when they don't.
     */
    private fun growIfNeeded(needed: Int) {
        checkMaxReadUnit(needed)
        if (needed > buf.capacity()) {
            val newBuf = ByteBuffer.allocate(minOf(needed + GROW_PADDING, MAX_READ_UNIT))
            newBuf.order(ByteOrder.BIG_ENDIAN)
            newBuf.put(buf) // copy remaining unread data
            newBuf.flip()
            buf = newBuf
            reallocationCount++
        }
    }

    /**
     * Release oversized buffers back to the default capacity after a large frame
     * has been consumed, so one big frame doesn't pin memory for the session.
     */
    private fun shrinkIfOversized() {
        if (buf.capacity() > DEFAULT_CAPACITY * SHRINK_THRESHOLD_MULTIPLIER && buf.remaining() == 0) {
            val newBuf = ByteBuffer.allocate(DEFAULT_CAPACITY).apply {
                order(ByteOrder.BIG_ENDIAN)
                flip()
            }
            buf = newBuf
            reallocationCount++
        }
    }

    /**
     * Wakes the selector from another thread (e.g., during disconnect).
     * This unblocks any select() call in fillOrEof().
     */
    fun wakeup() {
        try {
            selector.wakeup()
        } catch (_: Exception) {}
    }

    fun close() {
        try {
            selector.wakeup()
        } catch (_: Exception) {}
        try {
            selectionKey.cancel()
        } catch (_: Exception) {}
        try {
            selector.close()
        } catch (_: Exception) {}
    }

    private var noDataCount = 0L
    private var lastReadAt = 0L

    companion object {
        const val DEFAULT_CAPACITY = 131072 // 128KB — reduced for low-end devices
        private const val GROW_PADDING = 4096
        private const val SHRINK_THRESHOLD_MULTIPLIER = 4
        private const val NO_DATA_LOG_INTERVAL = 100L

        /**
         * Hard ceiling for a single read unit (6-byte header + payload). Frames
         * larger than [FrameCodec.MAX_PAYLOAD_SIZE] are rejected by the codec
         * before reaching the reader; this backstop keeps a buggy or hostile
         * caller from allocating an arbitrarily large buffer via growIfNeeded.
         */
        internal val MAX_READ_UNIT: Int = FrameCodec.HEADER_SIZE + FrameCodec.MAX_PAYLOAD_SIZE
    }
}
