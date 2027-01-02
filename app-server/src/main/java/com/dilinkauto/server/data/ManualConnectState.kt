package com.dilinkauto.server.data

import android.content.Context
import com.dilinkauto.protocol.AppPrefs
import com.dilinkauto.protocol.Ports
import com.dilinkauto.server.adb.WifiGatewayProbe

/** 解析后的手动连接端点（主机地址与端口）。 */
data class ManualEndpoint(
    val host: String,
    val port: Int = Ports.DEFAULT_PORT,
) {
    /** 转为持久化字符串：默认端口仅存主机，自定义端口保留 `host:port`（IPv6 带方括号）。 */
    fun toStorageString(): String {
        val formattedHost = if (host.contains(':')) "[$host]" else host
        return if (port == Ports.DEFAULT_PORT) formattedHost else "$formattedHost:$port"
    }
}

/** 手动连接输入校验错误类型。 */
enum class ManualEndpointError {
    BLANK,
    INVALID_HOST,
    INVALID_PORT,
}

/** 手动连接端点解析结果。 */
sealed class ManualEndpointResult {
    data class Valid(val endpoint: ManualEndpoint) : ManualEndpointResult()
    data class Error(val reason: ManualEndpointError) : ManualEndpointResult()
}

/**
 * Default-IP resolution + last-used-IP memory for the manual-connect box
 * (audit R3-SRP-08). Prefs access and the WiFi-gateway probe used to live
 * inside the composable; the box now only binds to this state.
 */
class ManualConnectState(private val context: Context) {

    private val prefs = context.getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)

    /** Saved valid IP/endpoint, else the WiFi gateway, else the Android-hotspot default. */
    val defaultIp: String
        get() {
            val saved = prefs.getString(KEY_LAST_MANUAL_IP, null)
            val validSaved = saved?.let { raw ->
                (parseEndpoint(raw) as? ManualEndpointResult.Valid)?.endpoint?.toStorageString()
            }
            return validSaved ?: WifiGatewayProbe.gatewayIpOr(context).ifEmpty { HOTSPOT_DEFAULT_IP }
        }

    /** Remember [ip] as the last-used address for the next visit. */
    fun remember(ip: String) {
        prefs.edit().putString(KEY_LAST_MANUAL_IP, ip).apply()
    }

    companion object {
        private const val KEY_LAST_MANUAL_IP = "last_manual_ip"
        private const val HOTSPOT_DEFAULT_IP = "192.168.43.1"
        private const val MIN_PORT = 1
        private const val MAX_PORT = 65535
        private const val MAX_IPV4_OCTET = 255
        private const val MAX_IPV4_OCTET_DIGITS = 3
        private const val IPV4_OCTET_COUNT = 4
        private const val MAX_HOSTNAME_LENGTH = 253
        private const val MAX_LABEL_LENGTH = 63

        private val HOSTNAME_LABEL_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
        private val IPV6_BODY_REGEX = Regex("^[0-9A-Fa-f:.]+$")

        /**
         * 解析并校验手动输入的目标地址：支持 IPv4、方括号包裹的 IPv6 及局域网主机名，
         * 以及可选的 `:port`（1..65535）。
         */
        fun parseEndpoint(raw: String): ManualEndpointResult {
            val trimmed = raw.trim()
            return when {
                trimmed.isEmpty() -> ManualEndpointResult.Error(ManualEndpointError.BLANK)
                trimmed.any { it.isWhitespace() || it.isISOControl() || it == '/' || it == '\\' } ->
                    ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST)
                trimmed.startsWith('[') -> parseBracketedIpv6(trimmed)
                else -> parseHostAndOptionalPort(trimmed)
            }
        }

        private fun parseBracketedIpv6(input: String): ManualEndpointResult {
            val closeIndex = input.indexOf(']')
            val host = if (closeIndex > 1) input.substring(1, closeIndex) else ""
            val remainder = if (closeIndex > 1) input.substring(closeIndex + 1) else ""
            val isValidIpv6 = host.contains(':') && IPV6_BODY_REGEX.matches(host)
            return when {
                !isValidIpv6 -> ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST)
                remainder.isEmpty() -> ManualEndpointResult.Valid(ManualEndpoint(host, Ports.DEFAULT_PORT))
                !remainder.startsWith(':') -> ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST)
                else -> parsePortAndBuild(host, remainder.substring(1))
            }
        }

        private fun parseHostAndOptionalPort(input: String): ManualEndpointResult {
            val firstColon = input.indexOf(':')
            val lastColon = input.lastIndexOf(':')
            if (firstColon != lastColon) {
                return ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST)
            }
            val host = if (firstColon >= 0) input.substring(0, firstColon) else input
            val portRaw = if (firstColon >= 0) input.substring(firstColon + 1) else null
            return when {
                !isValidIpv4OrHostname(host) -> ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST)
                portRaw == null -> ManualEndpointResult.Valid(ManualEndpoint(host, Ports.DEFAULT_PORT))
                else -> parsePortAndBuild(host, portRaw)
            }
        }

        private fun parsePortAndBuild(host: String, portRaw: String): ManualEndpointResult {
            val port = portRaw.toIntOrNull()
            return if (port != null && port in MIN_PORT..MAX_PORT && portRaw.all { it.isDigit() }) {
                ManualEndpointResult.Valid(ManualEndpoint(host, port))
            } else {
                ManualEndpointResult.Error(ManualEndpointError.INVALID_PORT)
            }
        }

        private fun isValidIpv4OrHostname(host: String): Boolean {
            if (host.isEmpty() || host.length > MAX_HOSTNAME_LENGTH) return false
            val numericOrDotOnly = host.all { it.isDigit() || it == '.' }
            return if (numericOrDotOnly) {
                isValidIpv4(host)
            } else {
                isValidHostname(host)
            }
        }

        private fun isValidIpv4(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != IPV4_OCTET_COUNT) return false
            return parts.all { part ->
                part.isNotEmpty() &&
                    part.length <= MAX_IPV4_OCTET_DIGITS &&
                    part.all { it.isDigit() } &&
                    (part.length == 1 || !part.startsWith('0')) &&
                    (part.toIntOrNull() ?: -1) in 0..MAX_IPV4_OCTET
            }
        }

        private fun isValidHostname(host: String): Boolean {
            val labels = host.split('.')
            return labels.all { label ->
                label.isNotEmpty() &&
                    label.length <= MAX_LABEL_LENGTH &&
                    HOSTNAME_LABEL_REGEX.matches(label)
            }
        }
    }
}
