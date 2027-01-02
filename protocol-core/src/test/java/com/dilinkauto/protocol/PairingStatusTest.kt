package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [PairingStatus] 与 [ControlMsg.PAIRING_STATUS] 编解码单元测试。
 */
class PairingStatusTest {

    @Test
    fun `PAIRING_STATUS 常量与所有配对状态码往返编解码正确`() {
        assertEquals(0x38.toByte(), ControlMsg.PAIRING_STATUS)

        val statuses = listOf(
            PairingStatus.PAIRING_REQUIRED,
            PairingStatus.PAIRING_DECLINED,
            PairingStatus.PAIRING_TIMEOUT,
        )
        for (status in statuses) {
            val encoded = PairingStatus.encode(status)
            assertArrayEquals(byteArrayOf(status), encoded)
            assertEquals(status, PairingStatus.decode(encoded))
        }
    }

    @Test
    fun `空载荷或未知状态码解码返回 null，附加扩展字节保持前向兼容`() {
        assertNull(PairingStatus.decode(ByteArray(0)))
        assertNull(PairingStatus.decode(byteArrayOf(0x00)))
        assertNull(PairingStatus.decode(byteArrayOf(0x7F)))
        assertEquals(
            PairingStatus.PAIRING_REQUIRED,
            PairingStatus.decode(byteArrayOf(PairingStatus.PAIRING_REQUIRED, 0x00)),
        )
    }
}
