package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LiveDisplayScalingMessageTest {

    @Test
    fun `encode and decode round-trip for DPI and portrait window mode`() {
        val msg = LiveDisplayScalingMessage(
            dpi = 200,
            windowMode = DisplayWindowMode.ADAPTIVE_PORTRAIT,
            packageName = "com.tencent.mm",
        )
        val decoded = LiveDisplayScalingMessage.decode(msg.encode())
        assertEquals(msg, decoded)
    }

    @Test
    fun `encode and decode round-trip for auto DPI and fullscreen mode without package`() {
        val msg = LiveDisplayScalingMessage(
            dpi = LiveDisplayScalingMessage.DPI_AUTO,
            windowMode = DisplayWindowMode.FULLSCREEN,
        )
        val decoded = LiveDisplayScalingMessage.decode(msg.encode())
        assertEquals(msg, decoded)
    }

    @Test
    fun `encode and decode round-trip for unchanged DPI and boundary DPI values`() {
        val unchanged = LiveDisplayScalingMessage(
            dpi = LiveDisplayScalingMessage.DPI_UNCHANGED,
            windowMode = DisplayWindowMode.UNCHANGED,
        )
        assertEquals(unchanged, LiveDisplayScalingMessage.decode(unchanged.encode()))

        val minDpi = LiveDisplayScalingMessage(dpi = LiveDisplayScalingMessage.MIN_DPI)
        assertEquals(minDpi, LiveDisplayScalingMessage.decode(minDpi.encode()))

        val maxDpi = LiveDisplayScalingMessage(dpi = LiveDisplayScalingMessage.MAX_DPI)
        assertEquals(maxDpi, LiveDisplayScalingMessage.decode(maxDpi.encode()))
    }

    @Test
    fun `decode rejects out-of-range DPI`() {
        val rawTooLow = ByteBuffer.allocate(7).order(ByteOrder.BIG_ENDIAN)
            .putInt(119)
            .put(DisplayWindowMode.UNCHANGED.id)
            .putShort(0)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LiveDisplayScalingMessage.decode(rawTooLow)
        }

        val rawTooHigh = ByteBuffer.allocate(7).order(ByteOrder.BIG_ENDIAN)
            .putInt(481)
            .put(DisplayWindowMode.UNCHANGED.id)
            .putShort(0)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LiveDisplayScalingMessage.decode(rawTooHigh)
        }
    }

    @Test
    fun `decode rejects unknown window mode and illegal package name`() {
        val badMode = ByteBuffer.allocate(7).order(ByteOrder.BIG_ENDIAN)
            .putInt(200)
            .put(9.toByte())
            .putShort(0)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LiveDisplayScalingMessage.decode(badMode)
        }

        val badPkgBytes = "com.bad;rm -rf /".toByteArray(Charsets.UTF_8)
        val badPkg = ByteBuffer.allocate(7 + badPkgBytes.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(200)
            .put(DisplayWindowMode.ADAPTIVE_PORTRAIT.id)
            .putShort(badPkgBytes.size.toShort())
            .put(badPkgBytes)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LiveDisplayScalingMessage.decode(badPkg)
        }
    }

    @Test
    fun `decode rejects truncated payload`() {
        assertThrows(ProtocolDecodeException::class.java) {
            LiveDisplayScalingMessage.decode(byteArrayOf(0, 0, 0))
        }
    }

    @Test
    fun `feature flag and control message constants stay stable`() {
        assertEquals(0x40, FEATURE_LIVE_DISPLAY_SCALING)
        assertEquals(0x38.toByte(), ControlMsg.SET_LIVE_DISPLAY_SCALING)
    }
}
