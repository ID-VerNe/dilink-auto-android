package com.dilinkauto.client.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #525：源码接线钉子，防止「分享车机包」按钮与回调只在单个界面生效或漏接。
 */
class CarApkShareWiringTest {

    private val mainActivity = sourceOf("app-client/src/main/java/com/dilinkauto/client/MainActivity.kt")
    private val mainScreen = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/MainScreen.kt")
    private val onboarding = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/OnboardingScreen.kt")
    private val filePaths = sourceOf("app-client/src/main/res/xml/file_paths.xml")

    @Test
    fun `MainActivity wires CarApkSharer into both main and onboarding screens`() {
        val wiring = "onShareCarApk = { shareActionController.shareCarApk() }"
        val count = Regex(Regex.escape(wiring)).findAll(mainActivity).count()
        assertTrue("MainActivity 引导页与主页都应注入分享车机包回调，实际 $count 处", count == 2)
    }

    @Test
    fun `MainScreen and OnboardingScreen forward share callback to install sections`() {
        assertTrue(
            "MainScreen 必须把 onShareCarApk 传给 CarInstallCard",
            mainScreen.contains("onShareCarApk = onShareCarApk,"),
        )
        assertTrue(
            "MainScreen 必须把 isSharingCarApk 传给 CarInstallCard",
            mainScreen.contains("isSharingCarApk = isSharingCarApk,"),
        )
        assertTrue(
            "OnboardingScreen 必须把 onShareCarApk 传给 CarSetupInstallSection",
            onboarding.contains("onShareCarApk = onShareCarApk,"),
        )
        assertTrue(
            "OnboardingScreen 必须把 isSharingCarApk 传给 CarSetupInstallSection",
            onboarding.contains("isSharingCarApk = isSharingCarApk,"),
        )
    }

    @Test
    fun `file_paths exposes cacheDir share copies to FileProvider`() {
        assertTrue(
            "file_paths.xml 必须暴露 cacheDir/share 给 FileProvider",
            filePaths.contains("""<cache-path name="shared" path="share/" />"""),
        )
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
