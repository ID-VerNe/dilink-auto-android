package com.dilinkauto.client.service

/**
 * issue #529：手机侧「临时显示手机屏」（`phone_action`）后的自动重新遮罩策略。
 *
 * 背景：显露走 `ACTION_SET_PHONE_SCREEN` → `setPhoneScreenHiddenState(hidden=false,
 * "phone_action")`，旧实现只写状态、回传车机与更新通知，没有回收定时器；而
 * `MainActivity` 的 `FLAG_KEEP_SCREEN_ON` 常驻，显露后手机停在全屏 `#0D1117` 的
 * `MainScreen` 直到手动隐藏或断连（实测 5m47s，观感「整屏暗灰」）。
 *
 * 规则：仅记录最近一次手机侧显露的时刻；到 [timeoutMs] 后 [shouldAutoHide] 返回 true，
 * 直到调用方执行隐藏后经 [reset] 复位。显式隐藏、离开 STREAMING 也会复位；车机经
 * `vd_server` 的显式显示不经过本策略（`ConnectionService` 只在 `phone_action` 时调用
 * [onPhoneReveal]）。
 *
 * 时间由调用方传单调时钟（`SystemClock.elapsedRealtime()`），墙钟跳变不误触发。
 * 非线程安全：调用方（`ConnectionService` 单写入口）串行使用。
 */
internal class PhoneScreenRevealPolicy(
    private val timeoutMs: Long = DEFAULT_REVEAL_AUTO_HIDE_MS,
) {
    private var revealedAtMs: Long? = null

    /** 手机侧显露发生（`hidden=false`, `reason="phone_action"`）时记录计时起点。 */
    fun onPhoneReveal(nowMs: Long) {
        revealedAtMs = nowMs
    }

    /** 显式隐藏（任意来源 `hidden=true`）、车机接管显隐或会话结束：取消待触发的自动隐藏。 */
    fun reset() {
        revealedAtMs = null
    }

    /** 距自动隐藏还剩多少毫秒；未计时返回 null，到点返回 0，时钟回拨按完整窗口处理。 */
    fun msUntilAutoHide(nowMs: Long): Long? {
        val start = revealedAtMs ?: return null
        val elapsed = nowMs - start
        return if (elapsed <= 0L) timeoutMs else (timeoutMs - elapsed).coerceAtLeast(0L)
    }

    /** 显露是否已到自动隐藏时限（在 [reset] 前幂等返回 true，便于重试）。 */
    fun shouldAutoHide(nowMs: Long): Boolean {
        val start = revealedAtMs ?: return false
        return nowMs - start >= timeoutMs
    }

    companion object {
        /** 30s：覆盖临时查看/短操作，又能在用户放下手机后及时回到纯黑遮罩。 */
        const val DEFAULT_REVEAL_AUTO_HIDE_MS = 30_000L
    }
}
