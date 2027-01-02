package com.dilinkauto.desktop.ui

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG 2.2 SC 4.1.3 实时区域语义回归测试（app-desktop 5 处动态状态与错误区域）。
 */
class LiveRegionSemanticsTest {

    @Test
    fun `DesktopWindow keeps SwingPanel free of liveRegion while MirrorStateViews covers loading and recovery cards`() {
        val windowSrc = RepoSourceLoader.readText(
            "app-desktop/src/main/java/com/dilinkauto/desktop/ui/DesktopWindow.kt",
        )
        val swingPanelBlock = windowSrc.substringAfter("SwingPanel(").substringBefore(")")
        assertFalse("SwingPanel 视频容器不得附加 liveRegion", swingPanelBlock.contains("liveRegion"))

        val viewsSrc = RepoSourceLoader.readText(
            "app-desktop/src/main/java/com/dilinkauto/desktop/ui/MirrorStateViews.kt",
        )
        val loadingView = viewsSrc.substringAfter("internal fun StagedLoadingView").substringBefore("internal fun DisconnectRecoveryCard")
        val disconnectCard = viewsSrc.substringAfter("internal fun DisconnectRecoveryCard").substringBefore("internal fun SelfHealRecoveryCard")
        val selfHealCard = viewsSrc
            .substringAfter("internal fun SelfHealRecoveryCard")
            .substringBefore("internal fun DisconnectedIdleCard")
        val idleCard = viewsSrc
            .substringAfter("internal fun DisconnectedIdleCard")
            .substringBefore("private fun MirrorCardBackdrop")

        assertTrue("StagedLoadingView 必须声明 LiveRegionMode.Polite", loadingView.contains("LiveRegionMode.Polite"))
        assertTrue(
            "StagedLoadingView 必须通过 liveRegionDescription 剥离每秒递增耗时以防刷屏",
            loadingView.contains("liveRegionDescription") && viewsSrc.contains("clearAndSetSemantics"),
        )
        assertTrue("DisconnectRecoveryCard 必须声明 LiveRegionMode.Assertive", disconnectCard.contains("LiveRegionMode.Assertive"))
        assertTrue("SelfHealRecoveryCard 必须声明 LiveRegionMode.Assertive", selfHealCard.contains("LiveRegionMode.Assertive"))
        assertTrue("DisconnectedIdleCard 必须声明 LiveRegionMode.Polite", idleCard.contains("LiveRegionMode.Polite"))
        assertFalse("DisconnectedIdleCard 不得声明 LiveRegionMode.Assertive", idleCard.contains("LiveRegionMode.Assertive"))
        val sasPanel = viewsSrc
            .substringAfter("private fun PairingSasPanel")
            .substringBefore("private fun MirrorCardBackdrop")
        assertTrue("PairingSasPanel 必须声明 LiveRegionMode.Assertive", sasPanel.contains("LiveRegionMode.Assertive"))
    }

    @Test
    fun `DisplaySettings exposes Polite for decoder status and Polite or Assertive for phoneScreenHint`() {
        val src = RepoSourceLoader.readText("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DisplaySettings.kt")
        assertTrue("解码器状态必须声明 LiveRegionMode.Polite", src.contains("LiveRegionMode.Polite"))
        assertTrue(
            "phoneScreenHint 失败提示必须使用 LiveRegionMode.Assertive",
            src.contains("phoneScreenHintIsError") && src.contains("LiveRegionMode.Assertive"),
        )
    }

    @Test
    fun `AppGridView exposes Polite on empty app list state`() {
        val src = RepoSourceLoader.readText("app-desktop/src/main/java/com/dilinkauto/desktop/ui/AppGridView.kt")
        val emptyBranch = src.substringAfter("if (apps.isEmpty())").substringBefore("LazyVerticalGrid")
        assertTrue("AppGridView 空列表提示必须声明 LiveRegionMode.Polite", emptyBranch.contains("LiveRegionMode.Polite"))
    }
}
