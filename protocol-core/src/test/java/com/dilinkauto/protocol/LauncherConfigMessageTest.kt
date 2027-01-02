package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LauncherConfigMessageTest {

    @Test
    fun `encode and decode round-trip preserves order and default startup package`() {
        val msg = LauncherConfigMessage(
            orderedPackages = listOf("com.autonavi.minimap", "com.netease.cloudmusic", "com.tencent.mm"),
            defaultStartupPackage = "com.autonavi.minimap",
        )
        val decoded = LauncherConfigMessage.decode(msg.encode())
        assertEquals(msg, decoded)
    }

    @Test
    fun `encode and decode round-trip with empty list and null startup package`() {
        val msg = LauncherConfigMessage(orderedPackages = emptyList(), defaultStartupPackage = null)
        val decoded = LauncherConfigMessage.decode(msg.encode())
        assertEquals(emptyList<String>(), decoded.orderedPackages)
        assertNull(decoded.defaultStartupPackage)
    }

    @Test
    fun `decode deduplicates repeated packages while preserving first-seen order`() {
        val pkgA = "com.example.a".toByteArray(Charsets.UTF_8)
        val pkgB = "com.example.b".toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(2 + (2 + pkgA.size) * 2 + (2 + pkgB.size) + 2)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putShort(3)
        buf.putShort(pkgA.size.toShort()).put(pkgA)
        buf.putShort(pkgB.size.toShort()).put(pkgB)
        buf.putShort(pkgA.size.toShort()).put(pkgA)
        buf.putShort(0)

        val decoded = LauncherConfigMessage.decode(buf.array())
        assertEquals(listOf("com.example.a", "com.example.b"), decoded.orderedPackages)
        assertNull(decoded.defaultStartupPackage)
    }

    @Test
    fun `decode rejects illegal package names in ordered list or startup field`() {
        val badPkg = "com.bad;id".toByteArray(Charsets.UTF_8)
        val badListPayload = ByteBuffer.allocate(2 + 2 + badPkg.size + 2).order(ByteOrder.BIG_ENDIAN)
            .putShort(1)
            .putShort(badPkg.size.toShort())
            .put(badPkg)
            .putShort(0)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LauncherConfigMessage.decode(badListPayload)
        }

        val badStartupPayload = ByteBuffer.allocate(2 + 2 + badPkg.size).order(ByteOrder.BIG_ENDIAN)
            .putShort(0)
            .putShort(badPkg.size.toShort())
            .put(badPkg)
            .array()
        assertThrows(ProtocolDecodeException::class.java) {
            LauncherConfigMessage.decode(badStartupPayload)
        }
    }

    @Test
    fun `decode rejects truncated payload`() {
        assertThrows(ProtocolDecodeException::class.java) {
            LauncherConfigMessage.decode(byteArrayOf(0))
        }
    }

    @Test
    fun `data message constant stays stable`() {
        assertEquals(0x08.toByte(), DataMsg.LAUNCHER_CONFIG)
    }
}
