package com.dilinkauto.client.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全屏黑遮罩键盘退出判据与提示对比度测试。
 */
class PhoneScreenMaskTest {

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
}
