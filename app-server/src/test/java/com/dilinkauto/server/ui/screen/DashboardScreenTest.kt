package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import com.dilinkauto.protocol.VdAreaTier
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分屏仪表盘路由回落、导航卡片主文案拼接与设置抽屉待生效变更计数的纯函数单测。
 */
class DashboardScreenTest {

    @Test
    fun `resolveEffectiveScreen keeps dashboard in landscape and falls back to APP in portrait`() {
        assertEquals(Screen.DASHBOARD, resolveEffectiveScreen(Screen.DASHBOARD, isLandscape = true))
        assertEquals(Screen.APP, resolveEffectiveScreen(Screen.DASHBOARD, isLandscape = false))
        assertEquals(Screen.HOME, resolveEffectiveScreen(Screen.HOME, isLandscape = false))
        assertEquals(Screen.APP, resolveEffectiveScreen(Screen.APP, isLandscape = true))
    }

    @Test
    fun `buildNavigationPrimaryLine formats distance, road, and fallback cleanly`() {
        val full = NavigationState(
            isActive = true,
            maneuver = NavigationManeuver.TURN_RIGHT,
            distanceText = "350m",
            roadName = "Zhongshan Rd",
            etaText = "10 min",
            sourcePackage = "com.autonavi.minimap",
            timestampMs = 1L,
        )
        assertEquals("350m · Zhongshan Rd", buildNavigationPrimaryLine(full))

        val distanceOnly = full.copy(roadName = "")
        assertEquals("350m", buildNavigationPrimaryLine(distanceOnly))

        val roadOnly = full.copy(distanceText = "")
        assertEquals("Zhongshan Rd", buildNavigationPrimaryLine(roadOnly))

        val empty = full.copy(distanceText = "", roadName = "")
        assertEquals("", buildNavigationPrimaryLine(empty))
    }

    @Test
    fun `ReconnectSettingsSnapshot diffCount counts only changed reconnect-scoped fields`() {
        val base = ReconnectSettingsSnapshot(
            devMode = false,
            audioEnabled = true,
            startupDpi = 160,
            startupBitrate = 4_000_000,
            startupFps = 24,
            vdAreaTier = VdAreaTier.AUTO,
        )
        assertEquals(0, base.diffCount(base))

        val oneChanged = base.copy(startupFps = 30)
        assertEquals(1, base.diffCount(oneChanged))

        val threeChanged = base.copy(
            audioEnabled = false,
            startupDpi = 180,
            vdAreaTier = VdAreaTier.COMPAT_2560,
        )
        assertEquals(3, base.diffCount(threeChanged))
    }
}
