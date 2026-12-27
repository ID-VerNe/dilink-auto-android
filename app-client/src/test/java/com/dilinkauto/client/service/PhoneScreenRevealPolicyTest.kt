package com.dilinkauto.client.service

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
}
