package com.dilinkauto.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit

/**
 * 验证 `NioReader` 默认 500 ms 选择器超时相对 16 ms（60 fps 帧间隔）在空闲连接下的唤醒次数降幅，
 * 并确认有字节到达时 `Selector.select` 立即唤醒，无额外延迟。
 */
class NioReaderIdleWakeupTest {

    private class ChannelPair(val ch: SocketChannel, val peer: Socket) : AutoCloseable {
        override fun close() {
            runCatching { ch.close() }
            runCatching { peer.close() }
        }
    }

    private fun openIdleLoopbackPair(): ChannelPair {
        ServerSocket(0).use { server ->
            val ch = SocketChannel.open(InetSocketAddress("127.0.0.1", server.localPort))
            val peer = server.accept()
            ch.configureBlocking(false)
            return ChannelPair(ch, peer)
        }
    }

    private fun readNoDataCount(reader: NioReader): Long {
        val field = NioReader::class.java.getDeclaredField("noDataCount")
        field.isAccessible = true
        return field.getLong(reader)
    }

    private suspend fun measureIdleWakeups(selectTimeoutMs: Long?): Long {
        openIdleLoopbackPair().use { pair ->
            val reader = if (selectTimeoutMs != null) {
                NioReader(pair.ch, LIFECYCLE_BUF_CAPACITY, selectTimeoutMs)
            } else {
                NioReader(pair.ch, LIFECYCLE_BUF_CAPACITY)
            }
            try {
                val job = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                    runCatching { reader.readByte() }
                }
                delay(IDLE_WINDOW_MS)
                val wakeups = readNoDataCount(reader)
                reader.close()
                job.cancelAndJoin()
                return wakeups
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun `default 500ms selector timeout reduces idle wakeups by at least 20x vs 16ms`() = runBlocking {
        val baselineWakeups = measureIdleWakeups(selectTimeoutMs = BASELINE_16MS_TIMEOUT)
        val defaultWakeups = measureIdleWakeups(selectTimeoutMs = null)

        val ratio = baselineWakeups.toDouble() / defaultWakeups.coerceAtLeast(1L).toDouble()
        println(
            "[NioReaderIdleWakeup] window=${IDLE_WINDOW_MS}ms baseline(16ms)=$baselineWakeups " +
                "default(500ms)=$defaultWakeups reduction=${String.format(java.util.Locale.US, "%.1fx", ratio)}",
        )

        assertTrue(
            "16ms 基线在 ${IDLE_WINDOW_MS}ms 空闲窗口内应产生至少 40 次唤醒，实际=$baselineWakeups",
            baselineWakeups >= MIN_BASELINE_WAKEUPS,
        )
        assertTrue(
            "默认 500ms 超时在 ${IDLE_WINDOW_MS}ms 空闲窗口内应至多 4 次唤醒，实际=$defaultWakeups",
            defaultWakeups <= MAX_DEFAULT_WAKEUPS,
        )
        assertTrue(
            "默认 500ms 超时相对 16ms 基线应降低至少 20 倍唤醒，实际=${ratio}x (base=$baselineWakeups, def=$defaultWakeups)",
            ratio >= MIN_REDUCTION_RATIO,
        )
    }

    @Test
    fun `default 500ms selector timeout still wakes immediately when data arrives`() {
        openIdleLoopbackPair().use { pair ->
            val reader = NioReader(pair.ch, LIFECYCLE_BUF_CAPACITY)
            try {
                var received: Byte = 0
                val t = Thread {
                    received = reader.readByteBlocking()
                }.apply {
                    isDaemon = true
                    start()
                }
                Thread.sleep(ARRIVAL_PRE_WAIT_MS)
                val sentAtNs = System.nanoTime()
                pair.peer.getOutputStream().write(TEST_BYTE.toInt())
                pair.peer.getOutputStream().flush()
                t.join(JOIN_TIMEOUT_MS)
                val wakeupMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentAtNs)

                assertEquals(TEST_BYTE, received)
                assertTrue(
                    "有字节到达时应立即唤醒 (<${MAX_DATA_WAKEUP_MS}ms)，实际=${wakeupMs}ms",
                    wakeupMs < MAX_DATA_WAKEUP_MS,
                )
            } finally {
                reader.close()
            }
        }
    }

    companion object {
        private const val LIFECYCLE_BUF_CAPACITY = 4096
        private const val IDLE_WINDOW_MS = 1_100L
        private const val BASELINE_16MS_TIMEOUT = 16L
        private const val MIN_BASELINE_WAKEUPS = 40L
        private const val MAX_DEFAULT_WAKEUPS = 4L
        private const val MIN_REDUCTION_RATIO = 20.0
        private const val ARRIVAL_PRE_WAIT_MS = 40L
        private const val TEST_BYTE: Byte = 0x5A
        private const val JOIN_TIMEOUT_MS = 1_000L
        private const val MAX_DATA_WAKEUP_MS = 100L
    }
}
