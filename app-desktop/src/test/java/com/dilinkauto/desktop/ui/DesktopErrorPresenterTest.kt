package com.dilinkauto.desktop.ui

import com.dilinkauto.desktop.AdbValidationField
import com.dilinkauto.desktop.SessionChannel
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.sanitizeDiagnosticDetail
import com.dilinkauto.protocol.CONNECTION_METHOD_USB_ADB
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DesktopErrorPresenter] 与 [SessionError] 脱敏规则的单元测试。
 *
 * 验证全部 [SessionError] 子类型都映射为纯中文标题与说明，不含英文协议标记、毫秒单位或
 * 过时的 `config.json` 手改提示，且敏感会话密钥绝不泄漏到技术详情中。
 */
class DesktopErrorPresenterTest {

    private val forbiddenCopyTokens = listOf(
        "DISCONNECT",
        "VD_PORTS_BOUND",
        "fail-closed",
        "handshake rejected",
        "ms",
        "config.json",
        "log_enabled",
        "JNA",
        "kernel32",
        "desktop.log",
        "D3D11VA",
        "adb.exe",
        "越界会被夹紧",
    )

    @Test
    fun `全部 SessionError 变体均产出纯中文文案且不含协议黑话或 config_json 提示`() {
        for (error in sampleAllSessionErrors()) {
            for (reachedStreaming in listOf(false, true)) {
                val presented = DesktopErrorPresenter.present(
                    error = error,
                    phoneHost = "192.168.1.42",
                    reachedStreaming = reachedStreaming,
                    streamingDurationSeconds = if (reachedStreaming) 95L else null,
                )
                assertTrue("标题不应为空: $error", presented.title.isNotBlank())
                assertTrue("说明不应为空: $error", presented.explanation.isNotBlank())
                assertTrue("主按钮文案不应为空: $error", presented.primaryActionLabel.isNotBlank())
                assertTrue("技术详情不应为空: $error", presented.technicalDetails.isNotBlank())

                val visibleCopy = "${presented.title}\n${presented.explanation}\n${presented.primaryActionLabel}"
                for (token in forbiddenCopyTokens) {
                    assertFalse(
                        "用户可见文案不得包含 '$token'（error=$error）：$visibleCopy",
                        visibleCopy.contains(token, ignoreCase = false),
                    )
                }
            }
        }
    }

    private fun sampleAllSessionErrors(): List<SessionError?> = listOf(
        SessionError.HandshakeRejected(deviceName = "MI 9", technicalDetail = "handshake rejected by phone"),
        SessionError.InvalidAuthToken(stage = SessionState.HANDSHAKING, technicalDetail = "fail-closed"),
        SessionError.InvalidAuthToken(stage = SessionState.STREAMING, technicalDetail = "fail-closed"),
        SessionError.ConnectionTimeout(
            channel = SessionChannel.CONTROL,
            host = "192.168.1.42",
            port = 9637,
            timeoutMs = 3_000L,
            technicalDetail = "connect timeout 3000ms",
        ),
        SessionError.ConnectionTimeout(
            channel = SessionChannel.VIDEO,
            host = "192.168.1.42",
            port = 9638,
            timeoutMs = 5_000L,
            technicalDetail = "connect timeout 5000ms",
        ),
        SessionError.ConnectionTimeout(
            channel = SessionChannel.INPUT,
            host = "192.168.1.42",
            port = 9639,
            timeoutMs = 1_500L,
            technicalDetail = "connect timeout 1500ms",
        ),
        SessionError.VirtualDisplayTimeout(
            timeoutMs = 30_000L,
            technicalDetail = "timed out waiting for VD_PORTS_BOUND after 30s",
        ),
        SessionError.ChannelDisconnected(channel = SessionChannel.CONTROL, technicalDetail = "control disconnected"),
        SessionError.ChannelDisconnected(channel = SessionChannel.VIDEO, technicalDetail = "video disconnected"),
        SessionError.ChannelDisconnected(channel = SessionChannel.INPUT, technicalDetail = "input disconnected"),
        SessionError.PhoneDisconnected(technicalDetail = "phone sent DISCONNECT"),
        SessionError.UserDisconnected(),
        SessionError.DeveloperModeDisabled(
            connectionMethod = CONNECTION_METHOD_USB_ADB,
            technicalDetail = "未开启 ADB 开发者模式",
        ),
        SessionError.AdbDeployFailed(host = "192.168.1.42", adbPort = 5555, technicalDetail = "ADB 部署失败"),
        SessionError.InvalidAdbValidationField(field = AdbValidationField.ADB_PORT, technicalDetail = "adb 端口非法"),
        SessionError.InvalidAdbValidationField(field = AdbValidationField.JAR_PATH, technicalDetail = "JAR 路径不在白名单内"),
        SessionError.InvalidAdbValidationField(
            field = AdbValidationField.JAR_SHA256,
            technicalDetail = "SHA-256 摘要缺失或非法",
        ),
        SessionError.PairingDeclined(technicalDetail = "手机端拒绝了配对请求"),
        SessionError.PairingTimeout(technicalDetail = "等待手机端确认配对超时"),
        SessionError.Unexpected(stage = SessionState.CONNECTING, technicalDetail = "Connection refused"),
        null,
    )

