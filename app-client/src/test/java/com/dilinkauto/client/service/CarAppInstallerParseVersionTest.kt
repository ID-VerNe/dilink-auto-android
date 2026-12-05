package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CarAppInstaller.parseInstalledVersion 单测（从 readInstalledVersion 提取的纯函数）。
 *
 * C-5（issue #330）：未安装与已装版本必须显式区分——未安装返回 `null`，不再用魔法串
 * `"0"` 当哨兵。真实 `versionName=0` / `0.0` 是非空版本，必须原样返回，不能被归一化成
 * 「未安装」哨兵；否则分段比较会把它们判成与哨兵相等而跳过首装。
 */
class CarAppInstallerParseVersionTest {

    @Test
    fun `parses version name from dumpsys output`() {
        assertEquals("0.17.0", CarAppInstaller.parseInstalledVersion("  versionName=0.17.0 (android...)\n"))
    }

    @Test
    fun `returns null when dumpsys prints nothing`() {
        assertNull(CarAppInstaller.parseInstalledVersion(""))
    }

    @Test
    fun `returns null for an empty version value`() {
        assertNull(CarAppInstaller.parseInstalledVersion("versionName=\n"))
    }

    @Test
    fun `takes the first match in the output`() {
        // 多个 versionName 行时取第一个（document first-match semantics）
        assertEquals("9.9.9", CarAppInstaller.parseInstalledVersion("versionName=9.9.9\nversionName=0.17.0"))
    }

    @Test
    fun `a version name cannot contain whitespace`() {
        assertEquals("0.17.0", CarAppInstaller.parseInstalledVersion("versionName=0.17.0 next=1"))
    }

    @Test
    fun `no version line yields null`() {
        assertNull(CarAppInstaller.parseInstalledVersion("some unrelated output"))
    }

    @Test
    fun `a real zero version is returned as-is rather than treated as absent`() {
        // hazard 回归：versionName=0 / 0.0 是车机上真实存在的版本名，不得被读成「未安装」。
        assertEquals("0", CarAppInstaller.parseInstalledVersion("versionName=0\n"))
        assertEquals("0.0", CarAppInstaller.parseInstalledVersion("versionName=0.0\n"))
    }
}
