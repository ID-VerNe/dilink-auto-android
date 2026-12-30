package com.dilinkauto.protocol

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * 控制通道（端口 9637）双向 TLS 配置。
 *
 * - 服务端（手机）：`needClientAuth = true`，验证对端证书合法性；未知对端在握手层进入
 *   TOFU 配对审批（应用层 [PeerAuthorizationGate] 门控），绝不放行未授权设备获取密钥。
 * - 客户端（车机/桌面）：出示本机客户端证书；若已固定手机指纹（或 `allowTofu = false`），
 *   则在 TLS 握手阶段直接校验指纹匹配，不匹配立即 fail-closed 断连。
 */
data class ControlTlsConfig(
    val identity: TlsIdentity,
    val peerTrustStore: PeerTrustStore,
    val allowTofu: Boolean = true,
    val expectedPeerFingerprint: String? = null,
)

/**
 * 控制通道 TLS 协议配置与自定义指纹校验 TrustManager。
 *
 * 优先启用 TLS 1.3，并兼容 Android 9（API 28）BYD DiLink 车机的 TLS 1.2，
 * 严禁协商 TLS 1.0 / 1.1 / SSLv3。
 */
object ControlTls {
    private val PREFERRED_PROTOCOLS = listOf("TLSv1.3", "TLSv1.2")

    fun buildSslContext(config: ControlTlsConfig): SSLContext {
        val ctx = SSLContext.getInstance("TLS")
        val km = TlsIdentity.createKeyManager(config.identity)
        val tm = PinningTofuTrustManager(config)
        ctx.init(arrayOf(km), arrayOf(tm), SecureRandom())
        return ctx
    }

    fun configureEnabledProtocols(socket: SSLSocket) {
        val supported = socket.supportedProtocols.toSet()
        val enabled = PREFERRED_PROTOCOLS.filter { it in supported }
        require(enabled.isNotEmpty()) { "No supported TLS 1.3/1.2 protocol available on SSLSocket" }
        socket.enabledProtocols = enabled.toTypedArray()
    }

    fun configureEnabledProtocols(serverSocket: SSLServerSocket) {
        val supported = serverSocket.supportedProtocols.toSet()
        val enabled = PREFERRED_PROTOCOLS.filter { it in supported }
        require(enabled.isNotEmpty()) { "No supported TLS 1.3/1.2 protocol available on SSLServerSocket" }
        serverSocket.enabledProtocols = enabled.toTypedArray()
        serverSocket.needClientAuth = true
    }

    /** 校验对端叶证书的有效期与自签名完整性，返回其 SHA-256 指纹。 */
    internal fun validateLeafCertificate(chain: Array<out X509Certificate>?): String {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Peer certificate chain is missing (fail-closed)")
        }
        val leaf = chain[0]
        leaf.checkValidity()
        if (leaf.issuerX500Principal == leaf.subjectX500Principal) {
            try {
                leaf.verify(leaf.publicKey)
            } catch (e: GeneralSecurityException) {
                throw CertificateException("Peer self-signed certificate signature invalid", e)
            }
        }
        return TlsIdentity.fingerprintOf(leaf)
    }

    private class PinningTofuTrustManager(
        private val config: ControlTlsConfig,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val fp = validateLeafCertificate(chain)
            verifyFingerprintPolicy(fp)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val fp = validateLeafCertificate(chain)
            verifyFingerprintPolicy(fp)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        private fun verifyFingerprintPolicy(peerFingerprint: String) {
            val expected = config.expectedPeerFingerprint?.let { TlsIdentity.normalizeFingerprint(it) }
            if (expected != null) {
                val matches = MessageDigest.isEqual(
                    expected.toByteArray(Charsets.US_ASCII),
                    peerFingerprint.toByteArray(Charsets.US_ASCII),
                )
                if (!matches) {
                    throw CertificateException("Peer certificate fingerprint mismatch (fail-closed)")
                }
                return
            }
            if (!config.allowTofu && !config.peerTrustStore.isTrusted(peerFingerprint)) {
                throw CertificateException("Peer certificate is not pinned in trust store (fail-closed)")
            }
        }
    }
}
