package com.dilinkauto.server.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 实时显示缩放快捷控制纯逻辑与设置抽屉重连变更计数单测。
 */
class LiveDisplayQuickControlTest {

    @Test
    fun `resolveDisplayDpi prefers effectiveVdDpi then startupDpi then fallback`() {
        assertEquals(220, resolveDisplayDpi(effectiveVdDpi = 220, startupDpi = 160))
        assertEquals(180, resolveDisplayDpi(effectiveVdDpi = 0, startupDpi = 180))
        assertEquals(200, resolveDisplayDpi(effectiveVdDpi = 0, startupDpi = 0, fallbackDpi = 200))
        // 非法值被夹紧或回落
        assertEquals(120, resolveDisplayDpi(effectiveVdDpi = 0, startupDpi = 0, fallbackDpi = 80))
        assertEquals(480, resolveDisplayDpi(effectiveVdDpi = 0, startupDpi = 0, fallbackDpi = 600))
    }

    @Test
    fun `stepLiveDpi clamps within safe bounds`() {
        assertEquals(220, stepLiveDpi(currentDpi = 200, delta = LIVE_DISPLAY_DPI_STEP))
        assertEquals(180, stepLiveDpi(currentDpi = 200, delta = -LIVE_DISPLAY_DPI_STEP))
        assertEquals(120, stepLiveDpi(currentDpi = 120, delta = -LIVE_DISPLAY_DPI_STEP))
        assertEquals(320, stepLiveDpi(currentDpi = 310, delta = LIVE_DISPLAY_DPI_STEP, maxSafeDpi = 320))
        assertEquals(480, stepLiveDpi(currentDpi = 470, delta = LIVE_DISPLAY_DPI_STEP, maxSafeDpi = 0))
    }

    @Test
    fun `ReconnectSettingsSnapshot diffCount excludes startupDpi when liveDpiSupported is true`() {
        val baseline = ReconnectSettingsSnapshot(
            devMode = false,
            audioEnabled = true,
            startupDpi = 0,
            startupBitrate = 8_000_000,
            startupFps = 60,
            vdAreaTier = 0,
        )
        val dpiOnlyChanged = baseline.copy(startupDpi = 240)

        // 旧手机不支持实时 DPI 时，仍计入需重连变更
        assertEquals(1, baseline.diffCount(dpiOnlyChanged))
        assertEquals(1, baseline.diffCount(dpiOnlyChanged, liveDpiSupported = false))
        // 新手机支持实时 DPI 时，DPI 变更立即生效，不计入需重连变更
        assertEquals(0, baseline.diffCount(dpiOnlyChanged, liveDpiSupported = true))

        // 其他需重连设置项（如帧率）仍正常计入
        val dpiAndFpsChanged = dpiOnlyChanged.copy(startupFps = 30)
        assertEquals(1, baseline.diffCount(dpiAndFpsChanged, liveDpiSupported = true))
        assertEquals(2, baseline.diffCount(dpiAndFpsChanged, liveDpiSupported = false))
    }
}
