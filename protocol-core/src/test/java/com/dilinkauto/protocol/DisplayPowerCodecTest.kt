package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #338：lifecycle 通道手机屏显示/隐藏指令（MSG_DISPLAY_POWER）编解码单测。
 * 期望值写字面量，不用被测函数反推。
 */
class DisplayPowerCodecTest {

    @Test
    fun `message id stays in lifecycle numbering space`() {
        assertEquals(0x16.toByte(), VdLifecycle.MSG_DISPLAY_POWER)
    }

    @Test
    fun `encode uses one byte 1 for visible and 0 for hidden`() {
        assertArrayEquals(byteArrayOf(1), VdLifecycle.encodeDisplayPower(true))
        assertArrayEquals(byteArrayOf(0), VdLifecycle.encodeDisplayPower(false))
    }

    @Test
    fun `decode round trips both states`() {
        // issue #345：0 必须严格解码为 false，避免 null == true 也通过的弱断言。
        assertEquals(true, VdLifecycle.decodeDisplayPower(byteArrayOf(1)))
        assertEquals(false, VdLifecycle.decodeDisplayPower(byteArrayOf(0)))
    }

    @Test
    fun `decode rejects wrong length`() {
        assertNull(VdLifecycle.decodeDisplayPower(ByteArray(0)))
        assertNull(VdLifecycle.decodeDisplayPower(byteArrayOf(1, 0)))
    }

    @Test
    fun `decode rejects values other than 0 and 1`() {
        assertNull(VdLifecycle.decodeDisplayPower(byteArrayOf(2)))
        assertNull(VdLifecycle.decodeDisplayPower(byteArrayOf(-1)))
    }
}
