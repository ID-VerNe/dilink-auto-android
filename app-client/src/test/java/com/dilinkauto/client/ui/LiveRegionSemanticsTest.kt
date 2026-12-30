package com.dilinkauto.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * WCAG 2.2 SC 4.1.3 实时区域语义与节流逻辑回归测试（app-client 8 处动态状态区域）。
 *
 * app-client 纯 JVM 单测不引入 Compose UI 测试运行时，遵循仓库的源码契约测试范式
 * 覆盖全部 8 处状态区域的 Polite / Assertive 语义声明，同时直接单测下载里程碑与
 * 引导页自动推进延迟纯函数。
 */
class LiveRegionSemanticsTest {

    @Test
    fun `downloadProgressMilestone quantizes to 25 percent steps`() {
        assertEquals(0, downloadProgressMilestone(-5))
        assertEquals(0, downloadProgressMilestone(0))
        assertEquals(0, downloadProgressMilestone(1))
        assertEquals(0, downloadProgressMilestone(24))
        assertEquals(25, downloadProgressMilestone(25))
        assertEquals(25, downloadProgressMilestone(49))
        assertEquals(50, downloadProgressMilestone(50))
        assertEquals(50, downloadProgressMilestone(74))
        assertEquals(75, downloadProgressMilestone(75))
        assertEquals(75, downloadProgressMilestone(99))
        assertEquals(100, downloadProgressMilestone(100))
        assertEquals(100, downloadProgressMilestone(120))
    }

    @Test
    fun `onboardingAutoAdvanceDelayMs extends delay when screen reader is active`() {
        assertEquals(300L, onboardingAutoAdvanceDelayMs(isScreenReaderActive = false))
        assertTrue(
            "开启屏幕阅读器时应延长自动推进延迟以便播报「已授权」",
            onboardingAutoAdvanceDelayMs(isScreenReaderActive = true) > 300L,
        )
    }

    @Test
    fun `MainScreen exposes Polite on PhoneScreenVisibleCard and StatusCard and Assertive on CarInstallCard errors`() {
        val src = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/MainScreen.kt")
        val phoneCard = src.substringAfter("fun PhoneScreenVisibleCard").substringBefore("fun StatusCard")
        val statusCard = src.substringAfter("fun StatusCard").substringBefore("fun CarInstallCard")
        val installCard = src.substringAfter("fun CarInstallCard")

        assertTrue("PhoneScreenVisibleCard 必须声明 LiveRegionMode.Polite", phoneCard.contains("LiveRegionMode.Polite"))
        assertTrue("StatusCard 必须声明 LiveRegionMode.Polite", statusCard.contains("LiveRegionMode.Polite"))
        assertTrue("CarInstallCard 必须声明 LiveRegionMode.Polite", installCard.contains("LiveRegionMode.Polite"))
        assertTrue(
            "CarInstallCard 在 ERROR / AUTH_NEEDED 时必须切换为 LiveRegionMode.Assertive",
            installCard.contains("LiveRegionMode.Assertive") && installCard.contains("isError || isAuthNeeded"),
        )
    }

    @Test
    fun `CarSetupInstallSection exposes Polite for DONE and in-progress and Assertive for ERROR and AUTH_NEEDED`() {
        val src = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/CarSetupInstallSection.kt")
        val doneBranch = src.substringAfter("InstallStatus.DONE ->").substringBefore("InstallStatus.AUTH_NEEDED ->")
        val authBranch = src.substringAfter("InstallStatus.AUTH_NEEDED ->").substringBefore("InstallStatus.ERROR ->")
        val errorBranch = src.substringAfter("InstallStatus.ERROR ->").substringBefore("else ->")
        val stageProgress = src.substringAfter("fun InstallStageProgress")

        assertTrue("DONE 分支必须声明 LiveRegionMode.Polite", doneBranch.contains("LiveRegionMode.Polite"))
        assertTrue("AUTH_NEEDED 分支必须声明 LiveRegionMode.Assertive", authBranch.contains("LiveRegionMode.Assertive"))
        assertTrue("ERROR 分支必须声明 LiveRegionMode.Assertive", errorBranch.contains("LiveRegionMode.Assertive"))
        assertTrue("安装阶段进度必须声明 LiveRegionMode.Polite", stageProgress.contains("LiveRegionMode.Polite"))
    }

