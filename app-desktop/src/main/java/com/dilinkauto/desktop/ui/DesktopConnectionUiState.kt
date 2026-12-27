package com.dilinkauto.desktop.ui

import com.dilinkauto.desktop.SessionState

/** 桌面端统一的只读连接状态阶段，供导航栏、应用启动器与镜像加载视图共享。 */
enum class ConnectionPhase(val badgeLabel: String) {
    UNCONFIGURED("未配置"),
    DISCONNECTED("未连接"),
    CONNECTING("连接中"),
    CONNECTED("已连接"),
}

/** 桌面端统一的只读连接状态契约。 */
data class DesktopConnectionUiState(
    val phoneHost: String?,
    val hasSession: Boolean,
    val sessionState: SessionState,
    val firstFrameReceived: Boolean,
    val inputConnected: Boolean,
    val phase: ConnectionPhase,
) {
    /** 仅当输入通道就绪时才允许触发主页 / 返回 / 最近等手机控制键。 */
    val phoneControlsEnabled: Boolean get() = hasSession && inputConnected

    /** 会话处于连接中或已连接时暴露「断开」操作。 */
    val canDisconnect: Boolean get() = phase == ConnectionPhase.CONNECTING || phase == ConnectionPhase.CONNECTED

    companion object {
        val Unconfigured = DesktopConnectionUiState(
            phoneHost = null,
            hasSession = false,
            sessionState = SessionState.IDLE,
            firstFrameReceived = false,
            inputConnected = false,
            phase = ConnectionPhase.UNCONFIGURED,
        )
    }
}

/**
 * 从 [phoneHost]、会话存在性、[sessionState]、[firstFrameReceived] 与 [inputConnected]
 * 派生统一的只读连接状态模型。
 */
fun deriveDesktopConnectionUiState(
    phoneHost: String?,
    hasSession: Boolean,
    sessionState: SessionState,
    firstFrameReceived: Boolean,
    inputConnected: Boolean,
): DesktopConnectionUiState {
    val normalizedHost = phoneHost?.trim()?.ifEmpty { null }
    val phase = when {
        normalizedHost == null -> ConnectionPhase.UNCONFIGURED
        !hasSession || sessionState == SessionState.DISCONNECTED -> ConnectionPhase.DISCONNECTED
        sessionState == SessionState.STREAMING && (firstFrameReceived || inputConnected) -> ConnectionPhase.CONNECTED
        else -> ConnectionPhase.CONNECTING
    }
    return DesktopConnectionUiState(
        phoneHost = normalizedHost,
        hasSession = hasSession,
        sessionState = sessionState,
        firstFrameReceived = firstFrameReceived,
        inputConnected = inputConnected,
        phase = phase,
    )
}
