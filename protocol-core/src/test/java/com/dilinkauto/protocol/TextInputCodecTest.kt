package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文本输入桥载荷编解码单测（issue #337）。
 *
 * 期望值一律写字面量/手算字节，不用被测函数反推。
 */
class TextInputCodecTest {

    // ─── TEXT_COMMIT ───

    @Test
    fun `commit decodes chinese and emoji utf8`() {
        val text = "中文测试🎉abc"
        assertEquals(text, TextInput.decodeCommit(text.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `commit accepts payload exactly at max bytes`() {
        val payload = ByteArray(TextInput.MAX_TEXT_BYTES) { 'a'.code.toByte() }
        assertEquals(TextInput.MAX_TEXT_BYTES, TextInput.decodeCommit(payload).length)
    }

    @Test
    fun `commit rejects empty payload and empty decoded text`() {
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeCommit(ByteArray(0)) }
    }

    @Test
    fun `commit rejects payload one byte over max`() {
        val payload = ByteArray(TextInput.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeCommit(payload) }
    }

    @Test
    fun `commit rejects malformed utf8`() {
        // 0xFF 在 UTF-8 中永不合法
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeCommit(byteArrayOf(0xFF.toByte())) }
        // 截断的三字节序列
        assertThrows(IllegalArgumentException::class.java) {
            TextInput.decodeCommit(byteArrayOf(0xE4.toByte(), 0xB8.toByte()))
        }
        // 过长编码（overlong）的 '/'：C0 AF
        assertThrows(IllegalArgumentException::class.java) {
            TextInput.decodeCommit(byteArrayOf(0xC0.toByte(), 0xAF.toByte()))
        }
    }

    @Test
    fun `commit preserves spaces and control characters`() {
        assertEquals("  a b\n", TextInput.decodeCommit("  a b\n".toByteArray(Charsets.UTF_8)))
    }

    // ─── TEXT_DELETE ───

    @Test
    fun `delete encodes 4 byte big endian`() {
        assertArrayEquals(byteArrayOf(0, 0, 0, 1), TextInput.encodeDelete(1))
        assertArrayEquals(byteArrayOf(0, 0, 0, 64), TextInput.encodeDelete(64))
        assertArrayEquals(byteArrayOf(0, 0, 0, 10), TextInput.encodeDelete(10))
    }

    @Test
    fun `delete round trips range boundaries`() {
        assertEquals(1, TextInput.decodeDelete(TextInput.encodeDelete(1)))
        assertEquals(64, TextInput.decodeDelete(TextInput.encodeDelete(64)))
        assertEquals(37, TextInput.decodeDelete(TextInput.encodeDelete(37)))
    }

    @Test
    fun `delete rejects out of range and wrong payload length`() {
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeDelete(0) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeDelete(65) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeDelete(-1) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeDelete(byteArrayOf(0, 0, 0)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeDelete(byteArrayOf(0, 0, 0, 0, 1)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeDelete(byteArrayOf(0, 0, 0, 0)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeDelete(byteArrayOf(0, 0, 0, 65)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeDelete(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())) }
    }

    // ─── TEXT_EDITOR_ACTION ───

    @Test
    fun `editor action encodes 4 byte big endian and round trips 1 to 7`() {
        assertArrayEquals(byteArrayOf(0, 0, 0, 1), TextInput.encodeEditorAction(1))
        assertArrayEquals(byteArrayOf(0, 0, 0, 7), TextInput.encodeEditorAction(7))
        for (action in 1..7) {
            assertEquals(action, TextInput.decodeEditorAction(TextInput.encodeEditorAction(action)))
        }
    }

    @Test
    fun `editor action rejects 0 8 negative and wrong length`() {
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeEditorAction(0) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeEditorAction(8) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeEditorAction(-1) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeEditorAction(byteArrayOf(0, 0, 0, 0)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeEditorAction(byteArrayOf(0, 0, 0, 8)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeEditorAction(byteArrayOf(0, 0, 1)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeEditorAction(byteArrayOf(1, 0, 0, 0, 0)) }
    }

    // ─── TEXT_INPUT_STATE ───

    @Test
    fun `state encodes one byte and round trips 0 1 2`() {
        assertArrayEquals(byteArrayOf(0), TextInput.encodeState(0))
        assertArrayEquals(byteArrayOf(1), TextInput.encodeState(1))
        assertArrayEquals(byteArrayOf(2), TextInput.encodeState(2))
        assertEquals(0, TextInput.decodeState(byteArrayOf(0)))
        assertEquals(1, TextInput.decodeState(byteArrayOf(1)))
        assertEquals(2, TextInput.decodeState(byteArrayOf(2)))
    }

    @Test
    fun `state rejects out of range and wrong length`() {
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeState(-1) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.encodeState(3) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeState(byteArrayOf(3)) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeState(byteArrayOf(0xFF.toByte())) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeState(byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { TextInput.decodeState(byteArrayOf(1, 0)) }
    }

    // ─── 线上常量（单边改值即红） ───

    @Test
    fun `wire constants are pinned`() {
        assertEquals(0x05.toByte(), InputMsg.TOUCH_CANCEL)
        assertEquals(0x20, FEATURE_TEXT_INPUT)
        assertEquals(0x20.toByte(), InputMsg.TEXT_COMMIT)
        assertEquals(0x21.toByte(), InputMsg.TEXT_DELETE)
        assertEquals(0x22.toByte(), InputMsg.TEXT_EDITOR_ACTION)
        assertEquals(0x35.toByte(), ControlMsg.TEXT_INPUT_STATE)

        assertEquals(0x12.toByte(), VdLifecycle.MSG_TEXT_COMMIT)
        assertEquals(0x13.toByte(), VdLifecycle.MSG_TEXT_DELETE)
        assertEquals(0x14.toByte(), VdLifecycle.MSG_TEXT_EDITOR_ACTION)
        assertEquals(0x15.toByte(), VdLifecycle.MSG_TEXT_IME_STATE)
        assertEquals(0xFE, VdLifecycle.CMD_ENABLE_TEXT_IME)
        assertEquals(0xFF, VdLifecycle.CMD_STOP)
    }

    @Test
    fun `new input and control message types do not collide with existing values`() {
        val inputValues = listOf(
            InputMsg.TOUCH_DOWN, InputMsg.TOUCH_MOVE, InputMsg.TOUCH_UP, InputMsg.TOUCH_MOVE_BATCH,
            InputMsg.TOUCH_CANCEL, InputMsg.KEY_EVENT, InputMsg.TEXT_COMMIT, InputMsg.TEXT_DELETE,
            InputMsg.TEXT_EDITOR_ACTION,
        )
        assertEquals(inputValues.size, inputValues.toSet().size)

        val controlValues = listOf(
            ControlMsg.HANDSHAKE_REQUEST, ControlMsg.HANDSHAKE_RESPONSE, ControlMsg.HEARTBEAT,
            ControlMsg.HEARTBEAT_ACK, ControlMsg.DISCONNECT, ControlMsg.LAUNCH_APP, ControlMsg.GO_HOME,
            ControlMsg.GO_BACK, ControlMsg.GO_RECENT, ControlMsg.APP_STARTED, ControlMsg.APP_STOPPED,
            ControlMsg.VD_STACK_EMPTY, ControlMsg.VD_SERVER_READY, ControlMsg.APP_UNINSTALL,
            ControlMsg.APP_INFO, ControlMsg.VD_PORTS_BOUND, ControlMsg.SET_DISPLAY_POWER,
            ControlMsg.REQUEST_SYNC_FRAME, ControlMsg.REQUEST_DISPLAY_HEAL, ControlMsg.TEXT_INPUT_STATE,
        )
        assertEquals(controlValues.size, controlValues.toSet().size)

        assertNotEquals(TextInput.STATE_UNSUPPORTED, TextInput.STATE_READY)
        assertNotEquals(TextInput.STATE_READY, TextInput.STATE_FAILED)
        assertTrue(TextInput.MAX_TEXT_BYTES > 0 && TextInput.MAX_DELETE_COUNT == 64)
    }
}
