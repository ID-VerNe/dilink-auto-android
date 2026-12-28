package com.dilinkauto.client.service

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #537：Shizuku 未就绪窗口的等待退避时间线（注入时钟 / 事件线，不做真实等待）。
 *
 * 现场（`client.log:33..234`）：19:49:29–19:49:57 连续 7 次 fail-closed 拆会话，重试间隔
 * 1.5–9s 毫无退避；binder 19:50:08 才回来。修复后按 1/2/4/8s 翻倍（单次上限 15s）等它，
 * 总预算 60s，预算耗尽仍 fail-closed。
 */
class ShizukuWaitRetryTest {

    /** 虚拟时钟：sleep 推进 now，记下整条退避时间线。 */
    private class Timeline {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val waitLogs = mutableListOf<Triple<Long, Int, Long>>()
    }

    private fun retry(t: Timeline) = ShizukuWaitRetry(
        clockMs = { t.now },
        sleep = { delayMs ->
            t.sleeps += delayMs
            t.now += delayMs
        },
        onWait = { waitMs, waitNo, waitedMs -> t.waitLogs += Triple(waitMs, waitNo, waitedMs) },
    )

    @Test
    fun `backoff timeline is 1 2 4 8 then capped at 15 seconds`() {
        val t = Timeline()
        val r = retry(t)
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L, 15_000L),
            (0..6).map { r.waitDelayMs(it) },
        )
        assertEquals("大下标也必须封顶在 15s", 15_000L, r.waitDelayMs(100))
    }

    @Test
    fun `binder recovering inside the wait window resumes deploy at the next backoff slot`() = runBlocking {
        // 现场相对时间线（19:49:29 = 0ms）：binder 39s 后才回来 → 注入事件线在 45s 的槽位成功。
        val t = Timeline()
        val attemptTimes = mutableListOf<Long>()
        val result = retry(t).run {
            attemptTimes += t.now
            if (t.now >= 45_000L) ShizukuWaitRetry.Step.SUCCESS else ShizukuWaitRetry.Step.WAIT_AND_RETRY
        }

        assertEquals(
            "尝试时刻必须严格按 1/2/4/8/15s 退避推进",
            listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 30_000L, 45_000L),
            attemptTimes,
        )
        assertEquals(
            "实际等待间隔：1/2/4/8/15/15s",
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L),
            t.sleeps,
        )
        assertEquals(
            ShizukuWaitRetry.Result.Succeeded(attempts = 7, waitedMs = 45_000L, waitCount = 6),
            result,
        )
        assertEquals("等待日志编号从 1 递增", listOf(1, 2, 3, 4, 5, 6), t.waitLogs.map { it.second })
        assertEquals(
            "等待日志必须报告累计等待时长",
            listOf(1_000L, 3_000L, 7_000L, 15_000L, 30_000L, 45_000L),
            t.waitLogs.map { it.third },
        )
    }

    @Test
    fun `binder never returning exhausts the 60s budget and fails closed`() = runBlocking {
        val t = Timeline()
        val result = retry(t).run { ShizukuWaitRetry.Step.WAIT_AND_RETRY }

        assertEquals(
            "7 段等待 1+2+4+8+15+15+15 = 60s，预算耗尽后不再睡第 8 段",
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L, 15_000L),
            t.sleeps,
        )
        assertEquals("总等待恰为 60s 上限", 60_000L, t.now)
        assertEquals(
            "第 8 次尝试仍在 60s 槽位执行；随后预算耗尽 → WaitBudgetExhausted（调用方拆会话）",
            ShizukuWaitRetry.Result.WaitBudgetExhausted(attempts = 8, waitedMs = 60_000L, waitCount = 7),
            result,
        )
    }

    @Test
    fun `permanent failure fails closed immediately without waiting`() = runBlocking {
        val t = Timeline()
        var calls = 0
        val result = retry(t).run {
            calls++
            ShizukuWaitRetry.Step.FAIL_CLOSED
        }

        assertEquals("确定性失败只尝试一次", 1, calls)
        assertTrue("确定性失败不得进入等待", t.sleeps.isEmpty())
        assertEquals(
            ShizukuWaitRetry.Result.FailedClosed(attempts = 1, waitedMs = 0L, waitCount = 0),
            result,
        )
    }

    @Test
    fun `success on first attempt does not wait`() = runBlocking {
        val t = Timeline()
        val result = retry(t).run { ShizukuWaitRetry.Step.SUCCESS }

        assertTrue("首次成功不得等待", t.sleeps.isEmpty())
        assertEquals(ShizukuWaitRetry.Result.Succeeded(attempts = 1, waitedMs = 0L, waitCount = 0), result)
    }

    @Test
    fun `budget is measured with the injected clock so a slow attempt cannot overshoot`() = runBlocking {
        val t = Timeline()
        val result = retry(t).run {
            // 模拟本次尝试本身耗时 59.5s：再等 1s 就会超过 60s 预算 → 直接 FailedClosed，不再睡。
            t.now += 59_500L
            ShizukuWaitRetry.Step.WAIT_AND_RETRY
        }

        assertTrue("预算不足一段等待时不得再睡", t.sleeps.isEmpty())
        assertEquals(
            ShizukuWaitRetry.Result.WaitBudgetExhausted(attempts = 1, waitedMs = 0L, waitCount = 0),
            result,
        )
    }

    @Test
    fun `binder dead maps to wait while still-ready shizuku keeps deterministic fail-closed`() {
        assertEquals(
            "候选 C：binder dead / 未就绪不视为终态，进入等待重试",
            ShizukuWaitRetry.Step.WAIT_AND_RETRY,
            shizukuFailureStep(shizukuReadyNow = false),
        )
        assertEquals(
            "Shizuku 仍可用时的部署失败是确定性失败，必须保持 fail-closed",
            ShizukuWaitRetry.Step.FAIL_CLOSED,
            shizukuFailureStep(shizukuReadyNow = true),
        )
    }
}
