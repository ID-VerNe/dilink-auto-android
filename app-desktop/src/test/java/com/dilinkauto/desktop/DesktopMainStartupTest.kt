package com.dilinkauto.desktop

import com.dilinkauto.desktop.config.DesktopSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [resolveStartupPlan] 单元测试：GUI 模式无 IP 也进窗口，--probe 仍要求 IP。 */
class DesktopMainStartupTest {

    @Test
    fun guiMode_withoutHostOrSavedIp_stillOpensWindow() {
        val plan = resolveStartupPlan(
            args = emptyArray(),
            settings = DesktopSettings(devPhoneIp = ""),
            configFilePath = "/tmp/config.json",
        )
        assertTrue("GUI 模式缺 IP 必须仍打开窗口，实际为 $plan", plan is StartupPlan.Window)
        val window = plan as StartupPlan.Window
        assertEquals("", window.config.phoneHost)
    }

    @Test
    fun probeMode_withoutHost_exitsWithUsage() {
        val plan = resolveStartupPlan(
            args = arrayOf("--probe"),
            settings = DesktopSettings(devPhoneIp = ""),
            configFilePath = "/tmp/config.json",
        )
        assertTrue("--probe 缺 IP 必须返回用法并退出，实际为 $plan", plan is StartupPlan.ExitMissingHost)
        val exit = plan as StartupPlan.ExitMissingHost
        assertTrue(exit.usage.contains("用法:"))
        assertTrue(exit.usage.contains("dev_phone_ip"))
    }

    @Test
    fun probeMode_withCliHost_runsProbe() {
        val plan = resolveStartupPlan(
            args = arrayOf("192.168.43.1", "--probe"),
            settings = DesktopSettings(devPhoneIp = ""),
            configFilePath = "/tmp/config.json",
        )
        assertTrue(plan is StartupPlan.Probe)
        assertEquals("192.168.43.1", (plan as StartupPlan.Probe).config.phoneHost)
    }

    @Test
    fun guiMode_cliHostOverridesSavedIp() {
        val plan = resolveStartupPlan(
            args = arrayOf("192.168.43.99", "1600", "900"),
            settings = DesktopSettings(devPhoneIp = "192.168.43.1"),
            configFilePath = "/tmp/config.json",
        )
        assertTrue(plan is StartupPlan.Window)
        val config = (plan as StartupPlan.Window).config
        assertEquals("192.168.43.99", config.phoneHost)
        assertEquals(1600, config.viewportWidth)
        assertEquals(900, config.viewportHeight)
    }
}
