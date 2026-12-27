package com.dilinkauto.protocol

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.IllegalBlockingModeException
import java.nio.channels.IllegalSelectorException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * NIO 非阻塞写工具类。
 *
 * 从 [FrameCodec] 抽离底层 SocketChannel 写入循环与超时控制，
 * 提供标准化的非阻塞 SocketChannel 完全写入支持：
 * - 常规有缓冲空间时直写快路径零额外开销；
 * - 仅在 `channel.write` 返回 0 时懒创建临时 [Selector] 等待 [SelectionKey.OP_WRITE] 就绪，
 *   避免背压期间高频自旋占用 CPU。
 */
object NioWriter {
    /**
     * 写侧「零进展」判死的等待上限。
     *
     * issue #70：原来 5s。这个超时的语义是「链路彻底死了」——一次误判的代价是整条
     * 会话重建（重启引擎 + 重建 VD + 重新部署），远大于多等几秒；而 2.5h 导航日志里
     * 4 次 `Write timed out` 全部落在关键帧突发叠加 WiFi 抖动的窗口上，5s 过于激进。
     * 只要有一次 `write > 0` 就重置 deadline，所以放宽它不会让「真死」的链路永远挂着。
     */
    const val WRITE_TIMEOUT_NS = 10_000_000_000L // 10 秒
    const val WRITE_BACKOFF_NS = 100_000L // 100us — 非可注册测试通道的退避上限
    private const val NANOS_PER_MS = 1_000_000L

    /** 仅用于单测与基准统计零进展等待次数（仅慢路径 `write == 0` 触发，快路径零开销）。 */
    internal val zeroWriteWaitCount = AtomicLong(0L)

    /**
     * Writes all remaining bytes from [buf] to [channel].
     * 连续 [WRITE_TIMEOUT_NS] 没有任何进展（send buffer 满 / 对端不读）才抛 IOException。
     */
    @JvmStatic
    fun writeAll(channel: SocketChannel, buf: ByteBuffer) = writeAll(channel, buf, WRITE_TIMEOUT_NS)

    /**
     * [writeAll] 的可注入 deadline 版本：行为单测用它把 10s 缩到几十毫秒，
     * 从而在不拖慢测试的前提下钉住「有进展就重置、零进展才超时」这条语义。
     */
    @JvmStatic
    fun writeAll(channel: SocketChannel, buf: ByteBuffer, timeoutNs: Long) {
        var deadline = System.nanoTime() + timeoutNs
        var waiter: WriteWaiter? = null
        try {
            while (buf.hasRemaining()) {
                val n = channel.write(buf)
                if (n > 0) {
                    deadline = System.nanoTime() + timeoutNs // 有进展即重置 deadline
                    continue
                }
                waiter = awaitOrTimeout(waiter, channel, deadline, timeoutNs, buf.remaining().toLong())
            }
        } finally {
            waiter?.close()
        }
    }

    /**
     * 使用 gathering write（`SocketChannel.write(ByteBuffer[], offset, length)`）将多个缓冲区的剩余字节
     * 按顺序完整写入 [channel]。
     * 连续 [WRITE_TIMEOUT_NS] 没有任何进展（send buffer 满 / 对端不读）才抛 IOException。
     */
    @JvmStatic
    fun writeAll(channel: SocketChannel, bufs: Array<ByteBuffer>) = writeAll(channel, bufs, WRITE_TIMEOUT_NS)

    /**
     * gathering write 的可注入 deadline 版本：通过活动索引推进已排空的缓冲区，
     * 避免重复扫描或重发已写字节，并保持与单缓冲区版本一致的「有进展就重置、零进展才超时」语义。
     */
    @JvmStatic
    fun writeAll(channel: SocketChannel, bufs: Array<ByteBuffer>, timeoutNs: Long) {
        var index = advanceDrainedBuffers(bufs, 0)
        var deadline = System.nanoTime() + timeoutNs
        var waiter: WriteWaiter? = null
        try {
            while (index < bufs.size) {
                val n = channel.write(bufs, index, bufs.size - index)
                if (n > 0L) {
                    deadline = System.nanoTime() + timeoutNs // 有进展即重置 deadline
                    index = advanceDrainedBuffers(bufs, index)
                    continue
                }
                waiter = awaitOrTimeout(waiter, channel, deadline, timeoutNs, remainingBytes(bufs, index))
            }
        } finally {
            waiter?.close()
        }
    }

