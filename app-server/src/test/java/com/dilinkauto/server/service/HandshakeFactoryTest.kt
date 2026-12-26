package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.pm.PackageInfo
import com.dilinkauto.protocol.HandshakeRequest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [buildHandshakeRequest] JVM 单测：验证通过 PackageInfoCompat.getLongVersionCode
 * 读取版本号并写入 [HandshakeRequest.appVersionCode]，且编解码前后保持一致。
 */
class HandshakeFactoryTest {

    private class FakePackageInfo(
        name: String?,
        private val longCode: Long,
    ) : PackageInfo() {
        init {
            versionName = name
            // JVM 单测中 Build.VERSION.SDK_INT 为 0（< 28），PackageInfoCompat 会回退读
            // versionCode 字段；通过反射写入避免单测自身触发弃用警告，同时覆写
            // getLongVersionCode 以兼容 API 28+ 路径。
            PackageInfo::class.java.getField("versionCode").setInt(this, longCode.toInt())
        }

        override fun getLongVersionCode(): Long = longCode
    }

    @Test
    fun `buildHandshakeRequest populates appVersionCode from PackageInfoCompat`() {
        val pi = FakePackageInfo(name = "20260415-1200", longCode = 26041512L)
        val req = buildHandshakeRequest(
            context = ContextWrapper(null),
            screenWidth = 1920,
            screenHeight = 1080,
            screenDpi = 240,
            targetFps = 60,
            dpiOverride = 0,
            bitrate = 8_000_000,
            audioEnabled = true,
            monoAtHandshakeMs = 1234L,
            wallClockAtHandshakeMs = 5678L,
            packageInfo = pi,
        )

        assertEquals(26041512, req.appVersionCode)
        assertEquals("20260415-1200", req.appVersionName)

        // 验证线协议编解码往返一致
        val decoded = HandshakeRequest.decode(req.encode())
        assertEquals(26041512, decoded.appVersionCode)
        assertEquals("20260415-1200", decoded.appVersionName)
    }

    @Test
    fun `buildHandshakeRequest defaults null versionName to empty string`() {
        val pi = FakePackageInfo(name = null, longCode = 26041599L)
        val req = buildHandshakeRequest(
            context = ContextWrapper(null),
            screenWidth = 1280,
            screenHeight = 720,
            screenDpi = 160,
            targetFps = 30,
            dpiOverride = 0,
            audioEnabled = false,
            monoAtHandshakeMs = 100L,
            wallClockAtHandshakeMs = 200L,
            packageInfo = pi,
        )

        assertEquals(26041599, req.appVersionCode)
        assertEquals("", req.appVersionName)
    }
}
