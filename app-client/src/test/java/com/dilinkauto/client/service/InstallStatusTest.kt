package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * InstallStatus.parse / stageIndex / isInProgress / isTerminal 单测。
 *
 * C-6（issue #330）：主路径已改走协调器产出的结构化枚举（见 CarInstallCoordinatorTest /
 * CarAppInstallHostTest），`parse` 只作为旧串 / 兜底分类器保留。这里锁定兜底规则的既有行为：
 * 英文子串仍按旧表分类；非英文本地化串与旧文案匹配不到关键词时仍落 IDLE——这正是主路径
 * 不能依赖 parse 的原因，本地化文案的转圈 / 对勾 / 错误 / 需授权由结构化枚举驱动。
 */
class InstallStatusTest {

    @Test
    fun `empty and unrecognized are idle`() {
        assertEquals(InstallStatus.IDLE, InstallStatus.parse(""))
        assertEquals(-1, InstallStatus.stageIndex(""))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("something else"))
    }

    @Test
    fun `production status strings classify as expected`() {
        assertEquals(InstallStatus.SEARCHING, InstallStatus.parse("Searching for car"))
        assertEquals(InstallStatus.CONNECTING, InstallStatus.parse("Connecting to 192.168.1.5…"))
        assertEquals(InstallStatus.CHECKING, InstallStatus.parse("Checking version"))
        assertEquals(InstallStatus.PUSHING, InstallStatus.parse("Push APK (12MB)…"))
        assertEquals(InstallStatus.INSTALLING, InstallStatus.parse("Installing v0.17.0…"))
        assertEquals(InstallStatus.LAUNCHING, InstallStatus.parse("Launching car app…"))
        assertEquals(InstallStatus.DONE, InstallStatus.parse("Already up-to-date (v0.17.0)"))
        assertEquals(InstallStatus.DONE, InstallStatus.parse("Car app v0.17.0 installed!"))
        assertEquals(InstallStatus.AUTH_NEEDED, InstallStatus.parse("Authorization required — approve on the car"))
        assertEquals(InstallStatus.ERROR, InstallStatus.parse("Failed: boom"))
        assertEquals(InstallStatus.ERROR, InstallStatus.parse("Error: boom"))
        assertEquals(InstallStatus.ERROR, InstallStatus.parse("Car not found. Plug into USB or check WiFi ADB."))
    }

    @Test
    fun `success keyword wins over failure keywords in one string`() {
        // 现状：Success 先于 Error/Failed 判定（兜底旧串规则，保持不变）
        assertEquals(InstallStatus.DONE, InstallStatus.parse("Failed: Success"))
    }

    @Test
    fun `localized strings fall back to idle because parse matches english substrings only`() {
        // hazard 文档（C-6）：values-zh / values-fr / values-ru 等本地化文案不含英文关键词，
        // 兜底 parse 只能落 IDLE。主路径由协调器直接给出结构化枚举，不走这条兜底；本用例只
        // 钉住兜底边界，防止有人误以为 parse 能识别本地化文案。
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("已是最新版本 (v0.17.0)"))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("车机端应用 v0.17.0 安装成功！"))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("失败：boom"))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("需要授权 — 请在车机屏幕上点击接受"))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("正在搜索车机"))
    }

    @Test
    fun `fallback parse leaves unreachable and invalid ip messages idle`() {
        // hazard 文档：这两条旧串不含 parse 认识的关键词，兜底仍是 IDLE。结构化路径上
        // 「不可达」由协调器 resolver 映射 ERROR，「非法 IP」由 host 映射 ERROR，见
        // CarInstallCoordinatorTest / CarAppInstallHostTest。
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("192.168.1.5 not reachable on port 5555"))
        assertEquals(InstallStatus.IDLE, InstallStatus.parse("Invalid IP: 1.2.3"))
    }

    @Test
    fun `fallback parse reads the in-flight guard message as installing`() {
        // 旧串 "Install already in progress" 命中 "Install" 子串 → INSTALLING。
        // 结构化路径上 host 直接给 INSTALLING（见 CarAppInstallHostTest），语义一致。
        assertEquals(InstallStatus.INSTALLING, InstallStatus.parse("Install already in progress"))
        assertTrue(InstallStatus.parse("Install already in progress").isInProgress)
    }

    @Test
    fun `is in progress covers exactly the stage states`() {
        val expected = listOf(
            InstallStatus.SEARCHING,
            InstallStatus.CONNECTING,
            InstallStatus.CHECKING,
            InstallStatus.PUSHING,
            InstallStatus.INSTALLING,
            InstallStatus.LAUNCHING,
        )
        assertEquals(expected, InstallStatus.values().filter { it.isInProgress })
    }

    @Test
    fun `is terminal covers done error and auth needed`() {
        assertEquals(
            listOf(InstallStatus.AUTH_NEEDED, InstallStatus.DONE, InstallStatus.ERROR),
            InstallStatus.values().filter { it.isTerminal },
        )
    }

    @Test
    fun `stage index follows the last matching keyword`() {
        assertEquals(0, InstallStatus.stageIndex("Searching for car"))
        assertEquals(1, InstallStatus.stageIndex("Connecting to 10.0.0.5…"))
        assertEquals(2, InstallStatus.stageIndex("Checking version"))
        assertEquals(3, InstallStatus.stageIndex("Push APK (12MB)…"))
        assertEquals(4, InstallStatus.stageIndex("Installing v0.17.0…"))
        assertEquals(5, InstallStatus.stageIndex("Launching car app…"))
        assertEquals(-1, InstallStatus.stageIndex("Already up-to-date (v1)"))
        assertEquals(-1, InstallStatus.stageIndex("Failed"))
    }

    @Test
    fun `stage keywords are in execution order`() {
        assertEquals(
            listOf("Searching", "Connecting", "Checking", "Push", "Install", "Launching"),
            InstallStatus.stageKeywords.map { it.first },
        )
    }

    @Test
    fun `auth needed is the only attention terminal state`() {
        val s = InstallStatus.parse("Authorization required")
        assertEquals(InstallStatus.AUTH_NEEDED, s)
        assertTrue(s.isTerminal)
        assertFalse(s.isInProgress)
    }

    @Test
    fun `enum stageIndex maps all six in-progress stages directly and others to -1`() {
        assertEquals(-1, InstallStatus.IDLE.stageIndex())
        assertEquals(0, InstallStatus.SEARCHING.stageIndex())
        assertEquals(1, InstallStatus.CONNECTING.stageIndex())
        assertEquals(2, InstallStatus.CHECKING.stageIndex())
        assertEquals(3, InstallStatus.PUSHING.stageIndex())
        assertEquals(4, InstallStatus.INSTALLING.stageIndex())
        assertEquals(5, InstallStatus.LAUNCHING.stageIndex())
        assertEquals(-1, InstallStatus.AUTH_NEEDED.stageIndex())
        assertEquals(-1, InstallStatus.DONE.stageIndex())
        assertEquals(-1, InstallStatus.ERROR.stageIndex())

        // 确保每个枚举值都被覆盖，且进行中枚举数量与六阶段清单一致
        val mapped = InstallStatus.values().filter { it.stageIndex() >= 0 }
        assertEquals(InstallStatus.stageKeywords.size, mapped.size)
        assertEquals(InstallStatus.values().filter { it.isInProgress }, mapped)
    }
}
