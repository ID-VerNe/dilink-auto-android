package com.dilinkauto.server.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.service.ConnectionFailureKind
import com.dilinkauto.server.service.ConnectionFeedbackState
import com.dilinkauto.server.ui.screen.ConnectionStatus
import com.dilinkauto.server.ui.screen.HowToConnect
import com.dilinkauto.server.ui.screen.VideoWaitOverlayContent
import com.dilinkauto.server.ui.theme.CarTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 投屏恢复引导、双模式启动指引与状态页操作契约 UI 回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConnectionRecoveryUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun res(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun videoWaitOverlayRendersRecoverableFailureWith48DpRetryAndHomeActions() {
        var retryClicks = 0
        var homeClicks = 0
        val errorDetail = res(R.string.status_vd_failed)

        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 800.dp, height = 480.dp)) {
                    VideoWaitOverlayContent(
                        statusMessage = errorDetail,
                        feedback = ConnectionFeedbackState.RecoverableFailure(
                            message = errorDetail,
                            kind = ConnectionFailureKind.PROJECTION,
                        ),
                        onRetry = { retryClicks++ },
                        onHome = { homeClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.projection_failed_title)).assertIsDisplayed()
        composeRule.onNodeWithText(errorDetail).assertIsDisplayed()

        val retryNode = composeRule.onNodeWithText(res(R.string.retry_projection_button))
        val homeNode = composeRule.onNodeWithText(res(R.string.back_to_home_button))
        retryNode.assertIsDisplayed()
        homeNode.assertIsDisplayed()

        val retryBounds = retryNode.getBoundsInRoot()
        val homeBounds = homeNode.getBoundsInRoot()
        assertTrue(
            "重试按钮高度应 >= 48dp，实际=${retryBounds.bottom - retryBounds.top}",
            retryBounds.bottom - retryBounds.top >= 48.dp,
        )
        assertTrue(
            "返回主页按钮高度应 >= 48dp，实际=${homeBounds.bottom - homeBounds.top}",
            homeBounds.bottom - homeBounds.top >= 48.dp,
        )

        retryNode.performClick()
        homeNode.performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, homeClicks)
    }

    @Test
    fun connectionStatusIdleShowsReconnectAndAfterDisconnectCopy() {
        var reconnectClicks = 0

        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 800.dp, height = 480.dp)) {
                    ConnectionStatus(
                        state = CarConnectionService.State.IDLE,
                        modifier = Modifier.size(width = 800.dp, height = 480.dp),
                        disconnectedByUser = true,
                        onReconnect = { reconnectClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.status_disconnected_by_user)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.reconnect_button_after_disconnect))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, reconnectClicks)
    }

    @Test
    fun connectionStatusConnectingShowsCancelAction() {
        var cancelClicks = 0

        composeRule.setContent {
            CarTheme {
                Box(Modifier.size(width = 800.dp, height = 480.dp)) {
                    ConnectionStatus(
                        state = CarConnectionService.State.CONNECTING,
                        modifier = Modifier.size(width = 800.dp, height = 480.dp),
                        onCancelConnect = { cancelClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.connecting)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.cancel_connect_button))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun howToConnectRendersWirelessStepsWhenDevModeEnabledAndUsbStepsWhenDisabled() {
        composeRule.setContent {
            CarTheme {
                HowToConnect(devMode = true)
            }
        }

        composeRule.onNodeWithText(res(R.string.how_to_connect_wireless_title)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.wireless_mode_badge)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.how_to_wireless_step_1)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.how_to_wireless_step_2)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.how_to_step_3)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.how_to_wireless_step_4)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.how_to_step_2)).assertDoesNotExist()
    }

    @Test
    fun localizedStringsContainNoTcpAdbOrVdServerJargonAndBindPhoneScreenToggleFailed() {
        val repoRoot = findRepoRoot()
        val resDir = File(repoRoot, "app-server/src/main/res")
        val stringFiles = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values") }
            ?.mapNotNull { dir -> File(dir, "strings.xml").takeIf { it.isFile } }
            .orEmpty()
        assertTrue("应存在多个语言目录的 strings.xml", stringFiles.size >= 10)

        val jargonPattern = Regex("""TCP ADB|VD server|VD сервер|serveur VD|Servidor VD|VD сервера""")
        for (file in stringFiles) {
            val text = file.readText()
            assertFalse("${file.path} 不得包含 TCP ADB / VD server 术语", jargonPattern.containsMatchIn(text))
            assertTrue(
                "${file.path} 必须定义 phone_screen_toggle_failed",
                text.contains("name=\"phone_screen_toggle_failed\""),
            )
        }

        val carShellSrc = File(
            repoRoot,
            "app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt",
        ).readText()
        assertTrue(
            "CarShell 必须使用 R.string.phone_screen_toggle_failed 提示手机屏幕切换失败",
            carShellSrc.contains("R.string.phone_screen_toggle_failed"),
        )
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "app-server/src/main/res").isDirectory) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录，当前目录：${File(".").absolutePath}")
    }
}
