package com.dilinkauto.server.service

import android.view.KeyEvent
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import android.media.session.PlaybackState as FrameworkPlaybackState

/**
 * 车机端 `MediaSession` 声明支持的媒体控制动作掩码，
 * 确保比亚迪 DiLink 系统将方向盘媒体键路由到本应用的 `MediaSession`。
 */
internal const val MEDIA_SESSION_SUPPORTED_ACTIONS: Long =
    FrameworkPlaybackState.ACTION_PLAY or
        FrameworkPlaybackState.ACTION_PAUSE or
        FrameworkPlaybackState.ACTION_PLAY_PAUSE or
        FrameworkPlaybackState.ACTION_SKIP_TO_NEXT or
        FrameworkPlaybackState.ACTION_SKIP_TO_PREVIOUS

/**
 * 映射后的框架层 `PlaybackState` 快照（纯 JVM 可测）。
 */
internal data class FrameworkPlaybackSnapshot(
    val state: Int,
    val positionMs: Long,
    val playbackSpeed: Float,
    val actions: Long = MEDIA_SESSION_SUPPORTED_ACTIONS,
)

/**
 * 判断按键码是否为本模块需要接管的硬件媒体键。
 *
 * 仅覆盖方向盘播放控制五键；返回键、语音助手等非媒体键不在范围内。
 */
internal fun isHandledMediaKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_NEXT,
    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    -> true
    else -> false
}

/**
 * 判断按键码是否为方向盘语音助手触发键。
 *
 * 独立于 [isHandledMediaKeyCode]，仅在投屏会话 `STREAMING` 时转发至手机触发语音助手，
 * 不涉及蓝牙 HFP 或麦克风上行。
 */
internal fun isVoiceAssistKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOICE_ASSIST,
    KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_SEARCH,
    -> true
    else -> false
}

/**
 * 将硬件媒体键码映射为协议层 [MediaAction]（纯 JVM 可测）。
 *
 * [isPlaying] 用于 `KEYCODE_MEDIA_PLAY_PAUSE` 切换键决定发 `PAUSE` 还是 `PLAY`。
 */
internal fun mediaKeyCodeToAction(keyCode: Int, isPlaying: Boolean): MediaAction? = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY -> MediaAction.PLAY
    KeyEvent.KEYCODE_MEDIA_PAUSE -> MediaAction.PAUSE
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (isPlaying) MediaAction.PAUSE else MediaAction.PLAY
    KeyEvent.KEYCODE_MEDIA_NEXT -> MediaAction.NEXT
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> MediaAction.PREVIOUS
    else -> null
}

/**
 * 将协议层 [PlaybackState] 映射为框架层 `android.media.session.PlaybackState` 参数（纯 JVM 可测）。
 *
 * 当手机端尚未推送 `MEDIA_PLAYBACK_STATE`（`protocolState == null`）时，投屏会话期间
 * 默认上报 `STATE_PLAYING`，确保 DiLink 车机把方向盘媒体键路由到 DiLink-Auto。
 */
internal fun toFrameworkPlaybackState(protocolState: PlaybackState?): FrameworkPlaybackSnapshot {
    if (protocolState == null) {
        return FrameworkPlaybackSnapshot(
            state = FrameworkPlaybackState.STATE_PLAYING,
            positionMs = FrameworkPlaybackState.PLAYBACK_POSITION_UNKNOWN,
            playbackSpeed = 1.0f,
        )
    }
    return when (protocolState.state) {
        PlaybackState.PLAYING -> FrameworkPlaybackSnapshot(
            state = FrameworkPlaybackState.STATE_PLAYING,
            positionMs = protocolState.positionMs,
            playbackSpeed = 1.0f,
        )
        PlaybackState.PAUSED -> FrameworkPlaybackSnapshot(
            state = FrameworkPlaybackState.STATE_PAUSED,
            positionMs = protocolState.positionMs,
            playbackSpeed = 0.0f,
        )
        PlaybackState.STOPPED -> FrameworkPlaybackSnapshot(
            state = FrameworkPlaybackState.STATE_STOPPED,
            positionMs = protocolState.positionMs,
            playbackSpeed = 0.0f,
        )
        else -> FrameworkPlaybackSnapshot(
            state = FrameworkPlaybackState.STATE_PAUSED,
            positionMs = protocolState.positionMs,
            playbackSpeed = 0.0f,
        )
    }
}
