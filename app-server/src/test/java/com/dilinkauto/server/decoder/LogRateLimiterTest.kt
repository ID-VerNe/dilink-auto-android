package com.dilinkauto.server.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 诊断日志时间窗口限流器（issue #535）。
 *
 * 钉住四件事：
 *  1. 同一条件首条立即放行，窗口内（< 1s）只吞不打；
 *  2. 到达窗口边界（≥ 1s）再放行时，行里带得上自上次放行以来被吞掉的条数；
 *  3. 不同条件互不影响（四类微重同步丢弃各算各的窗口）；
 *  4. `reset()`（会话边界）与时钟回退不会把条件永久卡死。
 */
class LogRateLimiterTest {

    private var nowMs = 0L

    private fun limiter(windowMs: Long = LogRateLimiter.DEFAULT_WINDOW_MS): LogRateLimiter =
        LogRateLimiter(windowMs = windowMs, clock = { nowMs })

    @Test
    fun `首条立即放行_窗口内只吞不打_到窗口边界带被吞条数放行`() {
        val limiter = limiter()

        val first = limiter.onEvent("resyncRecv")
        assertTrue("首条必须立即放行，否则现场看不到第一次断链", first.shouldLog)
        assertEquals("首条没有可吞的旧事件", 0L, first.suppressed)

        repeat(3) {
            val swallowed = limiter.onEvent("resyncRecv")
            assertFalse("1s 窗口内不得重复放行", swallowed.shouldLog)
        }
        nowMs = 999L
        assertFalse("差 1ms 仍在窗口内", limiter.onEvent("resyncRecv").shouldLog)

        nowMs = 1_000L
        val boundary = limiter.onEvent("resyncRecv")
        assertTrue("到达 1s 边界必须放行（跨秒到达的丢弃要各自留痕）", boundary.shouldLog)
        assertEquals("放行行必须带上窗口内被吞的 4 条（#2..#5）", 4L, boundary.suppressed)
    }

    @Test
    fun `同窗口内被吞条数逐次累加且放行后重新计数`() {
        val limiter = limiter()
        assertTrue(limiter.onEvent("queueFullP").shouldLog)
        repeat(2) { assertFalse(limiter.onEvent("queueFullP").shouldLog) }

        nowMs = 1_000L
        val second = limiter.onEvent("queueFullP")
        assertTrue(second.shouldLog)
        assertEquals(2L, second.suppressed)

        // 放行后窗口从这次放行时刻重新起算。
        assertFalse(limiter.onEvent("queueFullP").shouldLog)
        nowMs = 1_999L
        assertFalse(limiter.onEvent("queueFullP").shouldLog)
        nowMs = 2_000L
        val third = limiter.onEvent("queueFullP")
        assertTrue(third.shouldLog)
        assertEquals("上一次放行后又被吞了 2 条", 2L, third.suppressed)
    }

    @Test
    fun `不同条件各自独立限流`() {
        val limiter = limiter()
        val keys = listOf("feedSkip", "resyncRecv", "queueEvict", "queueFullP")
        for (key in keys) {
            val decision = limiter.onEvent(key)
            assertTrue("条件 $key 的首条应立即放行", decision.shouldLog)
        }
        for (key in keys) {
            assertFalse("条件 $key 在自己的窗口内应被吞", limiter.onEvent(key).shouldLog)
        }

        // 错开各条件的首条日志时刻，验证窗口互不干扰、被吞计数不串账。
        limiter.reset()
        nowMs = 1_000L
        assertTrue(limiter.onEvent("resyncRecv").shouldLog)
        nowMs = 1_200L
        assertTrue(limiter.onEvent("queueFullP").shouldLog)
        nowMs = 1_500L
        assertFalse("queueFullP 在 1200 放行不代表 resyncRecv 也到窗口", limiter.onEvent("resyncRecv").shouldLog)
        nowMs = 2_000L
        val resumed = limiter.onEvent("resyncRecv")
        assertTrue(resumed.shouldLog)
        assertEquals("其他条件的放行/被吞不得串进 resyncRecv 的计数", 1L, resumed.suppressed)
        nowMs = 2_100L
        assertFalse("queueFullP 的窗口到 2200 才结束", limiter.onEvent("queueFullP").shouldLog)
    }

    @Test
    fun `reset 后重新从首条起算`() {
        val limiter = limiter()
        assertTrue(limiter.onEvent("queueEvict").shouldLog)
        repeat(2) { limiter.onEvent("queueEvict") }
        limiter.reset()

        val afterReset = limiter.onEvent("queueEvict")
        assertTrue("会话边界后首条应立即放行", afterReset.shouldLog)
        assertEquals("reset 清掉上一个会话累计的被吞计数", 0L, afterReset.suppressed)
    }

    @Test
    fun `时钟回退时当作新窗口避免永久静默`() {
        val limiter = limiter()
        nowMs = 10_000L
        assertTrue(limiter.onEvent("queueFullP").shouldLog)
        nowMs = 5_000L
        val backward = limiter.onEvent("queueFullP")
        assertTrue("时钟回退不能让限流器永久拒绝放行", backward.shouldLog)
    }

    @Test
    fun `自定义窗口生效`() {
        val limiter = limiter(windowMs = 500L)
        assertTrue(limiter.onEvent("feedSkip").shouldLog)
        nowMs = 499L
        assertFalse(limiter.onEvent("feedSkip").shouldLog)
        nowMs = 500L
        val logged = limiter.onEvent("feedSkip")
        assertTrue(logged.shouldLog)
        assertEquals(1L, logged.suppressed)
    }
}
