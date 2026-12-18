package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.TextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInputUiStateTest {

    @Test
    fun `entry button shows only on mirror page when phone supports and state is ready`() {
        assertTrue(textInputEntryVisible(visible = true, phoneSupported = true, TextInput.STATE_READY))
        assertFalse(textInputEntryVisible(visible = false, phoneSupported = true, TextInput.STATE_READY))
        assertFalse(textInputEntryVisible(visible = true, phoneSupported = false, TextInput.STATE_READY))
        assertFalse(textInputEntryVisible(visible = true, phoneSupported = true, TextInput.STATE_UNSUPPORTED))
        assertFalse(textInputEntryVisible(visible = true, phoneSupported = true, TextInput.STATE_FAILED))
    }

    @Test
    fun `input bar requires visible entry and user request`() {
        assertTrue(textInputBarVisible(visible = true, entryVisible = true, requested = true))
        assertFalse(textInputBarVisible(visible = true, entryVisible = true, requested = false))
        assertFalse(textInputBarVisible(visible = false, entryVisible = true, requested = true))
        assertFalse(textInputBarVisible(visible = true, entryVisible = false, requested = true))
    }

    @Test
    fun `send enabled only for non-empty draft within byte budget`() {
        assertFalse(canSendText(""))
        assertTrue(canSendText("你好"))
        assertTrue(canSendText("a".repeat(TextInput.MAX_TEXT_BYTES)))
        assertFalse(canSendText("a".repeat(TextInput.MAX_TEXT_BYTES + 1)))
        // 多字节 UTF-8：按字节数而不是字符数判定
        val half = "你".repeat(TextInput.MAX_TEXT_BYTES / 3) // 8190 字节
        assertTrue(canSendText(half))
        assertFalse(canSendText(half + "abc")) // 8193 字节
    }

    @Test
    fun `draft clears only when service accepted the send`() {
        assertEquals("", draftAfterSendAccepted("你好", accepted = true))
        assertEquals("你好", draftAfterSendAccepted("你好", accepted = false))
    }
}