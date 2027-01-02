package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.awt.event.KeyEvent as AwtKeyEvent

/**
 * 快捷键抽屉与 `NavRail` 提示副标签的 UI 行为、200% 缩放无障碍与无头渲染测试。
 */
class ShortcutDrawerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun navRailDisplaysShortcutHintsAndTogglesShortcutDrawer() {
        var toggleCount = 0
        composeRule.setContent {
            Box(Modifier.size(width = 160.dp, height = 720.dp)) {
                NavRail(
                    view = DesktopView.MIRROR,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    shortcutsOpen = false,
                    onToggleShortcuts = { toggleCount++ },
                )
            }
        }

        composeRule.onNodeWithText("主页").assertIsDisplayed()
        composeRule.onNodeWithText("Alt+Home").assertIsDisplayed()
        composeRule.onNodeWithText("返回").assertIsDisplayed()
        composeRule.onNodeWithText("Esc/右键").assertIsDisplayed()
        composeRule.onNodeWithText("最近").assertIsDisplayed()
        composeRule.onNodeWithText("快捷键").assertIsDisplayed()
        composeRule.onNodeWithText("F1").assertIsDisplayed()

        composeRule.onNodeWithText("快捷键").performClick()
        assertEquals(1, toggleCount)
    }

    @Test
    fun shortcutDrawerDisplaysAllSectionsAndBindingsAndSupportsClose() {
        var closeCount = 0
        composeRule.setContent {
            Box(Modifier.size(width = SHORTCUT_DRAWER_WIDTH, height = 720.dp)) {
                ShortcutDrawer(onClose = { closeCount++ })
            }
        }

        composeRule.onNodeWithText("操控与快捷键").assert(isHeading).assertIsDisplayed()
        listOf("鼠标操控", "键盘导航", "窗口").forEach { sectionTitle ->
            composeRule.onNodeWithText(sectionTitle).assert(isHeading).assertIsDisplayed()
        }

        DESKTOP_SHORTCUT_SECTIONS.flatMap { it.items }.forEach { item ->
            composeRule.onNodeWithText(item.action).assertIsDisplayed()
            composeRule.onNodeWithText(item.binding).assertIsDisplayed()
        }
        composeRule.onNodeWithText("Esc ✕").assertIsDisplayed()
        composeRule.onNodeWithText("确认点击 · 仅准星模式").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("关闭快捷键面板").performClick()
        assertEquals(1, closeCount)
    }

    @Test
    fun shortcutDrawerDismissesOnEscapeKey() {
        var closeCount = 0
        val focusRequester = FocusRequester()
        val scene = ImageComposeScene(width = 320, height = 600, density = Density(1f)) {
            Box(Modifier.size(width = SHORTCUT_DRAWER_WIDTH, height = 600.dp)) {
                ShortcutDrawer(
                    onClose = { closeCount++ },
                    modifier = Modifier.focusRequester(focusRequester),
                )
            }
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }
        try {
            scene.render()
            val dummySource = object : java.awt.Component() {}
            val escEvent = AwtKeyEvent(
                dummySource,
                AwtKeyEvent.KEY_PRESSED,
                System.currentTimeMillis(),
                0,
                AwtKeyEvent.VK_ESCAPE,
                AwtKeyEvent.CHAR_UNDEFINED,
            )
            val consumed = scene.sendKeyEvent(KeyEvent(escEvent))
            scene.render()
            assertTrue("ShortcutDrawer 应消费 Esc 按键事件", consumed)
            assertEquals(1, closeCount)
        } finally {
            scene.close()
        }
    }

    @Test
    fun shortcutDrawerScrollsToBottomAt200PercentFontScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = SHORTCUT_DRAWER_WIDTH, height = 320.dp)) {
                    ShortcutDrawer(onClose = {})
                }
            }
        }

        composeRule.onNodeWithText("快捷键面板").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun shortcutDrawerCloseButtonExpandsWithoutClippingAt200PercentScale() {
        var closeCount = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                Box(Modifier.size(width = SHORTCUT_DRAWER_WIDTH, height = 320.dp)) {
                    ShortcutDrawer(onClose = { closeCount++ })
                }
            }
        }

        val closeNode = composeRule.onNodeWithContentDescription("关闭快捷键面板")
        closeNode.assertIsDisplayed()
        val bounds = closeNode.getBoundsInRoot()
        val height = bounds.bottom - bounds.top
        assertTrue("200% 缩放下关闭按钮高度应扩展至 > 28dp 避免裁切，实际=$height", height > 28.dp)
        assertTrue(
            "200% 缩放下关闭按钮不得超出抽屉右边界（${SHORTCUT_DRAWER_WIDTH}），实际 right=${bounds.right}",
            bounds.right <= SHORTCUT_DRAWER_WIDTH,
        )
        val headingBounds = composeRule.onNodeWithText("操控与快捷键").getBoundsInRoot()
        assertTrue(
            "200% 缩放下标题与关闭按钮不得重叠（heading.right=${headingBounds.right}, close.left=${bounds.left}）",
            headingBounds.right <= bounds.left,
        )
        closeNode.performClick()
        assertEquals(1, closeCount)
    }

    @Test
    fun renderMirrorLayoutWithAndWithoutShortcutDrawer_succeeds() {
        val outDir = (System.getProperty("screenshotDir") ?: System.getenv("SCREENSHOT_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        outDir?.mkdirs()

        val withDrawerBytes = renderMirrorShell(shortcutsOpen = true)
        assertTrue("带快捷键抽屉的三栏布局渲染输出不应为空", withDrawerBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-mirror-with-shortcuts.png").writeBytes(withDrawerBytes) }

        val withoutDrawerBytes = renderMirrorShell(shortcutsOpen = false)
        assertTrue("收起快捷键抽屉后的布局渲染输出不应为空", withoutDrawerBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-mirror-drawer-closed.png").writeBytes(withoutDrawerBytes) }
    }

    private fun renderMirrorShell(shortcutsOpen: Boolean): ByteArray = renderScene(1280, 800) {
        Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
            NavRail(
                view = DesktopView.MIRROR,
                onSelectView = {},
                onGoHome = {},
                onGoBack = {},
                onGoRecent = {},
                shortcutsOpen = shortcutsOpen,
                onToggleShortcuts = {},
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                ScreenTitle("手机镜像画面（实时视频区）")
            }
            if (shortcutsOpen) {
                ShortcutDrawer(
                    onClose = {},
                    modifier = Modifier
                        .width(SHORTCUT_DRAWER_WIDTH)
                        .fillMaxHeight(),
                )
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
