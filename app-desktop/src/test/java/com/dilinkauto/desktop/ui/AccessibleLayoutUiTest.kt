package com.dilinkauto.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dilinkauto.desktop.apps.AppEntry
import com.dilinkauto.protocol.AppCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 桌面端 200% 字体缩放与标题语义回归测试（WCAG 2.2 SC 1.3.1 / 1.4.4 / 1.4.10）。
 */
class AccessibleLayoutUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun displaySettingsExposesAllFourHeadingsAndExpandsDpiFieldAt200PercentScale() {
        val state = DisplayPanelState(
            phoneHost = "192.168.43.1",
            devMode = false,
            screens = emptyList(),
            fullscreen = false,
            dpi = 240,
            hwaccel = true,
            hardwareInUse = true,
            keepAwake = true,
            keepAwakeSupported = true,
            phoneScreenOn = false,
            phoneScreenHint = null,
            phoneScreenEnabled = true,
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 640.dp, height = 360.dp)) {
                    DisplaySettingsView(
                        state = state,
                        onToggleFullscreen = {},
                        onMoveToScreen = {},
                        onToggleKeepAwake = {},
                        onTogglePhoneScreen = {},
                        onOpenConnectionSetup = {},
                        onApplyAndReconnect = { _, _ -> },
                    )
                }
            }
        }

        // 主标题与五个小节标题全部暴露 Heading 语义
        listOf("显示设置", "连接", "窗口", "画质（改动已自动保存）", "本机", "手机").forEach { title ->
            composeRule.onNodeWithText(title).assert(isHeading)
        }

        // 200% 缩放下最底部小节可滚动触达
        composeRule.onNodeWithText("手机").performScrollTo().assertIsDisplayed()

        // DPI 输入框在 200% 缩放下不锁死在 72dp，能够扩展容纳数字（先滚入视口，避免裁剪后宽度为 0）
        val dpiNode = composeRule.onNodeWithText("240").performScrollTo()
        val dpiBounds = dpiNode.getBoundsInRoot()
        val dpiWidth = dpiBounds.right - dpiBounds.left
        assertTrue("DPI 输入框宽度应 >= 72dp，实际=$dpiWidth", dpiWidth >= 72.dp)
    }

    @Test
    fun appGridToolbarReflowsWithoutHorizontalScrollAt320DpAnd200PercentScale() {
        val apps = listOf(
            AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION, null),
            AppEntry("com.tencent.qqmusic", "QQ音乐", AppCategory.MUSIC, null),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 640.dp)) {
                    AppGridView(
                        apps = apps,
                        onLaunch = {},
                    )
                }
            }
        }

        val searchNode = composeRule.onNodeWithContentDescription("搜索应用")
        searchNode.assertIsDisplayed()
        val searchBounds = searchNode.getBoundsInRoot()
        assertTrue("搜索框右边界不得溢出 320dp 视口，实际=${searchBounds.right}", searchBounds.right <= 320.dp)

        val chipBounds = AppCategoryFilter.entries.map { filter ->
            val node = composeRule.onNodeWithText(filter.label)
            node.assertIsDisplayed()
            val bounds = node.getBoundsInRoot()
            assertTrue(
                "分类芯片「${filter.label}」右边界不得溢出 320dp 视口，实际=${bounds.right}",
                bounds.right <= 320.dp,
            )
            bounds
        }
        assertTrue(
            "320dp + 200% 缩放下 5 个分类芯片应纵向折行，首尾芯片 top 应不同",
            chipBounds.last().top > chipBounds.first().top,
        )
    }

    @Test
    fun appGridEmptyStateCardScrollsToActionButtonInShortViewportAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 220.dp)) {
                    AppGridView(
                        apps = emptyList(),
                        onLaunch = {},
                        connectionState = DesktopConnectionUiState.Unconfigured,
                    )
                }
            }
        }

        composeRule.onNodeWithText("尚未配置手机主机").assert(isHeading)
        composeRule.onNodeWithText("连接设置").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun displaySettingsSavesDpiAndHwaccelImmediatelyAndShowsReconnectBannerOnlyWhenPending() {
        var toggledHwaccel: Boolean? = null
        var reconnectClicks = 0
        var panelState by mutableStateOf(
            DisplayPanelState(
                phoneHost = "192.168.43.1",
                devMode = false,
                screens = emptyList(),
                fullscreen = false,
                dpi = 240,
                hwaccel = true,
                hardwareInUse = true,
                decodeStatus = DecodeStatus.HARDWARE_ACTIVE,
                hasPendingQualityReconnect = false,
                keepAwake = false,
                keepAwakeSupported = true,
                phoneScreenOn = false,
                phoneScreenEnabled = false,
            ),
        )
        composeRule.setContent {
            Box(Modifier.size(width = 640.dp, height = 800.dp)) {
                DisplaySettingsView(
                    state = panelState,
                    onToggleFullscreen = {},
                    onMoveToScreen = {},
                    onToggleKeepAwake = {},
                    onTogglePhoneScreen = {},
                    onOpenConnectionSetup = {},
                    onCommitDpi = { dpi -> panelState = panelState.copy(dpi = dpi, hasPendingQualityReconnect = true) },
                    onToggleHwaccel = { hwaccel ->
                        toggledHwaccel = hwaccel
                        panelState = panelState.copy(hwaccel = hwaccel, hasPendingQualityReconnect = true)
                    },
                    onApplyAndReconnect = { _, _ -> reconnectClicks++ },
                )
            }
        }
        composeRule.onNodeWithText("立即重连").assertDoesNotExist()
        composeRule.onNodeWithText("当前解码：硬解").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("硬件加速解码", substring = true).performScrollTo().performClick()
        assertEquals(false, toggledHwaccel)
        composeRule.onNodeWithText("立即重连").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, reconnectClicks)
        val dpiField = composeRule.onNodeWithContentDescription(dpiOverrideLabel()).performScrollTo()
        dpiField.performTextClearance()
        dpiField.performTextInput("999")
        composeRule.onNodeWithText("将自动调整为 480", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        panelState = panelState.copy(
            phoneHost = "",
            dpi = 320,
            hwaccel = true,
            decodeStatus = DecodeStatus.OFFLINE,
            hasPendingQualityReconnect = false,
        )
        composeRule.onNodeWithText("320").assertIsDisplayed()
        composeRule.onNodeWithText("当前解码：未连接（已偏好硬件加速解码）").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("回退为软解", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("立即重连").assertDoesNotExist()
    }

    @Test
    fun appSearchFieldKeepsPersistentVisibleLabelAfterTypingAt320DpAnd200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 640.dp)) {
                    AppGridView(
                        apps = listOf(AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION)),
                        onLaunch = {},
                        connectionState = deriveDesktopConnectionUiState(
                            phoneHost = "192.168.43.1",
                            hasSession = true,
                            sessionState = com.dilinkauto.desktop.SessionState.STREAMING,
                            firstFrameReceived = true,
                            inputConnected = true,
                        ),
                    )
                }
            }
        }

        // 未输入前，可见标签「搜索应用」与占位提示「输入应用名筛选」均展示
        composeRule.onNodeWithText("搜索应用").assertIsDisplayed()
        composeRule.onNodeWithText("输入应用名筛选").assertIsDisplayed()

        // 输入内容后，占位提示消失但持久化标签「搜索应用」依然可见且不溢出 320dp 宽度
        val searchField = composeRule.onNodeWithContentDescription("搜索应用")
        searchField.performTextInput("高德")
        composeRule.onNodeWithText("输入应用名筛选").assertDoesNotExist()
        val labelNode = composeRule.onNodeWithText("搜索应用").assertIsDisplayed()
        val bounds = labelNode.getBoundsInRoot()
        assertTrue("320dp + 200% 缩放下搜索标签不应超出右边界，实际 right=${bounds.right}", bounds.right <= 320.dp)
    }

    @Test
    fun navRailScrollsVerticallyInShortViewportAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 220.dp)) {
                    NavRail(
                        view = DesktopView.MIRROR,
                        onSelectView = {},
                        onGoHome = {},
                        onGoBack = {},
                        onGoRecent = {},
                    )
                }
            }
        }

        // 矮视口 + 200% 字体缩放下，底部「最近」按钮可通过纵向滚动触达
        composeRule.onNodeWithText("最近").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun checkRowIndicatorGrowsPast16DpWithoutClippingAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 480.dp, height = 160.dp)) {
                    CheckRow(
                        label = "全屏（F11）",
                        checked = true,
                        onCheckedChange = {},
                    )
                }
            }
        }

        val checkBounds = composeRule.onNodeWithText("✓").getBoundsInRoot()
        val checkHeight = checkBounds.bottom - checkBounds.top
        assertTrue("200% 缩放下勾选框高度应大于 16dp 以防裁切，实际=$checkHeight", checkHeight > 16.dp)
    }

    @Test
    fun appGridViewDisplaysLongAppLabelAt200PercentScale() {
        val longName = "非常长的导航地图与语音助手应用名称测试"
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 480.dp, height = 320.dp)) {
                    AppGridView(
                        apps = listOf(AppEntry("com.example.nav", longName, AppCategory.NAVIGATION, null)),
                        onLaunch = {},
                        connectionState = deriveDesktopConnectionUiState(
                            phoneHost = "192.168.43.1",
                            hasSession = true,
                            sessionState = com.dilinkauto.desktop.SessionState.STREAMING,
                            firstFrameReceived = true,
                            inputConnected = true,
                        ),
                    )
                }
            }
        }

        composeRule.onNodeWithText(longName).assertIsDisplayed()
    }
}
