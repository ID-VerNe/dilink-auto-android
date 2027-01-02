package com.dilinkauto.client.service

import com.dilinkauto.client.R

/**
 * 手机屏临时显露期间的自动重新遮罩状态快照，供 UI 展示倒计时与保持显示控制。
 *
 * @param autoHideEnabled 设置页「自动重新隐藏手机屏幕」偏好当前是否开启。
 * @param heldVisible 本次显露是否已被用户点选「保持显示」暂停自动隐藏（手动隐藏/车机指令/离开 STREAMING 时清空）。
 * @param autoHideDeadlineElapsedMs 自动重新隐藏的单调时钟截止时刻（`SystemClock.elapsedRealtime()`）；未计时时为 null。
 */
data class PhoneScreenRevealState(
    val autoHideEnabled: Boolean = true,
    val heldVisible: Boolean = false,
    val autoHideDeadlineElapsedMs: Long? = null,
) {
    /** 当前是否存在进行中的自动隐藏倒计时。 */
    val isCountdownActive: Boolean
        get() = autoHideEnabled && !heldVisible && autoHideDeadlineElapsedMs != null
}

/**
 * 根据投屏期间手机屏遮罩状态与显露策略，选择前台通知文案资源 ID。
 * 仅在存在活动倒计时时显示 30 秒自动隐藏文案；暂停、关闭或车机触发显露时显示手动隐藏文案。
 */
internal fun streamingNotificationMessageRes(
    phoneScreenHidden: Boolean,
    revealState: PhoneScreenRevealState,
): Int = when {
    phoneScreenHidden -> R.string.notification_streaming_hidden
    revealState.isCountdownActive -> R.string.notification_streaming_shown
    else -> R.string.notification_streaming_shown_manual
}

/**
 * issue #529：手机侧「临时显示手机屏」（`phone_action`）后的自动重新遮罩策略。
 *
 * 背景：显露走 `ACTION_SET_PHONE_SCREEN` → `setPhoneScreenHiddenState(hidden=false,
 * "phone_action")`，默认 30 秒无交互后自动恢复纯黑遮罩；同时满足 WCAG 2.2 SC 2.2.1：
 * - 用户可在设置中关闭自动隐藏（G198）；
 * - 显露期间用户触摸/输入/滚动会重置 30 秒无操作窗口；
 * - 用户可对本次显露点选「保持显示」暂停自动隐藏，直到手动隐藏、车机指令或离开 STREAMING。
 *
 * 时间由调用方传单调时钟（`SystemClock.elapsedRealtime()`），墙钟跳变不误触发。
 * 非线程安全：调用方（`ConnectionService` 单写入口）串行使用。
 */
internal class PhoneScreenRevealPolicy(
    private val timeoutMs: Long = DEFAULT_REVEAL_AUTO_HIDE_MS,
) {
    private var autoHideEnabled: Boolean = true
    private var heldVisible: Boolean = false
    private var lastActivityAtMs: Long? = null

    val isAutoHideEnabled: Boolean
        get() = autoHideEnabled

    val isHeld: Boolean
        get() = heldVisible

    /** 同步设置页的自动隐藏开关；关闭时立即清除待触发倒计时。 */
    fun setAutoHideEnabled(enabled: Boolean) {
        autoHideEnabled = enabled
        if (!enabled) {
            lastActivityAtMs = null
        }
    }

    /** 手机侧显露发生（`hidden=false`, `reason="phone_action"`）时记录计时起点并清除旧保持标记。 */
    fun onPhoneReveal(nowMs: Long, autoHideEnabled: Boolean = this.autoHideEnabled) {
        this.autoHideEnabled = autoHideEnabled
        heldVisible = false
        lastActivityAtMs = if (autoHideEnabled) nowMs else null
    }

    /**
     * 显露期间收到用户交互信号时重置 30 秒无操作窗口。
     *
     * @return 若当前处于自动隐藏计时并已成功延期，返回 true；否则返回 false。
     */
    fun onUserInteraction(nowMs: Long): Boolean {
        if (!autoHideEnabled || heldVisible || lastActivityAtMs == null) return false
        lastActivityAtMs = nowMs
        return true
    }

    /** 本次显露保持可见：暂停自动隐藏直到手动隐藏、车机接管或离开 STREAMING。 */
    fun holdVisible() {
        heldVisible = true
        lastActivityAtMs = null
    }

    /** 显式隐藏（任意来源 `hidden=true`）、车机接管显隐或会话结束：取消待触发的自动隐藏并清除本次保持标记。 */
    fun reset() {
        lastActivityAtMs = null
        heldVisible = false
    }

    /** 自动隐藏截止时刻（单调时钟）；未计时、已暂停或已关闭自动隐藏时返回 null。 */
    fun autoHideDeadlineMs(): Long? =
        if (!autoHideEnabled || heldVisible) null else lastActivityAtMs?.plus(timeoutMs)

    /** 距自动隐藏还剩多少毫秒；未计时、已暂停或已关闭时返回 null，到点返回 0，时钟回拨按完整窗口处理。 */
    fun msUntilAutoHide(nowMs: Long): Long? {
        val start = if (autoHideEnabled && !heldVisible) lastActivityAtMs else null
        return start?.let {
            val elapsed = nowMs - it
            if (elapsed <= 0L) timeoutMs else (timeoutMs - elapsed).coerceAtLeast(0L)
        }
    }

    /** 显露是否已到自动隐藏时限（在 [reset] 前幂等返回 true，便于重试）。 */
    fun shouldAutoHide(nowMs: Long): Boolean {
        val start = if (autoHideEnabled && !heldVisible) lastActivityAtMs else null
        return start != null && nowMs - start >= timeoutMs
    }

    /** 导出供 UI 消费的不可变状态快照。 */
    fun snapshot(): PhoneScreenRevealState = PhoneScreenRevealState(
        autoHideEnabled = autoHideEnabled,
        heldVisible = heldVisible,
        autoHideDeadlineElapsedMs = autoHideDeadlineMs(),
    )

    companion object {
        /** 30s：覆盖临时查看/短操作，又能在用户放下手机后及时回到纯黑遮罩。 */
        const val DEFAULT_REVEAL_AUTO_HIDE_MS = 30_000L
    }
}
