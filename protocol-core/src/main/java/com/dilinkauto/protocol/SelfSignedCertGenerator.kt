package com.dilinkauto.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 纯 Kotlin/JDK 实现的 X.509 v3 自签名 ECDSA P-256 证书生成器（无外部依赖，兼容 JVM 17 与 Android API 28+）。
 *
 * 证书携带 `serverAuth` 与 `clientAuth` 扩展密钥用法，以便同一设备身份在双向 TLS（mTLS）
 * 握手里同时充当服务端与客户端；起始时间前移 1 天以容忍车机冷启动时钟偏移。
 */
object SelfSignedCertGenerator {
    private const val EC_CURVE_NAME = "secp256r1"
    private const val SIG_ALG_NAME = "SHA256withECDSA"
    private const val SERIAL_BITS = 120
    private const val CLOCK_SKEW_MS = 24L * 60L * 60L * 1000L
    private const val VALIDITY_YEARS_MS = 20L * 365L * 24L * 60L * 60L * 1000L
    private const val MAX_CN_LENGTH = 64

    // ASN.1 DER 标签常量
    private const val TAG_BOOLEAN = 0x01
    private const val TAG_INTEGER = 0x02
    private const val TAG_BIT_STRING = 0x03
    private const val TAG_OCTET_STRING = 0x04
    private const val TAG_OID = 0x06
    private const val TAG_UTF8_STRING = 0x0C
    private const val TAG_UTC_TIME = 0x17
    private const val TAG_GENERALIZED_TIME = 0x18
    private const val TAG_SEQUENCE = 0x30
    private const val TAG_SET = 0x31
    private const val TAG_CONTEXT_0 = 0xA0
    private const val TAG_CONTEXT_3 = 0xA3
    private const val UTC_TIME_MAX_YEAR = 2049
    private const val LONG_LEN_MASK = 0x80
    private const val SHORT_LEN_MAX = 0x7F
    private const val TWO_BYTE_LEN_MAX = 0xFFFF
    private const val FOUR_BYTE_LEN_COUNT = 4
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val X509_V3_VERSION = 2
    private const val KEY_USAGE_DIGITAL_SIGNATURE = 0x80
    private const val KEY_USAGE_UNUSED_BITS = 7

