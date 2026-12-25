package com.dilinkauto.vdserver

import com.dilinkauto.protocol.VdLifecycle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

/**
 * 验证 `vd-server` 生命周期握手首包帧格式：
 * `MSG_AUTH` (1B) + 32 字节会话令牌 + `MSG_DISPLAY_READY` (1B) + `displayId` (4B 大端) + `flags` (1B)。
 */
class LifecycleAuthHandshakeTest {

    @Test
    fun `buildLifecycleHandshakeFrame 按顺序编码 MSG_AUTH、32 字节令牌与 MSG_DISPLAY_READY`() {
        val token = VdLifecycle.generateAuthToken()
        val frame = buildLifecycleHandshakeFrame(token, displayId = 42, hasInjection = true)

        assertEquals(1 + VdLifecycle.AUTH_TOKEN_BYTES + 6, frame.size)
        val buf = ByteBuffer.wrap(frame)
        assertEquals(VdLifecycle.MSG_AUTH, buf.get())
        val actualToken = ByteArray(VdLifecycle.AUTH_TOKEN_BYTES)
        buf.get(actualToken)
        assertArrayEquals(token, actualToken)
        assertEquals(VdLifecycle.MSG_DISPLAY_READY, buf.get())
        assertEquals(42, buf.getInt())
        assertEquals(1.toByte(), buf.get())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildLifecycleHandshakeFrame 拒绝非 32 字节令牌`() {
        buildLifecycleHandshakeFrame(ByteArray(16), displayId = 1, hasInjection = false)
    }
}
