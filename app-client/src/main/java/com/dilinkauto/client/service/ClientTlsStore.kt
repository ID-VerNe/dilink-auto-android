package com.dilinkauto.client.service

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.ControlTlsConfig
import com.dilinkauto.protocol.FileTlsIdentityStore
import com.dilinkauto.protocol.FileTrustedPeerStore
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PairingChallenge
import com.dilinkauto.protocol.PeerTrustStore
import com.dilinkauto.protocol.TlsIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * 手机端控制通道（端口 9637）设备身份与已配对接收端白名单存储。
 *
 * 优先使用 `AndroidKeyStore` 生成并保存硬件保护的 ECDSA P-256 密钥对与自签名证书；
 * 当设备 Keystore 不可用或处于单元测试（Robolectric）环境时，自动回退至应用私有目录
 * `filesDir/tls/identity.p12`（owner-only 权限）。私钥绝不落入共享存储或日志。
 */
object ClientTlsStore {
    private const val TAG = "ClientTlsStore"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "dilink_auto_phone_mtls_ec_p256"
    private const val EC_CURVE = "secp256r1"
    private const val TLS_DIR = "tls"
    private const val PAIRED_FILE = "paired_devices.json"
    private const val CLOCK_SKEW_MS = 24L * 60L * 60L * 1000L
    private const val VALIDITY_YEARS_MS = 20L * 365L * 24L * 60L * 60L * 1000L

    private val lock = Any()

    @Volatile
    private var cachedIdentity: TlsIdentity? = null

    @Volatile
    private var cachedPeerStore: FileTrustedPeerStore? = null

    private val _pairedDevices = MutableStateFlow<List<PairedDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedDevice>> = _pairedDevices.asStateFlow()

    fun getOrCreateIdentity(context: Context): TlsIdentity = cachedIdentity ?: synchronized(lock) {
        cachedIdentity ?: (loadOrCreateAndroidKeystoreIdentity() ?: loadOrCreateFileIdentity(context))
            .also { cachedIdentity = it }
    }

    fun peerStore(context: Context): PeerTrustStore = cachedPeerStore ?: synchronized(lock) {
        cachedPeerStore ?: FileTrustedPeerStore(
            File(File(context.applicationContext.filesDir, TLS_DIR), PAIRED_FILE),
        ).also { store ->
            cachedPeerStore = store
            _pairedDevices.value = store.listTrusted()
        }
    }

    fun buildServerTlsConfig(context: Context): ControlTlsConfig = ControlTlsConfig(
        identity = getOrCreateIdentity(context),
        peerTrustStore = peerStore(context),
        allowTofu = true,
    )

    fun refresh(context: Context) {
        _pairedDevices.value = peerStore(context).listTrusted()
    }

    fun revoke(context: Context, fingerprintSha256: String): Boolean {
        val removed = peerStore(context).revoke(fingerprintSha256)
        _pairedDevices.value = peerStore(context).listTrusted()
        return removed
    }

    private fun loadOrCreateFileIdentity(context: Context): TlsIdentity {
        val dir = File(context.applicationContext.filesDir, TLS_DIR)
        val cn = Build.MODEL.orEmpty().ifBlank { "DiLinkPhone" }
        return FileTlsIdentityStore(dir, cn).loadOrCreate()
    }

    private fun loadOrCreateAndroidKeystoreIdentity(): TlsIdentity? = try {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existingKey = ks.getKey(KEY_ALIAS, null) as? PrivateKey
        val existingCert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
        if (existingKey != null && existingCert != null) {
            existingCert.checkValidity()
            TlsIdentity(existingKey, existingCert)
        } else {
            generateInAndroidKeystore(ks)
        }
    } catch (e: GeneralSecurityException) {
        FileLog.w(TAG, "AndroidKeyStore unavailable, falling back to private PKCS12 store: ${e.javaClass.simpleName}")
        null
    } catch (e: IllegalStateException) {
        FileLog.w(TAG, "AndroidKeyStore illegal state, falling back to private PKCS12 store: ${e.javaClass.simpleName}")
        null
    } catch (e: UnsupportedOperationException) {
        FileLog.w(TAG, "AndroidKeyStore unsupported, falling back to private PKCS12 store: ${e.javaClass.simpleName}")
        null
    }

