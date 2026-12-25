package com.dilinkauto.server.ui

import com.dilinkauto.server.ui.screen.settingInputContentDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 车机端无障碍控件、持久输入框标签、空调 chip 语义与镜像画面名称的单元测试与源码契约测试。
 */
class ServerAccessibilityTest {

    private val labeledControlsSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/LabeledControls.kt")
    private val carLaunchSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchScreen.kt")
    private val carLaunchSettingsSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchSettings.kt")
    private val homeSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
    private val imeOverlaySrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarTextInputOverlay.kt")
    private val infoBarSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")
    private val carShellSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
    private val mirrorSrc =
        sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/MirrorScreen.kt")

    @Test
    fun `settingInputContentDescription combines title and unit when suffix is present`() {
        assertEquals("Startup DPI", settingInputContentDescription("Startup DPI", ""))
        assertEquals("Video Bitrate (Mbps)", settingInputContentDescription("Video Bitrate", "Mbps"))
        assertEquals("Target FPS (FPS)", settingInputContentDescription("Target FPS", "FPS"))
    }

    @Test
    fun `InfoChip preserves null default contentDescription and stores custom value`() {
        val plain = InfoChip("12:30")
        assertNull(plain.onClick)
        assertNull(plain.contentDescription)

        val ac = InfoChip(text = "24°", onClick = {}, contentDescription = "Climate control, 24°")
        assertEquals("24°", ac.text)
        assertEquals("Climate control, 24°", ac.contentDescription)
    }

    @Test
    fun `LabeledControls merges switch and radio semantics`() {
        assertTrue(labeledControlsSrc.contains(".toggleable("))
        assertTrue(labeledControlsSrc.contains("role = Role.Switch"))
        assertTrue(labeledControlsSrc.contains("onCheckedChange = null"))
        assertTrue(labeledControlsSrc.contains(".selectable("))
        assertTrue(labeledControlsSrc.contains("role = Role.RadioButton"))
        assertTrue(labeledControlsSrc.contains("onClick = null"))
    }

    @Test
    fun `CarLaunchScreen and HomeScreen replace all standalone Switches with LabeledSwitchRow`() {
        assertEquals(3, Regex("""LabeledSwitchRow\(""").findAll(carLaunchSrc).count())
        assertFalse("CarLaunchScreen 不得保留未合并的裸 Switch", carLaunchSrc.contains("Switch("))

        assertEquals(1, Regex("""LabeledSwitchRow\(""").findAll(homeSrc).count())
        assertFalse("HomeScreen 不得保留未合并的裸 Switch", homeSrc.contains("Switch("))
    }

    @Test
    fun `all server text inputs expose persistent labels or contentDescription`() {
        val homeField = homeSrc.substringAfter("BasicTextField(").substringBefore("IconButton(")
        assertTrue(
            "HomeScreen 内联搜索框必须绑定语义 contentDescription",
            homeField.contains(".semantics { contentDescription = searchAppsLabel }"),
        )

        val imeField = imeOverlaySrc.substringAfter("OutlinedTextField(").substringBefore("keyboardActions =")
        assertTrue("CarTextInputOverlay 输入框必须提供持久 label", imeField.contains("label = {"))

        val settingField = carLaunchSettingsSrc.substringAfter("OutlinedTextField(").substringBefore("colors =")
        assertTrue("SettingSection 输入框必须提供持久 label", settingField.contains("label = {"))
        assertTrue(
            "SettingSection 输入框必须绑定语义 contentDescription",
            settingField.contains("contentDescription = inputA11yDescription"),
        )
    }

    @Test
    fun `ClickableInfoChip binds AC contentDescription and Role Button while CarShell populates ac_chip_a11y`() {
        assertTrue(infoBarSrc.contains("val contentDescription: String? = null"))
        assertTrue(infoBarSrc.contains("semantics(mergeDescendants = true)"))
        assertTrue(infoBarSrc.contains("contentDescription = a11yDescription"))
        assertTrue(infoBarSrc.contains("role = Role.Button"))
        assertEquals(2, Regex("""R\.string\.ac_chip_a11y""").findAll(carShellSrc).count())
    }

    @Test
    fun `MirrorScreen assigns localized contentDescription and marks decorative views`() {
        assertEquals(3, Regex("""R\.string\.mirror_display_a11y""").findAll(mirrorSrc).count())
        assertTrue(mirrorSrc.contains("View.IMPORTANT_FOR_ACCESSIBILITY_YES"))
        assertTrue(mirrorSrc.contains("View.IMPORTANT_FOR_ACCESSIBILITY_NO"))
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
