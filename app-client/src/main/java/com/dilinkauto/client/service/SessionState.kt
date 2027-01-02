package com.dilinkauto.client.service

/**
 * Lifecycle states of the client car connection session.
 *
 * Extracted from [ConnectionService] (SRP) to decouple session lifecycle
 * state definition from the Android Service host.
 */
enum class SessionState {
    IDLE,
    WAITING,
    CONNECTED,
    STREAMING,
    ;

    val isRunning: Boolean
        get() = this != IDLE
}

/**
 * issue #338：只有真正处于 STREAMING 且状态为「隐藏手机屏幕」时才渲染全屏黑遮罩。
 * 断连 / 回待机 / 握手阶段一律不遮罩，避免残留黑屏。
 */
fun shouldShowPhoneScreenMask(state: SessionState, phoneScreenHidden: Boolean): Boolean =
    state == SessionState.STREAMING && phoneScreenHidden

/**
 * 仅在 STREAMING 期间保持屏幕常亮，避免 IDLE / WAITING / CONNECTED 阶段无谓耗电。
 */
fun shouldKeepScreenOn(state: SessionState): Boolean =
    state == SessionState.STREAMING
