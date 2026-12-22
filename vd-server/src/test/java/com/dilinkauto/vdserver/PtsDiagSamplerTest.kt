package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #370（#244 第 6 项）：帧级 PTS 单调性检查与窗口帧率统计的纯函数契约。
 *
 * 被测对象不碰 EGL/Android：[PtsMonotonic.analyze] 只看 PTS 序列，[PtsWindowFps.fps]
 * 只看帧数与窗口时长；环形缓冲的「超限覆盖最旧」由 [PtsDiagSampler] 自己保证。
 * 诊断开关关闭时 [GlPipeline] 持有 `null` 采样器，不调用任何记录方法（见构造默认值）。
 */
class PtsDiagSamplerTest {

    @Test
    fun `monotonic increasing series reports zero backtracks`() {
        val report = PtsMonotonic.analyze(listOf(0L, 1_000L, 2_000L, 3_000L))
        assertEquals(4, report.points)
        assertEquals(0, report.backtracks)
        assertTrue(report.monotonic)
        assertEquals(0L, report.firstPtsNanos)
        assertEquals(3_000L, report.lastPtsNanos)
        assertEquals(0L, report.maxBacktrackNanos)
    }

    @Test
    fun `equal timestamps are not a backtrack`() {
        val report = PtsMonotonic.analyze(listOf(5L, 5L, 5L))
        assertEquals(0, report.backtracks)
        assertTrue(report.monotonic)
        assertEquals(0L, report.maxBacktrackNanos)
    }

    @Test
    fun `series with a backtrack reports count and largest drop`() {
        // 300 → 200 倒退 100ns；其余相邻递增。
        val report = PtsMonotonic.analyze(listOf(100L, 300L, 200L, 400L))
        assertEquals(1, report.backtracks)
        assertFalse(report.monotonic)
        assertEquals(100L, report.maxBacktrackNanos)
        assertEquals(100L, report.firstPtsNanos)
        assertEquals(400L, report.lastPtsNanos)
    }

    @Test
    fun `window fps is frames over window milliseconds`() {
        assertEquals(20.0, PtsWindowFps.fps(20, 1_000), 0.000001)
        // 静止保活口径：500ms 一帧 → 2fps。
        assertEquals(2.0, PtsWindowFps.fps(10, 5_000), 0.000001)
        assertEquals(0.0, PtsWindowFps.fps(0, 5_000), 0.000001)
    }

    @Test
    fun `ring buffer evicts oldest entries beyond capacity`() {
        val sampler = PtsDiagSampler(capacity = 4)
        listOf(1L, 2L, 3L, 4L, 5L, 6L).forEach(sampler::recordPresentation)
        assertEquals(listOf(3L, 4L, 5L, 6L), sampler.presentationSnapshot())
    }

    @Test
    fun `encoder buffer microseconds are stored as nanoseconds`() {
        val sampler = PtsDiagSampler(capacity = 4)
        sampler.recordEncoderBuffer(1_000L) // 1000 µs = 1_000_000 ns
        assertEquals(listOf(1_000_000L), sampler.encoderBufferSnapshot())
    }
}
