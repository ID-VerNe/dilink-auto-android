package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * issue #276：握手时钟基准尾字段的线格式单测。
 *
 * 三条硬要求：
 * 1. 新字段能 round-trip；
 * 2. 老车机不带尾字段时解出 0（手机据此不做换算），其余字段不受影响；
 * 3. 布局固定为 `vdAreaTier(4B) + carMono(8B) + carWall(8B)`，追加在末尾，
 *    老手机忽略多出来的 16 字节。
 */
class HandshakeClockBaselineTest {

    private fun request(mono: Long, wall: Long) = HandshakeRequest(
        deviceName = "TestCar",
        screenWidth = 1204,
        screenHeight = 660,
        screenDpi = 160,
        appVersionCode = 1,
        dpiOverride = 240,
        bitrate = 4_000_000,
        vdAreaTier = VdAreaTier.COMPAT_2560,
        carMonoAtHandshakeMs = mono,
        carWallAtHandshakeMs = wall,
    )

    @Test
    fun `时钟基准能 round-trip`() {
        val encoded = request(123_456, 1_700_000_000_000).encode()
        val decoded = HandshakeRequest.decode(encoded)
        assertEquals(123_456L, decoded.carMonoAtHandshakeMs)
        assertEquals(1_700_000_000_000L, decoded.carWallAtHandshakeMs)
        // 其余尾字段必须按原偏移解出，不能被追加字段挤歪。
        assertEquals(240, decoded.dpiOverride)
        assertEquals(4_000_000, decoded.bitrate)
        assertEquals(VdAreaTier.COMPAT_2560, decoded.vdAreaTier)
    }

    @Test
    fun `老车机不带时钟字段时解出 0 且不影响其他字段`() {
        val full = request(123_456, 1_700_000_000_000).encode()
        // 砍掉尾部的 16 字节 = 老版本车机的帧。
        val legacy = full.copyOfRange(0, full.size - 16)
        val decoded = HandshakeRequest.decode(legacy)
        assertEquals(0L, decoded.carMonoAtHandshakeMs)
        assertEquals(0L, decoded.carWallAtHandshakeMs)
        assertEquals(240, decoded.dpiOverride)
        assertEquals(4_000_000, decoded.bitrate)
        assertEquals(VdAreaTier.COMPAT_2560, decoded.vdAreaTier)
    }

    @Test
    fun `只带单调时钟的半截尾字段也安全`() {
        val full = request(123_456, 1_700_000_000_000).encode()
        val half = full.copyOfRange(0, full.size - 8)
        val decoded = HandshakeRequest.decode(half)
        assertEquals(123_456L, decoded.carMonoAtHandshakeMs)
        assertEquals(0L, decoded.carWallAtHandshakeMs)
    }

    @Test
    fun `时钟字段固定在帧尾`() {
        val encoded = request(123_456, 1_700_000_000_000).encode()
        val tail = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN)
        tail.position(encoded.size - 16)
        assertEquals(123_456L, tail.long)
        assertEquals(1_700_000_000_000L, tail.long)
    }

    @Test
    fun `旧解码器忽略新增的 16 字节尾字段`() {
        val full = request(123_456, 1_700_000_000_000).encode()
        // 旧端（#276 之前）收到的帧没有尾字段，长度恰好少 16 字节。
        val legacyFrame = full.copyOfRange(0, full.size - 16)
        assertEquals(16, full.size - legacyFrame.size)
        // 旧帧解码不得抛异常，时钟解出 0，其余字段不受影响。
        val decoded = HandshakeRequest.decode(legacyFrame)
        assertEquals(0L, decoded.carMonoAtHandshakeMs)
        assertEquals(0L, decoded.carWallAtHandshakeMs)
        assertEquals(240, decoded.dpiOverride)
        assertEquals(4_000_000, decoded.bitrate)
        assertEquals(VdAreaTier.COMPAT_2560, decoded.vdAreaTier)
    }

    @Test
    fun `builder 能写入握手时钟`() {
        val built = HandshakeRequest.builder()
            .deviceName("TestCar")
            .screenSize(1204, 660)
            .appVersionCode(1)
            .clockAtHandshake(9_999L, 1_700_000_009_999L)
            .build()
        assertEquals(9_999L, built.carMonoAtHandshakeMs)
        assertEquals(1_700_000_009_999L, built.carWallAtHandshakeMs)
    }
}
