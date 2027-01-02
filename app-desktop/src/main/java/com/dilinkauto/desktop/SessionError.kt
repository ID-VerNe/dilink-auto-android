package com.dilinkauto.desktop

import java.io.IOException

/** 桌面端与手机通信的三条逻辑通道。 */
enum class SessionChannel {
    CONTROL,
    VIDEO,
    INPUT,
}

/** ADB 部署前对手机握手响应字段的白名单校验项。 */
enum class AdbValidationField {
    ADB_PORT,
    JAR_PATH,
    JAR_SHA256,
}

/**
 * 桌面端会话生命周期中的结构化错误模型。
 *
 * 替代原先直接向上层与 UI 透传的原始英文/协议异常字符串：
 * - 用户可见文案统一由 [com.dilinkauto.desktop.ui.DesktopErrorPresenter] 按具体子类型生成纯中文说明；
 * - [technicalDetail] 仅供「技术详情」折叠面板与 `desktop.log` 排查使用，绝不包含会话密钥等敏感凭证。
 */
sealed interface SessionError {
    /** 供技术详情折叠面板与日志使用的诊断细节（不含敏感凭证）。 */
    val technicalDetail: String?

    /** 手机端拒绝了握手请求。 */
    data class HandshakeRejected(
        val deviceName: String = "",
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 手机端用户拒绝了配对确认请求。 */
    data class PairingDeclined(
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 手机端配对确认超时（60 秒内未确认）。 */
    data class PairingTimeout(
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 握手响应缺少或返回了非法的会话安全认证密钥。 */
    data class InvalidAuthToken(
        val stage: SessionState,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 建立控制、视频或输入通道连接超时。 */
    data class ConnectionTimeout(
        val channel: SessionChannel,
        val host: String,
        val port: Int,
        val timeoutMs: Long,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 等待手机端虚拟显示端口就绪超时。 */
    data class VirtualDisplayTimeout(
        val timeoutMs: Long,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 控制、视频或输入通道意外断开。 */
    data class ChannelDisconnected(
        val channel: SessionChannel,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 手机端主动发送断开指令结束会话。 */
    data class PhoneDisconnected(
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 用户在桌面端主动断开或取消了连接。 */
    data class UserDisconnected(
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 手机无 Shizuku 且桌面端未开启 ADB 开发者模式，无法自动部署投屏服务。 */
    data class DeveloperModeDisabled(
        val connectionMethod: Byte,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 通过本机 ADB 部署手机端投屏服务失败。 */
    data class AdbDeployFailed(
        val host: String,
        val adbPort: Int,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 手机握手响应中下发的 ADB 部署字段未通过安全白名单校验。 */
    data class InvalidAdbValidationField(
        val field: AdbValidationField,
        override val technicalDetail: String? = null,
    ) : SessionError

    /** 未归类的网络或运行时异常。 */
    data class Unexpected(
        val stage: SessionState,
        override val technicalDetail: String? = null,
    ) : SessionError
}

/**
 * 携带结构化 [SessionError] 的受检 IO 异常，供会话编排与 ADB 部署路径向上抛出。
 */
class SessionErrorException(
    val error: SessionError,
    cause: Throwable? = null,
) : IOException(error.technicalDetail ?: error::class.simpleName, cause)

/**
 * 脱敏技术诊断文本，确保不会把敏感会话密钥带入 [SessionError.technicalDetail] 或界面。
 */
internal fun sanitizeDiagnosticDetail(raw: String?, sensitiveToken: String): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() }?.let { trimmed ->
        if (sensitiveToken.isBlank()) trimmed else trimmed.replace(sensitiveToken, "[REDACTED]")
    }
