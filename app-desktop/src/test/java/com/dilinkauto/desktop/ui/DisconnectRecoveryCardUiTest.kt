package com.dilinkauto.desktop.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dilinkauto.desktop.SessionChannel
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.protocol.CONNECTION_METHOD_USB_ADB
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * [DisconnectRecoveryCard] 与 [DisplaySettingsView] 的 Compose 交互与视觉回归测试。
 */
class DisconnectRecoveryCardUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `DisconnectRecoveryCard 默认折叠技术详情，点击展开后支持复制与打开日志`() {
        var openSetupCount = 0
        var openLogCount = 0
        var copiedText: String? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 800.dp, height = 640.dp)) {
                    DisconnectRecoveryCard(
                        phoneHost = "192.168.1.42",
                        reachedStreaming = false,
                        streamingDurationSeconds = null,
                        error = SessionError.DeveloperModeDisabled(
                            connectionMethod = CONNECTION_METHOD_USB_ADB,
                            technicalDetail = "未开启 ADB 开发者模式",
                        ),
                        logNotice = null,
                        onReconnect = {},
                        onOpenConnectionSetup = { openSetupCount++ },
                        onOpenLog = { openLogCount++ },
                        onOpenDisplaySettings = {},
                        onCopyDetails = { copiedText = it },
                    )
                }
            }
        }

        composeRule.onNodeWithText("连接未建立").assertIsDisplayed()
        composeRule.onNodeWithText("前往连接页开启").assertIsDisplayed().performClick()
        assertEquals(1, openSetupCount)

        // 默认折叠：不显示技术详情与复制按钮，并向辅助技术声明「已收起」状态
        composeRule.onNodeWithText("展开技术详情 ▸")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已收起"))
        composeRule.onNodeWithText("复制详情").assertDoesNotExist()
        composeRule.onNodeWithText("打开日志文件").assertDoesNotExist()

        // 点击展开：状态切换为「已展开」
        composeRule.onNodeWithText("展开技术详情 ▸").performClick()
        composeRule.onNodeWithText("收起技术详情 ▾")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))

        // 验证复制回调及 1.5s 反馈文案
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("复制详情").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(100L)
        assertTrue("复制内容应包含主机信息", copiedText?.contains("192.168.1.42") == true)
        composeRule.onNodeWithText("已复制").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.onNodeWithText("复制详情").assertIsDisplayed()
        composeRule.mainClock.autoAdvance = true

        // 点击打开日志
        composeRule.onNodeWithText("打开日志文件").assertIsDisplayed().performClick()
        assertEquals(1, openLogCount)
    }

    @Test
    fun `DisconnectRecoveryCard 在重连类错误下提供「重新连接」与「连接设置」按钮`() {
        var reconnectCount = 0
        var openSetupCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 800.dp, height = 640.dp)) {
                    DisconnectRecoveryCard(
                        phoneHost = "192.168.1.42",
                        reachedStreaming = false,
                        streamingDurationSeconds = null,
                        error = SessionError.ConnectionTimeout(
                            channel = SessionChannel.CONTROL,
                            host = "192.168.1.42",
                            port = 9637,
                            timeoutMs = 3_000L,
                            technicalDetail = "connect timeout 3000ms",
                        ),
                        logNotice = null,
                        onReconnect = { reconnectCount++ },
                        onOpenConnectionSetup = { openSetupCount++ },
                        onOpenLog = {},
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("重新连接").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("显示设置").assertIsDisplayed()
        assertEquals(1, reconnectCount)
        // 点击次按钮「连接设置」需能跳到 DesktopView.SETUP（通过 onOpenConnectionSetup 回调）
        composeRule.onNodeWithText("连接设置").assertIsDisplayed().performClick()
        assertEquals(1, openSetupCount)
    }

    @Test
    fun `DisplaySettingsView 不支持保持常亮时展示纯中文提示且不提及 JNA 或 kernel32`() {
        val state = DisplayPanelState(
            phoneHost = "192.168.1.42",
            devMode = false,
            screens = emptyList(),
            fullscreen = false,
            dpi = 240,
            hwaccel = true,
            hardwareInUse = true,
            keepAwake = false,
            keepAwakeSupported = false,
            phoneScreenOn = false,
            phoneScreenEnabled = true,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 720.dp, height = 800.dp)) {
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

        composeRule.onNodeWithText("当前系统不支持保持常亮（仅 Windows 可用）").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("JNA", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("kernel32", substring = true).assertDoesNotExist()
    }

    @Test
    fun `DisconnectRecoveryCard 无头渲染输出非空 PNG`() {
        val outDir = (System.getProperty("screenshotDir") ?: System.getenv("SCREENSHOT_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        outDir?.mkdirs()

        val collapsedBytes = renderRecoveryScene(expanded = false)
        assertTrue("DisconnectRecoveryCard 折叠态渲染输出不应为空", collapsedBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-recovery-card-collapsed.png").writeBytes(collapsedBytes) }

        val expandedBytes = renderRecoveryScene(expanded = true)
        assertTrue("DisconnectRecoveryCard 展开态渲染输出不应为空", expandedBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-recovery-card-expanded.png").writeBytes(expandedBytes) }
    }

    private fun renderRecoveryScene(expanded: Boolean): ByteArray = renderScene(1280, 800) {
        CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.MIRROR,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                )
                Box(Modifier.fillMaxSize()) {
                    DisconnectRecoveryCard(
                        phoneHost = "192.168.1.42",
                        reachedStreaming = false,
                        streamingDurationSeconds = null,
                        error = SessionError.DeveloperModeDisabled(
                            connectionMethod = CONNECTION_METHOD_USB_ADB,
                            technicalDetail = "未开启 ADB 开发者模式",
                        ),
                        logNotice = null,
                        onReconnect = {},
                        onOpenConnectionSetup = {},
                        onOpenLog = {},
                        onOpenDisplaySettings = {},
                        modifier = Modifier.fillMaxSize(),
                        initialDetailsExpanded = expanded,
                    )
                }
            }
        }
    }

    private fun renderScene(
        width: Int,
        height: Int,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): ByteArray {
        val scene = ImageComposeScene(
            width = width,
            height = height,
            density = Density(1f),
            content = content,
        )
        return try {
            val image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("PNG 编码失败")
            data.bytes
        } finally {
            scene.close()
        }
    }
}
