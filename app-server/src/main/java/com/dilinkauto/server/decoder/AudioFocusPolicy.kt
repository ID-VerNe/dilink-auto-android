package com.dilinkauto.server.decoder

import android.media.AudioManager
import com.dilinkauto.protocol.MediaAction

/** 车机端音频焦点满音量增益。 */
internal const val AUDIO_FOCUS_GAIN_FULL = 1.0f

/** 车机端临时避让（导航播报等）时的压低音量增益。 */
internal const val AUDIO_FOCUS_GAIN_DUCKED = 0.2f

/** 车机端失去焦点或被拒时的静音增益。 */
internal const val AUDIO_FOCUS_GAIN_MUTED = 0.0f

/** 音频焦点状态（纯 JVM 可测状态机，不依赖 Android 运行时）。 */
internal enum class AudioFocusState {
    /** 未申请或已释放。 */
    NONE,

    /** 已获得焦点，满音量播放。 */
    GRANTED,

    /** 临时避让压低音量（如车机导航播报）。 */
    DUCKED,

    /** 临时失去焦点并静音/暂停（如蓝牙来电），恢复时自动恢复播放。 */
    PAUSED_TRANSIENT,

    /** 永久失去焦点（如切回车机收音机）或申请被拒，保持静音。 */
    LOST,
}

/**
 * 一次音频焦点状态迁移产生的副作用：
 * - [state]：迁移后的焦点状态；
 * - [volume]：需要同步给 `AudioTrack.setVolume` 的目标增益；
 * - [mediaAction]：需要通知手机端执行的媒体动作（`PAUSE` / `PLAY` / `null`）。
 */
internal data class AudioFocusEffect(
    val state: AudioFocusState,
    val volume: Float,
    val mediaAction: MediaAction? = null,
)

/**
 * 车机端 `AudioPlayer` 依赖的焦点控制器抽象。
 *
 * 抽成接口以便 `AudioPlayer` 在纯 JVM 单测里注入假实现，不直接耦合 `Context` / `AudioManager`。
 */
internal interface AudioFocusController {
    /** 播放启动前申请 `AUDIOFOCUS_GAIN`，返回初始状态与增益（异常不得向外抛）。 */
    fun requestFocus(): AudioFocusEffect

    /** 播放停止或会话断开时释放音频焦点（幂等，异常不得向外抛）。 */
    fun abandonFocus()
}

/**
 * 车机端音频焦点状态机（纯 JVM 可测）。
 *
 * 迁移规则：
 * - `requestAudioFocus` 返回 `GRANTED` → `GRANTED`（1.0f）；`DELAYED` → `PAUSED_TRANSIENT`（0.0f）；
 *   `FAILED` 或其他值 → `LOST`（0.0f，跳过放音）。
 * - `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` → `DUCKED`（0.2f）。
 * - `AUDIOFOCUS_LOSS_TRANSIENT` → `PAUSED_TRANSIENT`（0.0f + `MediaAction.PAUSE`）。
 * - `AUDIOFOCUS_LOSS` → `LOST`（0.0f + `MediaAction.PAUSE`）。
 * - `AUDIOFOCUS_GAIN` → `GRANTED`（1.0f；若此前处于 `PAUSED_TRANSIENT` 且曾因临时失焦暂停，则补发 `MediaAction.PLAY`）。
 * - `abandon` → `NONE`（恢复默认增益 1.0f，不发媒体动作）。
 */
internal class AudioFocusStateMachine {

    @Volatile
    private var currentState: AudioFocusState = AudioFocusState.NONE

    @Volatile
    private var pausedByTransientLoss: Boolean = false

    val state: AudioFocusState get() = currentState

    fun onRequestResult(result: Int): AudioFocusEffect = synchronized(this) {
        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                currentState = AudioFocusState.GRANTED
                pausedByTransientLoss = false
                AudioFocusEffect(AudioFocusState.GRANTED, AUDIO_FOCUS_GAIN_FULL)
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                currentState = AudioFocusState.PAUSED_TRANSIENT
                pausedByTransientLoss = false
                AudioFocusEffect(AudioFocusState.PAUSED_TRANSIENT, AUDIO_FOCUS_GAIN_MUTED)
            }
            else -> {
                currentState = AudioFocusState.LOST
                pausedByTransientLoss = false
                AudioFocusEffect(AudioFocusState.LOST, AUDIO_FOCUS_GAIN_MUTED)
            }
        }
    }

    fun onFocusChange(focusChange: Int): AudioFocusEffect = synchronized(this) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                val shouldResume = currentState == AudioFocusState.PAUSED_TRANSIENT && pausedByTransientLoss
                currentState = AudioFocusState.GRANTED
                pausedByTransientLoss = false
                AudioFocusEffect(
                    state = AudioFocusState.GRANTED,
                    volume = AUDIO_FOCUS_GAIN_FULL,
                    mediaAction = if (shouldResume) MediaAction.PLAY else null,
                )
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                currentState = AudioFocusState.DUCKED
                AudioFocusEffect(
                    state = AudioFocusState.DUCKED,
                    volume = AUDIO_FOCUS_GAIN_DUCKED,
                )
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                currentState = AudioFocusState.PAUSED_TRANSIENT
                pausedByTransientLoss = true
                AudioFocusEffect(
                    state = AudioFocusState.PAUSED_TRANSIENT,
                    volume = AUDIO_FOCUS_GAIN_MUTED,
                    mediaAction = MediaAction.PAUSE,
                )
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                currentState = AudioFocusState.LOST
                pausedByTransientLoss = false
                AudioFocusEffect(
                    state = AudioFocusState.LOST,
                    volume = AUDIO_FOCUS_GAIN_MUTED,
                    mediaAction = MediaAction.PAUSE,
                )
            }
            else -> {
                AudioFocusEffect(
                    state = currentState,
                    volume = volumeFor(currentState),
                )
            }
        }
    }

    fun onAbandoned(): AudioFocusEffect = synchronized(this) {
        currentState = AudioFocusState.NONE
        pausedByTransientLoss = false
        AudioFocusEffect(AudioFocusState.NONE, AUDIO_FOCUS_GAIN_FULL)
    }

    private fun volumeFor(state: AudioFocusState): Float = when (state) {
        AudioFocusState.NONE, AudioFocusState.GRANTED -> AUDIO_FOCUS_GAIN_FULL
        AudioFocusState.DUCKED -> AUDIO_FOCUS_GAIN_DUCKED
        AudioFocusState.PAUSED_TRANSIENT, AudioFocusState.LOST -> AUDIO_FOCUS_GAIN_MUTED
    }
}
