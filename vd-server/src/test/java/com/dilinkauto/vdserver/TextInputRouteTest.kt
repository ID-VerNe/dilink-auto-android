package com.dilinkauto.vdserver

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.InputMsg
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdLifecycle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 9639 INPUT 帧路由单测（issue #337）。
 *
 * 覆盖：合法文本帧原样入队、非法文本帧丢弃并告警且不崩、触摸/未知帧仍走 TouchInjector。
 */
class TextInputRouteTest {

    private class Recorder {
        val enqueued = mutableListOf<Pair<Byte, ByteArray>>()
        val warnings = mutableListOf<String>()
        val others = mutableListOf<FrameCodec.Frame>()
    }

    private fun frame(type: Byte, payload: ByteArray) =
        FrameCodec.Frame(channel = Channel.INPUT, messageType = type, payload = payload)

    private fun run(vararg frames: FrameCodec.Frame): Recorder {
        val rec = Recorder()
        for (f in frames) {
            TextInputRoute.route(
                frame = f,
                enqueue = { t, p -> rec.enqueued += t to p },
                warn = { rec.warnings += it },
                onOther = { rec.others += it },
            )
        }
        return rec
    }

    @Test
    fun `valid text commit is enqueued verbatim as MSG_TEXT_COMMIT`() {
        val bytes = "中文测试🎉abc".toByteArray(Charsets.UTF_8)
        val rec = run(frame(InputMsg.TEXT_COMMIT, bytes))

        assertEquals(1, rec.enqueued.size)
        assertEquals(VdLifecycle.MSG_TEXT_COMMIT, rec.enqueued[0].first)
        assertArrayEquals(bytes, rec.enqueued[0].second)
        assertTrue(rec.warnings.isEmpty())
        assertTrue(rec.others.isEmpty())
    }

    @Test
    fun `invalid text commit payloads are dropped with warning and never crash`() {
        val oversized = ByteArray(TextInput.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() }
        val rec = run(
            frame(InputMsg.TEXT_COMMIT, ByteArray(0)),
            frame(InputMsg.TEXT_COMMIT, byteArrayOf(0xFF.toByte())),
            frame(InputMsg.TEXT_COMMIT, byteArrayOf(0xE4.toByte(), 0xB8.toByte())),
            frame(InputMsg.TEXT_COMMIT, oversized),
        )

        assertTrue("非法提交一律不入队", rec.enqueued.isEmpty())
        assertEquals(4, rec.warnings.size)
        assertTrue("非法文本帧不得落到触摸注入", rec.others.isEmpty())
    }

    @Test
    fun `valid text delete and editor action are enqueued verbatim`() {
        val deletePayload = TextInput.encodeDelete(64)
        val actionPayload = TextInput.encodeEditorAction(6)
        val rec = run(
            frame(InputMsg.TEXT_DELETE, deletePayload),
            frame(InputMsg.TEXT_EDITOR_ACTION, actionPayload),
        )

        assertEquals(2, rec.enqueued.size)
        assertEquals(VdLifecycle.MSG_TEXT_DELETE, rec.enqueued[0].first)
        assertArrayEquals(byteArrayOf(0, 0, 0, 64), rec.enqueued[0].second)
        assertEquals(VdLifecycle.MSG_TEXT_EDITOR_ACTION, rec.enqueued[1].first)
        assertArrayEquals(byteArrayOf(0, 0, 0, 6), rec.enqueued[1].second)
        assertTrue(rec.warnings.isEmpty())
    }

    @Test
    fun `out of range delete and action are dropped with warning`() {
        val rec = run(
            frame(InputMsg.TEXT_DELETE, byteArrayOf(0, 0, 0, 0)),
            frame(InputMsg.TEXT_DELETE, byteArrayOf(0, 0, 0, 65)),
            frame(InputMsg.TEXT_DELETE, byteArrayOf(0, 0, 1)),
            frame(InputMsg.TEXT_EDITOR_ACTION, byteArrayOf(0, 0, 0, 0)),
            frame(InputMsg.TEXT_EDITOR_ACTION, byteArrayOf(0, 0, 0, 8)),
            frame(InputMsg.TEXT_EDITOR_ACTION, byteArrayOf(1, 0, 0, 0, 0)),
        )

        assertTrue(rec.enqueued.isEmpty())
        assertEquals(6, rec.warnings.size)
        assertTrue(rec.others.isEmpty())
    }

    @Test
    fun `touch key and unknown frames still go to the touch injector`() {
        val frames = listOf(
            frame(InputMsg.TOUCH_DOWN, ByteArray(16)),
            frame(InputMsg.TOUCH_MOVE, ByteArray(16)),
            frame(InputMsg.TOUCH_UP, ByteArray(16)),
            frame(InputMsg.TOUCH_MOVE_BATCH, ByteArray(4)),
            frame(InputMsg.KEY_EVENT, ByteArray(4)),
            frame(0x7F, ByteArray(2)),
        )
        val rec = run(*frames.toTypedArray())

        assertTrue(rec.enqueued.isEmpty())
        assertTrue(rec.warnings.isEmpty())
        assertEquals(6, rec.others.size)
        assertEquals(InputMsg.TOUCH_DOWN, rec.others[0].messageType)
        assertEquals(0x7F.toByte(), rec.others[5].messageType)
    }
}
