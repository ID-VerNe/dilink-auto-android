package com.dilinkauto.server.service

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.dilinkauto.protocol.ControlTlsConfig
import com.dilinkauto.protocol.FileTlsIdentityStore
import com.dilinkauto.protocol.FileTrustedPeerStore
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PeerTrustStore
import com.dilinkauto.protocol.TlsIdentity
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * 车机端控制通道（端口 9637）mTLS 设备身份与已配对手机证书指纹存储。
 *
 * 身份密钥优先保存在 AndroidKeyStore（ECDSA P-256）；在不支持 KeyStore 生成自签名证书的
 * 旧版车机固件或 JVM 单测环境下自动回落到应用私有目录 `filesDir/tls`（0700/0600）。
 * 严禁在日志中输出私钥材料。
 */
@Suppress("TooManyFunctions")
internal object CarTlsStore {
    private const val TAG = "CarTlsStore"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "dilink_car_control_mtls_v1"
    private const val TLS_DIR_NAME = "tls"
    private const val PAIRED_PHONES_FILE = "paired_phones.json"
    private const val EC_CURVE_NAME = "secp256r1"
    private const val CERT_SERIAL_BITS = 64
    private const val CERT_BACKDATE_MS = 24L * 60L * 60L * 1000L
    private const val CERT_VALIDITY_YEARS = 20L
    private const val CERT_VALIDITY_MS = CERT_VALIDITY_YEARS * 365L * 24L * 60L * 60L * 1000L

    private val lock = Any()

    @Volatile
    private var cachedIdentity: TlsIdentity? = null

    @Volatile
    private var cachedPeerStore: FileTrustedPeerStore? = null

    fun buildClientTlsConfig(
        context: Context,
        allowPairingMode: Boolean = false,
    ): ControlTlsConfig {
        val store = peerStore(context)
        return ControlTlsConfig(
            identity = loadOrCreateIdentity(context),
            peerTrustStore = store,
            allowTofu = allowPairingMode || store.listTrusted().isEmpty(),
        )
    }

    fun hasTrustedPhones(context: Context): Boolean =
        peerStore(context).listTrusted().isNotEmpty()

    internal fun resetForTesting() {
        synchronized(lock) {
            cachedIdentity = null
            cachedPeerStore = null
        }
    }

    fun peerStore(context: Context): PeerTrustStore {
        cachedPeerStore?.let { return it }
        return synchronized(lock) {
            cachedPeerStore ?: FileTrustedPeerStore(
                File(tlsDir(context), PAIRED_PHONES_FILE),
            ).also { cachedPeerStore = it }
        }
    }

    fun isTrustedPhone(context: Context, fingerprintSha256: String): Boolean =
        peerStore(context).isTrusted(fingerprintSha256)

    fun pinPhone(context: Context, fingerprintSha256: String, deviceName: String) {
        val label = deviceName.ifBlank { "Phone" }
        peerStore(context).trust(
            PairedDevice(
                fingerprintSha256 = fingerprintSha256,
                deviceName = label,
                pairedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun loadOrCreateIdentity(context: Context): TlsIdentity {
        cachedIdentity?.let { return it }
        return synchronized(lock) {
            cachedIdentity ?: createOrLoadIdentityLocked(context).also { cachedIdentity = it }
        }
    }

    private fun createOrLoadIdentityLocked(context: Context): TlsIdentity {
        val keystoreIdentity = loadOrCreateAndroidKeyStoreIdentity()
        if (keystoreIdentity != null) return keystoreIdentity
        val fileStore = FileTlsIdentityStore(
            directory = tlsDir(context),
            commonName = deviceCommonName(),
        )
        return fileStore.loadOrCreate()
    }

    private fun loadOrCreateAndroidKeyStoreIdentity(): TlsIdentity? = try {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
        ks.load(null)
        if (!ks.containsAlias(KEY_ALIAS)) {
            generateAndroidKeyStoreIdentity()
        }
        val privateKey = ks.getKey(KEY_ALIAS, null) as? PrivateKey
        val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
        if (privateKey != null && cert != null) {
            TlsIdentity(privateKey = privateKey, certificate = cert)
        } else {
            null
        }
    } catch (e: GeneralSecurityException) {
        Log.w(TAG, "AndroidKeyStore unavailable, falling back to app-private TLS store: ${e.message}")
        null
    } catch (e: IOException) {
        Log.w(TAG, "AndroidKeyStore I/O error, falling back to app-private TLS store: ${e.message}")
        null
    }

    private fun generateAndroidKeyStoreIdentity() {
        val now = System.currentTimeMillis()
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec(EC_CURVE_NAME))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal("CN=${deviceCommonName()}"))
            .setCertificateSerialNumber(BigInteger(CERT_SERIAL_BITS, SecureRandom()).abs().max(BigInteger.ONE))
            .setCertificateNotBefore(Date(now - CERT_BACKDATE_MS))
            .setCertificateNotAfter(Date(now + CERT_VALIDITY_MS))
            .build()
        kpg.initialize(spec)
        kpg.generateKeyPair()
    }

    private fun tlsDir(context: Context): File =
        File((context.applicationContext ?: context).filesDir, TLS_DIR_NAME)

    private fun deviceCommonName(): String {
        val raw = Build.MODEL.orEmpty().trim()
        return if (raw.isNotEmpty()) raw.replace(',', ' ') else "DiLinkCar"
    }
}