    @Test
    fun `配对被拒绝与配对超时均展示中文标题与握手阶段高亮`() {
        val declined = DesktopErrorPresenter.present(
            error = SessionError.PairingDeclined(),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
        assertEquals("手机端已拒绝配对", declined.title)
        assertEquals(ConnectionStep.HANDSHAKE.ordinal, declined.failedStepIndex)
        assertEquals(RecoveryAction.RECONNECT, declined.primaryAction)
        assertTrue(declined.explanation.contains("拒绝"))

        val timeout = DesktopErrorPresenter.present(
            error = SessionError.PairingTimeout(),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
        assertEquals("配对确认已超时", timeout.title)
        assertEquals(ConnectionStep.HANDSHAKE.ordinal, timeout.failedStepIndex)
        assertEquals(RecoveryAction.RECONNECT, timeout.primaryAction)
        assertTrue(timeout.explanation.contains("60 秒"))
    }

    @Test
    fun `开发者模式未开启时高亮虚拟显示步骤并推荐前往连接页`() {
        val presented = DesktopErrorPresenter.present(
            error = SessionError.DeveloperModeDisabled(
                connectionMethod = CONNECTION_METHOD_USB_ADB,
                technicalDetail = "未开启 ADB 开发者模式",
            ),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )

        assertEquals("连接未建立", presented.title)
        assertEquals(ConnectionStep.VIRTUAL_DISPLAY.ordinal, presented.failedStepIndex)
        assertEquals(RecoveryAction.OPEN_SETUP, presented.primaryAction)
        assertTrue(presented.explanation.contains("连接"))
    }

    @Test
    fun `连接超时与虚拟显示超时以秒而非毫秒展示`() {
        val connTimeout = DesktopErrorPresenter.present(
            error = SessionError.ConnectionTimeout(
                channel = SessionChannel.CONTROL,
                host = "192.168.1.42",
                port = 9637,
                timeoutMs = 3_000L,
                technicalDetail = "connect timeout 3000ms",
            ),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
        assertTrue(connTimeout.explanation.contains("3 秒"))
        assertFalse(connTimeout.explanation.contains("ms"))
        assertEquals(ConnectionStep.CONNECT.ordinal, connTimeout.failedStepIndex)

        val vdTimeout = DesktopErrorPresenter.present(
            error = SessionError.VirtualDisplayTimeout(
                timeoutMs = 30_000L,
                technicalDetail = "VD_PORTS_BOUND timeout",
            ),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
        assertTrue(vdTimeout.explanation.contains("30 秒"))
        assertFalse(vdTimeout.explanation.contains("VD_PORTS_BOUND"))
        assertEquals(ConnectionStep.VIRTUAL_DISPLAY.ordinal, vdTimeout.failedStepIndex)
    }

    @Test
    fun `sanitizeDiagnosticDetail 脱敏会话认证密钥`() {
        val secret = "super-secret-session-token-123456"
        val sanitized = sanitizeDiagnosticDetail("auth failed with token=$secret", secret)
        assertNotNull(sanitized)
        assertFalse("脱敏结果不得包含原始密钥", sanitized!!.contains(secret))
        assertTrue("脱敏结果应包含占位符", sanitized.contains("[REDACTED]"))
    }

    @Test
    fun `UserDisconnected 使用中性断开文案并指引连接设置`() {
        val presented = DesktopErrorPresenter.present(
            error = SessionError.UserDisconnected(),
            phoneHost = "192.168.1.42",
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
        assertEquals("已主动断开连接", presented.title)
        assertEquals(null, presented.failedStepIndex)
        assertTrue(presented.explanation.contains("192.168.1.42"))
        assertTrue(presented.explanation.contains("连接设置"))
    }
}
