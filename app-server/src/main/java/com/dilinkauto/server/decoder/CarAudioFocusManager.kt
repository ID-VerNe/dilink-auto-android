package com.dilinkauto.server.decoder

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.dilinkauto.protocol.MediaAction

/**
 * 车机端 `AudioManager` 音频焦点管理器（API 26+ `AudioFocusRequest`）。
 *
 * 所有系统调用均用 `try/catch` 隔离，遵循 `AudioPlayer` 的 R6 原则：
 * 音频焦点异常绝不影响视频投屏会话。
 */
internal class CarAudioFocusManager(
    context: Context,
    private val onGainChanged: (Float) -> Unit,
    private val onMediaAction: (MediaAction) -> Unit,
    private val log: (String) -> Unit,
) : AudioFocusController {

    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lock = Any()
    private val stateMachine = AudioFocusStateMachine()
    private var activeRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val effect = synchronized(lock) {
            stateMachine.onFocusChange(focusChange).also { eff ->
                safeApplyGain(eff.volume)
            }
        }
        log("focusChange=$focusChange -> state=${effect.state} vol=${effect.volume} action=${effect.mediaAction}")
        effect.mediaAction?.let { action ->
            try {
                onMediaAction(action)
            } catch (e: Exception) {
                log("onMediaAction($action) failed: ${e.message}")
            }
        }
    }

    override fun requestFocus(): AudioFocusEffect = synchronized(lock) {
        val manager = audioManager
        if (manager == null) {
            log("AudioManager unavailable — skipping unmuted playback")
            val effect = stateMachine.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            safeApplyGain(effect.volume)
            return@synchronized effect
        }
        try {
            val request = activeRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { activeRequest = it }

            val result = manager.requestAudioFocus(request)
            val effect = stateMachine.onRequestResult(result)
            safeApplyGain(effect.volume)
            log("requestAudioFocus result=$result -> state=${effect.state} vol=${effect.volume}")
            effect
        } catch (e: Exception) {
            log("requestAudioFocus failed (non-fatal): ${e.message}")
            val effect = stateMachine.onRequestResult(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            safeApplyGain(effect.volume)
            effect
        }
    }

    override fun abandonFocus() {
        synchronized(lock) {
            val request = activeRequest
            activeRequest = null
            stateMachine.onAbandoned()
            if (request != null) {
                try {
                    val result = audioManager?.abandonAudioFocusRequest(request)
                    log("abandonAudioFocusRequest result=$result")
                } catch (e: Exception) {
                    log("abandonAudioFocusRequest failed (non-fatal): ${e.message}")
                }
            }
        }
    }

    private fun safeApplyGain(volume: Float) {
        try {
            onGainChanged(volume)
        } catch (e: Exception) {
            log("onGainChanged($volume) failed: ${e.message}")
        }
    }
}
