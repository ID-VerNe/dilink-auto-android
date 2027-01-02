package com.dilinkauto.desktop.config

import com.dilinkauto.protocol.ControlTlsConfig
import com.dilinkauto.protocol.FileTlsIdentityStore
import com.dilinkauto.protocol.FileTrustedPeerStore
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PeerTrustStore
import com.dilinkauto.protocol.TlsIdentity
import java.io.File
import java.net.InetAddress

/**
 * 桌面端控制通道（端口 9637）mTLS 设备身份与已配对手机证书指纹存储。
 *
 * 私钥与证书持久化在仅当前用户可读写的私有目录 `[DesktopPaths.home]/tls` 中；
 * 严禁将私钥材料输出到任何日志。
 */
object DesktopTlsStore {
    private const val TLS_DIR_NAME = "tls"
    private const val PAIRED_PHONES_FILE = "paired_phones.json"
    private const val DEFAULT_COMMON_NAME = "DiLinkDesktop"

    private val lock = Any()

    @Volatile
    private var cachedHomePath: String? = null

    @Volatile
    private var cachedIdentity: TlsIdentity? = null

    @Volatile
    private var cachedPeerStore: FileTrustedPeerStore? = null

    fun buildClientTlsConfig(
        home: File = DesktopPaths.home(),
        allowPairingMode: Boolean = false,
    ): ControlTlsConfig {
        val store = peerStore(home)
        return ControlTlsConfig(
            identity = loadOrCreateIdentity(home),
            peerTrustStore = store,
            allowTofu = allowPairingMode || store.listTrusted().isEmpty(),
        )
    }

    fun isTrustedPhone(fingerprintSha256: String, home: File = DesktopPaths.home()): Boolean =
        peerStore(home).isTrusted(fingerprintSha256)

    fun peerStore(home: File = DesktopPaths.home()): PeerTrustStore {
        val canonical = home.absolutePath
        if (cachedHomePath == canonical) {
            cachedPeerStore?.let { return it }
        }
        return synchronized(lock) {
            if (cachedHomePath != canonical) {
                cachedHomePath = canonical
                cachedIdentity = null
                cachedPeerStore = null
            }
            cachedPeerStore ?: FileTrustedPeerStore(
                File(tlsDir(home), PAIRED_PHONES_FILE),
            ).also { cachedPeerStore = it }
        }
    }

    fun loadOrCreateIdentity(home: File = DesktopPaths.home()): TlsIdentity {
        val canonical = home.absolutePath
        if (cachedHomePath == canonical) {
            cachedIdentity?.let { return it }
        }
        return synchronized(lock) {
            if (cachedHomePath != canonical) {
                cachedHomePath = canonical
                cachedIdentity = null
                cachedPeerStore = null
            }
            cachedIdentity ?: FileTlsIdentityStore(
                directory = tlsDir(home),
                commonName = localHostCommonName(),
            ).loadOrCreate().also { cachedIdentity = it }
        }
    }

    fun pinPhone(
        fingerprintSha256: String,
        deviceName: String,
        home: File = DesktopPaths.home(),
    ) {
        val label = deviceName.ifBlank { "Phone" }
        peerStore(home).trust(
            PairedDevice(
                fingerprintSha256 = fingerprintSha256,
                deviceName = label,
                pairedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun tlsDir(home: File): File = File(home, TLS_DIR_NAME)

    private fun localHostCommonName(): String {
        val host = runCatching { InetAddress.getLocalHost().hostName }.getOrNull().orEmpty().trim()
        return if (host.isNotEmpty()) host.replace(',', ' ') else DEFAULT_COMMON_NAME
    }
}
