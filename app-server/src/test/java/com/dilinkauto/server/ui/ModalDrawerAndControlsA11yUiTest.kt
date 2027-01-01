package com.dilinkauto.server.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfoDataMessage
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.nav.DockAppShortcut
import com.dilinkauto.server.ui.nav.DockShortcutButton
import com.dilinkauto.server.ui.nav.NavActionButton
import com.dilinkauto.server.ui.screen.AppInfoDialog
import com.dilinkauto.server.ui.screen.LaunchSettingsDrawer
import com.dilinkauto.server.ui.screen.MiniPlayerMode
import com.dilinkauto.server.ui.screen.NowPlayingCollapsedChip
import com.dilinkauto.server.ui.screen.NowPlayingOverlay
import com.dilinkauto.server.ui.screen.ThemeModeSection
import com.dilinkauto.server.ui.theme.CarTheme
import com.dilinkauto.server.ui.theme.CarThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 宽屏模态设置抽屉 Dialog 隔离、标题 heading、主题单选组、导航按钮与媒体控件语义的 Compose UI 测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModalDrawerAndControlsA11yUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val isSelectableGroup = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
    private val hasSelectedKey = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
    private val isButtonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val isRadioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private val isSwitchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
    private val isPoliteLiveRegion = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        LiveRegionMode.Polite,
    )

    private fun res(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun hasClickLabel(expected: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == '$expected'") { node ->
            node.config.getOrNull(SemanticsActions.OnClick)?.label == expected
        }

    @Test
    fun wideLaunchSettingsDrawerMountsDialogWithHeadingAndDismissibleButtonScrim() {
        var dismissCount = 0
        composeRule.setContent {
            CarTheme {
                var visible by remember { mutableStateOf(true) }
                Box(Modifier.size(width = 800.dp, height = 480.dp)) {
                    Button(onClick = { visible = true }) { Text("Open settings") }
                    LaunchSettingsDrawer(
                        visible = visible,
                        isWide = true,
                        topInsetForInfoBar = true,
                        themeMode = CarThemeMode.AUTO,
                        onThemeModeChange = {},
                        devMode = false,
                        onDevModeChange = {},
                        audioEnabled = true,
                        phoneAudioSupported = true,
                        onAudioEnabledChange = {},
                        startupDpi = 0,
                        onStartupDpiChange = {},
                        dpiNote = "",
                        startupFps = 24,
                        onStartupFpsChange = {},
                        measuredFps = 0.0,
                        startupBitrate = 2500,
                        onStartupBitrateChange = {},
                        vdAreaTier = 0,
                        onVdAreaTierChange = {},
                        onDismiss = {
                            dismissCount += 1
                            visible = false
                        },
                    )
                }
            }
        }

        // 宽屏设置抽屉挂载在独立 Dialog 窗口中，标题声明 heading 语义
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onNodeWithText(res(R.string.launch_settings_drawer_title))
            .assertIsDisplayed()
            .assert(isHeading)

        // 遮罩具备 Role.Button、contentDescription 与关闭标签，通过无障碍点击动作可关闭抽屉
        val closeLabel = res(R.string.launch_settings_close)
        val hasCloseDesc = SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(closeLabel))
        composeRule.onNode(isButtonRole and hasClickLabel(closeLabel) and hasCloseDesc)
            .assertExists()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, dismissCount)
        composeRule.onNode(isDialog()).assertDoesNotExist()

        // 再次打开并通过抽屉右上角关闭按钮关闭（排除同样带 launch_settings_close 描述的遮罩）
        composeRule.onNodeWithText("Open settings").performClick()
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onNode(hasCloseDesc and !hasClickLabel(closeLabel)).performClick()
        assertEquals(2, dismissCount)
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun themeModeSectionExposesHeadingLiveRegionRadioGroupAnd48dpScalableHeight() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    var selected by remember { mutableStateOf(CarThemeMode.AUTO) }
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        ThemeModeSection(
                            selectedMode = selected,
                            onModeChange = { selected = it },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.theme_mode_title)).assert(isHeading)
        val expectedAutoText = listOf(
            androidx.compose.ui.text.AnnotatedString(res(R.string.theme_mode_auto)),
        )
        composeRule.onNode(
            isPoliteLiveRegion and SemanticsMatcher.expectValue(SemanticsProperties.Text, expectedAutoText),
        ).assertExists()
        composeRule.onNode(isSelectableGroup).assertExists()

        // 三个选项均具备 Role.RadioButton 与 selected 状态，且在 200% 字号下高度 >= 48dp
        val autoButton = composeRule.onNode(
            isRadioRole and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        )
        autoButton.assertIsDisplayed()
        val autoBounds = autoButton.getBoundsInRoot()
        val autoHeight = autoBounds.bottom - autoBounds.top
        assertTrue("200% 缩放下主题按钮高度应 >= 48dp，实际=$autoHeight", autoHeight >= 48.dp)

        // 切换到深色后单选态与 polite liveRegion 同步更新
        composeRule.onNodeWithText(res(R.string.theme_mode_dark))
            .assert(isRadioRole)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
            .performClick()

        val darkNodes = composeRule.onAllNodesWithText(res(R.string.theme_mode_dark))
        // 一个是当前模式 liveRegion 标签，一个是已选中的单选按钮
        assertEquals(2, darkNodes.fetchSemanticsNodes().size)
        composeRule.onNode(
            isRadioRole and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        ).assertExists()
    }

    @Test
    fun appInfoDialogExposesHeadingOnTitle() {
        val info = AppInfoDataMessage(
            packageName = "com.example.maps",
            appName = "Car Maps",
            versionName = "1.2.3",
            versionCode = 123L,
            installTime = 1_700_000_000_000L,
            targetSdk = 34,
        )
        composeRule.setContent {
            CarTheme {
                AppInfoDialog(info = info, onDismiss = {})
            }
        }

        composeRule.onNodeWithText("Car Maps")
            .assertIsDisplayed()
            .assert(isHeading)
    }

    @Test
    fun navActionAndDockShortcutButtonsExposeExactRolesWithoutSpuriousSelectedState() {
        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 300.dp, height = 200.dp)) {
                    NavActionButton(
                        icon = Icons.Default.Home,
                        label = res(R.string.nav_home),
                        onClick = {},
                    )
                    NavActionButton(
                        icon = Icons.Default.Keyboard,
                        label = res(R.string.ime_input_button),
                        onClick = {},
                        checked = true,
                        active = true,
                    )
                    DockShortcutButton(
                        shortcut = DockAppShortcut(
                            packageName = "com.example.music",
                            appName = "Music",
                            category = AppCategory.MUSIC,
                            isPinned = true,
                        ),
                        onClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription(res(R.string.nav_home))
            .assert(isButtonRole)
            .assert(!hasSelectedKey)

        composeRule.onNodeWithContentDescription(res(R.string.ime_input_button))
            .assert(isSwitchRole)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assert(!hasSelectedKey)

        composeRule.onNodeWithContentDescription("Music")
            .assert(isButtonRole)
    }

    @Test
    fun mediaControlsAndAccessibleSurfaceButtonExposeButtonRoleAndExpandLabel() {
        val metadata = MediaMetadata(
            title = "Highway Star",
            artist = "Deep Purple",
            album = "Machine Head",
            durationMs = 180_000L,
        )
        val playing = PlaybackState(
            state = PlaybackState.PLAYING,
            positionMs = 30_000L,
        )

        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 600.dp, height = 400.dp)) {
                    NowPlayingOverlay(
                        metadata = metadata,
                        playbackState = playing,
                        mode = MiniPlayerMode.COLLAPSED,
                        onModeChange = {},
                        onPlayPause = {},
                        onNext = {},
                        onPrevious = {},
                        onSeek = {},
                    )
                    NowPlayingOverlay(
                        metadata = metadata,
                        playbackState = playing,
                        mode = MiniPlayerMode.COMPACT,
                        onModeChange = {},
                        onPlayPause = {},
                        onNext = {},
                        onPrevious = {},
                        onSeek = {},
                    )
                    NowPlayingCollapsedChip(
                        metadata = metadata,
                        onExpand = {},
                    )
                    AccessibleSurfaceButton(onClick = {}) {
                        Text("Settings Entry")
                    }
                }
            }
        }

        // CollapsedMiniPlayerTab
        composeRule.onNodeWithContentDescription(res(R.string.now_playing_restore))
            .assert(isButtonRole)

        // CompactMiniPlayer track row (Role.Button + now_playing_expand label)
        composeRule.onNode(
            isButtonRole and hasClickLabel(res(R.string.now_playing_expand)),
        ).assertExists()

        // NowPlayingCollapsedChip (Role.Button)
        val trackNodes = composeRule.onAllNodesWithText("Highway Star")
        assertTrue(
            "CompactMiniPlayer 与 NowPlayingCollapsedChip 均应暴露 Role.Button",
            trackNodes.fetchSemanticsNodes().all { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Button
            },
        )

        // AccessibleSurfaceButton (Role.Button)
        composeRule.onNodeWithText("Settings Entry")
            .assert(isButtonRole)
    }
}
