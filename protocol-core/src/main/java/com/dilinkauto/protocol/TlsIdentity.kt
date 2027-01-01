package com.dilinkauto.protocol

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.X509KeyManager

/**
 * 设备的双向 TLS 持久身份（ECDSA P-256 私钥 + 自签名 X.509 证书）。
 *
 * 私钥绝不进入日志或 `toString()`。
 */
data class TlsIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val fingerprintSha256: String = fingerprintOf(certificate),
) {
    override fun toString(): String =
        "TlsIdentity(fingerprint=${formatShortFingerprint(fingerprintSha256)})"

    companion object {
        private const val HEX_LEN = 64
        private const val SHORT_FP_CHARS = 16
        private const val GROUP_SIZE = 4
        private const val SAS_MODULO = 1_000_000
        private const val SAS_DOMAIN_PREFIX = "DiLinkAuto-TOFU-SAS-v1"
        private const val POSITIVE_INT_MASK = 0x7F
        private const val BYTE_MASK = 0xFF
        private const val SHIFT_24 = 24
        private const val SHIFT_16 = 16
        private const val SHIFT_8 = 8
        private const val DIGEST_BYTE_3 = 3
        private const val IDENTITY_ALIAS = "dilink-identity"

        /** 计算 X.509 证书 DER 编码的 SHA-256 小写十六进制指纹（64 字符）。 */
        fun fingerprintOf(cert: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            val sb = StringBuilder(HEX_LEN)
            for (b in digest) {
                sb.append(String.format(Locale.US, "%02x", b.toInt() and BYTE_MASK))
            }
            return sb.toString()
        }

        /** 校验 SHA-256 十六进制指纹格式并规范为小写；非法时返回 null。 */
        fun normalizeFingerprint(raw: String?): String? {
            if (raw == null) return null
            val trimmed = raw.trim().lowercase(Locale.US)
            val valid = trimmed.length == HEX_LEN && trimmed.all { it in '0'..'9' || it in 'a'..'f' }
            return if (valid) trimmed else null
        }

        /** 用于 UI 展示的简短指纹前缀（如 `AB12:CD34:EF56:7890`）。 */
        fun formatShortFingerprint(fingerprint: String): String {
            val upper = fingerprint.trim().uppercase(Locale.US).take(SHORT_FP_CHARS)
            return upper.chunked(GROUP_SIZE).joinToString(":")
        }

        /**
         * 从双方证书对称派生 6 位短认证码（SAS），供首次 TOFU 配对核验。
         *
         * 两个指纹先按字典序排序再哈希，保证手机端（服务端）与车机/桌面端（客户端）
         * 计算出完全一致的 6 位数字。
         */
        fun deriveSasCode(localCert: X509Certificate, peerCert: X509Certificate): String =
            deriveSasCode(fingerprintOf(localCert), fingerprintOf(peerCert))

        /** 从双方 SHA-256 指纹对称派生 6 位短认证码（SAS）。 */
        fun deriveSasCode(fingerprintA: String, fingerprintB: String): String {
            val a = requireNotNull(normalizeFingerprint(fingerprintA)) { "Invalid fingerprint A" }
            val b = requireNotNull(normalizeFingerprint(fingerprintB)) { "Invalid fingerprint B" }
            val first = if (a <= b) a else b
            val second = if (a <= b) b else a
            val input = "$SAS_DOMAIN_PREFIX|$first|$second".toByteArray(Charsets.UTF_8)
            val digest = MessageDigest.getInstance("SHA-256").digest(input)
            val value = ((digest[0].toInt() and POSITIVE_INT_MASK) shl SHIFT_24) or
                ((digest[1].toInt() and BYTE_MASK) shl SHIFT_16) or
                ((digest[2].toInt() and BYTE_MASK) shl SHIFT_8) or
                (digest[DIGEST_BYTE_3].toInt() and BYTE_MASK)
            return String.format(Locale.US, "%06d", value % SAS_MODULO)
        }

        /** 构造固定返回本身份的 [X509KeyManager]（兼容 AndroidKeyStore 与 PKCS12）。 */
        fun createKeyManager(identity: TlsIdentity): X509KeyManager = object : X509KeyManager {
            private val aliases = arrayOf(IDENTITY_ALIAS)
            private val chain = arrayOf(identity.certificate)

            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = aliases
            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String = IDENTITY_ALIAS

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = aliases
            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String = IDENTITY_ALIAS

            override fun getCertificateChain(alias: String?): Array<X509Certificate> = chain
            override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
        }
    }
}

/**
 * 基于应用私有目录 PKCS#12 文件的设备身份持久化存储（桌面端与 Android 回退路径共用）。
 *
 * 目录与密钥文件均施加 owner-only 权限（POSIX `0700`/`0600` + `File.setReadable/Writable`）。
 */
class FileTlsIdentityStore(
    private val directory: File,
    private val commonName: String,
    private val fileName: String = DEFAULT_FILE_NAME,
) {
    private val lock = Any()

    @Volatile
    private var cached: TlsIdentity? = null

    fun loadOrCreate(): TlsIdentity = cached ?: synchronized(lock) {
        cached ?: run {
            ensurePrivateDirectory(directory)
            val file = File(directory, fileName)
            val loaded = if (file.isFile) loadFromFile(file) else null
            (loaded ?: createAndPersist(file)).also { cached = it }
        }
    }

    private fun loadFromFile(file: File): TlsIdentity? = try {
        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        FileInputStream(file).use { ks.load(it, STORE_PASSWORD) }
        val key = ks.getKey(ALIAS, STORE_PASSWORD) as? PrivateKey
        val cert = ks.getCertificate(ALIAS) as? X509Certificate
        if (key != null && cert != null) {
            cert.checkValidity()
            TlsIdentity(key, cert)
        } else {
            null
        }
    } catch (e: IOException) {
        PlatformLog.w(TAG, "Failed to read TLS identity from private store, regenerating: ${e.javaClass.simpleName}")
        null
    } catch (e: GeneralSecurityException) {
        PlatformLog.w(TAG, "Invalid TLS identity in private store, regenerating: ${e.javaClass.simpleName}")
        null
    }

    private fun createAndPersist(file: File): TlsIdentity {
        val (pair, cert) = SelfSignedCertGenerator.generate(commonName)
        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        ks.load(null, STORE_PASSWORD)
        ks.setKeyEntry(ALIAS, pair.private, STORE_PASSWORD, arrayOf(cert))
        val tmp = File(directory, "$fileName.tmp")
        FileOutputStream(tmp).use { ks.store(it, STORE_PASSWORD) }
        enforceOwnerOnlyFile(tmp)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        enforceOwnerOnlyFile(file)
        return TlsIdentity(pair.private, cert)
    }

    companion object {
        private const val TAG = "FileTlsIdentityStore"
        private const val DEFAULT_FILE_NAME = "identity.p12"
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val ALIAS = "dilink-identity"
        private val STORE_PASSWORD = CharArray(0)

        internal fun ensurePrivateDirectory(dir: File) {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            dir.setReadable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(false, false)
            dir.setWritable(true, true)
            dir.setExecutable(false, false)
            dir.setExecutable(true, true)
            runCatching {
                Files.setPosixFilePermissions(
                    dir.toPath(),
                    setOf(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                    ),
                )
            }
        }

        internal fun enforceOwnerOnlyFile(file: File) {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
            runCatching {
                Files.setPosixFilePermissions(
                    file.toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            }
        }
    }
}
