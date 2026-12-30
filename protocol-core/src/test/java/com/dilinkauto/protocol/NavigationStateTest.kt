package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NavigationStateTest {

    @Test
    fun `round-trip encodes and decodes active navigation state with unicode fields`() {
        val original = NavigationState(
            isActive = true,
            maneuver = NavigationManeuver.TURN_RIGHT,
            distanceText = "350 米",
            roadName = "深南大道",
            etaText = "14:42 · 12 分钟",
            sourcePackage = "com.autonavi.minimap",
            timestampMs = 1_735_500_000_000L,
        )
        val decoded = NavigationState.decode(original.encode())
        assertEquals(original, decoded)
        assertTrue(decoded.isActive)
    }

    @Test
    fun `round-trip encodes and decodes inactive navigation state`() {
        val inactive = NavigationState.inactive(sourcePackage = "com.baidu.BaiduMap", timestampMs = 42L)
        val decoded = NavigationState.decode(inactive.encode())
        assertEquals(inactive, decoded)
        assertFalse(decoded.isActive)
        assertEquals(NavigationManeuver.UNKNOWN, decoded.maneuver)
    }

    @Test
    fun `unknown maneuver byte falls back to UNKNOWN`() {
        val encoded = NavigationState(
            isActive = true,
            maneuver = NavigationManeuver.STRAIGHT,
            distanceText = "100 m",
        ).encode()
        encoded[1] = 0x7F
        val decoded = NavigationState.decode(encoded)
        assertEquals(NavigationManeuver.UNKNOWN, decoded.maneuver)
    }

    @Test(expected = ProtocolDecodeException::class)
    fun `truncated header throws ProtocolDecodeException`() {
        NavigationState.decode(byteArrayOf(1, 2, 3))
    }

    @Test(expected = ProtocolDecodeException::class)
    fun `truncated string payload throws ProtocolDecodeException`() {
        val valid = NavigationState(isActive = true, distanceText = "500 m").encode()
        NavigationState.decode(valid.copyOf(valid.size - 2))
    }

    @Test(expected = ProtocolDecodeException::class)
    fun `oversized string length prefix throws ProtocolDecodeException`() {
        val buf = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
        buf.put(1)
        buf.put(1)
        buf.putLong(0L)
        buf.putShort((NavigationState.MAX_TEXT_BYTES + 1).toShort())
        NavigationState.decode(buf.array())
    }

    @Test(expected = ProtocolDecodeException::class)
    fun `invalid sourcePackage throws ProtocolDecodeException`() {
        val buf = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN)
        buf.put(1)
        buf.put(1)
        buf.putLong(0L)
        buf.putShort(0) // distance
        buf.putShort(0) // road
        buf.putShort(0) // eta
        val badPkg = "../etc/passwd".toByteArray(Charsets.UTF_8)
        buf.putShort(badPkg.size.toShort())
        buf.put(badPkg)
        NavigationState.decode(buf.array().copyOf(buf.position()))
    }

    @Test
    fun `protocol constants expose TRIGGER_VOICE_ASSIST and DOCK_POSITION`() {
        assertEquals(0x37.toByte(), ControlMsg.TRIGGER_VOICE_ASSIST)
        assertEquals(0x20.toByte(), DataMsg.NAVIGATION_STATE)
        assertEquals(0x10, FEATURE_NAVIGATION)
        assertEquals("dock_position", AppPrefs.DOCK_POSITION)
    }
}
