package com.dilinkauto.client.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 全屏黑遮罩键盘退出判据、提示对比度与持久焦点框测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PhoneScreenMaskTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `key up on supported reveal keys triggers reveal`() {
        val revealKeys = listOf(
            Key.Enter,
            Key.NumPadEnter,
            Key.Spacebar,
            Key.DirectionCenter,
        )
        for (key in revealKeys) {
            assertTrue("key=$key", isPhoneScreenMaskRevealKey(key, KeyEventType.KeyUp))
        }
    }

    @Test
    fun `key down and unknown events on reveal keys do not trigger reveal`() {
        val revealKeys = listOf(
            Key.Enter,
            Key.NumPadEnter,
            Key.Spacebar,
            Key.DirectionCenter,
        )
        for (key in revealKeys) {
            assertFalse("KeyDown key=$key", isPhoneScreenMaskRevealKey(key, KeyEventType.KeyDown))
            assertFalse("Unknown key=$key", isPhoneScreenMaskRevealKey(key, KeyEventType.Unknown))
        }
    }

    @Test
    fun `key up on unrelated keys does not trigger reveal`() {
        val unrelatedKeys = listOf(
            Key.Back,
            Key.Escape,
            Key.Tab,
            Key.DirectionUp,
            Key.DirectionDown,
            Key.A,
        )
        for (key in unrelatedKeys) {
            assertFalse("key=$key", isPhoneScreenMaskRevealKey(key, KeyEventType.KeyUp))
        }
    }

    @Test
    fun `mask hint color uses high contrast gray on black`() {
        assertEquals(Color(0xFF8E8E8E), MASK_HINT_COLOR)
    }

    @Test
    fun `focus border persists after hint fades past 2000ms and clears on focus loss`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val hintText = context.getString(R.string.phone_screen_mask_hint)
        val otherFocusRequester = FocusRequester()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    Box(Modifier.size(width = 320.dp, height = 480.dp)) {
                        PhoneScreenMask(onReveal = {})
                    }
                    Box(
                        Modifier
                            .size(16.dp)
                            .focusRequester(otherFocusRequester)
                            .focusable(),
                    )
                }
            }
        }

        // 初始挂载获得焦点：提示文与持久焦点框同时可见
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithText(hintText).assertIsDisplayed()
        composeRule.onNodeWithTag(PHONE_SCREEN_MASK_FOCUS_BORDER_TAG).assertIsDisplayed()

        // 超过 2,000 ms 后提示文淡出，但焦点框仍保持可见
        composeRule.mainClock.advanceTimeBy(2_500L)
        composeRule.onNodeWithText(hintText).assertDoesNotExist()
        composeRule.onNodeWithTag(PHONE_SCREEN_MASK_FOCUS_BORDER_TAG).assertIsDisplayed()

        // 焦点移出后焦点框消失
        composeRule.runOnUiThread { otherFocusRequester.requestFocus() }
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithTag(PHONE_SCREEN_MASK_FOCUS_BORDER_TAG).assertDoesNotExist()
    }
}
