package com.dilinkauto.server.decoder

import android.media.AudioManager
import com.dilinkauto.protocol.MediaAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 车机端音频焦点状态机与 `AudioPlayer` 焦点释放接线单测。
 */
class AudioFocusPolicyTest {

    @Test
    fun requestGranted_setsFullGainAndGrantedState() {
        val sm = AudioFocusStateMachine()
        val effect = sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        assertEquals(AudioFocusState.GRANTED, effect.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, effect.volume, 0.0001f)
        assertNull(effect.mediaAction)
        assertEquals(AudioFocusState.GRANTED, sm.state)
    }

    @Test
    fun requestDenied_mutesPlayback() {
        val sm = AudioFocusStateMachine()
        val effect = sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        assertEquals(AudioFocusState.LOST, effect.state)
        assertEquals(AUDIO_FOCUS_GAIN_MUTED, effect.volume, 0.0001f)
        assertNull(effect.mediaAction)
    }

    @Test
    fun requestDelayed_mutesUntilGainArrivesWithoutAutoPlay() {
        val sm = AudioFocusStateMachine()
        val delayed = sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
        assertEquals(AudioFocusState.PAUSED_TRANSIENT, delayed.state)
        assertEquals(AUDIO_FOCUS_GAIN_MUTED, delayed.volume, 0.0001f)
        assertNull(delayed.mediaAction)

        val gained = sm.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioFocusState.GRANTED, gained.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, gained.volume, 0.0001f)
        assertNull(gained.mediaAction)
    }

    @Test
    fun transientCanDuck_lowersGainAndGainRestoresFullGain() {
        val sm = AudioFocusStateMachine()
        sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val ducked = sm.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(AudioFocusState.DUCKED, ducked.state)
        assertEquals(AUDIO_FOCUS_GAIN_DUCKED, ducked.volume, 0.0001f)
        assertNull(ducked.mediaAction)

        val restored = sm.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioFocusState.GRANTED, restored.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, restored.volume, 0.0001f)
        assertNull(restored.mediaAction)
    }

    @Test
    fun transientLoss_mutesAndPauses_thenGainResumesPlay() {
        val sm = AudioFocusStateMachine()
        sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val lost = sm.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(AudioFocusState.PAUSED_TRANSIENT, lost.state)
        assertEquals(AUDIO_FOCUS_GAIN_MUTED, lost.volume, 0.0001f)
        assertEquals(MediaAction.PAUSE, lost.mediaAction)

        val resumed = sm.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioFocusState.GRANTED, resumed.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, resumed.volume, 0.0001f)
        assertEquals(MediaAction.PLAY, resumed.mediaAction)
    }

    @Test
    fun permanentLoss_mutesAndPauses_andLaterGainDoesNotAutoResume() {
        val sm = AudioFocusStateMachine()
        sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val lost = sm.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(AudioFocusState.LOST, lost.state)
        assertEquals(AUDIO_FOCUS_GAIN_MUTED, lost.volume, 0.0001f)
        assertEquals(MediaAction.PAUSE, lost.mediaAction)

        val gained = sm.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioFocusState.GRANTED, gained.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, gained.volume, 0.0001f)
        assertNull(gained.mediaAction)
    }

    @Test
    fun unknownFocusChange_preservesCurrentStateAndGain() {
        val sm = AudioFocusStateMachine()
        sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        sm.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        val unknown = sm.onFocusChange(9999)
        assertEquals(AudioFocusState.DUCKED, unknown.state)
        assertEquals(AUDIO_FOCUS_GAIN_DUCKED, unknown.volume, 0.0001f)
        assertNull(unknown.mediaAction)
    }

    @Test
    fun abandoned_resetsStateToNone() {
        val sm = AudioFocusStateMachine()
        sm.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        sm.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        val abandoned = sm.onAbandoned()
        assertEquals(AudioFocusState.NONE, abandoned.state)
        assertEquals(AUDIO_FOCUS_GAIN_FULL, abandoned.volume, 0.0001f)
        assertNull(abandoned.mediaAction)
        assertEquals(AudioFocusState.NONE, sm.state)
    }

    @Test
    fun audioPlayerStop_abandonsAudioFocusEvenWhenNotRunning_andSwallowsErrors() {
        var abandonCalls = 0
        val logs = mutableListOf<String>()
        val player = AudioPlayer().apply {
            logSink = { logs.add(it) }
            audioFocusController = object : AudioFocusController {
                override fun requestFocus(): AudioFocusEffect =
                    AudioFocusEffect(AudioFocusState.GRANTED, AUDIO_FOCUS_GAIN_FULL)

                override fun abandonFocus() {
                    abandonCalls++
                    throw IllegalStateException("simulated AudioManager failure")
                }
            }
        }

        // 未启动时调用 stop() 也应安全释放焦点且不向外抛异常
        player.stop()
        assertEquals(1, abandonCalls)
        assertTrue(logs.any { it.contains("abandonFocus failed") })

        // setFocusGain 在无活跃 AudioTrack 时安全无异常
        player.setFocusGain(AUDIO_FOCUS_GAIN_DUCKED)
        player.setFocusGain(AUDIO_FOCUS_GAIN_MUTED)
        player.setFocusGain(AUDIO_FOCUS_GAIN_FULL)
    }
}
