package com.dilinkauto.server.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.service.AcUiState
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.nav.PersistentNavBar
import com.dilinkauto.server.ui.screen.AcControlSheet
import com.dilinkauto.server.ui.screen.AppGrid
import com.dilinkauto.server.ui.screen.AppTile
import com.dilinkauto.server.ui.screen.AppTileData
import com.dilinkauto.server.ui.screen.BrandingSection
import com.dilinkauto.server.ui.screen.ConnectionStatus
import com.dilinkauto.server.ui.screen.HomeLayoutBudget
import com.dilinkauto.server.ui.screen.HowToConnect
import com.dilinkauto.server.ui.screen.NowPlayingBar
import com.dilinkauto.server.ui.screen.PairingSasBanner
import com.dilinkauto.server.ui.screen.SettingSection
import com.dilinkauto.server.ui.screen.ThemeModeSection
import com.dilinkauto.server.ui.screen.WifiAdbSetupCard
import com.dilinkauto.server.ui.theme.CarDark
import com.dilinkauto.server.ui.theme.CarLight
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
 * 车机端 200% 字体缩放、333dp 矮屏滚动与标题语义回归测试（WCAG 2.2 SC 1.3.1 / 1.4.4 / 1.4.10）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AccessibleLayoutUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun res(id: Int): String =
        ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    @Test
    fun acControlSheetExposesTitleHeadingAndScrollsAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AcControlSheet(
                            state = AcUiState(
                                temperatureC = 24,
                                started = true,
                                windLevel = 3,
                                windMode = 1,
                                cycleMode = 1,
                                ventilation = false,
                                compressor = true,
                            ),
                            onStepTemp = {},
                            onStepWind = {},
                            onCycleWindMode = {},
                            onToggleCycle = {},
                            onToggleVentilation = {},
                            onToggleCompressor = {},
                            onTogglePower = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.ac_title)).assert(isHeading)
        // 底部压缩机按钮在 333dp 高视口 + 200% 字体缩放下可滚动触达
        val compressorLabel = res(R.string.ac_compressor) + " · " + res(R.string.ac_state_on)
        composeRule.onNodeWithText(compressorLabel).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [33], qualifiers = "w533dp-h333dp-land-384dpi")
    fun acControlSheetTwoColumnAt533DpFitsFanStepperHeaderCloseAndSingleLinePills() {
        var dismissed = false
        setAcControlSheetContent(onDismiss = { dismissed = true })

        val fanLabelBounds = composeRule.onNodeWithText(res(R.string.ac_wind_level))
            .assertIsDisplayed()
            .getBoundsInRoot()
        val windDownBounds = composeRule.onNodeWithContentDescription(res(R.string.ac_wind_down))
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
            .getBoundsInRoot()
        val windUpBounds = composeRule.onNodeWithContentDescription(res(R.string.ac_wind_up))
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
            .getBoundsInRoot()
        val closeNode = composeRule.onNodeWithContentDescription(res(R.string.ac_action_close))
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
        val ventLabel = res(R.string.ac_ventilation) + " · " + res(R.string.ac_state_off)
        val acLabel = res(R.string.ac_compressor) + " · " + res(R.string.ac_state_on)
        val ventBounds = composeRule.onNodeWithText(ventLabel).assertIsDisplayed().getBoundsInRoot()
        val acBounds = composeRule.onNodeWithText(acLabel).assertIsDisplayed().getBoundsInRoot()

        assertTrue("风量标签应在步进按钮上方", fanLabelBounds.bottom <= windDownBounds.top + 1.dp)
        assertTrue(
            "双列模式下风量加按钮应位于右列通风按钮左侧，不得水平溢出",
            windUpBounds.right <= ventBounds.left,
        )
        assertTrue(
            "通风胶囊应单行展示，不撑高超过 52dp，实际=${ventBounds.bottom - ventBounds.top}",
            ventBounds.bottom - ventBounds.top <= 52.dp,
        )
        assertTrue(
            "A/C 胶囊应单行展示，不撑高超过 52dp，实际=${acBounds.bottom - acBounds.top}",
            acBounds.bottom - acBounds.top <= 52.dp,
        )

        closeNode.performClick()
        assertTrue("点击顶栏关闭按钮应触发 onDismiss", dismissed)
    }

    @Test
    @Config(sdk = [33], qualifiers = "uz-w533dp-h333dp-land-384dpi")
    fun acControlSheetUzbekFanStepperFitsWithoutClippingAt533Dp() {
        assertFanStepperFitsInTwoColumnLocale(expectedFanLabel = "Shamollatish")
    }

    @Test
    @Config(sdk = [33], qualifiers = "be-w533dp-h333dp-land-384dpi")
    fun acControlSheetBelarusianFanStepperFitsWithoutClippingAt533Dp() {
        assertFanStepperFitsInTwoColumnLocale(expectedFanLabel = "Абдзіманне")
    }

    private fun setAcControlSheetContent(onDismiss: () -> Unit = {}) {
        composeRule.setContent {
            CarTheme {
                AcControlSheet(
                    state = AcUiState(
                        temperatureC = 24,
                        started = true,
                        windLevel = 3,
                        windMode = 1,
                        cycleMode = 1,
                        ventilation = false,
                        compressor = true,
                    ),
                    onStepTemp = {},
                    onStepWind = {},
                    onCycleWindMode = {},
                    onToggleCycle = {},
                    onToggleVentilation = {},
                    onToggleCompressor = {},
                    onTogglePower = {},
                    onDismiss = onDismiss,
                )
            }
        }
    }

    private fun assertFanStepperFitsInTwoColumnLocale(expectedFanLabel: String) {
        setAcControlSheetContent()

        assertEquals(expectedFanLabel, res(R.string.ac_wind_level))
        val fanLabelBounds = composeRule.onNodeWithText(expectedFanLabel)
            .assertIsDisplayed()
            .getBoundsInRoot()
        val windDownBounds = composeRule.onNodeWithContentDescription(res(R.string.ac_wind_down))
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
            .getBoundsInRoot()
        val windUpBounds = composeRule.onNodeWithContentDescription(res(R.string.ac_wind_up))
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
            .getBoundsInRoot()
        val ventLabel = res(R.string.ac_ventilation) + " · " + res(R.string.ac_state_off)
        val ventBounds = composeRule.onNodeWithText(ventLabel).assertIsDisplayed().getBoundsInRoot()

        assertTrue("多语言风量标签应在步进按钮上方", fanLabelBounds.bottom <= windDownBounds.top + 1.dp)
        assertTrue("风量加按钮不得水平裁切侵入右列", windUpBounds.right <= ventBounds.left)
    }

    @Test
    fun carLaunchHeadingsAndSettingsExposeHeadingSemanticsAndExpandAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AdaptiveScrollColumn {
                            BrandingSection()
                            HowToConnect()
                            SettingSection(
                                title = res(R.string.startup_dpi_title),
                                subtitle = res(R.string.startup_dpi_desc),
                                hint = res(R.string.startup_dpi_hint),
                                currentValueText = "160",
                                manualSeed = "160",
                                presets = listOf(
                                    res(R.string.preset_auto) to 0,
                                    "140" to 140,
                                    res(R.string.preset_dpi_160) to 160,
                                ),
                                selectedPresetValue = 160,
                                onValueChange = {},
                                coerceManualValue = { 160 },
                            )
                            WifiAdbSetupCard()
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.branding_title)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.how_to_connect_title)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.startup_dpi_title)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.wifi_adb_setup_title)).assert(isHeading)

        // 预设按钮在 200% 缩放下不锁死在 30dp，高度自适应增长
        val presetBounds = composeRule.onNodeWithText(res(R.string.preset_auto))
            .performScrollTo()
            .getBoundsInRoot()
        val presetHeight = presetBounds.bottom - presetBounds.top
        assertTrue("200% 缩放下预设按钮高度应 >= 30dp，实际=$presetHeight", presetHeight >= 30.dp)
    }

    @Test
    fun connectionStatusScreensAndManualConnectExposeHeadingsAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AdaptiveScrollColumn {
                            ConnectionStatus(
                                state = CarConnectionService.State.IDLE,
                                modifier = Modifier.size(width = 533.dp, height = 420.dp),
                            )
                            ConnectionStatus(
                                state = CarConnectionService.State.CONNECTING,
                                modifier = Modifier.size(width = 533.dp, height = 200.dp),
                            )
                            ConnectionStatus(
                                state = CarConnectionService.State.CONNECTED,
                                modifier = Modifier.size(width = 533.dp, height = 200.dp),
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.searching_for_phone)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.connecting)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.connected_waiting_for_data)).assert(isHeading)
        composeRule.onNodeWithText(res(R.string.manual_connect_label)).assert(isHeading)
    }

    @Test
    fun persistentNavBarScrollsVerticallyIn333DpHeadUnitAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 240.dp)) {
                        PersistentNavBar(
                            onBack = {},
                            onHome = {},
                            onRecent = {},
                            onDisconnect = {},
                            connected = true,
                            chips = InfoChipList(
                                listOf(
                                    InfoChip(text = "12:30"),
                                    InfoChip(text = "26℃"),
                                    InfoChip(text = "85%"),
                                ),
                            ),
                            inputAvailable = true,
                            inputActive = false,
                            onInput = {},
                        )
                    }
                }
            }
        }

        // 矮屏 + 200% 字体缩放下，导航栏最底部「输入」按键可滚动触达
        composeRule.onNodeWithContentDescription(res(R.string.ime_input_button))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun appTileRendersLongLabelAt200PercentScale() {
        val longName = "高德地图车机导航语音版测试应用"
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 160.dp, height = 200.dp)) {
                        Column {
                            AppTile(
                                data = AppTileData(
                                    packageName = "com.autonavi.minimap",
                                    appName = longName,
                                    category = AppCategory.NAVIGATION,
                                    isPinned = false,
                                ),
                                onClick = {},
                                onUninstall = {},
                                onAppInfo = {},
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(longName).assertIsDisplayed()
    }

    @Test
    fun homeAppGridUninstallDialogExposesHeadingSemantics() {
        val appName = "导航测试"
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        AppGrid(
                            apps = listOf(
                                AppInfo(
                                    packageName = "com.example.nav",
                                    appName = appName,
                                    category = AppCategory.NAVIGATION,
                                    iconPng = ByteArray(0),
                                ),
                            ),
                            pinnedApps = emptySet(),
                            onTogglePin = {},
                            onAppClick = {},
                            onUninstall = {},
                            onAppInfo = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(appName).performTouchInput { longClick() }
        composeRule.onNodeWithText(res(R.string.action_uninstall)).performClick()
        val dialogTitle = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getString(R.string.action_uninstall_confirm_title, appName)
        composeRule.onNodeWithText(dialogTitle).assert(isHeading)
    }

    @Test
    fun connectionStatusScrollsToManualConnectAndValidatesBlankIpAt200PercentScale() {
        val submitted = mutableListOf<String>()
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        ConnectionStatus(
                            state = CarConnectionService.State.IDLE,
                            modifier = Modifier.fillMaxSize(),
                            onManualConnect = { host, _ -> submitted.add(host) },
                        )
                    }
                }
            }
        }

        val ipField = composeRule.onNodeWithText(res(R.string.manual_connect_ip_label))
        val connectButton = composeRule.onNodeWithText(res(R.string.manual_connect_button))
        val blankErrorText = res(R.string.status_blank_host)

        // 333dp 视口 + 200% 字号下可滚动触达输入框与连接按钮
        ipField.performScrollTo().performTextClearance()
        connectButton.performScrollTo().performClick()

        composeRule.onNodeWithText(blankErrorText)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        assertTrue("空白 IP 提交不得触发连接回调", submitted.isEmpty())

        // 输入非空 IP 后立即清除错误并允许提交
        ipField.performScrollTo().performTextInput("192.168.43.1")
        composeRule.onNodeWithText(blankErrorText).assertDoesNotExist()
        connectButton.performScrollTo().performClick()
        assertEquals(listOf("192.168.43.1"), submitted)
    }

    @Test
    fun compactNowPlayingBarExpandsVerticallyAt200PercentScale() {
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 533.dp, height = 333.dp)) {
                        NowPlayingBar(
                            metadata = MediaMetadata(
                                title = "Midnight Highway Symphony",
                                artist = "Electric Horizon Orchestra",
                                album = "",
                                durationMs = 180_000L,
                            ),
                            playbackState = PlaybackState(
                                state = PlaybackState.PLAYING,
                                positionMs = 30_000L,
                            ),
                            onPlayPause = {},
                            onNext = {},
                            onPrevious = {},
                            onCollapse = {},
                            showProgress = false,
                        )
                    }
                }
            }
        }

        val summaryNode = composeRule.onNodeWithText("Midnight Highway Symphony · Electric Horizon Orchestra")
        summaryNode.assertIsDisplayed()
        val bounds = summaryNode.getBoundsInRoot()
        val height = bounds.bottom - bounds.top
        assertTrue("200% 缩放下精简媒体栏曲目文本应正常展开而不被压扁，实际=$height", height >= 24.dp)
        assertTrue(HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP == 52)
    }

    @Test
    fun themeModeSectionButtonsMeet48DpFloorAndScaleAt200PercentFontSize() {
        val isRadioButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 400.dp, height = 333.dp)) {
                        ThemeModeSection(
                            selectedMode = CarThemeMode.DARK,
                            onModeChange = {},
                        )
                    }
                }
            }
        }

        val labels = listOf(
            res(R.string.theme_mode_auto),
            res(R.string.theme_mode_light),
            res(R.string.theme_mode_dark),
        )
        labels.forEach { label ->
            val node = composeRule.onNode(hasText(label) and isRadioButton)
            node.assertIsDisplayed()
            val bounds = node.getBoundsInRoot()
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue("ThemeModeSection 按钮[$label] 宽必须 >= 48dp，实测=$width", width >= 48.dp)
            assertTrue("ThemeModeSection 按钮[$label] 高必须 >= 48dp，实测=$height", height >= 48.dp)
        }
        composeRule.onNode(hasText(res(R.string.theme_mode_dark)) and isRadioButton).assertIsSelected()
    }

    @Test
    fun pairingSasBannerExposesHeadingPoliteLiveRegionDigitByDigitSasAndActions() {
        var confirmed = 0
        var declined = 0
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        composeRule.setContent {
            CarTheme {
                PairingSasBanner(
                    sasCode = "482915",
                    awaitingConfirmation = true,
                    onConfirm = { confirmed++ },
                    onDecline = { declined++ },
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.pairing_sas_title)).assert(isHeading).assertIsDisplayed()
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        val expectedCd = context.getString(R.string.pairing_sas_code_cd, formatSasForSpeech("482915"))
        composeRule.onNodeWithContentDescription(expectedCd).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.pairing_confirm_btn)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(res(R.string.pairing_decline_btn)).assertIsDisplayed().performClick()
        assertEquals(1, confirmed)
        assertEquals(1, declined)
    }

    @Test
    fun carThemePrimaryContainerColorsMeetWcagContrast() {
        fun contrastRatio(fg: Color, bg: Color): Double {
            val l1 = maxOf(fg.luminance(), bg.luminance()).toDouble()
            val l2 = minOf(fg.luminance(), bg.luminance()).toDouble()
            return (l1 + 0.05) / (l2 + 0.05)
        }

        val darkRatio = contrastRatio(CarDark.onPrimaryContainer, CarDark.primaryContainer)
        val lightRatio = contrastRatio(CarLight.onPrimaryContainer, CarLight.primaryContainer)
        assertTrue("CarDark primaryContainer 对比度必须 >= 4.5，实测=$darkRatio", darkRatio >= 4.5)
        assertTrue("CarLight primaryContainer 对比度必须 >= 4.5，实测=$lightRatio", lightRatio >= 4.5)
    }
}