    private fun generateInAndroidKeystore(ks: KeyStore): TlsIdentity? {
        val now = System.currentTimeMillis()
        val cn = Build.MODEL.orEmpty().ifBlank { "DiLinkPhone" }.replace(",", " ")
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec(EC_CURVE))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal("CN=$cn"))
            .setCertificateSerialNumber(BigInteger.valueOf(now))
            .setCertificateNotBefore(Date(now - CLOCK_SKEW_MS))
            .setCertificateNotAfter(Date(now + VALIDITY_YEARS_MS))
            .build()
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        kpg.initialize(spec)
        kpg.generateKeyPair()
        val key = ks.getKey(KEY_ALIAS, null) as? PrivateKey
        val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
        return if (key != null && cert != null) TlsIdentity(key, cert) else null
    }
}

/** 配对审批生命周期状态：区分待确认、已批准、已拒绝与 60 秒超时过期。 */
enum class PairingOutcome {
    PENDING,
    APPROVED,
    DECLINED,
    EXPIRED,
}

/** 供手机端配对弹窗展示的完整状态快照（含倒计时截止单调时钟与结果态）。 */
data class PairingPromptState(
    val challenge: PairingChallenge,
    val deadlineElapsedMs: Long,
    val timeoutMs: Long = PairingApprovalCoordinator.PAIRING_APPROVAL_TIMEOUT_MS,
    val outcome: PairingOutcome = PairingOutcome.PENDING,
)

/**
 * 手机端首次 TOFU 配对审批桥接：在 `ConnectionService` 与 `MainActivity` 弹窗之间传递
 * [PairingChallenge] 并等待用户批准/拒绝或超时（60s），超时后保留过期状态供 UI 明确提示与播报。
 */
object PairingApprovalCoordinator {
    const val PAIRING_APPROVAL_TIMEOUT_MS = 60_000L

    private val lock = Any()
    private var pendingDecision: Pair<String, CompletableDeferred<Boolean>>? = null

    internal var clockElapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() }
    internal var timeoutMsOverride: Long? = null

    private val _pendingRequest = MutableStateFlow<PairingChallenge?>(null)
    val pendingRequest: StateFlow<PairingChallenge?> = _pendingRequest.asStateFlow()

    private val _promptState = MutableStateFlow<PairingPromptState?>(null)
    val promptState: StateFlow<PairingPromptState?> = _promptState.asStateFlow()

    suspend fun requestApproval(challenge: PairingChallenge): Boolean {
        val decision = CompletableDeferred<Boolean>()
        val fp = challenge.peerFingerprintSha256
        val timeoutMs = timeoutMsOverride ?: PAIRING_APPROVAL_TIMEOUT_MS
        val deadlineMs = clockElapsedMsProvider() + timeoutMs
        synchronized(lock) {
            pendingDecision?.second?.complete(false)
            pendingDecision = fp to decision
            _pendingRequest.value = challenge
            _promptState.value = PairingPromptState(
                challenge = challenge,
                deadlineElapsedMs = deadlineMs,
                timeoutMs = timeoutMs,
                outcome = PairingOutcome.PENDING,
            )
        }
        return try {
            val result = withTimeoutOrNull(timeoutMs) { decision.await() }
            if (result == null) {
                synchronized(lock) {
                    if (pendingDecision?.first == fp) {
                        pendingDecision = null
                        _pendingRequest.value = null
                        val current = _promptState.value
                        if (current?.challenge?.peerFingerprintSha256 == fp) {
                            _promptState.value = current.copy(outcome = PairingOutcome.EXPIRED)
                        }
                    }
                }
                false
            } else {
                result
            }
        } catch (e: CancellationException) {
            synchronized(lock) {
                if (pendingDecision?.first == fp) {
                    pendingDecision = null
                    _pendingRequest.value = null
                    if (_promptState.value?.challenge?.peerFingerprintSha256 == fp) {
                        _promptState.value = null
                    }
                }
            }
            throw e
        }
    }

    fun resolve(fingerprintSha256: String, approved: Boolean) {
        synchronized(lock) {
            if (pendingDecision?.first == fingerprintSha256) {
                pendingDecision?.second?.complete(approved)
                pendingDecision = null
                _pendingRequest.value = null
                if (_promptState.value?.challenge?.peerFingerprintSha256 == fingerprintSha256) {
                    _promptState.value = null
                }
            }
        }
    }

    /** 用户关闭已过期的配对提示弹窗。 */
    fun dismissExpired() {
        synchronized(lock) {
            if (_promptState.value?.outcome == PairingOutcome.EXPIRED) {
                _promptState.value = null
            }
        }
    }

    internal fun resetForTesting() {
        synchronized(lock) {
            pendingDecision?.second?.complete(false)
            pendingDecision = null
            _pendingRequest.value = null
            _promptState.value = null
            clockElapsedMsProvider = { SystemClock.elapsedRealtime() }
            timeoutMsOverride = null
        }
    }
}