    // OID 字节编码（DER 内容，不含 tag 与 length）
    @Suppress("MagicNumber")
    private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)

    @Suppress("MagicNumber")
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)

    @Suppress("MagicNumber")
    private val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13)

    @Suppress("MagicNumber")
    private val OID_KEY_USAGE = byteArrayOf(0x55, 0x1D, 0x0F)

    @Suppress("MagicNumber")
    private val OID_EXT_KEY_USAGE = byteArrayOf(0x55, 0x1D, 0x25)

    @Suppress("MagicNumber")
    private val OID_EKU_SERVER_AUTH = byteArrayOf(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01)

    @Suppress("MagicNumber")
    private val OID_EKU_CLIENT_AUTH = byteArrayOf(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x02)

    private val UTC_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)

    private val GENERALIZED_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)

    private val secureRandom = SecureRandom()

    /** 生成新的 ECDSA P-256 密钥对及其自签名 X.509 v3 证书。 */
    fun generate(commonName: String, nowMs: Long = System.currentTimeMillis()): Pair<KeyPair, X509Certificate> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec(EC_CURVE_NAME), secureRandom)
        val keyPair = kpg.generateKeyPair()
        val cert = generateForKeyPair(keyPair, commonName, nowMs)
        return keyPair to cert
    }

    /** 使用给定 ECDSA P-256 密钥对签发自签名 X.509 v3 证书。 */
    fun generateForKeyPair(
        keyPair: KeyPair,
        commonName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): X509Certificate {
        val safeCn = commonName.trim().ifEmpty { "DiLinkAuto" }.take(MAX_CN_LENGTH)
        val serial = BigInteger(SERIAL_BITS, secureRandom).add(BigInteger.ONE)
        val notBefore = Instant.ofEpochMilli(nowMs - CLOCK_SKEW_MS)
        val notAfter = Instant.ofEpochMilli(nowMs + VALIDITY_YEARS_MS)

        val sigAlgSeq = derSeq(derTlv(TAG_OID, OID_ECDSA_SHA256))
        val dn = buildCommonNameDn(safeCn)
        val validity = derSeq(encodeTime(notBefore), encodeTime(notAfter))
        val extensions = derTlv(TAG_CONTEXT_3, derSeq(buildExtensions()))

        val tbs = derSeq(
            derTlv(TAG_CONTEXT_0, derTlv(TAG_INTEGER, byteArrayOf(X509_V3_VERSION.toByte()))),
            derTlv(TAG_INTEGER, serial.toByteArray()),
            sigAlgSeq,
            dn,
            validity,
            dn,
            keyPair.public.encoded,
            extensions,
        )

        val signer = Signature.getInstance(SIG_ALG_NAME)
        signer.initSign(keyPair.private, secureRandom)
        signer.update(tbs)
        val sigBytes = signer.sign()
        val certDer = derSeq(tbs, sigAlgSeq, derBitString(sigBytes))

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun buildCommonNameDn(cn: String): ByteArray {
        val cnAttr = derSeq(
            derTlv(TAG_OID, OID_COMMON_NAME),
            derTlv(TAG_UTF8_STRING, cn.toByteArray(Charsets.UTF_8)),
        )
        return derSeq(derTlv(TAG_SET, cnAttr))
    }

    private fun buildExtensions(): ByteArray {
        val basicConstraints = derSeq(
            derTlv(TAG_OID, OID_BASIC_CONSTRAINTS),
            derTlv(TAG_BOOLEAN, byteArrayOf(BYTE_MASK.toByte())),
            derTlv(TAG_OCTET_STRING, derSeq()),
        )
        val keyUsageBits = derTlv(
            TAG_BIT_STRING,
            byteArrayOf(KEY_USAGE_UNUSED_BITS.toByte(), KEY_USAGE_DIGITAL_SIGNATURE.toByte()),
        )
        val keyUsage = derSeq(
            derTlv(TAG_OID, OID_KEY_USAGE),
            derTlv(TAG_BOOLEAN, byteArrayOf(BYTE_MASK.toByte())),
            derTlv(TAG_OCTET_STRING, keyUsageBits),
        )
        val ekuValue = derSeq(
            derTlv(TAG_OID, OID_EKU_SERVER_AUTH),
            derTlv(TAG_OID, OID_EKU_CLIENT_AUTH),
        )
        val extKeyUsage = derSeq(
            derTlv(TAG_OID, OID_EXT_KEY_USAGE),
            derTlv(TAG_OCTET_STRING, ekuValue),
        )
        return concat(basicConstraints, keyUsage, extKeyUsage)
    }

    private fun encodeTime(instant: Instant): ByteArray {
        val useUtc = instant.atOffset(ZoneOffset.UTC).year <= UTC_TIME_MAX_YEAR
        val formatter = if (useUtc) UTC_TIME_FORMATTER else GENERALIZED_TIME_FORMATTER
        val tag = if (useUtc) TAG_UTC_TIME else TAG_GENERALIZED_TIME
        return derTlv(tag, formatter.format(instant).toByteArray(Charsets.US_ASCII))
    }

    private fun derBitString(bytes: ByteArray): ByteArray {
        val body = ByteArray(bytes.size + 1)
        body[0] = 0
        System.arraycopy(bytes, 0, body, 1, bytes.size)
        return derTlv(TAG_BIT_STRING, body)
    }

    private fun derSeq(vararg parts: ByteArray): ByteArray = derTlv(TAG_SEQUENCE, concat(*parts))

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    private fun derTlv(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = value.size
        when {
            len <= SHORT_LEN_MAX -> out.write(len)
            len <= BYTE_MASK -> {
                out.write(LONG_LEN_MASK or 1)
                out.write(len)
            }
            len <= TWO_BYTE_LEN_MAX -> {
                out.write(LONG_LEN_MASK or 2)
                out.write((len shr SHIFT_8) and BYTE_MASK)
                out.write(len and BYTE_MASK)
            }
            else -> {
                out.write(LONG_LEN_MASK or FOUR_BYTE_LEN_COUNT)
                out.write((len shr SHIFT_24) and BYTE_MASK)
                out.write((len shr SHIFT_16) and BYTE_MASK)
                out.write((len shr SHIFT_8) and BYTE_MASK)
                out.write(len and BYTE_MASK)
            }
        }
        out.write(value)
        return out.toByteArray()
    }
}
