package com.dilinkauto.desktop.config

/**
 * 手机 IPv4 / 主机名校验结果。
 */
sealed class HostValidation {
    data class Valid(val host: String) : HostValidation()
    data class Invalid(val reason: String) : HostValidation()
}

/**
 * 校验用户在连接向导或显示设置中输入的手机 IP / 主机名。
 *
 * 规则：
 * - 拒绝空串、空白字符、协议前缀（如 `http://`）以及带端口的写法（如 `192.168.1.2:9637`）；
 * - 若输入全由数字与点组成，按严格 IPv4（4 段 0..255）校验，避免把 `192.168.1.999` 误当主机名；
 * - 否则按 RFC 1123 主机名校验（每段 1..63 个字母/数字/连字符，首尾不能为连字符，总长 <= 253）。
 */
object HostValidator {

    private const val MAX_HOST_LENGTH = 253
    private const val MAX_LABEL_LENGTH = 63

    fun validate(raw: String): HostValidation {
        val host = raw.trim()
        if (host.isEmpty()) {
            return HostValidation.Invalid("请输入手机 IP 地址或主机名")
        }
        if (host.any { it.isWhitespace() }) {
            return HostValidation.Invalid("地址中不能包含空格")
        }
        if (host.contains("://") || host.contains('/')) {
            return HostValidation.Invalid("请仅输入 IP 或主机名，不要包含协议前缀或路径")
        }
        if (host.contains(':')) {
            return HostValidation.Invalid("请仅输入 IP 或主机名，不要附加端口号")
        }
        if (host.length > MAX_HOST_LENGTH) {
            return HostValidation.Invalid("主机名过长（最多 $MAX_HOST_LENGTH 个字符）")
        }

        if (looksNumericIp(host)) {
            return if (isValidIpv4(host)) {
                HostValidation.Valid(host)
            } else {
                HostValidation.Invalid("请输入有效的 IPv4 地址（例如 192.168.43.1）")
            }
        }

        return if (isValidHostname(host)) {
            HostValidation.Valid(host)
        } else {
            HostValidation.Invalid("请输入有效的 IPv4 地址或主机名")
        }
    }

    private fun looksNumericIp(host: String): Boolean =
        host.all { it.isDigit() || it == '.' }

    private fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val num = part.toIntOrNull() ?: return false
            num in 0..255
        }
    }

    private fun isValidHostname(host: String): Boolean {
        if (host.startsWith('.') || host.endsWith('.')) return false
        val labels = host.split('.')
        if (labels.isEmpty()) return false
        return labels.all { label ->
            label.length in 1..MAX_LABEL_LENGTH &&
                label.first().isLetterOrDigit() &&
                label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }
}
