package com.dilinkauto.server.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 车机壳层硬件返回键 / 系统边缘返回手势路由策略与分层 BackHandler 接线单测。
 */
class CarBackPolicyTest {

    @Test
    fun `any active overlay takes priority and resolves to DISMISS_OVERLAY`() {
        val overlayCases = listOf(
            CarBackOverlays(textInputVisible = true),
            CarBackOverlays(homeSearchExpanded = true),
            CarBackOverlays(disconnectConfirmVisible = true),
            CarBackOverlays(acSheetVisible = true),
            CarBackOverlays(appInfoVisible = true),
            CarBackOverlays(uninstallConfirmVisible = true),
        )

        for (overlays in overlayCases) {
            for (screen in Screen.entries) {
                assertEquals(
                    CarBackAction.DISMISS_OVERLAY,
                    resolveCarBackAction(
                        CarBackState(
                            showStreamingMode = true,
                            isConnected = true,
                            currentScreen = screen,
                            overlays = overlays,
                        ),
                    ),
                )
                assertEquals(
                    CarBackAction.DISMISS_OVERLAY,
                    resolveCarBackAction(
                        CarBackState(
                            showStreamingMode = false,
                            isConnected = false,
                            currentScreen = screen,
                            overlays = overlays,
                        ),
                    ),
                )
            }
        }
    }

    @Test
    fun `connected mirror screens forward back press to virtual display`() {
        assertEquals(
            CarBackAction.FORWARD_TO_VD,
            resolveCarBackAction(
                CarBackState(
                    showStreamingMode = true,
                    isConnected = true,
                    currentScreen = Screen.APP,
                ),
            ),
        )
        assertEquals(
            CarBackAction.FORWARD_TO_VD,
            resolveCarBackAction(
                CarBackState(
                    showStreamingMode = true,
                    isConnected = true,
                    currentScreen = Screen.DASHBOARD,
                ),
            ),
        )
    }

    @Test
    fun `streaming home screen and reconnecting gap stay anchored on home`() {
        assertEquals(
            CarBackAction.STAY_ON_HOME,
            resolveCarBackAction(
                CarBackState(
                    showStreamingMode = true,
                    isConnected = true,
                    currentScreen = Screen.HOME,
                ),
            ),
        )
        assertEquals(
            CarBackAction.STAY_ON_HOME,
            resolveCarBackAction(
                CarBackState(
                    showStreamingMode = true,
                    isConnected = false,
                    currentScreen = Screen.APP,
                ),
            ),
        )
        assertEquals(
            CarBackAction.STAY_ON_HOME,
            resolveCarBackAction(
                CarBackState(
                    showStreamingMode = true,
                    isConnected = false,
                    currentScreen = Screen.HOME,
                ),
            ),
        )
    }

    @Test
    fun `disconnected launch screen without overlays allows system exit`() {
        for (screen in Screen.entries) {
            assertEquals(
                CarBackAction.ALLOW_SYSTEM_EXIT,
                resolveCarBackAction(
                    CarBackState(
                        showStreamingMode = false,
                        isConnected = false,
                        currentScreen = screen,
                    ),
                ),
            )
        }
    }

    @Test
    fun `layered BackHandler blocks are wired in CarShell, CarTextInputOverlay, and HomeScreen`() {
        val shellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
        val textInputSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarTextInputOverlay.kt")
        val homeSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")

        assertTrue(
            "CarShell 必须导入并注册基础 BackHandler",
            shellSrc.contains("import androidx.activity.compose.BackHandler") &&
                shellSrc.contains("resolveCarBackAction(") &&
                shellSrc.contains("BackHandler(enabled = baseBackAction != CarBackAction.ALLOW_SYSTEM_EXIT)"),
        )
        assertTrue(
            "CarTextInputOverlay 必须在叶子内注册 BackHandler 收起输入条",
            textInputSrc.contains("import androidx.activity.compose.BackHandler") &&
                textInputSrc.contains("BackHandler(enabled = barVisible, onBack = onCollapse)"),
        )
        assertTrue(
            "HomeScreen 必须在 HomeContent 内注册 BackHandler 收起搜索栏",
            homeSrc.contains("import androidx.activity.compose.BackHandler") &&
                homeSrc.contains("BackHandler(enabled = searchExpanded, onBack = onCloseSearch)"),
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
