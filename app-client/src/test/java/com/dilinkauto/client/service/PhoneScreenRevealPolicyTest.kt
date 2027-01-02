package com.dilinkauto.client.service

import com.dilinkauto.client.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #529：手机侧显露（`phone_action`）后的自动重新遮罩策略。
 */
class PhoneScreenRevealPolicyTest {

    @Test
    fun `phone reveal auto hides after thirty seconds`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(1_000L)
        assertFalse(policy.shouldAutoHide(1_000L))
        assertFalse(policy.shouldAutoHide(1_000L + 29_999L))
        assertEquals(1L, policy.msUntilAutoHide(1_000L + 29_999L))
        assertTrue(policy.shouldAutoHide(1_000L + 30_000L))
        assertEquals(0L, policy.msUntilAutoHide(1_000L + 30_000L))
    }

    @Test
    fun `auto hide stays idempotent until reset`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(0L)
        assertTrue(policy.shouldAutoHide(30_000L))
        assertTrue("复位前重复检查必须保持 true", policy.shouldAutoHide(60_000L))
        policy.reset()
        assertFalse(policy.shouldAutoHide(60_000L))
        assertNull(policy.msUntilAutoHide(60_000L))
    }

    @Test
    fun `no reveal means no auto hide`() {
        val policy = PhoneScreenRevealPolicy()
        assertFalse(policy.shouldAutoHide(999_999L))
        assertNull(policy.msUntilAutoHide(999_999L))
    }

    @Test
    fun `a new reveal restarts the timer`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(1_000L)
        policy.onPhoneReveal(20_000L)
        assertFalse(policy.shouldAutoHide(31_000L))
        assertEquals(19_000L, policy.msUntilAutoHide(31_000L))
        assertTrue(policy.shouldAutoHide(50_000L))
    }

    @Test
    fun `clock rollback does not trigger early auto hide`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(50_000L)
        assertFalse(policy.shouldAutoHide(40_000L))
        assertEquals(
            PhoneScreenRevealPolicy.DEFAULT_REVEAL_AUTO_HIDE_MS,
            policy.msUntilAutoHide(40_000L),
        )
    }

    @Test
    fun `default timeout is thirty seconds`() {
        assertEquals(30_000L, PhoneScreenRevealPolicy.DEFAULT_REVEAL_AUTO_HIDE_MS)
    }

    @Test
    fun `disabling auto hide prevents timeout and clears deadline`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(nowMs = 1_000L, autoHideEnabled = false)

        assertFalse(policy.isAutoHideEnabled)
        assertFalse(policy.shouldAutoHide(100_000L))
        assertNull(policy.msUntilAutoHide(100_000L))
        assertNull(policy.autoHideDeadlineMs())
        assertEquals(
            PhoneScreenRevealState(autoHideEnabled = false, heldVisible = false, autoHideDeadlineElapsedMs = null),
            policy.snapshot(),
        )
    }

    @Test
    fun `setAutoHideEnabled false cancels active timer immediately`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(nowMs = 1_000L, autoHideEnabled = true)
        assertEquals(31_000L, policy.autoHideDeadlineMs())

        policy.setAutoHideEnabled(false)
        assertFalse(policy.shouldAutoHide(50_000L))
        assertNull(policy.autoHideDeadlineMs())
        assertNull(policy.msUntilAutoHide(50_000L))
    }

    @Test
    fun `user interaction resets inactivity deadline while revealed`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(nowMs = 1_000L, autoHideEnabled = true)
        assertEquals(31_000L, policy.autoHideDeadlineMs())

        assertTrue(policy.onUserInteraction(nowMs = 20_000L))
        assertEquals(50_000L, policy.autoHideDeadlineMs())
        assertFalse(policy.shouldAutoHide(31_000L))
        assertEquals(19_000L, policy.msUntilAutoHide(31_000L))
        assertTrue(policy.shouldAutoHide(50_000L))
    }

    @Test
    fun `holdVisible pauses auto hide for current reveal and reset clears hold`() {
        val policy = PhoneScreenRevealPolicy()
        policy.onPhoneReveal(nowMs = 1_000L, autoHideEnabled = true)
        policy.holdVisible()

        assertTrue(policy.isHeld)
        assertNull(policy.autoHideDeadlineMs())
        assertFalse(policy.shouldAutoHide(100_000L))
        assertFalse(policy.onUserInteraction(nowMs = 50_000L))

        // 手动隐藏或离开 STREAMING 后 reset 清除本次保持标记，但保留偏好开关
        policy.reset()
        assertFalse(policy.isHeld)
        assertTrue(policy.isAutoHideEnabled)

        // 下一次显露恢复自动 30s 倒计时
        policy.onPhoneReveal(nowMs = 200_000L, autoHideEnabled = true)
        assertEquals(230_000L, policy.autoHideDeadlineMs())
        assertTrue(policy.shouldAutoHide(230_000L))
    }

    @Test
    fun `streamingNotificationMessageRes selects copy matching hidden, countdown, paused, disabled, and car reveal`() {
        val countdownState = PhoneScreenRevealState(
            autoHideEnabled = true,
            heldVisible = false,
            autoHideDeadlineElapsedMs = 31_000L,
        )
        val pausedState = PhoneScreenRevealState(
            autoHideEnabled = true,
            heldVisible = true,
            autoHideDeadlineElapsedMs = null,
        )
        val disabledState = PhoneScreenRevealState(
            autoHideEnabled = false,
            heldVisible = false,
            autoHideDeadlineElapsedMs = null,
        )
        val carRevealState = PhoneScreenRevealState(
            autoHideEnabled = true,
            heldVisible = false,
            autoHideDeadlineElapsedMs = null,
        )

        assertEquals(
            R.string.notification_streaming_hidden,
            streamingNotificationMessageRes(phoneScreenHidden = true, revealState = countdownState),
        )
        assertEquals(
            R.string.notification_streaming_shown,
            streamingNotificationMessageRes(phoneScreenHidden = false, revealState = countdownState),
        )
        assertEquals(
            R.string.notification_streaming_shown_manual,
            streamingNotificationMessageRes(phoneScreenHidden = false, revealState = pausedState),
        )
        assertEquals(
            R.string.notification_streaming_shown_manual,
            streamingNotificationMessageRes(phoneScreenHidden = false, revealState = disabledState),
        )
        assertEquals(
            R.string.notification_streaming_shown_manual,
            streamingNotificationMessageRes(phoneScreenHidden = false, revealState = carRevealState),
        )
    }
}
