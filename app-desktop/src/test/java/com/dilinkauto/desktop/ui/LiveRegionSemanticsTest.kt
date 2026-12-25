package com.dilinkauto.desktop.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * WCAG 2.2 SC 4.1.3 实时区域语义回归测试（app-desktop 5 处动态状态与错误区域）。
 */
class LiveRegionSemanticsTest {

    @Test
    fun `DesktopWindow exposes Polite on connecting banner and Assertive on VideoFailurePanel without touching SwingPanel`() {
        val src = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DesktopWindow.kt")
        val windowBody = src.substringAfter("fun DesktopWindow").substringBefore("internal fun VideoFailurePanel")
        val failurePanel = src.substringAfter("internal fun VideoFailurePanel").substringBefore("private fun NavRail")

        assertTrue("连接中横幅必须声明 LiveRegionMode.Polite", windowBody.contains("LiveRegionMode.Polite"))
        assertTrue("VideoFailurePanel 必须声明 LiveRegionMode.Assertive", failurePanel.contains("LiveRegionMode.Assertive"))

        val swingPanelBlock = windowBody.substringAfter("SwingPanel(").substringBefore(")")
        assertFalse("SwingPanel 视频容器不得附加 liveRegion", swingPanelBlock.contains("liveRegion"))
    }

    @Test
    fun `DisplaySettings exposes Polite for decoder status and Polite or Assertive for phoneScreenHint`() {
        val src = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DisplaySettings.kt")
        assertTrue("解码器状态必须声明 LiveRegionMode.Polite", src.contains("LiveRegionMode.Polite"))
        assertTrue(
            "phoneScreenHint 失败提示必须使用 LiveRegionMode.Assertive",
            src.contains("phoneScreenHintIsError") && src.contains("LiveRegionMode.Assertive")
        )
    }

    @Test
    fun `AppGridView exposes Polite on empty app list state`() {
        val src = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/AppGridView.kt")
        val emptyBranch = src.substringAfter("if (apps.isEmpty())").substringBefore("LazyVerticalGrid")
        assertTrue("AppGridView 空列表提示必须声明 LiveRegionMode.Polite", emptyBranch.contains("LiveRegionMode.Polite"))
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
