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
    fun `keyboard action shows on expand hides on collapse and stays idle otherwise`() {
        // 展开：显式拉起；收起：显式收起
        assertEquals(KeyboardAction.SHOW, keyboardActionOnBarVisible(barVisible = true, wasBarVisible = false))
        assertEquals(KeyboardAction.HIDE, keyboardActionOnBarVisible(barVisible = false, wasBarVisible = true))
        // 状态不变：手势/系统收起键盘后不自动重拉（issue #343 项 4）
        assertEquals(KeyboardAction.NONE, keyboardActionOnBarVisible(barVisible = true, wasBarVisible = true))
        assertEquals(KeyboardAction.NONE, keyboardActionOnBarVisible(barVisible = false, wasBarVisible = false))
    }

    @Test
    fun `draft clears only when service accepted the send`() {
        assertEquals("", draftAfterSendAccepted("你好", accepted = true))
        assertEquals("你好", draftAfterSendAccepted("你好", accepted = false))
    }

    @Test
    fun `opening text input suppresses compact mini player and restores compact on close`() {
        val initial = MirrorBottomOverlayState(activeMiniPlayerMode = MiniPlayerMode.COMPACT)

        val suppressed = arbitrateMirrorBottomOverlay(initial, textInputBarVisible = true)
        assertFalse(suppressed.nowPlayingVisible)
        assertEquals(MiniPlayerMode.COMPACT, suppressed.suspendedMiniPlayerMode)

        // 保持展开期间重复重组不丢失暂存模式
        val stillSuppressed = arbitrateMirrorBottomOverlay(suppressed, textInputBarVisible = true)
        assertFalse(stillSuppressed.nowPlayingVisible)
        assertEquals(MiniPlayerMode.COMPACT, stillSuppressed.suspendedMiniPlayerMode)

        val restored = arbitrateMirrorBottomOverlay(stillSuppressed, textInputBarVisible = false)
        assertTrue(restored.nowPlayingVisible)
        assertEquals(MiniPlayerMode.COMPACT, restored.activeMiniPlayerMode)
        assertEquals(null, restored.suspendedMiniPlayerMode)
    }

    @Test
    fun `opening text input suppresses expanded mini player and restores expanded on close`() {
        val expanded = updateMirrorMiniPlayerMode(MirrorBottomOverlayState(), MiniPlayerMode.EXPANDED)
        assertEquals(MiniPlayerMode.EXPANDED, expanded.activeMiniPlayerMode)
        assertTrue(expanded.nowPlayingVisible)

        val suppressed = arbitrateMirrorBottomOverlay(expanded, textInputBarVisible = true)
        assertFalse(suppressed.nowPlayingVisible)
        assertEquals(MiniPlayerMode.EXPANDED, suppressed.suspendedMiniPlayerMode)

        val restored = arbitrateMirrorBottomOverlay(suppressed, textInputBarVisible = false)
        assertTrue(restored.nowPlayingVisible)
        assertEquals(MiniPlayerMode.EXPANDED, restored.activeMiniPlayerMode)
        assertEquals(null, restored.suspendedMiniPlayerMode)
    }

    @Test
    fun `opening text input suppresses collapsed mini player and restores collapsed on close`() {
        val collapsed = updateMirrorMiniPlayerMode(MirrorBottomOverlayState(), MiniPlayerMode.COLLAPSED)
        val suppressed = arbitrateMirrorBottomOverlay(collapsed, textInputBarVisible = true)
        assertFalse(suppressed.nowPlayingVisible)
        assertEquals(MiniPlayerMode.COLLAPSED, suppressed.suspendedMiniPlayerMode)

        val restored = arbitrateMirrorBottomOverlay(suppressed, textInputBarVisible = false)
        assertTrue(restored.nowPlayingVisible)
        assertEquals(MiniPlayerMode.COLLAPSED, restored.activeMiniPlayerMode)
        assertEquals(null, restored.suspendedMiniPlayerMode)
    }

    @Test
    fun `isCompactTextInputBar switches at 500dp container width boundary`() {
        assertTrue("457dp 内容区（533dp - 76dp 左侧栏）必须走双行堆叠布局", isCompactTextInputBar(457f))
        assertTrue("499dp 仍低于 500dp 断点，必须走双行堆叠布局", isCompactTextInputBar(499f))
        assertFalse("500dp 起切回单行横排布局", isCompactTextInputBar(500f))
        assertFalse("宽屏 640dp 走单行横排布局", isCompactTextInputBar(640f))
    }
}
