package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #345：手机 → 车机黑遮罩状态回报帧（ControlMsg.PHONE_SCREEN_STATE）编解码单测。
 * 期望值写字面量，不用被测函数反推。
 */
class PhoneScreenStateTest {

    @Test
    fun `message id stays in control numbering space`() {
        assertEquals(0x36.toByte(), ControlMsg.PHONE_SCREEN_STATE)
    }

    @Test
    fun `encode uses one byte 0 for hidden and 1 for visible`() {
        assertArrayEquals(byteArrayOf(0), PhoneScreenState.encodeHidden(true))
        assertArrayEquals(byteArrayOf(1), PhoneScreenState.encodeHidden(false))
    }

    @Test
    fun `decode round trips both states strictly`() {
        assertTrue(PhoneScreenState.decodeHidden(byteArrayOf(0)))
        assertFalse(PhoneScreenState.decodeHidden(byteArrayOf(1)))
        assertEquals(false, PhoneScreenState.decodeHidden(PhoneScreenState.encodeHidden(false)))
        assertEquals(true, PhoneScreenState.decodeHidden(PhoneScreenState.encodeHidden(true)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects empty payload`() {
        PhoneScreenState.decodeHidden(ByteArray(0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects two byte payload`() {
        PhoneScreenState.decodeHidden(byteArrayOf(0, 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects values other than 0 and 1`() {
        PhoneScreenState.decodeHidden(byteArrayOf(2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects negative byte`() {
        PhoneScreenState.decodeHidden(byteArrayOf(-1))
    }
}
