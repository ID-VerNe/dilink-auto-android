package com.dilinkauto.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dilinkauto.desktop.DesktopApp
import com.dilinkauto.desktop.SessionChannel
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.config.ProbeResult
import com.dilinkauto.protocol.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 桌面端共享卡片无障碍原语回归测试，覆盖全部 10 项 WCAG 2.2 Level A / AA 验收标准：
 * - SC 4.1.2 / 2.4.3 / 2.5.8：按钮 Role.Button、禁用态、单焦点停靠 Role.Switch、>= 24dp 触控高度
 * - SC 4.1.3：5 处动态状态/错误提示的 Assertive / Polite 实时区域
 * - SC 1.3.1 / 1.1.1：卡片与小节 Heading 语义、装饰性符号从语义树排除
 * - SC 1.4.1：ConnectionStepsStrip 步骤语义状态（已完成 / 进行中 / 待处理）
 * - SC 1.4.4 / 1.4.10：200% 字体缩放与窄视口纵向滚动、按钮自动换行与零裁切
 */
class DesktopCardsAccessibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val hasButtonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val hasSwitchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private fun hasLiveRegion(mode: LiveRegionMode) =
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, mode)

    private fun hasStateDescription(expected: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    @Test
    fun connectionSetupExposesHeadingsRolesSingleSwitchStopAndHidesDecorativeChevron() {
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 760.dp)) {
                ConnectionSetupView(
                    initialHost = "",
                    initialDevMode = false,
                    recentHosts = listOf("192.168.43.1", "192.168.1.104"),
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                )
            }
        }

        // 标题与小节标题暴露 Heading 语义
        composeRule.onNodeWithText("连接手机").assert(isHeading)
        composeRule.onNodeWithText("最近连接").assert(isHeading)

        // 禁用态的「测试连接」与「连接」仍保留 Role.Button 且声明禁用态
        composeRule.onNodeWithText("测试连接").assert(hasButtonRole).assertIsNotEnabled()
        composeRule.onNodeWithText("连接").assert(hasButtonRole).assertIsNotEnabled()

        // 最近连接行与「打开显示设置」暴露 Role.Button 且高度 >= 24dp
        val recentHostNode = composeRule.onNodeWithText("192.168.43.1")
        recentHostNode.assert(hasButtonRole)
        val recentBounds = recentHostNode.getBoundsInRoot()
        assertTrue(
            "最近连接行高度应 >= 24dp，实际=${recentBounds.bottom - recentBounds.top}",
            (recentBounds.bottom - recentBounds.top) >= 24.dp,
        )

        val displayLinkNode = composeRule.onNodeWithText("打开显示设置")
        displayLinkNode.assert(hasButtonRole)
        val displayLinkBounds = displayLinkNode.getBoundsInRoot()
        assertTrue(
            "打开显示设置按钮高度应 >= 24dp，实际=${displayLinkBounds.bottom - displayLinkBounds.top}",
            (displayLinkBounds.bottom - displayLinkBounds.top) >= 24.dp,
        )

        // 装饰性右箭头「›」必须从语义树排除
        composeRule.onAllNodesWithText("›").assertCountEquals(0)

        // ADB 开关行是唯一 Role.Switch 节点（无重复 Tab 停靠），支持切换状态且高度 >= 24dp
        composeRule.onAllNodes(hasSwitchRole).assertCountEquals(1)
        val switchRow = composeRule.onNodeWithText("启用 ADB 开发者模式", substring = true)
        switchRow.assert(hasSwitchRole)
        switchRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        val switchBounds = switchRow.getBoundsInRoot()
        assertTrue(
            "ADB 开关行高度应 >= 24dp，实际=${switchBounds.bottom - switchBounds.top}",
            (switchBounds.bottom - switchBounds.top) >= 24.dp,
        )
        switchRow.performClick()
        switchRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        composeRule.onNodeWithText("adb.exe", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("电脑端调试工具", substring = true).assertIsDisplayed()
    }

    @Test
    fun standaloneToggleSwitchMeets24DpMinimumHeight() {
        composeRule.setContent {
            Box(Modifier.size(width = 200.dp, height = 80.dp)) {
                ToggleSwitch(checked = false, onCheckedChange = {})
            }
        }

        val toggleNode = composeRule.onNode(hasSwitchRole)
        val bounds = toggleNode.getBoundsInRoot()
        assertTrue("ToggleSwitch 宽度应 >= 44dp，实际=${bounds.right - bounds.left}", (bounds.right - bounds.left) >= 44.dp)
        assertTrue("ToggleSwitch 高度应 >= 24dp，实际=${bounds.bottom - bounds.top}", (bounds.bottom - bounds.top) >= 24.dp)
    }

    @Test
    fun connectionSetupLiveRegionsCoverValidationAndAllProbeStates() {
        // 1. validationError -> Assertive
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 760.dp)) {
                ConnectionSetupView(
                    initialHost = "invalid host!",
                    initialDevMode = false,
                    recentHosts = emptyList(),
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                )
            }
        }
        composeRule.onNodeWithText("测试连接").performClick()
        composeRule.onNode(hasLiveRegion(LiveRegionMode.Assertive)).assertIsDisplayed()
    }

    @Test
    fun connectionSetupProbeTestingAndReachableExposePoliteWhileUnreachableExposesAssertive() {
        // Testing -> Polite
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 760.dp)) {
                ConnectionSetupView(
                    initialHost = "192.168.43.1",
                    initialDevMode = false,
                    recentHosts = emptyList(),
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                    initialProbeState = ConnectionProbeUiState.Testing("192.168.43.1"),
                )
            }
        }
        composeRule.onNodeWithText("正在检测端口", substring = true)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun connectionSetupProbeReachableExposesPolite() {
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 760.dp)) {
                ConnectionSetupView(
                    initialHost = "192.168.43.1",
                    initialDevMode = false,
                    recentHosts = emptyList(),
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                    initialProbeState = ConnectionProbeUiState.Done(
                        ProbeResult.Reachable(port = 9637, latencyMs = 8),
                    ),
                )
            }
        }
        composeRule.onNodeWithText("可达", substring = true)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun connectionSetupProbeUnreachableExposesAssertive() {
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 760.dp)) {
                ConnectionSetupView(
                    initialHost = "192.168.43.1",
                    initialDevMode = false,
                    recentHosts = emptyList(),
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                    initialProbeState = ConnectionProbeUiState.Done(
                        ProbeResult.Unreachable(port = 9637, reason = "连接被拒绝"),
                    ),
                )
            }
        }
        composeRule.onNodeWithText("不可达", substring = true)
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
    }

    @Test
    fun displaySettingsShowsReadOnlySummaryUsesSwitchesAndPoliteDpiClampNotice() {
        val state = DisplayPanelState(
            phoneHost = "192.168.43.1",
            devMode = true,
            screens = emptyList(),
            fullscreen = false,
            dpi = 240,
            hwaccel = true,
            hardwareInUse = true,
            keepAwake = false,
            keepAwakeSupported = true,
            phoneScreenOn = false,
            phoneScreenEnabled = false,
        )
        composeRule.setContent {
            Box(Modifier.size(width = 640.dp, height = 720.dp)) {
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

        // 只读连接摘要与「连接设置」跳转按钮
        composeRule.onNodeWithText("当前主机：192.168.43.1").assertIsDisplayed()
        composeRule.onNodeWithText("ADB 开发者模式：已开启").assertIsDisplayed()
        composeRule.onNodeWithText("连接设置").assert(hasButtonRole).assertIsDisplayed()

        // 四个开关统一采用 LabeledToggleRow (Role.Switch)，手机屏幕在输入未就绪时禁用
        composeRule.onAllNodes(hasSwitchRole).assertCountEquals(4)
        composeRule.onNodeWithText("显示手机屏幕", substring = true)
            .performScrollTo()
            .assert(hasSwitchRole)
            .assertIsNotEnabled()

        // 无内部工程术语残留
        composeRule.onNodeWithText("adb.exe", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("D3D11VA", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("越界会被夹紧", substring = true).assertDoesNotExist()

        // 越界 DPI 触发 Polite 实时区域提示
        val dpiField = composeRule.onNodeWithContentDescription(dpiOverrideLabel()).performScrollTo()
        dpiField.performTextClearance()
        dpiField.performTextInput("999")
        composeRule.onNodeWithText("应用时将自动调整为 480", substring = true)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertIsDisplayed()
    }

    @Test
    fun stagedLoadingViewExposesHeadingHidesBadgeGlyphAndAnnouncesStepStates() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 480.dp)) {
                StagedLoadingView(
                    phoneHost = "192.168.43.1",
                    sessionState = SessionState.WAITING_VD,
                    firstFrameReceived = false,
                    sessionGeneration = 1,
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        // 标题暴露 Heading 语义，装饰性符号「◌」从语义树排除
        composeRule.onNodeWithText("正在建立镜像连接").assert(isHeading)
        composeRule.onAllNodesWithText("◌").assertCountEquals(0)

        // 四步进度条通过语义 stateDescription 区分已完成 / 进行中 / 待处理
        composeRule.onNodeWithText("连接").assert(hasStateDescription("已完成"))
        composeRule.onNodeWithText("握手").assert(hasStateDescription("已完成"))
        composeRule.onNodeWithText("虚拟显示").assert(hasStateDescription("进行中"))
        composeRule.onNodeWithText("首帧画面").assert(hasStateDescription("待处理"))
    }

    @Test
    fun disconnectRecoveryCardExposesHeadingButtonRolesWrapsAndScrollsAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 360.dp)) {
                    DisconnectRecoveryCard(
                        phoneHost = "192.168.43.1",
                        reachedStreaming = true,
                        streamingDurationSeconds = 95L,
                        error = SessionError.ChannelDisconnected(
                            channel = SessionChannel.CONTROL,
                            technicalDetail = "控制通道连接超时",
                        ),
                        logNotice = null,
                        onReconnect = {},
                        onOpenConnectionSetup = {},
                        onOpenLog = {},
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("连接已中断").assert(isHeading)
        composeRule.onAllNodesWithText("!").assertCountEquals(0)

        val reconnect = composeRule.onNodeWithText("重新连接").performScrollTo()
        val connect = composeRule.onNodeWithText("连接设置").performScrollTo()
        val settings = composeRule.onNodeWithText("显示设置").performScrollTo()

        reconnect.assert(hasButtonRole).assertIsDisplayed()
        connect.assert(hasButtonRole).assertIsDisplayed()
        settings.assert(hasButtonRole).assertIsDisplayed()

        // 窄视口 + 200% 字体缩放下，恢复按钮通过 FlowRow 自动折行（不横向溢出 320dp）
        val reconnectBounds = reconnect.getBoundsInRoot()
        val settingsBounds = settings.getBoundsInRoot()
        val reconnectHeight = reconnectBounds.bottom - reconnectBounds.top
        assertTrue(
            "按钮右边界不得溢出 320dp 视口，实际=${reconnectBounds.right}",
            reconnectBounds.right <= 320.dp,
        )
        assertTrue(
            "后续按钮应自动折行到下一行，实际 top=${settingsBounds.top} vs first top=${reconnectBounds.top}",
            settingsBounds.top > reconnectBounds.top,
        )
        assertTrue(
            "200% 缩放下按钮高度应扩展至 > 40dp 避免文字裁切，实际=$reconnectHeight",
            reconnectHeight > 40.dp,
        )
    }

    @Test
    fun selfHealRecoveryCardExposesHeadingButtonRolesWrapsAndScrollsAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 360.dp)) {
                    SelfHealRecoveryCard(
                        alert = DesktopApp.SelfHealAlert(
                            reason = DesktopApp.SelfHealReason.SUSTAINED_BLACK_SCREEN,
                            attemptsExhausted = 2,
                        ),
                        logNotice = null,
                        onReconnect = {},
                        onOpenLog = {},
                        onContinueWatching = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("自动恢复已达上限").assert(isHeading)
        composeRule.onAllNodesWithText("!").assertCountEquals(0)
        composeRule.onNodeWithText("desktop.log", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("打开日志查看详情", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("握手").assertDoesNotExist()
        composeRule.onNodeWithText("虚拟显示").assertDoesNotExist()
        composeRule.onNodeWithText("首帧画面").assertDoesNotExist()

        val reconnect = composeRule.onNodeWithText("重新连接").performScrollTo()
        val openLog = composeRule.onNodeWithText("打开日志").performScrollTo()
        val continueWatch = composeRule.onNodeWithText("继续观看").performScrollTo()

        reconnect.assert(hasButtonRole).assertIsDisplayed()
        openLog.assert(hasButtonRole).assertIsDisplayed()
        continueWatch.assert(hasButtonRole).assertIsDisplayed()

        val reconnectBounds = reconnect.getBoundsInRoot()
        val continueBounds = continueWatch.getBoundsInRoot()
        assertTrue("按钮右边界不得溢出 320dp 视口，实际=${continueBounds.right}", continueBounds.right <= 320.dp)
        assertTrue("第三个按钮应自动折行到下一行", continueBounds.top > reconnectBounds.top)
    }

    @Test
    fun disconnectedIdleCardIsNeutralPoliteAndOmitsStepsAndTechnicalDetails() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 320.dp, height = 360.dp)) {
                    DisconnectedIdleCard(
                        phoneHost = "192.168.43.1",
                        onReconnect = {},
                        onOpenConnectionSetup = {},
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("已主动断开连接").assert(isHeading)
        composeRule.onNodeWithText("192.168.43.1", substring = true)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        composeRule.onAllNodes(hasLiveRegion(LiveRegionMode.Assertive)).assertCountEquals(0)
        composeRule.onAllNodesWithText("!").assertCountEquals(0)
        composeRule.onNodeWithText("握手").assertDoesNotExist()
        composeRule.onNodeWithText("虚拟显示").assertDoesNotExist()
        composeRule.onNodeWithText("首帧画面").assertDoesNotExist()
        composeRule.onNodeWithText("展开技术详情 ▸").assertDoesNotExist()

        val reconnect = composeRule.onNodeWithText("重新连接").performScrollTo()
        val setup = composeRule.onNodeWithText("连接设置").performScrollTo()
        val display = composeRule.onNodeWithText("显示设置").performScrollTo()
        reconnect.assert(hasButtonRole).assertIsDisplayed()
        setup.assert(hasButtonRole).assertIsDisplayed()
        display.assert(hasButtonRole).assertIsDisplayed()
    }

    @Test
    fun textInputFieldAndActionButtonExpandWithoutClippingAt200PercentScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = 480.dp, height = 240.dp)) {
                    TextInputField(
                        value = "192.168.43.1",
                        onValueChange = {},
                        contentDescription = "手机 IP 地址",
                        modifier = Modifier.testTag("text-input"),
                    )
                }
            }
        }

        val inputBounds = composeRule.onNodeWithTag("text-input").getBoundsInRoot()
        val inputHeight = inputBounds.bottom - inputBounds.top
        assertTrue("200% 缩放下 TextInputField 高度应大于 40dp 避免裁切，实际=$inputHeight", inputHeight > 40.dp)
    }

    @Test
    fun connectionSetupSupportsPairedPhonesTwoStepRevocationAndImmediateDevModeToggle() {
        val revoked = mutableListOf<String>()
        val devModes = mutableListOf<Boolean>()
        val fp = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val peers = listOf(
            PairedDevice(fingerprintSha256 = fp, deviceName = "Xiaomi 14 Pro", pairedAtMs = 1_760_000_000_000L),
        )

        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 800.dp)) {
                ConnectionSetupView(
                    initialHost = "192.168.43.1",
                    initialDevMode = false,
                    recentHosts = emptyList(),
                    pairedDevices = peers,
                    onDevModeChange = { devModes += it },
                    onRevokePairedDevice = { revoked += it },
                    onConnect = { _, _ -> },
                    onOpenDisplaySettings = {},
                )
            }
        }

        // ADB 开关切换立即触发 onDevModeChange 持久化
        composeRule.onNodeWithText("启用 ADB 开发者模式", substring = true).performClick()
        assertEquals(listOf(true), devModes)

        // 已配对手机列表支持两步内联确认取消配对
        composeRule.onNodeWithText("已配对手机").performScrollTo().assert(isHeading).assertIsDisplayed()
        composeRule.onNodeWithText("Xiaomi 14 Pro").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("取消配对").performScrollTo().assert(hasButtonRole).performClick()
        composeRule.onNodeWithText("确认取消").performScrollTo().assert(hasButtonRole).assertIsDisplayed()
        composeRule.onNodeWithText("取消").performScrollTo().assert(hasButtonRole).performClick()
        assertTrue("点击取消不得触发撤销回调", revoked.isEmpty())

        composeRule.onNodeWithText("取消配对").performScrollTo().performClick()
        composeRule.onNodeWithText("确认取消").performScrollTo().performClick()
        assertEquals(listOf(fp), revoked)
    }

    @Test
    fun pairingSasPanelExposesAssertiveLiveRegionAndCountdown() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.size(width = 800.dp, height = 640.dp)) {
                StagedLoadingView(
                    phoneHost = "192.168.43.1",
                    sessionState = SessionState.HANDSHAKING,
                    firstFrameReceived = false,
                    sessionGeneration = 1,
                    pairingSasCode = "482913",
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithContentDescription("正在等待手机确认配对", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("482 913").assertIsDisplayed()
        composeRule.onNodeWithText("剩余 60s", substring = true).assertIsDisplayed()
        composeRule.onNode(hasLiveRegion(LiveRegionMode.Assertive)).assertIsDisplayed()
    }
}
