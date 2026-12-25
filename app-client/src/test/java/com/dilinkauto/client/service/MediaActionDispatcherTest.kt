package com.dilinkauto.client.service

import android.view.KeyEvent
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.ProtocolDecodeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机端 `DataMsg.MEDIA_ACTION` 解码、按键映射与坏载荷防护单测。
 */
class MediaActionDispatcherTest {

    @Test
    fun mediaActionToKeyCode_mapsSupportedActionsAndReturnsNullForSeek() {
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, mediaActionToKeyCode(MediaAction.PLAY))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, mediaActionToKeyCode(MediaAction.PAUSE))
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, mediaActionToKeyCode(MediaAction.NEXT))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, mediaActionToKeyCode(MediaAction.PREVIOUS))
        assertNull(mediaActionToKeyCode(MediaAction.SEEK))
    }

    @Test
    fun handleMediaActionPayload_dispatchesPairedDownAndUpForAllTransportActions() {
        val cases = listOf(
            MediaAction.PLAY to KeyEvent.KEYCODE_MEDIA_PLAY,
            MediaAction.PAUSE to KeyEvent.KEYCODE_MEDIA_PAUSE,
            MediaAction.NEXT to KeyEvent.KEYCODE_MEDIA_NEXT,
            MediaAction.PREVIOUS to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )

        for ((action, expectedKeyCode) in cases) {
            val dispatched = mutableListOf<Pair<Int, Int>>()
            val warnings = mutableListOf<String>()

            val handled = handleMediaActionPayload(
                payload = byteArrayOf(action.id),
                dispatchKeyEvent = { keyAction, keyCode -> dispatched.add(keyAction to keyCode) },
                logWarn = { warnings.add(it) },
            )

            assertTrue("Expected $action to be handled", handled)
            assertEquals(
                listOf(
                    KeyEvent.ACTION_DOWN to expectedKeyCode,
                    KeyEvent.ACTION_UP to expectedKeyCode,
                ),
                dispatched,
            )
            assertTrue("Unexpected warnings for $action: $warnings", warnings.isEmpty())
        }
    }

    @Test
    fun handleMediaActionPayload_ignoresSeekSafely() {
        val dispatched = mutableListOf<Pair<Int, Int>>()
        val warnings = mutableListOf<String>()

        val handled = handleMediaActionPayload(
            payload = byteArrayOf(MediaAction.SEEK.id),
            dispatchKeyEvent = { keyAction, keyCode -> dispatched.add(keyAction to keyCode) },
            logWarn = { warnings.add(it) },
        )

        assertFalse(handled)
        assertTrue(dispatched.isEmpty())
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("SEEK"))
    }

    @Test
    fun handleMediaActionPayload_rejectsEmptyPayloadAndLogsWarning() {
        val dispatched = mutableListOf<Pair<Int, Int>>()
        val warnings = mutableListOf<String>()

        val handled = handleMediaActionPayload(
            payload = byteArrayOf(),
            dispatchKeyEvent = { keyAction, keyCode -> dispatched.add(keyAction to keyCode) },
            logWarn = { warnings.add(it) },
        )

        assertFalse(handled)
        assertTrue(dispatched.isEmpty())
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("Malformed MEDIA_ACTION"))
    }

    @Test
    fun handleMediaActionPayload_rejectsUnknownActionIdAndLogsWarning() {
        for (invalidId in listOf(99.toByte(), (-1).toByte(), 5.toByte())) {
            val dispatched = mutableListOf<Pair<Int, Int>>()
            val warnings = mutableListOf<String>()

            val handled = handleMediaActionPayload(
                payload = byteArrayOf(invalidId),
                dispatchKeyEvent = { keyAction, keyCode -> dispatched.add(keyAction to keyCode) },
                logWarn = { warnings.add(it) },
            )

            assertFalse("Invalid id $invalidId must be rejected", handled)
            assertTrue(dispatched.isEmpty())
            assertEquals(1, warnings.size)
            assertTrue(warnings[0].contains("Malformed MEDIA_ACTION"))
        }
    }

    @Test(expected = ProtocolDecodeException::class)
    fun decodeMediaAction_throwsOnEmptyPayload() {
        decodeMediaAction(byteArrayOf())
    }

    @Test(expected = ProtocolDecodeException::class)
    fun decodeMediaAction_throwsOnUnknownId() {
        decodeMediaAction(byteArrayOf(42))
    }

    @Test
    fun handleMediaActionPayload_isolatesDispatchException() {
        val warnings = mutableListOf<String>()

        val handled = handleMediaActionPayload(
            payload = byteArrayOf(MediaAction.PLAY.id),
            dispatchKeyEvent = { _, _ -> throw SecurityException("simulated AudioManager failure") },
            logWarn = { warnings.add(it) },
        )

        assertFalse(handled)
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("dispatch failed"))
    }
}
