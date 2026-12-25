package com.dilinkauto.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dilinkauto.desktop.apps.AppEntry
import com.dilinkauto.protocol.AppCategory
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
                        onApplyAndReconnect = { _, _ -> },
                    )
                }
            }
        }

        // 四个小节标题全部暴露 Heading 语义
        listOf("窗口", "画质（改动需重连）", "本机", "手机").forEach { title ->
            composeRule.onNodeWithText(title).assert(isHeading)
        }

        // 200% 缩放下最底部小节可滚动触达
        composeRule.onNodeWithText("手机").performScrollTo().assertIsDisplayed()

        // DPI 输入框在 200% 缩放下不锁死在 72dp，能够扩展容纳数字
        val dpiBounds = composeRule.onNodeWithText("240").getBoundsInRoot()
        val dpiWidth = dpiBounds.right - dpiBounds.left
        assertTrue("DPI 输入框宽度应 >= 72dp，实际=$dpiWidth", dpiWidth >= 72.dp)
    }

    @Test
    fun disconnectRecoveryCardExposesHeadingSemantics() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 640.dp, height = 420.dp)) {
                    DisconnectRecoveryCard(
                        phoneHost = "192.168.43.1",
                        reachedStreaming = false,
                        streamingDurationSeconds = null,
                        error = "连接超时",
                        logNotice = null,
                        onReconnect = {},
                        onOpenLog = {},
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("连接未建立").assert(isHeading).assertIsDisplayed()
        composeRule.onNodeWithText("重新连接").assertIsDisplayed()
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
                    )
                }
            }
        }

        composeRule.onNodeWithText(longName).assertIsDisplayed()
    }
}
