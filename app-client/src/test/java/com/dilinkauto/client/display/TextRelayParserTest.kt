package com.dilinkauto.client.display

import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdLifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 19647 文本中继载荷解析单测（issue #337）。
 */
class TextRelayParserTest {

    @Test
    fun `valid commit delete action state map to events`() {
        val commit = parseTextRelayPayload(
            VdLifecycle.MSG_TEXT_COMMIT,
            "中文测试🎉".toByteArray(Charsets.UTF_8)
        )
        assertEquals(TextRelayEvent.Commit("中文测试🎉"), commit)

        assertEquals(
            TextRelayEvent.Delete(3),
            parseTextRelayPayload(VdLifecycle.MSG_TEXT_DELETE, TextInput.encodeDelete(3))
        )
        assertEquals(
            TextRelayEvent.EditorAction(6),
            parseTextRelayPayload(VdLifecycle.MSG_TEXT_EDITOR_ACTION, TextInput.encodeEditorAction(6))
        )
        assertEquals(
            TextRelayEvent.ImeState(TextInput.STATE_READY),
            parseTextRelayPayload(VdLifecycle.MSG_TEXT_IME_STATE, TextInput.encodeState(TextInput.STATE_READY))
        )
        assertEquals(
            TextRelayEvent.ImeState(TextInput.STATE_FAILED),
            parseTextRelayPayload(VdLifecycle.MSG_TEXT_IME_STATE, byteArrayOf(2))
        )
    }

    @Test
    fun `invalid commit payloads return null instead of throwing`() {
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_COMMIT, ByteArray(0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_COMMIT, byteArrayOf(0xFF.toByte())))
        assertNull(
            parseTextRelayPayload(
                VdLifecycle.MSG_TEXT_COMMIT,
                ByteArray(TextInput.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() }
            )
        )
    }

    @Test
    fun `invalid delete action and state payloads return null`() {
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_DELETE, byteArrayOf(0, 0, 0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_DELETE, byteArrayOf(0, 0, 0, 0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_DELETE, byteArrayOf(0, 0, 0, 65)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_EDITOR_ACTION, byteArrayOf(0, 0, 0, 8)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_EDITOR_ACTION, byteArrayOf(1, 0, 0, 0, 0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_IME_STATE, byteArrayOf(3)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_IME_STATE, byteArrayOf(1, 0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_TEXT_IME_STATE, ByteArray(0)))
    }

    @Test
    fun `non text message types return null`() {
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_STACK_EMPTY, ByteArray(0)))
        assertNull(parseTextRelayPayload(VdLifecycle.MSG_DISPLAY_READY, byteArrayOf(0, 0, 0, 1, 0)))
        assertTrue(parseTextRelayPayload(0x7F, byteArrayOf(1)) == null)
    }
}
