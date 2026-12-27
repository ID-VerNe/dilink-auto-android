package com.dilinkauto.protocol

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Wire protocol for the phone ↔ VD-server *lifecycle channel*
 * (localhost TCP, see [Ports.LIFECYCLE_PORT]).
 *
 * Deliberately a separate object from the [FrameCodec]/ControlMsg message
 * numbering: this channel exchanges raw single bytes / tiny fixed records, and
 * its values (0x10/0x11) intentionally overlap ControlMsg's LAUNCH_APP/GO_HOME
 * numbers. The two protocols are unrelated — sharing a numbering space would
 * create false coupling, so a future ControlMsg renumber must never be allowed
 * to silently change this wire format.
 *
 * Both ends of the channel live off these constants so a change can never land
 * on only one side:
 *  - server (vd-server `PipelineServer`): sends AUTH + READY / STACK_EMPTY, reads STOP
 *  - phone (app-client `VirtualDisplayClient`): verifies AUTH, reads READY / STACK_EMPTY, sends STOP
 */
@Suppress("TooManyFunctions") // 生命周期消息的编解码对集中在一处，保证三端共享同一格式定义
object VdLifecycle {

    /** 传递每次会话 256-bit 生命周期鉴权令牌的进程环境变量名（绝不写入日志或共享存储）。 */
    const val ENV_LIFECYCLE_TOKEN: String = "DILINK_LIFECYCLE_TOKEN"

    /** 每次会话生命周期鉴权令牌字节长度（256-bit）。 */
    const val AUTH_TOKEN_BYTES: Int = 32

    /**
     * VD server → phone: 生命周期通道首帧鉴权消息（必须在 [MSG_DISPLAY_READY] 之前发送）。
     * Payload: 紧跟 32 字节原始随机令牌（由 [ENV_LIFECYCLE_TOKEN] 十六进制环境变量解码）。
     */
    const val MSG_AUTH: Byte = 0x01

    /**
     * VD server → phone: the virtual display is up.
     * Payload: 4-byte displayId, then 1-byte flags (bit0 = direct touch injection).
     */
    const val MSG_DISPLAY_READY: Byte = 0x10

    /**
     * VD server → phone: the last launched app left the display (stack empty,
     * launcher resumed). No payload — length byte only.
     */
    const val MSG_STACK_EMPTY: Byte = 0x11

    /**
     * VD server → phone: 提交最终文本（issue #337）。payload = UTF-8 字节（严格校验后原样转发）。
     * 帧格式与 [LifecycleWriter] 一致：type(1) + length(4, 大端) + payload。
     */
    const val MSG_TEXT_COMMIT: Byte = 0x12

    /** VD server → phone: 向前删除 count 个字符。payload = 4 字节大端整数（1..64）。 */
    const val MSG_TEXT_DELETE: Byte = 0x13

    /** VD server → phone: 编辑器动作。payload = 4 字节大端整数（1..7，EditorInfo.IME_ACTION_*）。 */
    const val MSG_TEXT_EDITOR_ACTION: Byte = 0x14

    /**
     * VD server → phone: 无 UI IME 切换结果（issue #337）。
     * payload = 1 字节：[TextInput.STATE_UNSUPPORTED] / [TextInput.STATE_READY] /
     * [TextInput.STATE_FAILED]。
     */
    const val MSG_TEXT_IME_STATE: Byte = 0x15

    /**
     * VD server → phone: 手机物理屏显示 / 隐藏（issue #338 黑屏遮罩）。
     * payload = 1 字节（见 [encodeDisplayPower] / [decodeDisplayPower]）：
     *  `1` = 显示手机屏幕（撤掉遮罩），`0` = 隐藏手机屏幕（盖全屏黑遮罩）。
     * 帧格式 type(1) + length(4, 大端) + payload(1)。
     */
    const val MSG_DISPLAY_POWER: Byte = 0x16

    /**
     * VD server → phone: 请求卸载白名单内的应用。
     * 不再由 vd-server 以 shell UID 2000 静默执行 `pm uninstall`，而是转发给手机端 App
     * 调起 Android 系统卸载确认框。
     * payload = UTF-8 包名（经 [requirePackageName] 校验），帧格式 type(1) + length(4, 大端) + payload。
     */
    const val MSG_APP_UNINSTALL_REQUEST: Byte = 0x17

    /**
     * VD server → phone: VD 顶层（前台）应用变化（issue #527）。
     *
     * 供车机端导航栏快捷入口排除当前正在镜像的前台应用；phone 端收到后原样经
     * `ControlMsg.APP_STARTED` 回传车机。payload 总以 1 字节标记开头（因此帧始终是
     * `type(1) + length(4, 大端) + payload` 的长度前缀形式，与空 payload 的
     * [MSG_STACK_EMPTY] 区分），格式见 [encodeForegroundApp] / [decodeForegroundApp]：
     *  - `0x00`：当前无前台应用（VD home / 空栈）；
     *  - `0x01` + UTF-8 包名（经 [requirePackageName] 校验）：当前前台应用。
     */
    const val MSG_APP_FOREGROUND: Byte = 0x18

