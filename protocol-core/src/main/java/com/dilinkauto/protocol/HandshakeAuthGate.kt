package com.dilinkauto.protocol

/**
 * 首次 TOFU 配对审批时呈现给用户的挑战信息（不含任何私钥或会话密钥）。
 */
data class PairingChallenge(
    val deviceName: String,
    val peerFingerprintSha256: String,
    val sasCode: String,
)

/**
 * 握手安全策略纯函数集合，便于 JVM 单元测试直接覆盖。
 */
object HandshakePolicy {
    /**
     * Shizuku 模式下仅由手机本地部署 `vd-server`，绝不通过 `HandshakeResponse` 向对端下发
     * `lifecycleToken`；仅在无 Shizuku（车机/桌面经 ADB 远程部署）时下发。
     */
    fun responseLifecycleToken(connectionMethod: Byte, lifecycleTokenHex: String): String =
        if (connectionMethod == CONNECTION_METHOD_SHIZUKU) "" else lifecycleTokenHex
}

/**
 * 手机端控制通道对端准入闸门：在派发 `HandshakeResponse`、签发密钥或触发 Shizuku 部署之前，
 * 强制核验对端客户端证书指纹是否在已配对白名单中；未知对端必须经过用户显式 TOFU 确认。
 */
class PeerAuthorizationGate(
    private val trustStore: PeerTrustStore,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * 校验对端是否获准继续执行 `handleHandshake`。
     *
     * @param peerFingerprint 已通过 mTLS 握手核验的对端证书 SHA-256 指纹；为空时立即 fail-closed。
     * @param sasCode 双方证书对称派生的 6 位短认证码。
     * @param deviceName 对端上报的设备名称（用于配对弹窗展示与白名单记录）。
     * @param requestPairingApproval 未知对端时的用户审批挂起回调；返回 `true` 才持久化并放行。
     * @return `true` 表示对端已获信任，允许下发 `HandshakeResponse`；`false` 必须立刻断开连接。
     */
    suspend fun authorize(
        peerFingerprint: String?,
        sasCode: String?,
        deviceName: String,
        requestPairingApproval: (suspend (PairingChallenge) -> Boolean)? = null,
    ): Boolean {
        val normalizedFp = TlsIdentity.normalizeFingerprint(peerFingerprint)
        return when {
            normalizedFp == null -> false
            trustStore.isTrusted(normalizedFp) -> true
            else -> requestAndPersistPairing(normalizedFp, sasCode, deviceName, requestPairingApproval)
        }
    }

    private suspend fun requestAndPersistPairing(
        normalizedFp: String,
        sasCode: String?,
        deviceName: String,
        requestPairingApproval: (suspend (PairingChallenge) -> Boolean)?,
    ): Boolean {
        val safeSas = sasCode?.takeIf { it.length == SAS_LENGTH && it.all(Char::isDigit) }
        val approved = if (safeSas != null && requestPairingApproval != null) {
            val cleanName = deviceName.trim().ifEmpty { TlsIdentity.formatShortFingerprint(normalizedFp) }
            val result = requestPairingApproval(PairingChallenge(cleanName, normalizedFp, safeSas))
            if (result) {
                trustStore.trust(PairedDevice(normalizedFp, cleanName, nowMs()))
            }
            result
        } else {
            false
        }
        return approved
    }

    companion object {
        private const val SAS_LENGTH = 6
    }
}
