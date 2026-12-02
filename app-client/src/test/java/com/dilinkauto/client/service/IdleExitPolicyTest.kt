package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * issue #306：空闲退出窗口的纯逻辑单测。
 *
 * 语义（2026-12-02 与发起人确认）：
 *  - 自动拉起：固定 2 分钟；
 *  - 手动开始：设置页可配 5 / 10 / 15 分钟，默认 10；
 *  - 配置缺失/损坏必须回落默认值，不能变成「立即退出」或「永不退出」。
 */
class IdleExitPolicyTest {

    @Test
    fun autoStartUsesFixedShortWindow() {
        assertEquals(120_000L, IdleExitPolicy.timeoutMs(manualStart = false, manualTimeoutMin = 5))
        assertEquals(120_000L, IdleExitPolicy.timeoutMs(manualStart = false, manualTimeoutMin = 10))
        assertEquals(120_000L, IdleExitPolicy.timeoutMs(manualStart = false, manualTimeoutMin = 15))
    }

    @Test
    fun manualStartUsesConfiguredWindow() {
        assertEquals(5 * 60_000L, IdleExitPolicy.timeoutMs(manualStart = true, manualTimeoutMin = 5))
        assertEquals(10 * 60_000L, IdleExitPolicy.timeoutMs(manualStart = true, manualTimeoutMin = 10))
        assertEquals(15 * 60_000L, IdleExitPolicy.timeoutMs(manualStart = true, manualTimeoutMin = 15))
    }

    @Test
    fun missingOrBrokenConfigFallsBackToDefault() {
        assertEquals(
            IdleExitPolicy.DEFAULT_MANUAL_TIMEOUT_MIN,
            IdleExitPolicy.sanitizeManualTimeoutMin(0),
        )
        assertEquals(
            IdleExitPolicy.DEFAULT_MANUAL_TIMEOUT_MIN,
            IdleExitPolicy.sanitizeManualTimeoutMin(-1),
        )
        // 0 是最危险的「看起来没配置」值：必须回落 10 分钟，而不是 0 分钟立即退出。
        assertEquals(10 * 60_000L, IdleExitPolicy.timeoutMs(manualStart = true, manualTimeoutMin = 0))
    }

    @Test
    fun manualTimeoutIsClampedToRange() {
        assertEquals(IdleExitPolicy.MIN_MANUAL_TIMEOUT_MIN, IdleExitPolicy.sanitizeManualTimeoutMin(1))
        assertEquals(IdleExitPolicy.MIN_MANUAL_TIMEOUT_MIN, IdleExitPolicy.sanitizeManualTimeoutMin(4))
        assertEquals(IdleExitPolicy.MAX_MANUAL_TIMEOUT_MIN, IdleExitPolicy.sanitizeManualTimeoutMin(16))
        assertEquals(IdleExitPolicy.MAX_MANUAL_TIMEOUT_MIN, IdleExitPolicy.sanitizeManualTimeoutMin(999))
    }
}
