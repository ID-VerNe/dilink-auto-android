package com.dilinkauto.server.service

import android.view.KeyEvent
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import android.media.session.PlaybackState as FrameworkPlaybackState

/**
 * 车机端 `MediaSession` 按键映射与播放状态同步纯逻辑单测。
 */
class MediaSessionPolicyTest {

    @Test
    fun isHandledMediaKeyCode_acceptsFiveMediaKeysAndRejectsOthers() {
        assertTrue(isHandledMediaKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(isHandledMediaKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertTrue(isHandledMediaKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertTrue(isHandledMediaKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertTrue(isHandledMediaKeyCode(KeyEvent.KEYCODE_MEDIA_PREVIOUS))

        assertFalse(isHandledMediaKeyCode(KeyEvent.KEYCODE_BACK))
        assertFalse(isHandledMediaKeyCode(KeyEvent.KEYCODE_VOICE_ASSIST))
        assertFalse(isHandledMediaKeyCode(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(isHandledMediaKeyCode(KeyEvent.KEYCODE_HOME))
    }

    @Test
    fun isVoiceAssistKeyCode_acceptsVoiceKeysAndRejectsMediaAndNavKeys() {
        assertTrue(isVoiceAssistKeyCode(KeyEvent.KEYCODE_VOICE_ASSIST))
        assertTrue(isVoiceAssistKeyCode(KeyEvent.KEYCODE_ASSIST))
        assertTrue(isVoiceAssistKeyCode(KeyEvent.KEYCODE_SEARCH))

        assertFalse(isVoiceAssistKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertFalse(isVoiceAssistKeyCode(KeyEvent.KEYCODE_BACK))
        assertFalse(isVoiceAssistKeyCode(KeyEvent.KEYCODE_HOME))
        assertFalse(isVoiceAssistKeyCode(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun mediaKeyCodeToAction_mapsAllFiveKeys() {
        assertEquals(MediaAction.PLAY, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PLAY, isPlaying = false))
        assertEquals(MediaAction.PLAY, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PLAY, isPlaying = true))
        assertEquals(MediaAction.PAUSE, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PAUSE, isPlaying = true))
        assertEquals(MediaAction.PAUSE, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PAUSE, isPlaying = false))
        assertEquals(MediaAction.PAUSE, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, isPlaying = true))
        assertEquals(MediaAction.PLAY, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, isPlaying = false))
        assertEquals(MediaAction.NEXT, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_NEXT, isPlaying = true))
        assertEquals(MediaAction.PREVIOUS, mediaKeyCodeToAction(KeyEvent.KEYCODE_MEDIA_PREVIOUS, isPlaying = true))
        assertNull(mediaKeyCodeToAction(KeyEvent.KEYCODE_BACK, isPlaying = true))
    }

    @Test
    fun toFrameworkPlaybackState_mapsProtocolStatesAndNullDefault() {
        val nullSnapshot = toFrameworkPlaybackState(null)
        assertEquals(FrameworkPlaybackState.STATE_PLAYING, nullSnapshot.state)
        assertEquals(FrameworkPlaybackState.PLAYBACK_POSITION_UNKNOWN, nullSnapshot.positionMs)
        assertEquals(1.0f, nullSnapshot.playbackSpeed, 0.0001f)
        assertEquals(MEDIA_SESSION_SUPPORTED_ACTIONS, nullSnapshot.actions)

        val playing = toFrameworkPlaybackState(PlaybackState(PlaybackState.PLAYING, 12_345L))
        assertEquals(FrameworkPlaybackState.STATE_PLAYING, playing.state)
        assertEquals(12_345L, playing.positionMs)
        assertEquals(1.0f, playing.playbackSpeed, 0.0001f)

        val paused = toFrameworkPlaybackState(PlaybackState(PlaybackState.PAUSED, 5_000L))
        assertEquals(FrameworkPlaybackState.STATE_PAUSED, paused.state)
        assertEquals(5_000L, paused.positionMs)
        assertEquals(0.0f, paused.playbackSpeed, 0.0001f)

        val stopped = toFrameworkPlaybackState(PlaybackState(PlaybackState.STOPPED, 0L))
        assertEquals(FrameworkPlaybackState.STATE_STOPPED, stopped.state)
        assertEquals(0L, stopped.positionMs)
        assertEquals(0.0f, stopped.playbackSpeed, 0.0001f)

        val unknown = toFrameworkPlaybackState(PlaybackState(99.toByte(), 100L))
        assertEquals(FrameworkPlaybackState.STATE_PAUSED, unknown.state)
        assertEquals(100L, unknown.positionMs)
        assertEquals(0.0f, unknown.playbackSpeed, 0.0001f)
    }
}