    /** Phone → VD server: graceful shutdown request (triggers running=false → cleanup()). */
    const val CMD_STOP: Int = 0xFF

    /**
     * Phone → VD server: 启用无 UI IME 并切换系统输入法（issue #337）。
     * vd-server 执行 [DisplayPowerController.enableHeadlessIme] 后回一条 [MSG_TEXT_IME_STATE]。
     */
    const val CMD_ENABLE_TEXT_IME: Int = 0xFE

    /** 编码 [MSG_DISPLAY_POWER] 的 1 字节 payload：`true` = 显示手机屏幕，`false` = 隐藏。 */
    fun encodeDisplayPower(visible: Boolean): ByteArray = byteArrayOf(if (visible) 1 else 0)

    /**
     * 解码 [MSG_DISPLAY_POWER] 的 payload；长度不是 1 或值不是 0/1 返回 null（由调用方丢弃并记日志）。
     */
    fun decodeDisplayPower(payload: ByteArray): Boolean? = when {
        payload.size != 1 -> null
        payload[0].toInt() == 1 -> true
        payload[0].toInt() == 0 -> false
        else -> null
    }

    /** 编码 [MSG_APP_UNINSTALL_REQUEST] 的包名 payload（严格校验包名格式）。 */
    fun encodeAppUninstallRequest(packageName: String): ByteArray =
        requirePackageName(packageName).toByteArray(Charsets.UTF_8)

    /** 解码 [MSG_APP_UNINSTALL_REQUEST] 的包名 payload；长度越界或非法包名返回 null。 */
    fun decodeAppUninstallRequest(payload: ByteArray): String? {
        if (payload.isEmpty() || payload.size > 255) return null
        return try {
            requirePackageName(String(payload, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** [MSG_APP_FOREGROUND] payload 的解码结果；[packageName] 为 null 表示当前无前台应用。 */
    data class ForegroundApp(val packageName: String?)

    /**
     * 编码 [MSG_APP_FOREGROUND] payload（issue #527）：`null` → `0x00`；
     * 包名 → `0x01` + UTF-8 字节（经 [requirePackageName] 严格校验，非法包名抛异常）。
     */
    fun encodeForegroundApp(packageName: String?): ByteArray {
        if (packageName == null) return byteArrayOf(0)
        val bytes = requirePackageName(packageName).toByteArray(Charsets.UTF_8)
        return ByteArray(1 + bytes.size).also {
            it[0] = 1
            bytes.copyInto(it, 1)
        }
    }

    /**
     * 解码 [MSG_APP_FOREGROUND] payload；标记非法、长度越界或包名非法返回 null
     * （由调用方丢弃并记日志）。
     */
    fun decodeForegroundApp(payload: ByteArray): ForegroundApp? {
        if (payload.isEmpty()) return null
        return when (payload[0].toInt()) {
            0 -> if (payload.size == 1) ForegroundApp(null) else null
            1 -> {
                if (payload.size <= 1 || payload.size > 1 + 255) {
                    null
                } else {
                    try {
                        ForegroundApp(
                            requirePackageName(String(payload, 1, payload.size - 1, Charsets.UTF_8)),
                        )
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            else -> null
        }
    }

    private val secureRandom = SecureRandom()
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    /** 使用 [SecureRandom] 生成 32 字节（256-bit）每次会话随机鉴权令牌。 */
    fun generateAuthToken(): ByteArray = ByteArray(AUTH_TOKEN_BYTES).also { secureRandom.nextBytes(it) }

    /**
     * 常量时间比对生命周期鉴权令牌（[MessageDigest.isEqual]）。
     * 任一侧长度不是 [AUTH_TOKEN_BYTES] 直接返回 false。
     */
    fun verifyAuthToken(expected: ByteArray, received: ByteArray): Boolean {
        if (expected.size != AUTH_TOKEN_BYTES || received.size != AUTH_TOKEN_BYTES) return false
        return MessageDigest.isEqual(expected, received)
    }

    /** 将 32 字节原始令牌编码为 64 字符小写十六进制串（用于环境变量与握手响应传输）。 */
    fun encodeAuthTokenHex(token: ByteArray): String {
        require(token.size == AUTH_TOKEN_BYTES) {
            "Expected $AUTH_TOKEN_BYTES-byte auth token, got ${token.size}"
        }
        val out = CharArray(AUTH_TOKEN_BYTES * 2)
        for (i in 0 until AUTH_TOKEN_BYTES) {
            val v = token[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    /**
     * 解码 64 字符十六进制令牌为 32 字节原始数组；空、长度不符或包含非十六进制字符返回 null。
     */
    fun decodeAuthTokenHex(hex: String?): ByteArray? {
        val trimmed = hex?.trim() ?: return null
        if (trimmed.length != AUTH_TOKEN_BYTES * 2) return null
        val out = ByteArray(AUTH_TOKEN_BYTES)
        for (i in 0 until AUTH_TOKEN_BYTES) {
            val hi = hexNibble(trimmed[i * 2])
            val lo = hexNibble(trimmed[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexNibble(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
