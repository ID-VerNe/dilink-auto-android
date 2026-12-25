package com.dilinkauto.server.ui.screen

import com.dilinkauto.server.ui.nav.NavAction
import com.dilinkauto.server.ui.nav.NavBarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 断开连接二次确认的源码契约测试。
 *
 * 钉住四条边界：
 *  1. `CarShell.kt` 横屏与竖屏两处 `onDisconnect` 都只打开确认弹窗，不得直连 `disconnectFromPhone()`；
 *  2. 只有在 `AlertDialog` 确认按钮里才调用 `service.disconnectFromPhone()` 并切回 `Screen.HOME`；
 *  3. `showStreamingMode` 变为 `false` 时自动关闭确认弹窗，且确认/取消按钮均保底 48dp 触控尺寸；
 *  4. `NavAction.Eject` 在 `CONNECTING`（`connected = false`）期间仍保持可用。
 */
class DisconnectConfirmContractTest {

    private val shellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
    private val enStrings = sourceOf("app-server/src/main/res/values/strings.xml")
    private val zhStrings = sourceOf("app-server/src/main/res/values-zh/strings.xml")
    private val zhCnStrings = sourceOf("app-server/src/main/res/values-zh-rCN/strings.xml")

    @Test
    fun `CarShell gates both nav bar onDisconnect callbacks behind confirmation dialog`() {
        assertTrue(
            "CarShell 必须维护 showDisconnectConfirm 本地状态",
            shellSrc.contains("var showDisconnectConfirm by remember"),
        )
        assertTrue(
            "showStreamingMode 变为 false 时必须自动关闭确认弹窗",
            shellSrc.contains("LaunchedEffect(showStreamingMode)") &&
                shellSrc.contains("if (!showStreamingMode) showDisconnectConfirm = false"),
        )
        assertEquals(
            "横屏左栏与竖屏底栏两处 onDisconnect 必须都只触发确认弹窗",
            2,
            Regex("""onDisconnect\s*=\s*\{\s*showDisconnectConfirm\s*=\s*true\s*\}""").findAll(shellSrc).count(),
        )
        assertEquals(
            "CarShell 中只允许在确认弹窗内调用一次 service.disconnectFromPhone()",
            1,
            Regex("""service\.disconnectFromPhone\(\)""").findAll(shellSrc).count(),
        )
    }

    @Test
    fun `disconnect confirmation dialog enforces 48dp minimum buttons and localized strings`() {
        val dialogBlock = shellSrc
            .substringAfter("if (showDisconnectConfirm)")
            .substringBefore("if (showStreamingMode)")
        assertTrue(
            "断开确认必须使用 Material 3 AlertDialog",
            dialogBlock.contains("AlertDialog("),
        )
        assertTrue(
            "确认断开时必须调用 service.disconnectFromPhone() 并回到 Screen.HOME",
            dialogBlock.contains("service.disconnectFromPhone()") &&
                dialogBlock.contains("currentScreen = Screen.HOME"),
        )
        assertEquals(
            "取消与断开两个按钮都必须保底 48dp 触控热区",
            2,
            Regex("""sizeIn\(minWidth\s*=\s*48\.dp,\s*minHeight\s*=\s*48\.dp\)""").findAll(dialogBlock).count(),
        )

        for (key in listOf("disconnect_confirm_title", "disconnect_confirm_body", "disconnect_confirm_action")) {
            assertTrue("values/strings.xml 缺少 $key", enStrings.contains("name=\"$key\""))
            assertTrue("values-zh/strings.xml 缺少 $key", zhStrings.contains("name=\"$key\""))
            assertTrue("values-zh-rCN/strings.xml 缺少 $key", zhCnStrings.contains("name=\"$key\""))
        }
    }

    @Test
    fun `eject action remains enabled while connecting`() {
        assertTrue(
            "CONNECTING 期间（connected = false）断开键必须保持可用，以便取消卡住的重连",
            NavBarLayout.isEnabled(NavAction.Eject, connected = false),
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
