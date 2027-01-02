package com.dilinkauto.desktop.ui

import com.dilinkauto.desktop.AdbValidationField
import com.dilinkauto.desktop.SessionChannel
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState

/** 恢复卡片主按钮对应的恢复动作。 */
internal enum class RecoveryAction {
    /** 跳转到左侧导航的「连接」页（[DesktopView.SETUP]）。 */
    OPEN_SETUP,

    /** 保持当前配置直接重新发起连接。 */
    RECONNECT,
}

/**
 * 面向恢复卡片的纯中文展示模型，由 [DesktopErrorPresenter] 从 [SessionError] 推导。
 */
internal data class PresentedSessionError(
    val title: String,
    val explanation: String,
    val failedStepIndex: Int?,
    val primaryAction: RecoveryAction,
    val primaryActionLabel: String,
    val technicalDetails: String,
)

/**
 * 将结构化 [SessionError] 转换为纯中文的用户说明、失败步骤下标、推荐恢复按钮以及折叠技术详情。
 */
internal object DesktopErrorPresenter {
    fun present(
        error: SessionError?,
        phoneHost: String,
        reachedStreaming: Boolean,
        streamingDurationSeconds: Long?,
    ): PresentedSessionError {
        val hostDisplay = phoneHost.trim().ifEmpty { "手机" }
        val durationPart = streamingDurationSeconds?.let { "（已投屏 ${formatElapsed(it)}）" }.orEmpty()
        return when (error) {
            is SessionError.DeveloperModeDisabled,
            is SessionError.AdbDeployFailed,
            is SessionError.InvalidAdbValidationField,
            -> presentAdbError(error, hostDisplay)
            is SessionError.HandshakeRejected,
            is SessionError.PairingDeclined,
            is SessionError.PairingTimeout,
            is SessionError.InvalidAuthToken,
            -> presentHandshakeError(error, hostDisplay)
            is SessionError.ConnectionTimeout,
            is SessionError.VirtualDisplayTimeout,
            -> presentTimeoutError(error, hostDisplay, reachedStreaming)
            is SessionError.ChannelDisconnected ->
                presentChannelDisconnected(error, hostDisplay, reachedStreaming, durationPart)
            is SessionError.PhoneDisconnected,
            is SessionError.UserDisconnected,
            is SessionError.Unexpected,
            -> presentDisconnectError(error, hostDisplay, reachedStreaming, durationPart)
            null -> presentFallback(hostDisplay, reachedStreaming, durationPart)
        }
    }
}

private const val STEP_CONNECT = 0
private const val STEP_HANDSHAKE = 1
private const val STEP_VIRTUAL_DISPLAY = 2
private const val STEP_FIRST_FRAME = 3
private const val MILLIS_PER_SECOND = 1_000L
private const val ROUND_UP_OFFSET_MS = 999L

