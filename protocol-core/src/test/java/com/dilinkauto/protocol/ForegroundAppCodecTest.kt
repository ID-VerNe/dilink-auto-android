package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #527：lifecycle 通道 VD 前台应用上报（MSG_APP_FOREGROUND）编解码单测。
 *
 * 期望值写字面量，不用被测函数反推；解码对非法标记/长度/包名一律返回 null 由调用方丢弃。
 */
class ForegroundAppCodecTest {

    @Test
    fun `message id is 0x18 in lifecycle numbering space`() {
        assertEquals(0x18.toByte(), VdLifecycle.MSG_APP_FOREGROUND)
    }

    @Test
    fun `encode null uses single none marker byte`() {
        assertArrayEquals(byteArrayOf(0), VdLifecycle.encodeForegroundApp(null))
    }

    @Test
    fun `encode package prefixes package marker and utf8 bytes`() {
        val expected = byteArrayOf(1) + "com.music.player".toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, VdLifecycle.encodeForegroundApp("com.music.player"))
    }

    @Test
    fun `decode round trips none and package`() {
        assertEquals(VdLifecycle.ForegroundApp(null), VdLifecycle.decodeForegroundApp(byteArrayOf(0)))
        assertEquals(
            VdLifecycle.ForegroundApp("com.music.player"),
            VdLifecycle.decodeForegroundApp(byteArrayOf(1) + "com.music.player".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun `encode rejects illegal package names`() {
        val bad = listOf("", "com..bad", "com.bad/activity", "com bad", "包名")
        for (name in bad) {
            val threw = try {
                VdLifecycle.encodeForegroundApp(name)
                false
            } catch (_: ProtocolDecodeException) {
                true
            }
            assertTrue("应拒绝非法包名: '$name'", threw)
        }
    }

    @Test
    fun `decode rejects empty malformed markers truncated and oversized payloads`() {
        assertNull(VdLifecycle.decodeForegroundApp(ByteArray(0)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(0, 1)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(2)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(-1)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(1)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(1) + ByteArray(256) { 'a'.code.toByte() }))
    }

    @Test
    fun `decode rejects illegal package name in package payload`() {
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(1) + "com..bad".toByteArray(Charsets.UTF_8)))
        assertNull(VdLifecycle.decodeForegroundApp(byteArrayOf(1) + "com.bad/x".toByteArray(Charsets.UTF_8)))
    }
}
