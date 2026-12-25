package com.dilinkauto.desktop.ui

import com.dilinkauto.protocol.VdDeployArgs
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 桌面端无障碍名称与输入框语义绑定的单元测试与源码契约测试。
 */
class DesktopAccessibilityTest {

    private val displaySettingsSrc =
        sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DisplaySettings.kt")
    private val desktopWindowSrc =
        sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DesktopWindow.kt")

    @Test
    fun `dpiOverrideLabel 包含 DPI 覆盖与有效范围说明`() {
        val label = dpiOverrideLabel()
        assertTrue(label.contains("DPI 覆盖"))
        assertTrue(label.contains(VdDeployArgs.DPI_OVERRIDE_MIN.toString()))
        assertTrue(label.contains(VdDeployArgs.DPI_OVERRIDE_MAX.toString()))
    }

    @Test
    fun `DisplaySettings 将 DPI 标签绑定为 BasicTextField 的 contentDescription`() {
        val textFieldBlock = displaySettingsSrc.substringAfter("BasicTextField(").substringBefore("CheckRow(")
        assertTrue(
            "DPI BasicTextField 必须通过 semantics 绑定 contentDescription",
            textFieldBlock.contains(".semantics { contentDescription = dpiLabel }"),
        )
    }

    @Test
    fun `DesktopWindow 为宿主 SwingPanel 绑定镜像画面 contentDescription`() {
        val swingPanelBlock = desktopWindowSrc.substringAfter("SwingPanel(").substringBefore("when (view)")
        assertTrue(
            "SwingPanel 必须绑定 SwingVideoView.ACCESSIBLE_NAME 作为 contentDescription",
            swingPanelBlock.contains(".semantics { contentDescription = SwingVideoView.ACCESSIBLE_NAME }"),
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
