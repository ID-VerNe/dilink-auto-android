package com.dilinkauto.desktop.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.awt.event.KeyEvent as AwtKeyEvent

/**
 * 桌面窗口级快捷键路由（`onPreviewKeyEvent`）与连接/显示表单回车提交测试。
 */
@OptIn(ExperimentalTestApi::class)
class DesktopWindowShortcutsAndFormsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Esc 优先关闭已展开的快捷键面板而不触发返回`() {
        var closedDrawer = 0
        var backCount = 0
        val actions = WindowShortcutActions(
            onToggleFullscreen = {},
            onToggleShortcuts = {},
            onCloseShortcuts = { closedDrawer++ },
            onGoBack = { backCount++ },
            onGoHome = {},
        )

        val consumed = handleDesktopWindowPreviewKeyEvent(
            key = Key.Escape,
            eventType = KeyEventType.KeyDown,
            isAltPressed = false,
            state = WindowShortcutState(
                view = DesktopView.MIRROR,
                shortcutsOpen = true,
                isTextInputFocused = false,
            ),
            actions = actions,
        )

        assertTrue(consumed)
        assertEquals(1, closedDrawer)
        assertEquals(0, backCount)
    }

    @Test
    fun `镜像页且抽屉关闭且无输入框聚焦时 Esc 触发返回、Alt+Home 触发主页`() {
        var backCount = 0
        var homeCount = 0
        val actions = WindowShortcutActions(
            onToggleFullscreen = {},
            onToggleShortcuts = {},
            onCloseShortcuts = {},
            onGoBack = { backCount++ },
            onGoHome = { homeCount++ },
        )
        val mirrorIdle = WindowShortcutState(
            view = DesktopView.MIRROR,
            shortcutsOpen = false,
            isTextInputFocused = false,
        )

        assertTrue(
            handleDesktopWindowPreviewKeyEvent(
                key = Key.Escape,
                eventType = KeyEventType.KeyDown,
                isAltPressed = false,
                state = mirrorIdle,
                actions = actions,
            ),
        )
        assertTrue(
            handleDesktopWindowPreviewKeyEvent(
                key = Key.MoveHome,
                eventType = KeyEventType.KeyDown,
                isAltPressed = true,
                state = mirrorIdle,
                actions = actions,
            ),
        )
        // 单独按 Home 或 KeyUp 不得误触发
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(
                key = Key.MoveHome,
                eventType = KeyEventType.KeyDown,
                isAltPressed = false,
                state = mirrorIdle,
                actions = actions,
            ),
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(
                key = Key.Escape,
                eventType = KeyEventType.KeyUp,
                isAltPressed = false,
                state = mirrorIdle,
                actions = actions,
            ),
        )

        assertEquals(1, backCount)
        assertEquals(1, homeCount)
    }

    @Test
    fun `文本输入框聚焦或非镜像页时不劫持 Esc、Alt+Home 与 Enter，F11 和 F1 全视图可用`() {
        var fullscreenCount = 0
        var shortcutsToggleCount = 0
        var backCount = 0
        var homeCount = 0
        val actions = WindowShortcutActions(
            onToggleFullscreen = { fullscreenCount++ },
            onToggleShortcuts = { shortcutsToggleCount++ },
            onCloseShortcuts = {},
            onGoBack = { backCount++ },
            onGoHome = { homeCount++ },
        )

        val focusedInputState = WindowShortcutState(
            view = DesktopView.MIRROR,
            shortcutsOpen = false,
            isTextInputFocused = true,
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(Key.Escape, KeyEventType.KeyDown, false, focusedInputState, actions),
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(Key.MoveHome, KeyEventType.KeyDown, true, focusedInputState, actions),
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(Key.Enter, KeyEventType.KeyDown, false, focusedInputState, actions),
        )

        val setupState = WindowShortcutState(
            view = DesktopView.SETUP,
            shortcutsOpen = false,
            isTextInputFocused = false,
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(Key.Escape, KeyEventType.KeyDown, false, setupState, actions),
        )
        assertFalse(
            handleDesktopWindowPreviewKeyEvent(Key.MoveHome, KeyEventType.KeyDown, true, setupState, actions),
        )

        DesktopView.entries.forEach { currentView ->
            val state = WindowShortcutState(view = currentView, shortcutsOpen = false, isTextInputFocused = false)
            assertTrue(handleDesktopWindowPreviewKeyEvent(Key.F11, KeyEventType.KeyDown, false, state, actions))
            assertTrue(handleDesktopWindowPreviewKeyEvent(Key.F1, KeyEventType.KeyDown, false, state, actions))
        }

        assertEquals(0, backCount)
        assertEquals(0, homeCount)
        assertEquals(DesktopView.entries.size, fullscreenCount)
        assertEquals(DesktopView.entries.size, shortcutsToggleCount)
    }

    @Test
    fun `ConnectionSetupView 在无效主机按 Enter 显示校验错误，有效主机按 Enter 提交连接`() {
        val submitted = mutableListOf<Pair<String, Boolean>>()
        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 720.dp, height = 640.dp)) {
                    ConnectionSetupView(
                        initialHost = "192.168.1.999",
                        initialDevMode = true,
                        recentHosts = emptyList(),
                        onConnect = { host, devMode -> submitted += host to devMode },
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        val hostField = composeRule.onNodeWithContentDescription("手机 IP 地址")
        hostField.performClick()
        hostField.performKeyPress(enterKeyEvent())
        assertTrue("无效主机按 Enter 不得触发 onConnect", submitted.isEmpty())
        composeRule.onNodeWithText("请输入有效的 IPv4 地址（例如 192.168.43.1）").assertIsDisplayed()
    }

    @Test
    fun `ConnectionSetupView 有效主机按 Enter 直接触发 onConnect`() {
        val submitted = mutableListOf<Pair<String, Boolean>>()
        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 720.dp, height = 640.dp)) {
                    ConnectionSetupView(
                        initialHost = "192.168.43.1",
                        initialDevMode = true,
                        recentHosts = emptyList(),
                        onConnect = { host, devMode -> submitted += host to devMode },
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }

        val hostField = composeRule.onNodeWithContentDescription("手机 IP 地址")
        hostField.performClick()
        hostField.performTextClearance()
        hostField.performTextInput("192.168.43.88")
        hostField.performKeyPress(enterKeyEvent())
        assertEquals(listOf("192.168.43.88" to true), submitted)
    }

    @Test
    fun `DisplaySettingsView DPI 输入框按 Enter 夹紧并立即保存，不自动触发重连`() {
        val committed = mutableListOf<Int>()
        val applied = mutableListOf<Pair<Int, Boolean>>()
        val state = DisplayPanelState(
            phoneHost = "192.168.43.1",
            devMode = false,
            screens = emptyList(),
            fullscreen = false,
            dpi = 240,
            hwaccel = true,
            hardwareInUse = true,
            decodeStatus = DecodeStatus.HARDWARE_ACTIVE,
            keepAwake = true,
            keepAwakeSupported = true,
            phoneScreenOn = false,
            phoneScreenEnabled = true,
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 720.dp, height = 800.dp)) {
                    DisplaySettingsView(
                        state = state,
                        onToggleFullscreen = {},
                        onMoveToScreen = {},
                        onToggleKeepAwake = {},
                        onTogglePhoneScreen = {},
                        onOpenConnectionSetup = {},
                        onCommitDpi = { committed += it },
                        onApplyAndReconnect = { dpi, hwaccel -> applied += dpi to hwaccel },
                    )
                }
            }
        }

        val dpiField = composeRule.onNodeWithContentDescription(dpiOverrideLabel())
        dpiField.performClick()
        dpiField.performTextClearance()
        dpiField.performTextInput("999")
        dpiField.performKeyPress(enterKeyEvent())
        assertEquals(listOf(480), committed)
        assertTrue("按 Enter 仅立即持久化 DPI，不自动强制重连", applied.isEmpty())
    }

    @Test
    fun `DisplaySettingsView 离线未配置主机时 DPI 输入框按 Enter 仍可离线保存且不触发重连`() {
        val committed = mutableListOf<Int>()
        val applied = mutableListOf<Pair<Int, Boolean>>()
        val state = DisplayPanelState(
            phoneHost = "bad host",
            devMode = false,
            screens = emptyList(),
            fullscreen = false,
            dpi = 240,
            hwaccel = true,
            hardwareInUse = false,
            decodeStatus = DecodeStatus.OFFLINE,
            keepAwake = false,
            keepAwakeSupported = true,
            phoneScreenOn = false,
            phoneScreenEnabled = false,
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Box(Modifier.size(width = 720.dp, height = 800.dp)) {
                    DisplaySettingsView(
                        state = state,
                        onToggleFullscreen = {},
                        onMoveToScreen = {},
                        onToggleKeepAwake = {},
                        onTogglePhoneScreen = {},
                        onOpenConnectionSetup = {},
                        onCommitDpi = { committed += it },
                        onApplyAndReconnect = { dpi, hwaccel -> applied += dpi to hwaccel },
                    )
                }
            }
        }

        val dpiField = composeRule.onNodeWithContentDescription(dpiOverrideLabel())
        dpiField.performClick()
        dpiField.performTextClearance()
        dpiField.performTextInput("320")
        dpiField.performKeyPress(enterKeyEvent())
        assertEquals(listOf(320), committed)
        assertTrue("未配置有效主机时按 Enter 不得触发 onApplyAndReconnect", applied.isEmpty())
    }

    @Test
    fun `DesktopWindow 使用 onPreviewKeyEvent 并向 SwingVideoView 注入 onDismissShortcuts`() {
        val src = sourceOf("app-desktop/src/main/java/com/dilinkauto/desktop/ui/DesktopWindow.kt")
        assertTrue("DesktopWindow 必须使用 Window(onPreviewKeyEvent = ...)", src.contains("onPreviewKeyEvent = {"))
        assertTrue("DesktopWindow 必须向 SwingVideoView 注入 onDismissShortcuts", src.contains("onDismissShortcuts = {"))
        assertTrue(
            "DesktopWindow 必须向 CompositionLocalProvider 提供 LocalTextInputFocusTracker",
            src.contains("LocalTextInputFocusTracker provides textInputFocusTracker"),
        )
    }

    private fun enterKeyEvent(): KeyEvent {
        val dummySource = object : java.awt.Component() {}
        return KeyEvent(
            AwtKeyEvent(
                dummySource,
                AwtKeyEvent.KEY_PRESSED,
                System.currentTimeMillis(),
                0,
                AwtKeyEvent.VK_ENTER,
                '\n',
            ),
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
