package com.dilinkauto.server.ui

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 车机端共享 UI 原语无障碍语义回归钉子（WCAG 2.2 SC 4.1.2 / SC 1.3.1 / SC 2.1.1）。
 *
 * 覆盖 InfoBar、NavBarComponents、PersistentNavBar、AcControlSheet、
 * CarLaunchSettings、HomeScreen 与 MirrorScreen 的语义契约及紧凑高度预算。
 */
class ServerAccessibilityContractTest {

    private val infoBarSrc = RepoSourceLoader.readText("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")
    private val primitivesSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/AccessiblePrimitives.kt",
    )
    private val navComponentsSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/nav/NavBarComponents.kt",
    )
    private val persistentNavSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/nav/PersistentNavBar.kt",
    )
    private val acSheetSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/AcControlSheet.kt",
    )
    private val launchScreenSrc =
        RepoSourceLoader.readText("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchScreen.kt")
    private val launchSettingsSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchSettings.kt",
    )
    private val nowPlayingSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/NowPlayingBar.kt",
    )
    private val carShellSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt",
    )
    private val appInfoDialogSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/AppInfoDialog.kt",
    )
    private val homeScreenSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt",
    )
    private val mirrorScreenSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/MirrorScreen.kt",
    )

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
        assertFalse(
            "NavActionButton 不得无条件声明 selected = active 污染无状态按键或 Switch 语义",
            navComponentsSrc.contains("selected = active"),
        )
        val dockShortcutBody = navComponentsSrc.substringAfter("fun DockShortcutButton(")
        assertTrue(
            "DockShortcutButton 必须向 clickable 传入 role = Role.Button",
            dockShortcutBody.contains("role = Role.Button"),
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
        val themeModeBody = launchSettingsSrc
            .substringAfter("internal fun ThemeModeSection(")
            .substringBefore("internal fun settingInputContentDescription(")
        assertTrue(
            "ThemeModeSection 必须复用 SectionHeading、LiveRegionMode.Polite 与 SelectableRadioChipRow",
            themeModeBody.contains("SectionHeading(") &&
                themeModeBody.contains("LiveRegionMode.Polite") &&
                themeModeBody.contains("SelectableRadioChipRow("),
        )
        assertFalse(
            "ThemeModeSection 不得再写死 34.dp 高度",
            themeModeBody.contains(".height(34.dp)"),
        )
    }

    @Test
    fun surfaceButtonsMediaControlsAndDialogTitlesExposeButtonRolesAndHeadings() {
        assertTrue(
            "AccessiblePrimitives 必须提供带 Role.Button 的 AccessibleSurfaceButton 原语",
            primitivesSrc.contains("fun AccessibleSurfaceButton(") &&
                primitivesSrc.contains("role = Role.Button"),
        )
        val statusCardBody = launchScreenSrc
            .substringAfter("private fun ConnectionStatusCard(")
            .substringBefore("private fun WirelessModeBadge(")
        assertTrue(
            "ConnectionStatusCard 设置入口必须使用 AccessibleSurfaceButton",
            statusCardBody.contains("AccessibleSurfaceButton("),
        )
        val collapsedTabBody = nowPlayingSrc
            .substringAfter("private fun CollapsedMiniPlayerTab(")
            .substringBefore("private fun CompactMiniPlayer(")
        assertTrue(
            "CollapsedMiniPlayerTab 必须使用 AccessibleSurfaceButton",
            collapsedTabBody.contains("AccessibleSurfaceButton("),
        )
        val compactPlayerBody = nowPlayingSrc
            .substringAfter("private fun CompactMiniPlayer(")
            .substringBefore("fun NowPlayingBar(")
        assertTrue(
            "CompactMiniPlayer 曲目行必须声明 Role.Button 与 now_playing_expand 点击标签",
            compactPlayerBody.contains("role = Role.Button") &&
                compactPlayerBody.contains("onClickLabel = stringResource(R.string.now_playing_expand)"),
        )
        val collapsedChipBody = nowPlayingSrc.substringAfter("fun NowPlayingCollapsedChip(")
        assertTrue(
            "NowPlayingCollapsedChip 必须向 clickable 传入 role = Role.Button",
            collapsedChipBody.contains("role = Role.Button"),
        )
        val drawerBody = launchScreenSrc
            .substringAfter("private fun LaunchSettingsDrawerBody(")
            .substringBefore("private fun HowToConnect(")
        assertTrue(
            "LaunchSettingsDrawerBody 标题必须使用 ScreenTitle",
            drawerBody.contains("ScreenTitle("),
        )
        val disconnectDialogBody = carShellSrc
            .substringAfter("if (showDisconnectConfirm)")
            .substringBefore("if (showStreamingMode)")
        assertTrue(
            "CarShell 断开确认弹窗标题必须使用 ScreenTitle",
            disconnectDialogBody.contains("ScreenTitle("),
        )
        assertTrue(
            "AppInfoDialog 标题必须使用 ScreenTitle",
            appInfoDialogSrc.contains("ScreenTitle("),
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
}
