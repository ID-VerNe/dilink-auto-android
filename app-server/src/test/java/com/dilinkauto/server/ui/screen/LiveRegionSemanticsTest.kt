package com.dilinkauto.server.ui.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * WCAG 2.2 SC 4.1.3 实时区域语义与防抖回归测试（app-server 6 处动态状态区域）。
 *
 * 沿用 [CarLaunchScreenScrollTest] / [AcChipSourceContractTest] 的源码契约测试范式，
 * 覆盖 6 处车机端状态区域的 Polite 语义声明、400ms 防抖与护栏约束（InfoBar 不得挂 liveRegion）。
 */
class LiveRegionSemanticsTest {

    @Test
    fun `ConnectionStatusCard exposes Polite liveRegion on status header row`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchScreen.kt")
        val card = src.substringAfter("fun ConnectionStatusCard").substringBefore("fun HowToConnect")
        assertTrue("ConnectionStatusCard 状态行必须声明 LiveRegionMode.Polite", card.contains("LiveRegionMode.Polite"))
    }

    @Test
    fun `ConnectionStatus exposes Polite liveRegion across IDLE CONNECTING and CONNECTED`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/ConnectionStatusScreen.kt")
        val statusFn = src.substringAfter("fun ConnectionStatus(").substringBefore("fun ManualConnectBox")
        assertTrue(
            "ConnectionStatus 的 IDLE / CONNECTING / CONNECTED 三个分支均须声明 LiveRegionMode.Polite",
            Regex("""LiveRegionMode\.Polite""").findAll(statusFn).count() >= 3,
        )
    }

    @Test
    fun `CarContentArea video-wait overlay exposes Polite liveRegion`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
        val contentArea = src.substringAfter("fun CarContentArea")
        assertTrue("视频等待遮罩必须声明 LiveRegionMode.Polite", contentArea.contains("LiveRegionMode.Polite"))
    }

    @Test
    fun `AcControlSheet exposes Polite liveRegion with 400ms debounce for temp and wind readouts`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/AcControlSheet.kt")
        assertTrue("AcControlSheet 必须配置 400ms 读数防抖", src.contains("400L"))
        assertTrue("AcControlSheet 必须为温度与风量使用 clearAndSetSemantics 防抖播报", src.contains("clearAndSetSemantics"))
        assertTrue(
            "AcControlSheet 电源状态、温度与风量读数均须声明 LiveRegionMode.Polite",
            Regex("""LiveRegionMode\.Polite""").findAll(src).count() >= 4,
        )
    }

    @Test
    fun `SettingSection exposes Polite liveRegion on currentValueText and note`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchSettings.kt")
        val section = src.substringAfter("fun SettingSection").substringBefore("fun WifiAdbSetupCard")
        assertTrue(
            "SettingSection 的 currentValueText 与 note 均须声明 LiveRegionMode.Polite",
            Regex("""LiveRegionMode\.Polite""").findAll(section).count() >= 2,
        )
    }

    @Test
    fun `AppGrid exposes Polite liveRegion with 400ms debounce on zero-match search state`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
        assertTrue("HomeScreen 搜索无匹配必须配置 400ms 防抖", src.contains("400L"))
        assertTrue("HomeScreen 搜索无匹配必须声明 LiveRegionMode.Polite", src.contains("LiveRegionMode.Polite"))
        assertTrue("HomeScreen 搜索无匹配必须使用 clearAndSetSemantics", src.contains("clearAndSetSemantics"))
    }

    @Test
    fun `HomeContent empty allowlist state exposes Polite liveRegion`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
        val emptyAllowlistBranch = src.substringAfter("if (sessionConnected && appList.isEmpty())")
            .substringBefore("} else if (sessionConnected && appList.isNotEmpty())")
        assertTrue(
            "白名单为空提示必须声明 LiveRegionMode.Polite",
            emptyAllowlistBranch.contains("R.string.home_allowlist_empty") &&
                emptyAllowlistBranch.contains("LiveRegionMode.Polite"),
        )
    }

    @Test
    fun `ManualConnectBox blank IP validation exposes Assertive liveRegion`() {
        val src = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/ConnectionStatusScreen.kt")
        val manualBox = src.substringAfter("fun ManualConnectBox(")
        assertTrue("ManualConnectBox 输入框必须设置 isError", manualBox.contains("isError ="))
        assertTrue("ManualConnectBox 必须提供本地化 supportingText 错误提示", manualBox.contains("supportingText ="))
        assertTrue(
            "ManualConnectBox 空白 IP 错误提示必须声明 LiveRegionMode.Assertive",
            manualBox.contains("R.string.status_blank_host") &&
                manualBox.contains("LiveRegionMode.Assertive"),
        )
    }

    @Test
    fun `CarShell and CarTextInputOverlay route failure alerts through Assertive SnackbarHost without Toast`() {
        val shellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
        val imeSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarTextInputOverlay.kt")
        assertTrue("CarShell 必须托管共享 SnackbarHost", shellSrc.contains("SnackbarHost("))
        assertTrue(
            "CarShell 的 SnackbarHost 必须声明 LiveRegionMode.Assertive 与 imePadding",
            shellSrc.contains("LiveRegionMode.Assertive") && shellSrc.contains(".imePadding()"),
        )
        assertFalse("CarShell 不得继续调用 Toast.makeText", shellSrc.contains("Toast.makeText"))
        assertFalse("CarTextInputOverlay 不得继续调用 Toast.makeText", imeSrc.contains("Toast.makeText"))
        assertTrue(
            "CarTextInputOverlay 拒发错误必须通过 LocalCarAlert 上报共享 SnackbarHost",
            imeSrc.contains("LocalCarAlert.current") && imeSrc.contains("showAlert("),
        )
    }

    @Test
    fun `guardrail InfoBar does not attach liveRegion to ticking clock chips`() {
        val infoBar = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")
        assertFalse("InfoBar 高频时钟 chip 不得附加 liveRegion", infoBar.contains("liveRegion"))
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
