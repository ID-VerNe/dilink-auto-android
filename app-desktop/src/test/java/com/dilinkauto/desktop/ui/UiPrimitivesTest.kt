package com.dilinkauto.desktop.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent

/**
 * 桌面 UI 无障碍原语测试：验证 DPI 输入框的 `Tab`/`Shift+Tab` 焦点穿越逻辑
 * 与 [Palette.FocusRing] 在所有桌面底色上的 WCAG 2.2 SC 1.4.11 对比度。
 */
class UiPrimitivesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Tab 按下时向下一个控件移动焦点并消费事件`() {
        val directions = mutableListOf<FocusDirection>()
        val consumed = handleTabFocusTraversal(
            key = Key.Tab,
            eventType = KeyEventType.KeyDown,
            isShiftPressed = false,
            moveFocus = {
                directions += it
                true
            },
        )
        assertTrue("DPI 输入框必须消费 Tab 的 KeyDown 事件", consumed)
        assertEquals(listOf(FocusDirection.Next), directions)
    }

    @Test
    fun `Shift+Tab 按下时向上一个控件移动焦点并消费事件`() {
        val directions = mutableListOf<FocusDirection>()
        val consumed = handleTabFocusTraversal(
            key = Key.Tab,
            eventType = KeyEventType.KeyDown,
            isShiftPressed = true,
            moveFocus = {
                directions += it
                true
            },
        )
        assertTrue("DPI 输入框必须消费 Shift+Tab 的 KeyDown 事件", consumed)
        assertEquals(listOf(FocusDirection.Previous), directions)
    }

    @Test
    fun `Tab 松键与非 Tab 按键不触发焦点移动也不消费`() {
        val directions = mutableListOf<FocusDirection>()
        assertFalse(
            handleTabFocusTraversal(
                key = Key.Tab,
                eventType = KeyEventType.KeyUp,
                isShiftPressed = false,
                moveFocus = {
                    directions += it
                    true
                },
            ),
        )
        assertFalse(
            handleTabFocusTraversal(
                key = Key.Two,
                eventType = KeyEventType.KeyDown,
                isShiftPressed = false,
                moveFocus = {
                    directions += it
                    true
                },
            ),
        )
        assertFalse(
            handleTabFocusTraversal(
                key = Key.Backspace,
                eventType = KeyEventType.KeyDown,
                isShiftPressed = false,
                moveFocus = {
                    directions += it
                    true
                },
            ),
        )
        assertTrue("非 Tab KeyDown 不得误触发 moveFocus", directions.isEmpty())
    }

    @Test
    fun `FocusRing 在所有桌面底色上的对比度均满足 WCAG 3_0 比 1`() {
        assertEquals(Color(0xFFFFFFFF), Palette.FocusRing)
        val surfaces = mapOf(
            "Accent" to Palette.Accent,
            "ButtonActive" to Palette.ButtonActive,
            "Button" to Palette.Button,
            "InputSurface" to Palette.InputSurface,
            "Rail" to Palette.Rail,
            "Backdrop" to Palette.Backdrop,
        )
        surfaces.forEach { (name, surface) ->
            val ratio = contrastRatio(Palette.FocusRing, surface)
            assertTrue(
                "Palette.FocusRing 在 $name 上的对比度为 $ratio，低于 WCAG 2.2 SC 1.4.11 要求的 3.0:1",
                ratio >= 3.0,
            )
        }
    }

    @Test
    fun `NumericTextField 在 Compose 场景中按 Tab 将焦点移至下一个勾选行并渲染纯白焦点环`() {
        val dpiFocusRequester = FocusRequester()
        var dpiValue = "320"
        var dpiFocused = false
        var checkRowFocused = false

        val scene = ImageComposeScene(width = 480, height = 220, density = Density(1f)) {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Palette.Backdrop)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NumericTextField(
                        value = dpiValue,
                        onValueChange = { dpiValue = it },
                        contentDescription = "DPI 覆盖",
                        modifier = Modifier
                            .width(84.dp)
                            .focusRequester(dpiFocusRequester)
                            .onFocusChanged { dpiFocused = it.isFocused || it.hasFocus },
                    )
                    Column(
                        modifier = Modifier.onFocusChanged { checkRowFocused = it.hasFocus },
                    ) {
                        CheckRow(
                            label = "D3D11VA Hardware Decode",
                            checked = true,
                            onCheckedChange = {},
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionButton("Retry Connection", onClick = {}, primary = true)
                        ActionButton("Display Settings", onClick = {})
                    }
                    LaunchedEffect(Unit) {
                        dpiFocusRequester.requestFocus()
                    }
                }
            }
        }
        try {
            scene.render()
            assertTrue("初始焦点应落在 DPI NumericTextField 上", dpiFocused)
            assertFalse("按 Tab 前勾选行不应持有焦点", checkRowFocused)

            val dummySource = object : java.awt.Component() {}
            fun sendTab(shift: Boolean = false) {
                val modifiers = if (shift) InputEvent.SHIFT_DOWN_MASK else 0
                val tabEvent = AwtKeyEvent(
                    dummySource,
                    AwtKeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    modifiers,
                    AwtKeyEvent.VK_TAB,
                    '\t',
                )
                scene.sendKeyEvent(KeyEvent(tabEvent))
            }

            sendTab(shift = false)
            scene.render()

            assertFalse("按 Tab 后 DPI 输入框应释放焦点", dpiFocused)
            assertTrue("按 Tab 后焦点应移至 D3D11VA CheckRow", checkRowFocused)
            assertEquals("Tab 不得向 DPI 输入框写入多余字符", "320", dpiValue)

            sendTab(shift = true)
            scene.render()

            assertTrue("按 Shift+Tab 后焦点应回到 DPI NumericTextField", dpiFocused)
            assertFalse("按 Shift+Tab 后勾选行应释放焦点", checkRowFocused)
            assertEquals("Shift+Tab 不得向 DPI 输入框写入多余字符", "320", dpiValue)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `TextInputField 在 Compose 场景中按 Tab 与 Shift+Tab 穿越焦点且不写入制表符`() {
        val hostFocusRequester = FocusRequester()
        var hostValue = "192.168.43.1"
        var hostFocused = false
        var buttonFocused = false

        val scene = ImageComposeScene(width = 480, height = 220, density = Density(1f)) {
            CompositionLocalProvider(LocalIndication provides DesktopFocusIndication) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Palette.Backdrop)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextInputField(
                        value = hostValue,
                        onValueChange = { hostValue = it },
                        contentDescription = "手机 IP 地址",
                        placeholder = "例如 192.168.43.1",
                        modifier = Modifier
                            .width(240.dp)
                            .focusRequester(hostFocusRequester)
                            .onFocusChanged { hostFocused = it.isFocused || it.hasFocus },
                    )
                    ActionButton(
                        label = "测试连接",
                        onClick = {},
                        modifier = Modifier.onFocusChanged { buttonFocused = it.isFocused || it.hasFocus },
                    )
                    LaunchedEffect(Unit) {
                        hostFocusRequester.requestFocus()
                    }
                }
            }
        }
        try {
            scene.render()
            assertTrue("初始焦点应落在主机 IP TextInputField 上", hostFocused)
            assertFalse("按 Tab 前按钮不应持有焦点", buttonFocused)

            val dummySource = object : java.awt.Component() {}
            fun sendTab(shift: Boolean = false) {
                val modifiers = if (shift) InputEvent.SHIFT_DOWN_MASK else 0
                val tabEvent = AwtKeyEvent(
                    dummySource,
                    AwtKeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    modifiers,
                    AwtKeyEvent.VK_TAB,
                    '\t',
                )
                scene.sendKeyEvent(KeyEvent(tabEvent))
            }

            sendTab(shift = false)
            scene.render()

            assertFalse("按 Tab 后 TextInputField 应释放焦点", hostFocused)
            assertTrue("按 Tab 后焦点应移至测试连接按钮", buttonFocused)
            assertEquals("Tab 不得向 TextInputField 写入制表符", "192.168.43.1", hostValue)

            sendTab(shift = true)
            scene.render()

            assertTrue("按 Shift+Tab 后焦点应回到 TextInputField", hostFocused)
            assertFalse("按 Shift+Tab 后按钮应释放焦点", buttonFocused)
            assertEquals("Shift+Tab 不得修改 TextInputField 文本", "192.168.43.1", hostValue)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `TextInputField 与 NumericTextField 暴露无障碍名称与错误语义`() {
        val hostErrorText = "请输入合法的 IP 地址或主机名"
        val dpiErrorText = "DPI 数值超出范围"
        composeRule.setContent {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextInputField(
                    value = "bad host",
                    onValueChange = {},
                    contentDescription = "手机 IP 地址",
                    errorMessage = hostErrorText,
                )
                TextInputField(
                    value = "192.168.43.1",
                    onValueChange = {},
                    contentDescription = "备用 IP 地址",
                    errorMessage = null,
                )
                NumericTextField(
                    value = "240",
                    onValueChange = {},
                    contentDescription = "DPI 覆盖",
                    errorMessage = dpiErrorText,
                )
            }
        }

        composeRule.onNodeWithContentDescription("手机 IP 地址")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, hostErrorText))
        composeRule.onNodeWithContentDescription("备用 IP 地址")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        composeRule.onNodeWithContentDescription("DPI 覆盖")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, dpiErrorText))
    }

    @Test
    fun `handleSubmitKey 仅在提供回调且 Enter 或 NumPadEnter 按下时触发提交`() {
        var submits = 0
        assertTrue(handleSubmitKey(Key.Enter, KeyEventType.KeyDown) { submits++ })
        assertTrue(handleSubmitKey(Key.NumPadEnter, KeyEventType.KeyDown) { submits++ })
        assertEquals(2, submits)

        assertFalse(handleSubmitKey(Key.Enter, KeyEventType.KeyUp) { submits++ })
        assertFalse(handleSubmitKey(Key.NumPadEnter, KeyEventType.KeyUp) { submits++ })
        assertFalse(handleSubmitKey(Key.Escape, KeyEventType.KeyDown) { submits++ })
        assertFalse(handleSubmitKey(Key.Enter, KeyEventType.KeyDown, onSubmit = null))
        assertEquals(2, submits)
    }

    @Test
    fun `TextInputField 与 NumericTextField 在按 Enter 时触发提交并上报焦点状态`() {
        val textFocusRequester = FocusRequester()
        val tracker = TextInputFocusTracker()
        var textSubmits = 0
        var numericSubmits = 0

        val scene = ImageComposeScene(width = 480, height = 240, density = Density(1f)) {
            CompositionLocalProvider(
                LocalIndication provides DesktopFocusIndication,
                LocalTextInputFocusTracker provides tracker,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().background(Palette.Backdrop).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextInputField(
                        value = "192.168.43.1",
                        onValueChange = {},
                        contentDescription = "手机 IP 地址",
                        onSubmit = { textSubmits++ },
                        modifier = Modifier.width(240.dp).focusRequester(textFocusRequester),
                    )
                    NumericTextField(
                        value = "240",
                        onValueChange = {},
                        contentDescription = "DPI 覆盖",
                        onSubmit = { numericSubmits++ },
                        modifier = Modifier.width(100.dp),
                    )
                    LaunchedEffect(Unit) { textFocusRequester.requestFocus() }
                }
            }
        }
        try {
            scene.render()
            assertTrue("TextInputField 聚焦时应更新 TextInputFocusTracker", tracker.isTextInputFocused)

            sendSceneKey(scene, AwtKeyEvent.VK_ENTER)
            assertEquals("TextInputField 按 Enter 应触发 onSubmit", 1, textSubmits)
            assertEquals(0, numericSubmits)

            sendSceneKey(scene, AwtKeyEvent.VK_TAB)
            assertTrue("Tab 切到 NumericTextField 后仍应标记文本输入聚焦", tracker.isTextInputFocused)

            sendSceneKey(scene, AwtKeyEvent.VK_ENTER)
            assertEquals("NumericTextField 按 Enter 应触发 onSubmit", 1, numericSubmits)
        } finally {
            scene.close()
        }
    }

    private fun sendSceneKey(scene: ImageComposeScene, keyCode: Int) {
        val dummySource = object : java.awt.Component() {}
        val event = AwtKeyEvent(
            dummySource,
            AwtKeyEvent.KEY_PRESSED,
            System.currentTimeMillis(),
            0,
            keyCode,
            AwtKeyEvent.CHAR_UNDEFINED,
        )
        scene.sendKeyEvent(KeyEvent(event))
        scene.render()
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = maxOf(a.luminance().toDouble(), b.luminance().toDouble())
        val l2 = minOf(a.luminance().toDouble(), b.luminance().toDouble())
        return (l1 + 0.05) / (l2 + 0.05)
    }
}
