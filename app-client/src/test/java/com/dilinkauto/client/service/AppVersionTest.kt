package com.dilinkauto.client.service

import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AppVersion.label] JVM 单测：验证迁移到 [PackageInfo.getLongVersionCode] 后，
 * preferCode、正常 versionName 返回以及 versionName 为 null 时的兜底行为一致。
 */
class AppVersionTest {

    private class FakePackageInfo(
        name: String?,
        private val longCode: Long,
    ) : PackageInfo() {
        init {
            versionName = name
        }

        override fun getLongVersionCode(): Long = longCode
    }

    @Test
    fun `preferCode returns longVersionCode even when versionName is present`() {
        val pi = FakePackageInfo(name = "20260415-1200", longCode = 26041512L)
        assertEquals("26041512", AppVersion.label(pi, preferCode = true))
    }

    @Test
    fun `default returns versionName when non-null`() {
        val pi = FakePackageInfo(name = "20260415-1200", longCode = 26041512L)
        assertEquals("20260415-1200", AppVersion.label(pi, preferCode = false))
    }

    @Test
    fun `null versionName falls back to longVersionCode`() {
        val pi = FakePackageInfo(name = null, longCode = 26041512L)
        assertEquals("26041512", AppVersion.label(pi, preferCode = false))
    }

    @Test
    fun `uses 64-bit longVersionCode rather than 32-bit versionCode`() {
        val aboveIntMax = 3_000_000_000L
        val pi = FakePackageInfo(name = null, longCode = aboveIntMax)
        assertEquals("3000000000", AppVersion.label(pi, preferCode = true))
        assertEquals("3000000000", AppVersion.label(pi, preferCode = false))
    }
}