    private fun awaitOrTimeout(
        waiter: WriteWaiter?,
        channel: SocketChannel,
        deadline: Long,
        timeoutNs: Long,
        remaining: Long,
    ): WriteWaiter {
        val now = System.nanoTime()
        if (now > deadline) {
            throw writeTimeoutException(remaining, timeoutNs)
        }
        val activeWaiter = waiter ?: WriteWaiter(channel)
        var handedOff = waiter != null
        try {
            activeWaiter.awaitWritable(deadline - now)
            handedOff = true
            return activeWaiter
        } finally {
            if (!handedOff) {
                activeWaiter.close()
            }
        }
    }

    private fun advanceDrainedBuffers(bufs: Array<ByteBuffer>, startIndex: Int): Int {
        var index = startIndex
        while (index < bufs.size && !bufs[index].hasRemaining()) {
            index++
        }
        return index
    }

    private fun remainingBytes(bufs: Array<ByteBuffer>, startIndex: Int): Long {
        var remaining = 0L
        for (i in startIndex until bufs.size) {
            remaining += bufs[i].remaining()
        }
        return remaining
    }

    private fun writeTimeoutException(remaining: Long, timeoutNs: Long): IOException = IOException(
        "Write timed out: $remaining bytes remaining, " +
            "send buffer full for ${timeoutNs / NANOS_PER_MS}ms",
    )

    /**
     * 零进展等待器：仅在首次 `channel.write` 返回 0 时懒创建，
     * 优先注册临时 [Selector] 监听 [SelectionKey.OP_WRITE] 阻塞等待内核可写事件；
     * 对不支持注册的测试替身（如 `ScriptedChannel` / `ScriptedGatheringChannel`）自动降级为有界退避，
     * 且全程不修改通道的 blocking 模式，避免干扰共享通道上的 [NioReader]。
     */
    private class WriteWaiter(
        private val channel: SocketChannel,
    ) : AutoCloseable {
        private var selector: Selector? = null
        private var useFallback = false

        fun awaitWritable(remainingNs: Long) {
            checkOpenAndNotInterrupted()
            zeroWriteWaitCount.incrementAndGet()
            val sel = if (useFallback) null else ensureSelector()
            if (sel == null) {
                parkFallback(remainingNs)
            } else {
                val waitMs = remainingNanosToWaitMs(remainingNs)
                sel.select(waitMs)
                sel.selectedKeys().clear()
                checkOpenAndNotInterrupted()
            }
        }

        private fun ensureSelector(): Selector? {
            if (selector == null) {
                if (channel.isBlocking) {
                    useFallback = true
                } else {
                    openAndRegisterSelector()
                }
            }
            return selector
        }

        private fun openAndRegisterSelector() {
            val opened = Selector.open()
            var registered = false
            try {
                channel.register(opened, SelectionKey.OP_WRITE)
                registered = true
                selector = opened
            } catch (_: IllegalSelectorException) {
                useFallback = true
            } catch (_: ClassCastException) {
                useFallback = true
            } catch (_: IllegalBlockingModeException) {
                useFallback = true
            } finally {
                if (!registered) {
                    closeQuietly(opened)
                }
            }
        }

        private fun remainingNanosToWaitMs(remainingNs: Long): Long {
            val wholeMs = remainingNs / NANOS_PER_MS
            val ceilMs = if (remainingNs % NANOS_PER_MS > 0L) wholeMs + 1L else wholeMs
            return ceilMs.coerceAtLeast(1L)
        }

        private fun parkFallback(remainingNs: Long) {
            val parkNs = minOf(WRITE_BACKOFF_NS, remainingNs).coerceAtLeast(1L)
            LockSupport.parkNanos(parkNs)
            checkOpenAndNotInterrupted()
        }

        private fun checkOpenAndNotInterrupted() {
            if (!channel.isOpen || Thread.currentThread().isInterrupted) {
                throw ClosedChannelException()
            }
        }

        override fun close() {
            val sel = selector ?: return
            selector = null
            closeQuietly(sel)
        }

        private fun closeQuietly(sel: Selector) {
            runCatching { sel.close() }
        }
    }
}
