package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import com.dilinkauto.protocol.VdAreaTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分屏仪表盘路由回落、伴随栏宽度预算、镜像等比缩放、导航卡片主文案拼接与设置抽屉会话基线的纯函数单测。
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
    fun `computeDashboardCompanionWidthDp enforces 192dp floor and 240dp ceiling`() {
        // 1280x800@2.4dpi 扣掉 75.8dp 导航栏后内容区 457.5dp：38% 为 173.85dp，必须夹紧到 192dp 保底
        val diLinkCompanion = computeDashboardCompanionWidthDp(457.5f)
        assertEquals(192f, diLinkCompanion, 0.01f)

        // 中等宽度（560dp）：38% 为 212.8dp，落在 [192, 240] 区间内
        assertEquals(212.8f, computeDashboardCompanionWidthDp(560f), 0.01f)

        // 宽屏（640dp / 800dp）：上限夹紧到 240dp
        assertEquals(240f, computeDashboardCompanionWidthDp(640f), 0.01f)
        assertEquals(240f, computeDashboardCompanionWidthDp(800f), 0.01f)

        // 192dp 伴随栏扣掉 2*8dp 外边距与 2*10dp 卡片内边距 = 156dp，容纳 3x48dp=144dp 媒体键无溢出
        val innerCardWidth = diLinkCompanion -
            (DASHBOARD_COMPANION_HORIZONTAL_PADDING_DP * 2) -
            (DASHBOARD_CARD_PADDING_DP * 2)
        assertTrue("伴随栏卡片内宽($innerCardWidth)必须 >= 144dp 以容纳三枚 48dp 媒体键", innerCardWidth >= 144f)

        // 2x2 快捷磁贴每格宽 >= 74dp（远高于 48dp 触控下限）
        val tileWidth = computeDashboardShortcutTileWidthDp(diLinkCompanion)
        assertEquals(74f, tileWidth, 0.01f)
        assertTrue("2x2 快捷磁贴宽度($tileWidth)必须 >= 48dp", tileWidth >= 48f)
    }

    @Test
    fun `computeFittedMirrorSize preserves native video aspect ratio with letterboxing`() {
        // 分屏场景：1098x800 (1.3725:1) 视频放进 637x800 较窄窗格 -> 宽受限，高按比例缩到 464px（上下黑边）
        val (fitW, fitH) = computeFittedMirrorSize(
            containerWidth = 637,
            containerHeight = 800,
            vdWidth = 1098,
            vdHeight = 800,
        )
        assertEquals(637, fitW)
        assertEquals(464, fitH)
        assertEquals(1098.0 / 800.0, fitW.toDouble() / fitH.toDouble(), 0.01)

        // 全屏场景：1098x800 视频放进 1098x800 窗格 -> 完全贴合
        assertEquals(1098 to 800, computeFittedMirrorSize(1098, 800, 1098, 800))

        // 高受限场景：16:9 视频放进超宽窗格 -> 高贴满，左右黑边
        assertEquals(711 to 400, computeFittedMirrorSize(1200, 400, 1600, 900))

        // 边界防护：非正容器返回 0x0，未知视频尺寸退回铺满容器
        assertEquals(0 to 0, computeFittedMirrorSize(0, 800, 1098, 800))
        assertEquals(637 to 800, computeFittedMirrorSize(637, 800, 0, 0))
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

    @Test
    fun `SettingsDrawerState preserves sessionBaseline across drawer close and reopen until disconnect`() {
        val drawerState = SettingsDrawerState()
        val initial = ReconnectSettingsSnapshot(
            devMode = false,
            audioEnabled = true,
            startupDpi = 160,
            startupBitrate = 4_000_000,
            startupFps = 24,
            vdAreaTier = VdAreaTier.AUTO,
        )
        var current = initial

        // 进入已连接态时捕获一次会话基线
        drawerState.syncSessionBaseline(isConnected = true) { current }
        assertEquals(initial, drawerState.sessionBaseline)

        // 打开抽屉修改设置，再关闭并重新打开抽屉：基线保持不变，仍能检测到 1 项待重连变更
        drawerState.visible = true
        current = initial.copy(startupFps = 30)
        drawerState.visible = false
        drawerState.syncSessionBaseline(isConnected = true) { current }
        drawerState.visible = true
        drawerState.syncSessionBaseline(isConnected = true) { current }
        assertEquals(initial, drawerState.sessionBaseline)
        assertEquals(1, drawerState.sessionBaseline!!.diffCount(current))

        // 撤销修改恢复原值后 diffCount 回到 0
        current = initial
        assertEquals(0, drawerState.sessionBaseline!!.diffCount(current))

        // 断开或应用并重连离开已连接态时清空基线，下次重连以新值为基线从 0 开始计数
        current = initial.copy(startupFps = 30)
        drawerState.syncSessionBaseline(isConnected = false) { current }
        assertNull(drawerState.sessionBaseline)

        drawerState.syncSessionBaseline(isConnected = true) { current }
        assertEquals(current, drawerState.sessionBaseline)
        assertEquals(0, drawerState.sessionBaseline!!.diffCount(current))
    }
}
