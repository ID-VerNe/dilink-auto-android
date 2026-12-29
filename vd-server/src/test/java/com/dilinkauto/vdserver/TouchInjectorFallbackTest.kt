package com.dilinkauto.vdserver

import android.view.MotionEvent
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.InputMsg
import com.dilinkauto.protocol.TouchEvent
import com.dilinkauto.protocol.TouchMoveBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream

/**
 * TouchInjector.handleTouchFrame —— 归一化坐标缩放 + shell 回退路径。
 *
 * 不调 initInputManager → inputManager==null，injectTouch 走 `input -d` shell 回退分支：
 * DOWN/UP 落一条 tap，MOVE 不落。这是 S-09/坐标缩放在 JVM 上唯一可达的纯逻辑路径。
 */
class TouchInjectorFallbackTest {

    private class CapturingShell : OutputStream() {
        val sb = StringBuilder()
        override fun write(b: ByteArray, off: Int, len: Int) {
            sb.append(String(b, off, len))
        }
        override fun write(b: Int) {
            sb.append(b.toChar())
        }
        fun lines(): List<String> = sb.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun control(type: Byte, payload: ByteArray) = FrameCodec.Frame(Channel.INPUT, type, payload)

    @Test
    fun `touch down scales normalized coords to pixels and shells a tap`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 7 }, { shell }, { })
        val e = TouchEvent(action = 0, pointerId = 0, x = 0.5f, y = 0.25f, pressure = 1f, timestamp = 0L)
        injector.handleTouchFrame(control(InputMsg.TOUCH_DOWN, e.encode()))
        // 0.5*1408=704, 0.25*792=198
        assertTrue(shell.lines().any { it == "input -d 7 tap 704 198" })
    }

    @Test
    fun `touch up scales and shells a tap`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 7 }, { shell }, { })
        val e = TouchEvent(action = 2, pointerId = 0, x = 0.5f, y = 0.25f, pressure = 1f, timestamp = 0L)
        injector.handleTouchFrame(control(InputMsg.TOUCH_UP, e.encode()))
        assertTrue(shell.lines().any { it == "input -d 7 tap 704 198" })
    }

    @Test
    fun `touch move does not shell a tap in the fallback path`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 7 }, { shell }, { })
        val e = TouchEvent(action = 1, pointerId = 0, x = 0.5f, y = 0.25f, pressure = 1f, timestamp = 0L)
        injector.handleTouchFrame(control(InputMsg.TOUCH_MOVE, e.encode()))
        assertTrue("MOVE 在回退路径下不应落 tap", shell.lines().isEmpty())
    }

    @Test
    fun `touch move batch decodes every pointer and shells none`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 7 }, { shell }, { })
        val batch = TouchMoveBatch(
            listOf(
                TouchEvent(1, 0, 0.1f, 0.1f, 1f, 0L),
                TouchEvent(1, 1, 0.2f, 0.2f, 1f, 0L),
            ),
        )
        injector.handleTouchFrame(control(InputMsg.TOUCH_MOVE_BATCH, batch.encode()))
        assertTrue("批量 MOVE 不应落 tap", shell.lines().isEmpty())
    }

    @Test
    fun `down is routed to the live display id`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 9 }, { shell }, { }) // displayId=9
        val e = TouchEvent(action = 0, pointerId = 0, x = 1f, y = 1f, pressure = 1f, timestamp = 0L)
        injector.handleTouchFrame(control(InputMsg.TOUCH_DOWN, e.encode()))
        assertTrue(shell.lines().any { it == "input -d 9 tap 1408 792" })
    }

    @Test
    fun `touch cancel does not shell a tap in the fallback path`() {
        val shell = CapturingShell()
        val injector = TouchInjector(1408, 792, { 7 }, { shell }, { })
        val cancel = TouchEvent(
            action = InputMsg.TOUCH_CANCEL,
            pointerId = 0,
            x = 0.5f,
            y = 0.25f,
            pressure = 0f,
            timestamp = 0L,
        )
        injector.handleTouchFrame(control(InputMsg.TOUCH_CANCEL, cancel.encode()))
        assertTrue("TOUCH_CANCEL 在回退路径下不应落 tap", shell.lines().isEmpty())
    }

    @Test
    fun `secondary pointer down preserves original gesture downTime`() {
        var now = 1000L
        val emitted = mutableListOf<TouchInjector.EmittedTouch>()
        val injector = TouchInjector(1408, 792, { 7 }, { null }, { }).apply {
            uptimeMillis = { now }
            eventEmitter = { emitted.add(it) }
        }

        val down0 = TouchEvent(InputMsg.TOUCH_DOWN, 0, 0.2f, 0.2f, 1f, now)
        injector.handleTouchFrame(control(InputMsg.TOUCH_DOWN, down0.encode()))

        now = 1032L
        val down1 = TouchEvent(InputMsg.TOUCH_DOWN, 1, 0.8f, 0.8f, 1f, now)
        injector.handleTouchFrame(control(InputMsg.TOUCH_DOWN, down1.encode()))

        assertEquals(2, emitted.size)
        assertEquals(MotionEvent.ACTION_DOWN, emitted[0].action)
        assertEquals(1000L, emitted[0].downTime)
        assertEquals(1, emitted[0].pointerCount)

        val expectedPointerDown =
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        assertEquals(expectedPointerDown, emitted[1].action)
        assertEquals(1000L, emitted[1].downTime)
        assertEquals(1032L, emitted[1].eventTime)
        assertEquals(2, emitted[1].pointerCount)
        assertEquals(listOf(0, 1), emitted[1].pointerIds)
    }

    @Test
    fun `synthesized pointer down in move batch preserves original gesture downTime`() {
        var now = 2000L
        val emitted = mutableListOf<TouchInjector.EmittedTouch>()
        val injector = TouchInjector(1408, 792, { 7 }, { null }, { }).apply {
            uptimeMillis = { now }
            eventEmitter = { emitted.add(it) }
        }

        val down0 = TouchEvent(InputMsg.TOUCH_DOWN, 0, 0.2f, 0.2f, 1f, now)
        injector.handleTouchFrame(control(InputMsg.TOUCH_DOWN, down0.encode()))

        now = 2048L
        val batch = TouchMoveBatch(
            listOf(
                TouchEvent(InputMsg.TOUCH_MOVE, 0, 0.25f, 0.25f, 1f, now),
                TouchEvent(InputMsg.TOUCH_MOVE, 1, 0.75f, 0.75f, 1f, now),
            ),
        )
        injector.handleTouchFrame(control(InputMsg.TOUCH_MOVE_BATCH, batch.encode()))

        // DOWN(0) -> synthesized ACTION_POINTER_DOWN(1) -> ACTION_MOVE(0,1)
        assertEquals(3, emitted.size)
        assertEquals(MotionEvent.ACTION_DOWN, emitted[0].action)
        assertEquals(2000L, emitted[0].downTime)

        val expectedPointerDown =
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        assertEquals(expectedPointerDown, emitted[1].action)
        assertEquals(2000L, emitted[1].downTime)

        assertEquals(MotionEvent.ACTION_MOVE, emitted[2].action)
        assertEquals(2000L, emitted[2].downTime)
        assertEquals(2, emitted[2].pointerCount)
    }

    @Test
    fun `touch cancel emits single ACTION_CANCEL and clears active pointers`() {
        var now = 3000L
        val emitted = mutableListOf<TouchInjector.EmittedTouch>()
        val injector = TouchInjector(1408, 792, { 7 }, { null }, { }).apply {
            uptimeMillis = { now }
            eventEmitter = { emitted.add(it) }
        }

        injector.handleTouchFrame(
            control(InputMsg.TOUCH_DOWN, TouchEvent(InputMsg.TOUCH_DOWN, 0, 0.2f, 0.2f, 1f, now).encode()),
        )
        now = 3016L
        injector.handleTouchFrame(
            control(InputMsg.TOUCH_DOWN, TouchEvent(InputMsg.TOUCH_DOWN, 1, 0.6f, 0.6f, 1f, now).encode()),
        )
        now = 3040L
        injector.handleTouchFrame(
            control(InputMsg.TOUCH_CANCEL, TouchEvent(InputMsg.TOUCH_CANCEL, 0, 0.2f, 0.2f, 0f, now).encode()),
        )

        assertEquals(3, emitted.size)
        val cancel = emitted[2]
        assertEquals(MotionEvent.ACTION_CANCEL, cancel.action)
        assertEquals(3000L, cancel.downTime)
        assertEquals(3040L, cancel.eventTime)
        assertEquals(2, cancel.pointerCount)
        assertEquals(listOf(0, 1), cancel.pointerIds)
        assertEquals(7, cancel.displayId)
        assertTrue("ACTION_CANCEL 后必须清空 activePointers", injector.activePointerIds().isEmpty())

        // 再次收到 TOUCH_CANCEL 时无活跃指针，必须空操作
        now = 3060L
        injector.handleTouchFrame(
            control(InputMsg.TOUCH_CANCEL, TouchEvent(InputMsg.TOUCH_CANCEL, 0, 0f, 0f, 0f, now).encode()),
        )
        assertEquals(3, emitted.size)
    }

    @Test
    fun `touch cancel with no active pointers is a no-op`() {
        val emitted = mutableListOf<TouchInjector.EmittedTouch>()
        val injector = TouchInjector(1408, 792, { 7 }, { null }, { }).apply {
            uptimeMillis = { 4000L }
            eventEmitter = { emitted.add(it) }
        }

        val cancel = TouchEvent(InputMsg.TOUCH_CANCEL, 0, 0f, 0f, 0f, 4000L)
        injector.handleTouchFrame(control(InputMsg.TOUCH_CANCEL, cancel.encode()))
        assertTrue("无活跃指针时 TOUCH_CANCEL 不应发出事件", emitted.isEmpty())
    }

    @Test
    fun `touch cancel clears active pointers even when displayIdProvider throws`() {
        var shouldThrow = false
        val injector = TouchInjector(
            displayWidth = 1408,
            displayHeight = 792,
            displayIdProvider = {
                if (shouldThrow) error("display gone") else 7
            },
            shellProvider = { null },
            logErr = { },
        ).apply {
            uptimeMillis = { 5000L }
            eventEmitter = { }
        }

        injector.handleTouchFrame(
            control(InputMsg.TOUCH_DOWN, TouchEvent(InputMsg.TOUCH_DOWN, 0, 0.5f, 0.5f, 1f, 5000L).encode()),
        )
        assertEquals(setOf(0), injector.activePointerIds())

        shouldThrow = true
        try {
            injector.handleTouchFrame(
                control(InputMsg.TOUCH_CANCEL, TouchEvent(InputMsg.TOUCH_CANCEL, 0, 0.5f, 0.5f, 0f, 5010L).encode()),
            )
        } catch (_: IllegalStateException) {
            // 预期 displayIdProvider 抛异常，验证 finally 仍清空活跃指针
        }
        assertTrue("异常路径下 finally 仍应清空 activePointers", injector.activePointerIds().isEmpty())
    }
}
