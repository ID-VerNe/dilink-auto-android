package com.dilinkauto.server.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 主页紧凑工具栏、精简媒体播放栏与置顶角标的回归测试。
 *
 * 沿用本模块 [AcChipSourceContractTest] / [CarLaunchScreenScrollTest] 的纯 JVM 测试范式：
 *  1. 校验 533x333dp 比亚迪 DiLink 横屏视口下的纵向空间预算（媒体播放时 AppGrid >= 225dp）；
 *  2. 校验单行曲目摘要拼接边界条件；
 *  3. 源码契约断言：确保常驻管理提示与底部搜索框已移除、置顶角标与媒体栏折叠开关就位、
 *     长按菜单 / 卸载确认弹窗 / 失败提示吐司未被破坏。
 */
class HomeScreenLayoutTest {

    private val homeSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
    private val nowPlayingSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/NowPlayingBar.kt")
    private val carShellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")

    @Test
    fun `533x333dp landscape display leaves at least 225dp for AppGrid while media plays`() {
        val gridHeightWithMedia = HomeLayoutBudget.availableGridHeightDp(
            viewportHeightDp = 333,
            showUtilityHeader = true,
            showExpandedMediaBar = true,
        )
        assertEquals(233, gridHeightWithMedia)
        assertTrue("媒体播放时 AppGrid 高度必须 >= 225dp，实测 $gridHeightWithMedia", gridHeightWithMedia >= 225)
    }

    @Test
    fun `collapsing NowPlayingBar reclaims its 52dp height for AppGrid`() {
        val expanded = HomeLayoutBudget.availableGridHeightDp(333, showUtilityHeader = true, showExpandedMediaBar = true)
        val collapsed = HomeLayoutBudget.availableGridHeightDp(333, showUtilityHeader = true, showExpandedMediaBar = false)
        assertEquals(HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP, collapsed - expanded)
        assertEquals(285, collapsed)
    }

    @Test
    fun `formatCompactTrackSummary handles title artist and blank inputs`() {
        assertEquals("Midnight Drive · Neon Horizon", formatCompactTrackSummary("Midnight Drive", "Neon Horizon"))
        assertEquals("Midnight Drive", formatCompactTrackSummary("  Midnight Drive  ", "   "))
        assertEquals("Neon Horizon", formatCompactTrackSummary("", "Neon Horizon"))
        assertEquals("", formatCompactTrackSummary("   ", ""))
    }

    @Test
    fun `HomeScreen consolidates top utility header and removes permanent bottom chrome`() {
        assertTrue("主页应渲染单行 HomeUtilityHeader", homeSrc.contains("HomeUtilityHeader("))
        assertFalse("旧双行 PhoneScreenControl 卡片必须已替换", homeSrc.contains("fun PhoneScreenControl("))
        assertFalse("常驻 app_manage_hint 文本行必须已移除", homeSrc.contains("R.string.app_manage_hint"))
        assertFalse("底部常驻 OutlinedTextField 搜索框必须已移除", homeSrc.contains("OutlinedTextField("))
        assertEquals(8, HomeLayoutBudget.GRID_TOP_PADDING_DP)
        assertEquals(48, HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP)
        assertEquals(48, HomeLayoutBudget.MIN_TOUCH_TARGET_DP)
        assertTrue(
            "HomeUtilityHeader 应使用 heightIn(min = 48.dp) 防止裁切",
            homeSrc.contains(".heightIn(min = HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP.dp)"),
        )
        assertTrue("HomeUtilityHeader 展开搜索应使用紧凑 BasicTextField", homeSrc.contains("BasicTextField("))
        assertFalse(
            "HomeUtilityHeader 不得继续使用 56dp Material 3 TextField",
            Regex("""\bTextField\(""").containsMatchIn(homeSrc),
        )
    }

    @Test
    fun `AppTile renders visible amber pin badge when pinned and preserves long-press actions`() {
        val appTileBody = homeSrc.substringAfter("fun AppTile(")
        assertTrue("AppTile 图标区域在 data.isPinned 为真时必须绘制图钉角标", appTileBody.contains("if (data.isPinned)"))
        assertTrue("置顶角标必须使用 Icons.Default.PushPin", appTileBody.contains("Icons.Default.PushPin"))
        assertTrue(
            "置顶角标必须使用主题 MaterialTheme.carColors.pinned",
            appTileBody.contains("tint = MaterialTheme.carColors.pinned"),
        )
        assertTrue("长按 DropdownMenu 必须保留", appTileBody.contains("DropdownMenu("))
        assertTrue("破坏性卸载确认 AlertDialog 必须保留", homeSrc.contains("AlertDialog("))
    }

    @Test
    fun `NowPlayingBar is 52dp with 48dp controls and collapse toggle`() {
        assertEquals(52, HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP)
        assertTrue("NowPlayingBar 必须包含收起按钮", nowPlayingSrc.contains("Icons.Default.KeyboardArrowDown"))
        assertTrue("收起态胶囊必须包含展开按钮", nowPlayingSrc.contains("Icons.Default.KeyboardArrowUp"))
        assertTrue("NowPlayingBar 必须使用单行摘要格式化函数", nowPlayingSrc.contains("formatCompactTrackSummary("))
        assertFalse("旧 56dp 播放按钮必须收敛为 48dp", nowPlayingSrc.contains("Modifier.size(56.dp)"))
    }

    @Test
    fun `CarShell preserves phoneScreenToggleFailed toast handling`() {
        assertTrue(
            "CarShell 必须继续监听 phoneScreenToggleFailed 并弹出失败提示",
            carShellSrc.contains("service.phoneScreenToggleFailed.collect"),
        )
    }

    @Test
    fun `utility header compact media bar and AC button adopt adaptiveMinHeight`() {
        val headerBody = homeSrc.substringAfter("private fun HomeUtilityHeader(")
            .substringBefore("data class AppTileData(")
        assertTrue(
            "HomeUtilityHeader 必须使用 adaptiveMinHeight 替代固定高度",
            headerBody.contains(".adaptiveMinHeight(HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP.dp)"),
        )
        assertFalse(
            "HomeUtilityHeader 的 LabeledSwitchRow 不得锁死 titleMaxLines = 1",
            headerBody.contains("titleMaxLines = 1"),
        )

        val compactBar = nowPlayingSrc.substringAfter("if (!showProgress) {")
            .substringBefore("Spacer(Modifier.width(8.dp))")
        assertTrue(
            "精简 NowPlayingBar 必须使用 adaptiveMinHeight 替代固定高度",
            compactBar.contains(".adaptiveMinHeight(HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP.dp)"),
        )
        assertTrue(
            "精简 NowPlayingBar 曲目摘要须允许最多 2 行",
            compactBar.contains("maxLines = 2"),
        )

        val acSheetSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/AcControlSheet.kt")
        val actionButton = acSheetSrc.substringAfter("private fun AcActionButton(")
        assertTrue(
            "AcActionButton 必须使用 adaptiveMinHeight 替代固定高度",
            actionButton.contains(".adaptiveMinHeight(AcControlLayout.ACTION_BUTTON_HEIGHT_DP.dp)"),
        )
        assertTrue(
            "AcActionButton 文本必须锁定单行并带省略号，防止 533dp 横屏双列下多语言胶囊折行撑高",
            actionButton.contains("maxLines = 1") &&
                actionButton.contains("overflow = TextOverflow.Ellipsis"),
        )
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
