package com.dilinkauto.server.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfoDataMessage
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.service.ConnectionFailureKind
import com.dilinkauto.server.service.ConnectionFeedbackState
import com.dilinkauto.server.ui.nav.DockAppShortcut
import com.dilinkauto.server.ui.nav.LocalRailCompact
import com.dilinkauto.server.ui.nav.PersistentNavBar
import com.dilinkauto.server.ui.screen.AppInfoDialog
import com.dilinkauto.server.ui.screen.CarTextInputOverlay
import com.dilinkauto.server.ui.screen.HowToConnect
import com.dilinkauto.server.ui.screen.TextInputUiHolder
import com.dilinkauto.server.ui.screen.VideoWaitOverlayContent
import com.dilinkauto.server.ui.theme.CarTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 车机浮层无障碍、容器宽文本输入条、333dp 左侧栏防溢出与语言无关天气图标 UI 回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CarOverlayAndRailUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun res(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun videoWaitFailureCardExposesHeadingAndScrollsAt200PercentScale() {
        val errorDetail = res(R.string.status_vd_failed)
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        VideoWaitOverlayContent(
                            statusMessage = errorDetail,
                            feedback = ConnectionFeedbackState.RecoverableFailure(
                                message = errorDetail,
                                kind = ConnectionFailureKind.PROJECTION,
                            ),
                            onRetry = {},
                            onHome = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.projection_failed_title))
            .assert(isHeading)
        composeRule.onNodeWithText(res(R.string.back_to_home_button))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun appInfoDialogScrollsAndWrapsLongPackageAt200PercentScale() {
        val longPkg = "com.example.very.long.automotive.navigation.companion.package.name"
        val info = AppInfoDataMessage(
            packageName = longPkg,
            appName = "Car Navigation Pro",
            versionName = "2026.12.1-automotive",
            versionCode = 20261201L,
            installTime = 1_700_000_000_000L,
            targetSdk = 35,
        )
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AppInfoDialog(info = info, onDismiss = {})
                    }
                }
            }
        }

        composeRule.onNodeWithText("Car Navigation Pro").assert(isHeading)
        composeRule.onNodeWithText(longPkg).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("35").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun howToConnectStepBadgeExpandsBeyondFixed24DpAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AdaptiveScrollColumn {
                            HowToConnect(devMode = false)
                        }
                    }
                }
            }
        }

        val stepBadgeBounds = composeRule.onNodeWithText("1").getBoundsInRoot()
        val badgeHeight = stepBadgeBounds.bottom - stepBadgeBounds.top
        assertTrue("200% 缩放下步骤编号徽标高度应自适应超过 24dp，实际=$badgeHeight", badgeHeight > 24.dp)
    }

    @Test
    fun carTextInputOverlayStacksInside457DpContainerWith48DpActionButtons() {
        val service = CarConnectionService()
        val holder = TextInputUiHolder(
            initialPhoneSupported = true,
            initialTextInputState = TextInput.STATE_READY,
        ).apply { requested = true }

        composeRule.setContent {
            CarTheme {
                // 模拟 533dp 车机屏减去 76dp 左侧栏后的 457dp 内容区（整屏仍 >500dp）
                Box(Modifier.size(width = 457.dp, height = 333.dp)) {
                    CarTextInputOverlay(
                        service = service,
                        visible = true,
                        textInputHolder = holder,
                    )
                }
            }
        }

        val hintBounds = composeRule.onNodeWithText(res(R.string.ime_input_hint)).getBoundsInRoot()
        val sendNode = composeRule.onNodeWithText(res(R.string.ime_send))
        val sendBounds = sendNode.getBoundsInRoot()
        assertTrue(
            "457dp 容器内动作按钮行必须堆叠在输入框下方（hintBottom=${hintBounds.bottom}, sendTop=${sendBounds.top}）",
            sendBounds.top >= hintBounds.bottom,
        )

        val actionLabels = listOf(
            res(R.string.ime_send),
            res(R.string.ime_delete_phone),
            res(R.string.ime_search),
            res(R.string.ime_done),
            res(R.string.ime_collapse),
        )
        actionLabels.forEach { label ->
            val node = composeRule.onNodeWithText(label)
            node.assertIsDisplayed()
            val bounds = node.getBoundsInRoot()
            val height = bounds.bottom - bounds.top
            assertTrue("文本输入按钮[$label] 高度必须 >= 48dp，实测=$height", height >= 48.dp)
        }
    }

    @Test
    fun persistentNavBarFitsFourChipsAndFiveButtonsIn333DpWithoutOverflow() {
        val chips = InfoChipList(
            listOf(
                InfoChip(text = "12:30"),
                InfoChip(text = "22°C", icon = Icons.Default.WbSunny, contentDescription = "Clear, 22°C"),
                InfoChip(text = "85%"),
                InfoChip(text = "24°", contentDescription = "Climate control, 24°", onClick = {}),
            ),
        )
        val shortcuts = listOf(
            DockAppShortcut("com.nav.maps", "Maps", AppCategory.NAVIGATION, isPinned = true),
            DockAppShortcut("com.music.app", "Music", AppCategory.MUSIC, isPinned = false),
        )

        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                    PersistentNavBar(
                        onBack = {},
                        onHome = {},
                        onRecent = {},
                        onDisconnect = {},
                        connected = true,
                        infoContent = { InfoChipColumn(chips, compact = LocalRailCompact.current) },
                        chipMetrics = InfoChipMetrics.from(chips),
                        inputAvailable = true,
                        inputActive = false,
                        onInput = {},
                        appShortcuts = shortcuts,
                        onAppShortcutClick = {},
                    )
                }
            }
        }

        // 333dp + 3 普通 chip + 1 可点空调 chip + 5 个导航键：不分配快捷槽
        composeRule.onNodeWithContentDescription("Maps").assertDoesNotExist()
        // 5 个导航键（含 Input 与 Eject）在紧凑态下均收缩至 44dp 且键间距为 2dp
        val homeBounds = composeRule.onNodeWithContentDescription(res(R.string.nav_home)).getUnclippedBoundsInRoot()
        val backBounds = composeRule.onNodeWithContentDescription(res(R.string.nav_back)).getUnclippedBoundsInRoot()
        val inputBounds = composeRule.onNodeWithContentDescription(res(R.string.ime_input_button))
            .getUnclippedBoundsInRoot()
        val ejectBounds = composeRule.onNodeWithContentDescription(res(R.string.nav_eject)).getUnclippedBoundsInRoot()
        val homeH = homeBounds.bottom - homeBounds.top
        val inputH = inputBounds.bottom - inputBounds.top
        val ejectH = ejectBounds.bottom - ejectBounds.top
        val gap = backBounds.top - homeBounds.bottom
        assertTrue("紧凑态 Home 按钮高度应为 44dp，实测=$homeH", homeH == 44.dp)
        assertTrue("紧凑态 Input 按钮高度应为 44dp，实测=$inputH", inputH == 44.dp)
        assertTrue("紧凑态 Eject 按钮高度应为 44dp，实测=$ejectH", ejectH == 44.dp)
        assertTrue("紧凑态按钮间距应为 2dp，实测=$gap", gap == 2.dp)
    }

    @Test
    fun weatherChipRendersIconTemperatureAndLocalizedA11yDescription() {
        val weatherA11y = "Clear, 22°C"
        val chips = InfoChipList(
            listOf(
                InfoChip(
                    text = "22°C",
                    icon = Icons.Default.WbSunny,
                    contentDescription = weatherA11y,
                ),
            ),
        )
        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 240.dp, height = 120.dp)) {
                    InfoBar(chips)
                }
            }
        }

        composeRule.onNodeWithText("22°C").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(weatherA11y).assertIsDisplayed()
    }
}