private fun presentAdbError(
    error: SessionError,
    hostDisplay: String,
): PresentedSessionError = when (error) {
    is SessionError.DeveloperModeDisabled -> PresentedSessionError(
        title = "连接未建立",
        explanation = "手机未启用 Shizuku，且本机尚未开启 ADB 开发者模式，无法启动投屏服务。请前往「连接」页开启 ADB 开发者模式后重试。",
        failedStepIndex = STEP_VIRTUAL_DISPLAY,
        primaryAction = RecoveryAction.OPEN_SETUP,
        primaryActionLabel = "前往连接页开启",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = "虚拟显示准备",
            reason = "未开启 ADB 开发者模式",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.AdbDeployFailed -> PresentedSessionError(
        title = "连接未建立",
        explanation = "无法通过 ADB 在手机上启动投屏服务。请确认手机已开启无线调试、与电脑在同一网络，且本机已安装 ADB 工具后前往「连接」页检查并重试。",
        failedStepIndex = STEP_VIRTUAL_DISPLAY,
        primaryAction = RecoveryAction.OPEN_SETUP,
        primaryActionLabel = "前往连接页检查",
        technicalDetails = buildDetails(
            host = "${error.host.ifBlank { hostDisplay }}:${error.adbPort}",
            stage = "虚拟显示准备",
            reason = "ADB 部署投屏服务失败",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.InvalidAdbValidationField -> {
        val explanation = when (error.field) {
            AdbValidationField.ADB_PORT ->
                "手机返回的调试端口异常，已自动中止连接以保护设备安全。请检查手机端应用版本后重试。"
            AdbValidationField.JAR_PATH ->
                "手机返回的投屏组件路径异常，已自动中止连接以保护设备安全。请更新手机端应用后重试。"
            AdbValidationField.JAR_SHA256 ->
                "手机返回的投屏组件校验信息异常，已自动中止连接以保护设备安全。请更新手机端应用后重试。"
        }
        PresentedSessionError(
            title = "连接未建立",
            explanation = explanation,
            failedStepIndex = STEP_VIRTUAL_DISPLAY,
            primaryAction = RecoveryAction.RECONNECT,
            primaryActionLabel = "重新连接",
            technicalDetails = buildDetails(
                host = hostDisplay,
                stage = "虚拟显示准备",
                reason = "部署参数安全校验未通过",
                raw = error.technicalDetail,
            ),
        )
    }
    else -> error("Unexpected ADB error: $error")
}

private fun presentHandshakeError(
    error: SessionError,
    hostDisplay: String,
): PresentedSessionError = when (error) {
    is SessionError.HandshakeRejected -> PresentedSessionError(
        title = "连接未建立",
        explanation = "手机拒绝了本次连接请求。请确认手机端 DiLink 正处于等待连接状态，且未被其他设备占用后重试。",
        failedStepIndex = STEP_HANDSHAKE,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = "协议握手",
            reason = "手机拒绝连接请求",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.PairingDeclined -> PresentedSessionError(
        title = "手机端已拒绝配对",
        explanation = "手机端拒绝了本次电脑配对请求。如需连接，请点击重新连接并在手机弹窗中核对 6 位验证码后选择信任。",
        failedStepIndex = STEP_HANDSHAKE,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = "安全配对",
            reason = "手机端用户拒绝配对",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.PairingTimeout -> PresentedSessionError(
        title = "配对确认已超时",
        explanation = "手机端在 60 秒内未确认本次配对请求。请解锁手机并保持 DiLink 在前台，点击重新连接后再次核对验证码。",
        failedStepIndex = STEP_HANDSHAKE,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = "安全配对",
            reason = "手机端配对确认超时",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.InvalidAuthToken -> {
        val step = if (error.stage == SessionState.HANDSHAKING) STEP_HANDSHAKE else STEP_FIRST_FRAME
        val stageText = if (error.stage == SessionState.HANDSHAKING) "协议握手" else "建立传输通道"
        PresentedSessionError(
            title = "连接未建立",
            explanation = "手机未提供有效的会话安全凭证，已中止本次连接。请重启手机端 DiLink 后重新连接。",
            failedStepIndex = step,
            primaryAction = RecoveryAction.RECONNECT,
            primaryActionLabel = "重新连接",
            technicalDetails = buildDetails(
                host = hostDisplay,
                stage = stageText,
                reason = "会话安全凭证无效",
                raw = error.technicalDetail,
            ),
        )
    }
    else -> error("Unexpected handshake error: $error")
}

private fun presentTimeoutError(
    error: SessionError,
    hostDisplay: String,
    reachedStreaming: Boolean,
): PresentedSessionError = when (error) {
    is SessionError.ConnectionTimeout -> {
        val seconds = ((error.timeoutMs.coerceAtLeast(1L) + ROUND_UP_OFFSET_MS) / MILLIS_PER_SECOND).coerceAtLeast(1L)
        val explanation = when (error.channel) {
            SessionChannel.CONTROL ->
                "连接手机超时（$seconds 秒）。请确认手机端 DiLink 已启动、地址填写正确，且手机与电脑在同一网络。"
            SessionChannel.VIDEO ->
                "连接手机视频画面通道超时（$seconds 秒）。请确认手机与电脑网络畅通后重试。"
            SessionChannel.INPUT ->
                "连接手机触控输入通道超时（$seconds 秒）。请确认手机与电脑网络畅通后重试。"
        }
        val step = if (error.channel == SessionChannel.CONTROL) STEP_CONNECT else STEP_FIRST_FRAME
        val stageText = if (error.channel == SessionChannel.CONTROL) "建立连接" else "首帧画面"
        PresentedSessionError(
            title = if (reachedStreaming) "连接已中断" else "连接未建立",
            explanation = explanation,
            failedStepIndex = step,
            primaryAction = RecoveryAction.RECONNECT,
            primaryActionLabel = "重新连接",
            technicalDetails = buildDetails(
                host = "${error.host.ifBlank { hostDisplay }}:${error.port}",
                stage = stageText,
                reason = "连接超时（$seconds 秒）",
                raw = error.technicalDetail,
            ),
        )
    }
    is SessionError.VirtualDisplayTimeout -> {
        val seconds = ((error.timeoutMs.coerceAtLeast(1L) + ROUND_UP_OFFSET_MS) / MILLIS_PER_SECOND).coerceAtLeast(1L)
        PresentedSessionError(
            title = "连接未建立",
            explanation = "等待手机准备虚拟显示超时（$seconds 秒）。请确认手机已启用 Shizuku，或前往「连接」页开启 ADB 开发者模式后重试。",
            failedStepIndex = STEP_VIRTUAL_DISPLAY,
            primaryAction = RecoveryAction.RECONNECT,
            primaryActionLabel = "重新连接",
            technicalDetails = buildDetails(
                host = hostDisplay,
                stage = "虚拟显示准备",
                reason = "等待虚拟显示就绪超时（$seconds 秒）",
                raw = error.technicalDetail,
            ),
        )
    }
    else -> error("Unexpected timeout error: $error")
}

private fun presentChannelDisconnected(
    error: SessionError.ChannelDisconnected,
    hostDisplay: String,
    reachedStreaming: Boolean,
    durationPart: String,
): PresentedSessionError {
    val (channelDetail, reason) = when (error.channel) {
        SessionChannel.CONTROL -> "控制通道已断开，请检查手机网络或应用状态后重新连接。" to "控制通道已断开"
        SessionChannel.VIDEO -> "视频画面通道已断开，请检查手机端投屏状态后重新连接。" to "视频通道已断开"
        SessionChannel.INPUT -> "触控输入通道已断开，请重新连接以恢复操控。" to "输入通道已断开"
    }
    val explanation = if (reachedStreaming) {
        "与 $hostDisplay 的连接已中断$durationPart，窗口位置已保留。$channelDetail"
    } else {
        channelDetail
    }
    val step = if (!reachedStreaming && error.channel == SessionChannel.CONTROL) STEP_CONNECT else STEP_FIRST_FRAME
    return PresentedSessionError(
        title = if (reachedStreaming) "连接已中断" else "连接未建立",
        explanation = explanation,
        failedStepIndex = step,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = if (reachedStreaming) "镜像推流" else "建立连接",
            reason = reason,
            raw = error.technicalDetail,
        ),
    )
}

private fun presentDisconnectError(
    error: SessionError,
    hostDisplay: String,
    reachedStreaming: Boolean,
    durationPart: String,
): PresentedSessionError = when (error) {
    is SessionError.PhoneDisconnected -> PresentedSessionError(
        title = if (reachedStreaming) "连接已中断" else "连接未建立",
        explanation = if (reachedStreaming) {
            "手机端已主动结束投屏$durationPart，窗口位置已保留。如需继续使用，可点击重新连接。"
        } else {
            "手机端主动结束了本次连接。请确认手机端 DiLink 仍在运行后重新连接。"
        },
        failedStepIndex = if (reachedStreaming) STEP_FIRST_FRAME else STEP_HANDSHAKE,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = if (reachedStreaming) "镜像推流" else "协议握手",
            reason = "手机端主动断开连接",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.UserDisconnected -> PresentedSessionError(
        title = "已主动断开连接",
        explanation = "已断开与 $hostDisplay 的连接，窗口位置已保留。如需继续使用，可点击重新连接或前往「连接设置」更换主机。",
        failedStepIndex = null,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = "主动断开",
            reason = "已主动断开连接",
            raw = error.technicalDetail,
        ),
    )
    is SessionError.Unexpected -> PresentedSessionError(
        title = if (reachedStreaming) "连接已中断" else "连接未建立",
        explanation = if (reachedStreaming) {
            "与 $hostDisplay 的连接意外中断$durationPart，窗口位置已保留。请重新连接，或展开技术详情查看诊断信息。"
        } else {
            "无法连接到 $hostDisplay，连接过程中发生异常。请确认手机端已启动且网络畅通后重试。"
        },
        failedStepIndex = stepForStage(error.stage),
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = stageLabel(error.stage),
            reason = "连接过程中发生异常",
            raw = error.technicalDetail,
        ),
    )
    else -> error("Unexpected disconnect error: $error")
}

private fun presentFallback(
    hostDisplay: String,
    reachedStreaming: Boolean,
    durationPart: String,
): PresentedSessionError {
    val explanation = if (reachedStreaming) {
        "与 $hostDisplay 的连接已中断$durationPart，窗口位置已保留。请点击重新连接恢复投屏。"
    } else {
        "无法连接到 $hostDisplay，会话已断开。请检查手机端状态后重试。"
    }
    return PresentedSessionError(
        title = if (reachedStreaming) "连接已中断" else "连接未建立",
        explanation = explanation,
        failedStepIndex = null,
        primaryAction = RecoveryAction.RECONNECT,
        primaryActionLabel = "重新连接",
        technicalDetails = buildDetails(
            host = hostDisplay,
            stage = if (reachedStreaming) "镜像推流" else "建立连接",
            reason = "会话已断开",
            raw = null,
        ),
    )
}

private fun stepForStage(stage: SessionState): Int = when (stage) {
    SessionState.IDLE, SessionState.CONNECTING, SessionState.DISCONNECTED -> STEP_CONNECT
    SessionState.HANDSHAKING -> STEP_HANDSHAKE
    SessionState.WAITING_VD -> STEP_VIRTUAL_DISPLAY
    SessionState.STREAMING -> STEP_FIRST_FRAME
}

private fun stageLabel(stage: SessionState): String = when (stage) {
    SessionState.IDLE, SessionState.CONNECTING -> "建立连接"
    SessionState.HANDSHAKING -> "协议握手"
    SessionState.WAITING_VD -> "虚拟显示准备"
    SessionState.STREAMING -> "首帧画面"
    SessionState.DISCONNECTED -> "会话收尾"
}

private fun buildDetails(
    host: String,
    stage: String,
    reason: String,
    raw: String?,
): String = buildString {
    append("主机：").append(host)
    append("\n阶段：").append(stage)
    append("\n原因：").append(reason)
    val trimmedRaw = raw?.trim().orEmpty()
    if (trimmedRaw.isNotEmpty() && trimmedRaw != reason) {
        append("\n详情：").append(trimmedRaw)
    }
}
