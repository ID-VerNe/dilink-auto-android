package com.dilinkauto.desktop.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 桌面端共享 UI 原语无障碍语义回归钉子（WCAG 2.2 SC 4.1.2 / SC 1.3.1）。
 *
 * 锁定 CheckRow、ActionButton、AppTile、NavRail 与 RailButton 的 Role、toggleable、
 * selectableGroup / selectable 语义，并确认桌面端保持零 Material 3 依赖。
 */
class DesktopAccessibilityContractTest {

    private val uiPrimitivesSrc = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/UiPrimitives.kt")
    private val appGridSrc = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/AppGridView.kt")
    private val desktopWindowSrc = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DesktopWindow.kt")
    private val desktopGradleSrc = sourceOf("app-desktop/build.gradle.kts")

    @Test
    fun checkRowUsesToggleableCheckboxAndClearsDecorativeCheckmarkSemantics() {
        assertTrue(
            "CheckRow 必须使用 Modifier.toggleable 暴露勾选状态",
            uiPrimitivesSrc.contains(".toggleable("),
        )
        assertTrue(
            "CheckRow 必须声明 Role.Checkbox",
            uiPrimitivesSrc.contains("role = Role.Checkbox"),
        )
        assertTrue(
            "CheckRow 的装饰性对勾符号必须清除语义，避免读屏播报原始字符",
            uiPrimitivesSrc.contains("clearAndSetSemantics"),
        )
    }

    @Test
    fun actionButtonAndAppTileAssignButtonRoleAndAvoidDuplicateIconDescription() {
        assertTrue(
            "ActionButton 必须向 clickable 传入 enabled 与 Role.Button（禁用态仍保留按钮语义）",
            uiPrimitivesSrc.contains(".clickable(enabled = enabled, role = Role.Button, onClick = onClick)"),
        )
        assertTrue(
            "桌面端 AppTile 必须向 clickable 传入 Role.Button",
            appGridSrc.contains(".clickable(role = Role.Button, onClick = onClick)"),
        )
        assertTrue(
            "桌面端 AppIcon 位图必须设置 contentDescription = null 避免与下方应用名重复播报",
            appGridSrc.contains("contentDescription = null"),
        )
        assertTrue(
            "桌面端 AppIcon 首字母占位块必须清除语义避免重复播报",
            appGridSrc.contains(".clearAndSetSemantics {}"),
        )
    }

    @Test
    fun navRailGroupsViewTabsAndDistinguishesTabVsButtonRoles() {
        assertTrue(
            "NavRail 必须用 selectableGroup 包裹 3 个视图切换按钮",
            desktopWindowSrc.contains(".selectableGroup()"),
        )
        assertTrue(
            "RailButton 对视图标签必须使用 Modifier.selectable 与 Role.Tab",
            desktopWindowSrc.contains("Modifier.selectable(") &&
                desktopWindowSrc.contains("role = Role.Tab"),
        )
        assertTrue(
            "RailButton 对手机导航动作必须使用 Role.Button",
            desktopWindowSrc.contains("Modifier.clickable(role = Role.Button, onClick = onClick)"),
        )
    }

    @Test
    fun desktopModuleKeepsZeroMaterial3Dependency() {
        assertFalse(
            "app-desktop 不得引入 Material 3 依赖",
            desktopGradleSrc.contains("material3"),
        )
    }

    @Test
    fun shortcutDrawerIsDockedBesideSwingPanelAndUsesButtonRoleForClose() {
        val shortcutDrawerSrc = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/ShortcutDrawer.kt")
        val iconButtonBlock = uiPrimitivesSrc.substringAfter("internal fun IconActionButton(")
            .substringBefore("internal val NoSessionEnded")
        assertTrue(
            "ShortcutDrawer 关闭按钮必须复用共享原语 IconActionButton",
            shortcutDrawerSrc.contains("IconActionButton("),
        )
        assertTrue(
            "IconActionButton 必须声明 Role.Button、Palette.Border 与 defaultMinSize",
            iconButtonBlock.contains(".clickable(role = Role.Button, onClick = onClick)") &&
                iconButtonBlock.contains("Palette.Border") &&
                iconButtonBlock.contains(".defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)"),
        )
        assertTrue(
            "DesktopWindow 主视频容器必须使用 weight(1f) 与停靠式 ShortcutDrawer 并列排布（audit WIN-01）",
            desktopWindowSrc.contains("Box(Modifier.weight(1f).fillMaxHeight())") &&
                desktopWindowSrc.contains("ShortcutDrawer("),
        )
    }

    @Test
    fun productionViewsDoNotCallRawBasicTextFieldOutsideUiPrimitives() {
        val uiDir = dirOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui")
        val offenders = uiDir
            .listFiles { file -> file.isFile && file.extension == "kt" && file.name != "UiPrimitives.kt" }
            .orEmpty()
            .filter { it.readText().contains("BasicTextField(") }
            .map { it.name }
        assertTrue(
            "桌面端生产视图不得绕过 UiPrimitives 直接调用 BasicTextField，违规文件：$offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun textInputPrimitivesBindFocusRingTabTraversalAndAccessibilitySemantics() {
        val numericBlock = uiPrimitivesSrc.substringAfter("internal fun NumericTextField(")
            .substringBefore("internal fun ScreenTitle(")
        assertTrue("NumericTextField 必须绑定 accessibleFocusRing", numericBlock.contains(".accessibleFocusRing(shape)"))
        assertTrue("NumericTextField 必须委托 handleTabFocusTraversal", numericBlock.contains("handleTabFocusTraversal("))
        assertTrue(
            "NumericTextField 必须设置 contentDescription 语义",
            numericBlock.contains("this.contentDescription = contentDescription"),
        )
        assertTrue("NumericTextField 必须在出错时声明 error(errorMessage)", numericBlock.contains("error(errorMessage)"))

        val textBlock = uiPrimitivesSrc.substringAfter("internal fun TextInputField(")
            .substringBefore("internal fun ActionButton(")
        assertTrue("TextInputField 外层容器必须绑定 accessibleFocusRing", textBlock.contains(".accessibleFocusRing(shape)"))
        assertTrue("TextInputField 必须委托 handleTabFocusTraversal", textBlock.contains("handleTabFocusTraversal("))
        assertTrue(
            "TextInputField 必须设置 contentDescription 语义",
            textBlock.contains("this.contentDescription = contentDescription"),
        )
        assertTrue("TextInputField 必须在出错时声明 error(errorMessage)", textBlock.contains("error(errorMessage)"))
    }

    private fun dirOf(relativePath: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("找不到目录 $relativePath —— 测试工作目录：${File(".").absolutePath}")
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
