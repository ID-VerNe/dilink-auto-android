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
    private val connectionSetupSrc =
        sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/ConnectionSetupView.kt")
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
    fun `DisplaySettings 使用 NumericTextField 并将 DPI 标签绑定为 contentDescription`() {
        val textFieldBlock = displaySettingsSrc.substringAfter("NumericTextField(").substringBefore("CheckRow(")
        assertTrue(
            "DPI 输入框必须使用共享原语 NumericTextField 并传入 contentDescription = dpiLabel",
            textFieldBlock.contains("contentDescription = dpiLabel"),
        )
    }

    @Test
    fun `ConnectionSetupView 与 DisplaySettings 为主机 IP 输入框绑定无障碍名称与错误语义`() {
        val setupFieldBlock = connectionSetupSrc.substringAfter("TextInputField(").substringBefore("ActionButton(")
        assertTrue(
            "ConnectionSetupView 主机 IP TextInputField 必须绑定 contentDescription = hostLabel",
            setupFieldBlock.contains("contentDescription = hostLabel"),
        )
        assertTrue(
            "ConnectionSetupView 主机 IP TextInputField 必须绑定 errorMessage = activeValidationError",
            setupFieldBlock.contains("errorMessage = activeValidationError"),
        )

        val displayFieldBlock = displaySettingsSrc.substringAfter("TextInputField(").substringBefore("ActionButton(")
        assertTrue(
            "DisplaySettings 主机 IP TextInputField 必须绑定 contentDescription = hostLabel",
            displayFieldBlock.contains("contentDescription = hostLabel"),
        )
        assertTrue(
            "DisplaySettings 主机 IP TextInputField 必须绑定 errorMessage = hostError",
            displayFieldBlock.contains("errorMessage = hostError"),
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
