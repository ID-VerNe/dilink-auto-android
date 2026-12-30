package com.dilinkauto.server.service

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.os.Build
import android.view.KeyEvent
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import android.media.session.PlaybackState as FrameworkPlaybackState

/**
 * 车机端框架层 `android.media.session.MediaSession` 生命周期管理器。
 *
 * 职责：
 * - 在 `STREAMING` 会话期间创建并激活 `MediaSession`，断开或服务销毁时释放；
 * - 将 `onPlay` / `onPause` / `onSkipToNext` / `onSkipToPrevious` / `onMediaButtonEvent`
 *   映射为 [MediaAction] 并经 [sendMediaAction] 发往手机端；
 * - 与 `CarSessionCoordinator.playbackState` 同步播放状态，使 DiLink 方向盘媒体键路由到本应用；
 * - 所有框架调用均做异常隔离，确保媒体会话故障不会干扰视频投屏。
 */
internal class CarMediaSessionManager(
    private val context: Context,
    private val sendMediaAction: (MediaAction) -> Unit,
    private val currentPlaybackState: () -> PlaybackState?,
    private val log: (String) -> Unit,
    private val onVoiceAssist: () -> Unit = {},
) {

    private val lock = Any()
    private var mediaSession: MediaSession? = null

    /**
     * 当手机端未下发 `MEDIA_PLAYBACK_STATE`（`null`）时，记录本地推断的播放状态，
     * 使 `KEYCODE_MEDIA_PLAY_PAUSE` 能够交替发送 `PAUSE` / `PLAY`。
     */
    @Volatile
    private var assumedPlaying: Boolean = true

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() {
            dispatchAction(MediaAction.PLAY, source = "MediaSession.onPlay")
        }

        override fun onPause() {
            dispatchAction(MediaAction.PAUSE, source = "MediaSession.onPause")
        }

        override fun onSkipToNext() {
            dispatchAction(MediaAction.NEXT, source = "MediaSession.onSkipToNext")
        }

        override fun onSkipToPrevious() {
            dispatchAction(MediaAction.PREVIOUS, source = "MediaSession.onSkipToPrevious")
        }

        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val keyEvent = extractKeyEvent(mediaButtonIntent)
            val isVoice = keyEvent != null && isVoiceAssistKeyCode(keyEvent.keyCode)
            val isMedia = keyEvent != null && isHandledMediaKeyCode(keyEvent.keyCode)
            return if (!isVoice && !isMedia) {
                super.onMediaButtonEvent(mediaButtonIntent)
            } else {
                if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                    if (isVoice) {
                        dispatchVoiceAssist(source = "MediaSession.onMediaButtonEvent")
                    } else {
                        handleMediaKeyCode(keyEvent.keyCode, source = "MediaSession.onMediaButtonEvent")
                    }
                }
                // 消费该媒体/语音键的 DOWN/UP/repeat，避免框架回退再触发一次造成重复发送。
                true
            }
        }
    }

    /** 激活 `MediaSession`（幂等）；进入 `STREAMING` 时调用。 */
    fun activate(initialPlaybackState: PlaybackState?) {
        synchronized(lock) {
            try {
                if (mediaSession == null) {
                    assumedPlaying = initialPlaybackState?.state != PlaybackState.PAUSED &&
                        initialPlaybackState?.state != PlaybackState.STOPPED
                    val session = MediaSession(context, SESSION_TAG)
                    session.setCallback(callback)
                    applyPlaybackStateLocked(session, initialPlaybackState)
                    session.isActive = true
                    mediaSession = session
                    log("MediaSession activated")
                } else {
                    mediaSession?.let { session ->
                        applyPlaybackStateLocked(session, initialPlaybackState)
                        if (!session.isActive) session.isActive = true
                    }
                }
            } catch (e: Exception) {
                log("MediaSession activate failed (non-fatal): ${e.message}")
            }
        }
    }

    /** 将 `CarSessionCoordinator.playbackState` 同步到已激活的 `MediaSession`。 */
    fun updatePlaybackState(protocolState: PlaybackState?) {
        synchronized(lock) {
            if (protocolState != null) {
                assumedPlaying = protocolState.state == PlaybackState.PLAYING
            }
            val session = mediaSession ?: return
            try {
                applyPlaybackStateLocked(session, protocolState)
            } catch (e: Exception) {
                log("MediaSession updatePlaybackState failed (non-fatal): ${e.message}")
            }
        }
    }

    /**
     * 处理硬件媒体键码（供 `MediaSession.Callback.onMediaButtonEvent` 与 `MainActivity` 兜底路径共用）。
     *
     * @return 若按键码为已支持的媒体键并已派发则返回 true。
     */
    fun handleMediaKeyCode(keyCode: Int, source: String): Boolean {
        val protocolState = currentPlaybackState()
        val isPlaying = protocolState?.let { it.state == PlaybackState.PLAYING } ?: assumedPlaying
        val action = mediaKeyCodeToAction(keyCode, isPlaying) ?: return false
        dispatchAction(action, source)
        return true
    }

    /** 释放 `MediaSession`（幂等）；离开 `STREAMING` 或服务销毁时调用。 */
    fun release() {
        synchronized(lock) {
            val session = mediaSession ?: return
            mediaSession = null
            try {
                session.isActive = false
                session.setCallback(null)
                session.release()
                log("MediaSession released")
            } catch (e: Exception) {
                log("MediaSession release failed (non-fatal): ${e.message}")
            }
        }
    }

    private fun dispatchVoiceAssist(source: String) {
        log("$source -> TRIGGER_VOICE_ASSIST")
        try {
            onVoiceAssist()
        } catch (e: Exception) {
            log("onVoiceAssist failed (non-fatal): ${e.message}")
        }
    }

    private fun dispatchAction(action: MediaAction, source: String) {
        when (action) {
            MediaAction.PLAY -> assumedPlaying = true
            MediaAction.PAUSE -> assumedPlaying = false
            else -> {}
        }
        log("$source -> $action")
        try {
            sendMediaAction(action)
        } catch (e: Exception) {
            log("sendMediaAction($action) failed (non-fatal): ${e.message}")
        }
    }

    private fun applyPlaybackStateLocked(session: MediaSession, protocolState: PlaybackState?) {
        val snapshot = toFrameworkPlaybackState(protocolState)
        val fwState = FrameworkPlaybackState.Builder()
            .setActions(snapshot.actions)
            .setState(snapshot.state, snapshot.positionMs, snapshot.playbackSpeed)
            .build()
        session.setPlaybackState(fwState)
    }

    private fun extractKeyEvent(intent: Intent): KeyEvent? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    } catch (e: Exception) {
        log("extractKeyEvent failed: ${e.message}")
        null
    }

    companion object {
        private const val SESSION_TAG = "DiLinkAutoMediaSession"
    }
}