    @Test
    fun `UpdateUi exposes Polite with 25 percent throttling and Assertive for Error`() {
        val src = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/UpdateUi.kt")
        val banner = src.substringAfter("fun MainUpdateBanner").substringBefore("fun AboutUpdateSection")
        val about = src.substringAfter("fun AboutUpdateSection").substringBefore("private fun UpdateAlertBannerCard")
        val alertCard = src
            .substringAfter("private fun UpdateAlertBannerCard")
            .substringBefore("private fun UpdateStatusBannerCard")
        val statusCard = src
            .substringAfter("private fun UpdateStatusBannerCard")
            .substringBefore("private fun UpdateDownloadProgress")
        val downloadProgress = src
            .substringAfter("private fun UpdateDownloadProgress")
            .substringBefore("private fun UpdateInstallButton")
        val progressRow = src.substringAfter("private fun UpdateProgressStatusRow")

        assertTrue("UpdateStatusBannerCard 必须声明 LiveRegionMode.Polite", statusCard.contains("LiveRegionMode.Polite"))
        assertTrue("UpdateProgressStatusRow 必须声明 LiveRegionMode.Polite", progressRow.contains("LiveRegionMode.Polite"))
        assertTrue("MainUpdateBanner 必须复用 UpdateStatusBannerCard", banner.contains("UpdateStatusBannerCard("))
        assertTrue("MainUpdateBanner 必须复用 UpdateDownloadProgress", banner.contains("UpdateDownloadProgress("))
        assertTrue("MainUpdateBanner 必须复用 UpdateProgressStatusRow", banner.contains("UpdateProgressStatusRow("))
        assertTrue(
            "UpdateDownloadProgress 必须使用 25% 里程碑节流、LiveRegionMode.Polite 与 clearAndSetSemantics",
            downloadProgress.contains("downloadProgressMilestone") &&
                downloadProgress.contains("clearAndSetSemantics") &&
                downloadProgress.contains("LiveRegionMode.Polite"),
        )
        assertTrue(
            "UpdateAlertBannerCard 必须声明 LiveRegionMode.Assertive",
            alertCard.contains("LiveRegionMode.Assertive"),
        )
        val bannerPermBranch = banner
            .substringAfter("is UpdateState.PermissionRequired ->")
            .substringBefore("is UpdateState.Error ->")
        val bannerErrorBranch = banner.substringAfter("is UpdateState.Error ->")
        assertTrue(
            "MainUpdateBanner 权限引导态必须复用 UpdateAlertBannerCard（Assertive）",
            bannerPermBranch.contains("UpdateAlertBannerCard("),
        )
        assertTrue(
            "MainUpdateBanner 错误态必须复用 UpdateAlertBannerCard（Assertive）",
            bannerErrorBranch.contains("UpdateAlertBannerCard("),
        )
        assertTrue("AboutUpdateSection 必须声明 LiveRegionMode.Polite", about.contains("LiveRegionMode.Polite"))
        assertTrue("AboutUpdateSection 必须复用 UpdateDownloadProgress", about.contains("UpdateDownloadProgress("))
        assertTrue("AboutUpdateSection 必须复用 UpdateProgressStatusRow", about.contains("UpdateProgressStatusRow("))
        val errorBranch = about.substringAfter("is UpdateState.Error ->")
        assertTrue("AboutUpdateSection 错误态必须声明 LiveRegionMode.Assertive", errorBranch.contains("LiveRegionMode.Assertive"))
    }

    @Test
    fun `AllowlistScreen exposes Polite and 400ms debounced zero-match search state`() {
        val src = sourceOf("app-client/src/main/java/com/dilinkauto/client/AllowlistScreen.kt")
        assertTrue("AllowlistScreen 必须配置 400ms 搜索无匹配防抖", src.contains("400L"))
        assertTrue(
            "AllowlistScreen 的计数、空列表提示与无匹配状态均须声明 LiveRegionMode.Polite",
            Regex("""LiveRegionMode\.Polite""").findAll(src).count() >= 3,
        )
        assertTrue("无匹配播报必须使用 clearAndSetSemantics 避免未防抖文本提前播报", src.contains("clearAndSetSemantics"))
    }

    @Test
    fun `OnboardingScreen exposes Polite on granted label and checks screen reader before auto-advance`() {
        val src = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/OnboardingScreen.kt")
        assertTrue("已授权文案必须声明 LiveRegionMode.Polite", src.contains("LiveRegionMode.Polite"))
        assertTrue("自动推进必须按屏幕阅读器状态动态计算延迟", src.contains("onboardingAutoAdvanceDelayMs"))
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
