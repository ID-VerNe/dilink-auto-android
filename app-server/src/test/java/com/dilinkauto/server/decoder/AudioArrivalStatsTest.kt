package com.dilinkauto.server.decoder

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 钉住 issue #536 候选 A 的到达间距统计（`AudioArrivalStats`，纯 JVM 可测）。
 *
 * 设计目标只有两条：**有界**（固定 6 桶直方图，长会话不涨内存/不刷日志）与**可判读**
 * （b0 = 同簇成批到达、b4/b5 = 簇间空档；窗口 2.5 s 取走即清零，字段可跨窗口直接相加）。
 * 期望值一律写字面量（桶上界 `<5 / 5–14 / 15–29 / 30–59 / 60–149 / ≥150 ms`）。
 */
class AudioArrivalStatsTest {

    private fun ms(n: Long): Long = n * 1_000_000L

    private fun assertBuckets(
        expected: List<Long>,
        window: AudioArrivalWindow,
    ) {
        assertEquals(expected, window.buckets)
    }

    @Test
    fun `gap buckets follow the 5 15 30 60 150 ms boundaries`() {
        val stats = AudioArrivalStats()
        val gaps = listOf(4L, 5L, 14L, 15L, 29L, 30L, 59L, 60L, 149L, 150L, 5000L)
        var t = 1_000_000_000L
        stats.onFrame(t)
        for (gap in gaps) {
            t += ms(gap)
            stats.onFrame(t)
        }
        val window = stats.consumeWindow()
        assertEquals(12, window.frames) // 首帧 + 11 个间隔
        assertEquals(5000, window.maxGapMs)
        // 4→b0；5,14→b1；15,29→b2；30,59→b3；60,149→b4；150,5000→b5
        assertBuckets(listOf(1L, 2L, 2L, 2L, 2L, 2L), window)
        assertEquals(window.frames - 1L, window.buckets.sum())
    }

    @Test
    fun `nanosecond remainder truncates down to whole milliseconds`() {
        val stats = AudioArrivalStats()
        stats.onFrame(0L)
        stats.onFrame(4_999_999L) // 4 ms → b0
        stats.onFrame(4_999_999L + 5_000_000L) // 恰好 5 ms → b1
        stats.onFrame(4_999_999L + 5_000_000L + 149_999_999L) // 149 ms → b4
        val window = stats.consumeWindow()
        assertBuckets(listOf(1L, 1L, 0L, 0L, 1L, 0L), window)
        assertEquals(149, window.maxGapMs)
    }

    @Test
    fun `first frame of a session has no gap to record`() {
        val stats = AudioArrivalStats()
        stats.onFrame(777L)
        val window = stats.consumeWindow()
        assertEquals(1, window.frames)
        assertEquals(0, window.maxGapMs)
        assertBuckets(listOf(0L, 0L, 0L, 0L, 0L, 0L), window)
    }

    @Test
    fun `consume clears the window but keeps the previous arrival for the next window`() {
        val stats = AudioArrivalStats()
        stats.onFrame(0L)
        stats.onFrame(ms(10)) // b1
        stats.onFrame(ms(20)) // b1
        val first = stats.consumeWindow()
        assertEquals(3, first.frames)
        assertEquals(10, first.maxGapMs)
        assertBuckets(listOf(0L, 2L, 0L, 0L, 0L, 0L), first)

        // 取走即清零：同一时刻再取是空窗口
        val empty = stats.consumeWindow()
        assertEquals(0, empty.frames)
        assertEquals(0, empty.maxGapMs)
        assertBuckets(listOf(0L, 0L, 0L, 0L, 0L, 0L), empty)

        // 跨窗口的首帧仍与上一窗口的最后一帧（t=20ms）比间隔：20 → 320ms = 300ms → b5
        stats.onFrame(ms(320))
        val second = stats.consumeWindow()
        assertEquals(1, second.frames)
        assertEquals(300, second.maxGapMs)
        assertBuckets(listOf(0L, 0L, 0L, 0L, 0L, 1L), second)
    }

    @Test
    fun `reset forgets both the window and the previous arrival`() {
        val stats = AudioArrivalStats()
        stats.onFrame(0L)
        stats.onFrame(ms(500))
        stats.reset()
        stats.onFrame(ms(10_000))
        val window = stats.consumeWindow()
        assertEquals(1, window.frames)
        assertEquals(0, window.maxGapMs)
        assertBuckets(listOf(0L, 0L, 0L, 0L, 0L, 0L), window)
    }

    @Test
    fun `non monotonic clock gaps are clamped to zero instead of underflowing`() {
        val stats = AudioArrivalStats()
        stats.onFrame(ms(100))
        stats.onFrame(ms(90)) // 倒退 10 ms（理论不会出现，兜底按 0 计）
        val window = stats.consumeWindow()
        assertBuckets(listOf(1L, 0L, 0L, 0L, 0L, 0L), window)
        assertEquals(0, window.maxGapMs)
    }

    @Test
    fun `burst cluster then silence maps to b0 and b4 b5`() {
        val stats = AudioArrivalStats()
        // 10 帧同时到齐（同一毫秒）→ 9 个零间隔全落 b0
        for (i in 0 until 10) stats.onFrame(ms(0) + i)
        stats.onFrame(ms(120)) // 与上一帧（约 0ms）间隔 ≈120ms → b4
        stats.onFrame(ms(320)) // 间隔 200ms → b5
        val window = stats.consumeWindow()
        assertEquals(12, window.frames)
        assertEquals(200, window.maxGapMs)
        assertBuckets(listOf(9L, 0L, 0L, 0L, 1L, 1L), window)
        // 判读：b0 占 9/11 说明到达成簇；b4+b5 说明簇间有 120/200 ms 空档
        assertEquals(11L, window.buckets.sum())
    }

    @Test
    fun `audio arrival line is a fixed single line contract`() {
        val line = audioArrivalLine(
            AudioArrivalWindow(
                frames = 47,
                maxGapMs = 312,
                buckets = listOf(3L, 5L, 20L, 8L, 9L, 2L),
            ),
        )
        assertEquals(
            "AudioArrival rx frames=47 maxGapMs=312 b0=3 b1=5 b2=20 b3=8 b4=9 b5=2",
            line,
        )
        assertEquals(
            "AudioArrival rx frames=0 maxGapMs=0 b0=0 b1=0 b2=0 b3=0 b4=0 b5=0",
            audioArrivalLine(AudioArrivalWindow(0, 0, List(AudioArrivalStats.BUCKET_COUNT) { 0L })),
        )
    }

    @Test
    fun `line formatter tolerates a short bucket list without throwing`() {
        val line = audioArrivalLine(AudioArrivalWindow(frames = 2, maxGapMs = 7, buckets = listOf(1L)))
        assertEquals("AudioArrival rx frames=2 maxGapMs=7 b0=1 b1=0 b2=0 b3=0 b4=0 b5=0", line)
    }
}
