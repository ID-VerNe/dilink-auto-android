package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.dilinkauto.desktop.SessionChannel
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.config.ProbeResult
import com.dilinkauto.desktop.display.DesktopScreen
import com.dilinkauto.protocol.PairedDevice
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 使用 Compose Desktop 的无头 [ImageComposeScene] 验证连接向导与显示设置页可正常渲染、
 * 无布局/组合异常；传入 `-DscreenshotDir=/tmp` 时顺带输出 PNG 截图供视觉核验。
 */
class ConnectionSetupRenderTest {

    @Test
    fun renderConnectionSetupAndDisplaySettings_succeeds() {
        val outDir = (System.getProperty("screenshotDir") ?: System.getenv("SCREENSHOT_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        outDir?.mkdirs()

        val setupBytes = renderScene(1280, 800) {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.SETUP,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                )
                Box(Modifier.fillMaxSize()) {
                    ConnectionSetupView(
                        initialHost = "192.168.43.1",
                        initialDevMode = false,
                        recentHosts = listOf("192.168.43.1", "192.168.1.104"),
                        pairedDevices = listOf(
                            PairedDevice(
                                fingerprintSha256 = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90",
                                deviceName = "Xiaomi 14 Pro",
                                pairedAtMs = 1_760_000_000_000L,
                            ),
                        ),
                        onConnect = { _, _ -> },
                        onOpenDisplaySettings = {},
                        initialProbeState = ConnectionProbeUiState.Done(
                            ProbeResult.Reachable(port = 9637, latencyMs = 12),
                        ),
                    )
                }
            }
        }
        assertTrue("ConnectionSetupView 渲染输出不应为空", setupBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-connection-setup.png").writeBytes(setupBytes) }

        val displayBytes = renderScene(1280, 800) {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.DISPLAY,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                )
                Box(Modifier.fillMaxSize()) {
                    DisplaySettingsView(
                        state = DisplayPanelState(
                            phoneHost = "192.168.43.1",
                            devMode = true,
                            screens = listOf(
                                DesktopScreen(
                                    index = 0,
                                    x = 0,
                                    y = 0,
                                    width = 1920,
                                    height = 1080,
                                    isPrimary = true,
                                ),
                            ),
                            fullscreen = false,
                            dpi = 320,
                            hwaccel = true,
                            hardwareInUse = true,
                            decodeStatus = DecodeStatus.HARDWARE_ACTIVE,
                            hasPendingQualityReconnect = true,
                            keepAwake = true,
                            keepAwakeSupported = true,
                            phoneScreenOn = false,
                            phoneScreenEnabled = true,
                        ),
                        onToggleFullscreen = {},
                        onMoveToScreen = {},
                        onToggleKeepAwake = {},
                        onTogglePhoneScreen = {},
                        onOpenConnectionSetup = {},
                        onApplyAndReconnect = { _, _ -> },
                    )
                }
            }
        }
        assertTrue("DisplaySettingsView 渲染输出不应为空", displayBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-display-settings.png").writeBytes(displayBytes) }

        val loadingBytes = renderScene(1280, 800) {
            StagedLoadingView(
                phoneHost = "192.168.43.1",
                sessionState = SessionState.WAITING_VD,
                firstFrameReceived = false,
                sessionGeneration = 1,
            )
        }
        assertTrue("StagedLoadingView 渲染输出不应为空", loadingBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-staged-loading.png").writeBytes(loadingBytes) }

        val pairingBytes = renderScene(1280, 800) {
            StagedLoadingView(
                phoneHost = "192.168.43.1",
                sessionState = SessionState.HANDSHAKING,
                firstFrameReceived = false,
                sessionGeneration = 1,
                pairingSasCode = "482913",
            )
        }
        assertTrue("PairingSasPanel 渲染输出不应为空", pairingBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-pairing-sas.png").writeBytes(pairingBytes) }

        val recoveryBytes = renderScene(1280, 800) {
            DisconnectRecoveryCard(
                phoneHost = "192.168.43.1",
                reachedStreaming = true,
                streamingDurationSeconds = 125L,
                error = SessionError.ChannelDisconnected(
                    channel = SessionChannel.CONTROL,
                    technicalDetail = "连接超时，手机端已断开",
                ),
                logNotice = null,
                onReconnect = {},
                onOpenConnectionSetup = {},
                onOpenLog = {},
                onOpenDisplaySettings = {},
            )
        }
        assertTrue("DisconnectRecoveryCard 渲染输出不应为空", recoveryBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-disconnect-recovery.png").writeBytes(recoveryBytes) }

        val narrowRecoveryBytes = renderScene(width = 360, height = 640, fontScale = 2.0f) {
            DisconnectRecoveryCard(
                phoneHost = "192.168.43.1",
                reachedStreaming = true,
                streamingDurationSeconds = 125L,
                error = SessionError.ChannelDisconnected(
                    channel = SessionChannel.VIDEO,
                    technicalDetail = "连接超时",
                ),
                logNotice = null,
                onReconnect = {},
                onOpenConnectionSetup = {},
                onOpenLog = {},
                onOpenDisplaySettings = {},
            )
        }
        assertTrue("窄视口 200% 字体缩放下 DisconnectRecoveryCard 渲染输出不应为空", narrowRecoveryBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-disconnect-recovery-narrow-200.png").writeBytes(narrowRecoveryBytes) }

        val idleBytes = renderScene(1280, 800) {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.MIRROR,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                )
                Box(Modifier.fillMaxSize()) {
                    DisconnectedIdleCard(
                        phoneHost = "192.168.43.1",
                        onReconnect = {},
                        onOpenConnectionSetup = {},
                        onOpenDisplaySettings = {},
                    )
                }
            }
        }
        assertTrue("DisconnectedIdleCard 渲染输出不应为空", idleBytes.isNotEmpty())
        outDir?.let { File(it, "dilink-disconnected-idle.png").writeBytes(idleBytes) }
    }

    private fun renderScene(
        width: Int,
        height: Int,
        fontScale: Float = 1f,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): ByteArray {
        val scene = ImageComposeScene(
            width = width,
            height = height,
            density = Density(density = 1f, fontScale = fontScale),
            content = content,
        )
        return try {
            val image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("PNG 编码失败")
            data.bytes
        } finally {
            scene.close()
        }
    }
}
