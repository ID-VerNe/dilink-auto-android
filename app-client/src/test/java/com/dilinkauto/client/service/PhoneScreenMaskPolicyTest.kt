package com.dilinkauto.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #338：全屏黑遮罩的渲染判据。
 * 只有 STREAMING + 隐藏状态才遮罩；断连/待机/握手中一律不遮，避免残留黑屏。
 */
class PhoneScreenMaskPolicyTest {

    @Test
    fun `streaming with hidden state shows mask`() {
        assertTrue(shouldShowPhoneScreenMask(SessionState.STREAMING, phoneScreenHidden = true))
    }

    @Test
    fun `streaming with revealed state does not show mask`() {
        assertFalse(shouldShowPhoneScreenMask(SessionState.STREAMING, phoneScreenHidden = false))
    }

    @Test
    fun `non streaming states never show mask even when hidden flag is set`() {
        for (state in listOf(SessionState.IDLE, SessionState.WAITING, SessionState.CONNECTED)) {
            assertFalse("state=$state", shouldShowPhoneScreenMask(state, phoneScreenHidden = true))
        }
    }
}
