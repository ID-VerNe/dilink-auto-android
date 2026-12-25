package com.dilinkauto.server.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 车机端共享 UI 原语无障碍语义回归钉子（WCAG 2.2 SC 4.1.2 / SC 1.3.1 / SC 2.1.1）。
 *
 * 覆盖 InfoBar、NavBarComponents、PersistentNavBar、AcControlSheet、
 * CarLaunchSettings、HomeScreen 与 MirrorScreen 的语义契约及紧凑高度预算。
 */
class ServerAccessibilityContractTest {

    private val infoBarSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")
    private val navComponentsSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/nav/NavBarComponents.kt")
    private val persistentNavSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/nav/PersistentNavBar.kt")
    private val acSheetSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/AcControlSheet.kt")
    private val launchSettingsSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchSettings.kt")
    private val homeScreenSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
    private val mirrorScreenSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/MirrorScreen.kt")

    @Test
    fun clickableInfoChipAssignsButtonRole() {
        assertTrue(
            "ClickableInfoChip 必须向 clickable 传入 role = Role.Button",
            infoBarSrc.contains("role = Role.Button"),
        )
    }

    @Test
    fun navActionButtonSupportsStatelessButtonAndToggleableSwitchWithinHeightBudget() {
        assertTrue(
            "NavActionButton 必须支持可选的开关状态参数",
            navComponentsSrc.contains("checked: Boolean? = null"),
        )
        assertTrue(
            "NavActionButton 对开关态动作必须使用 toggleable + Role.Switch",
            navComponentsSrc.contains("Modifier.toggleable(") &&
                navComponentsSrc.contains("role = Role.Switch"),
        )
        assertTrue(
            "NavActionButton 对无状态导航键必须使用 Role.Button",
            navComponentsSrc.contains("role = Role.Button"),
        )
        assertTrue(
            "NavActionButton 必须保持 48dp 最小宽与 4dp 纵向内边距以守住 1280x800@2.4 高度预算",
            navComponentsSrc.contains(".widthIn(min = 48.dp)") &&
                navComponentsSrc.contains(".padding(vertical = 4.dp)"),
        )
        assertTrue(
            "PersistentNavBar 必须为 NavAction.Input 传入 checked = inputActive",
            persistentNavSrc.contains("checked = inputActive"),
        )
    }

    @Test
    fun acControlSheetAssignsRolesAndToggleStateForClimateControls() {
        assertTrue(
            "AcStepButton 必须使用 Role.Button 并清除装饰符号语义",
            acSheetSrc.contains(".clickable(enabled = enabled, role = Role.Button, onClick = onClick)") &&
                acSheetSrc.contains("clearAndSetSemantics"),
        )
        assertTrue(
            "AcActionButton 必须支持二元开关（toggleable + Role.Switch）与状态描述",
            acSheetSrc.contains("Modifier.toggleable(") &&
                acSheetSrc.contains("role = Role.Switch") &&
                acSheetSrc.contains("this.stateDescription = stateDescription"),
        )
        assertTrue(
            "空调电源、内外循环、通风、压缩机 4 个二元开关必须传入 checked 状态",
            acSheetSrc.contains("checked = started") &&
                acSheetSrc.contains("checked = cycleMode?.let") &&
                acSheetSrc.contains("checked = state?.ventilation") &&
                acSheetSrc.contains("checked = state?.compressor"),
        )
    }

    @Test
    fun carLaunchSettingsPresetsUseSelectableGroupAndRadioButtonSemantics() {
        assertTrue(
            "CarLaunchSettings 预设 FlowRow 必须挂接 selectableGroup()",
            launchSettingsSrc.contains(".selectableGroup()"),
        )
        assertTrue(
            "CarLaunchSettings 预设按钮必须暴露 selected 与 Role.RadioButton 语义",
            launchSettingsSrc.contains("selected = isSelected") &&
                launchSettingsSrc.contains("role = Role.RadioButton"),
        )
    }

    @Test
    fun homeScreenAppTileExposesButtonRolePinnedStateAndCustomActions() {
        assertTrue(
            "车机端 AppTile 必须为 combinedClickable 指定 Role.Button",
            homeScreenSrc.contains("role = Role.Button"),
        )
        assertTrue(
            "车机端 AppTile 置顶时必须设置 stateDescription",
            homeScreenSrc.contains("if (data.isPinned)") &&
                homeScreenSrc.contains("stateDescription = pinnedStateLabel"),
        )
        assertTrue(
            "车机端 AppTile 必须通过 customActions 暴露置顶与卸载操作，免长按可触发",
            homeScreenSrc.contains("customActions = listOf(") &&
                homeScreenSrc.contains("onTogglePin(data.packageName)") &&
                homeScreenSrc.contains("onUninstall(data)"),
        )
    }

    @Test
    fun mirrorTouchProxyOverridesPerformClickAndGatesAccessibilityByScreenVisibility() {
        assertTrue(
            "MirrorTouchProxy 必须覆写 performClick()",
            mirrorScreenSrc.contains("override fun performClick(): Boolean"),
        )
        assertTrue(
            "MirrorTouchProxy 必须挂载无障碍代理并暴露描述与角色",
            mirrorScreenSrc.contains("ViewCompat.setAccessibilityDelegate") &&
                mirrorScreenSrc.contains("info.contentDescription") &&
                mirrorScreenSrc.contains("info.roleDescription"),
        )
        assertTrue(
            "非镜像页必须设置 IMPORTANT_FOR_ACCESSIBILITY_NO 避免 TalkBack 在 HOME 页卡焦点",
            mirrorScreenSrc.contains("IMPORTANT_FOR_ACCESSIBILITY_NO") &&
                mirrorScreenSrc.contains("IMPORTANT_FOR_ACCESSIBILITY_YES") &&
                mirrorScreenSrc.contains("container.touchProxy.updateAccessibility(visible)"),
        )
        assertFalse(
            "MirrorTouchProxy 不应保留未配对 performClick 的原始 setOnTouchListener",
            mirrorScreenSrc.contains("setOnTouchListener"),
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
