package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.TimeZone

/**
 * [SelfSignedCertGenerator] 在 2049/2050 年 UTC 边界与非 UTC 默认时区下的 ASN.1 时间编码单测。
 */
class SelfSignedCertGeneratorTest {

    private data class DerElement(
        val tag: Int,
        val value: ByteArray,
        val nextOffset: Int,
    )

    private fun readDerElement(bytes: ByteArray, offset: Int): DerElement {
        val tag = bytes[offset].toInt() and BYTE_MASK
        val firstLen = bytes[offset + 1].toInt() and BYTE_MASK
        val valueStart: Int
        val length: Int
        if (firstLen and LONG_LEN_MASK == 0) {
            length = firstLen
            valueStart = offset + 2
        } else {
            val numBytes = firstLen and SHORT_LEN_MAX
            var acc = 0
            for (i in 0 until numBytes) {
                acc = (acc shl SHIFT_8) or (bytes[offset + 2 + i].toInt() and BYTE_MASK)
            }
            length = acc
            valueStart = offset + 2 + numBytes
        }
        val value = bytes.copyOfRange(valueStart, valueStart + length)
        return DerElement(tag = tag, value = value, nextOffset = valueStart + length)
    }

    /** 从 X.509 TBSCertificate DER 中提取 Validity（notBefore、notAfter）两个原始 TLV 元素。 */
    private fun extractValidityTimes(cert: X509Certificate): Pair<DerElement, DerElement> {
        val tbsOuter = readDerElement(cert.tbsCertificate, 0)
        assertEquals("TBSCertificate 必须为 SEQUENCE", TAG_SEQUENCE, tbsOuter.tag)
        val body = tbsOuter.value
        var cursor = 0
        // 依次跳过 version([0])、serialNumber(INTEGER)、signature(SEQUENCE)、issuer(SEQUENCE)
        repeat(TBS_FIELDS_BEFORE_VALIDITY) {
            cursor = readDerElement(body, cursor).nextOffset
        }
        val validitySeq = readDerElement(body, cursor)
        assertEquals("Validity 必须为 SEQUENCE", TAG_SEQUENCE, validitySeq.tag)
        val notBefore = readDerElement(validitySeq.value, 0)
        val notAfter = readDerElement(validitySeq.value, notBefore.nextOffset)
        return notBefore to notAfter
    }

    private fun withDefaultTimeZone(zoneId: String, block: () -> Unit) {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
        try {
            block()
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun `utc 2049 uses UTCTime even when jvm default timezone is already in 2050`() {
        // UTC 为 2049-12-31T23:30:00Z；在 GMT+8 下本地时间为 2050-01-01T07:30:00+08:00
        val expectedNotBefore = Instant.parse("2049-12-31T23:30:00Z")
        val nowMs = expectedNotBefore.toEpochMilli() + ONE_DAY_MS

        withDefaultTimeZone("GMT+8") {
            val (keyPair, cert) = SelfSignedCertGenerator.generate("Boundary-2049", nowMs)
            cert.verify(keyPair.public)

            val (notBeforeEl, notAfterEl) = extractValidityTimes(cert)
            assertEquals("UTC 2049 必须编码为 UTCTime", TAG_UTC_TIME, notBeforeEl.tag)
            assertEquals("491231233000Z", String(notBeforeEl.value, Charsets.US_ASCII))
            assertEquals(expectedNotBefore, cert.notBefore.toInstant())

            assertEquals("20 年后（2069）必须编码为 GeneralizedTime", TAG_GENERALIZED_TIME, notAfterEl.tag)
            assertEquals(
                Instant.ofEpochMilli(nowMs + TWENTY_YEARS_MS),
                cert.notAfter.toInstant(),
            )
        }
    }

    @Test
    fun `utc 2050 uses GeneralizedTime even when jvm default timezone is still in 2049`() {
        // UTC 为 2050-01-01T00:30:00Z；在 GMT-8 下本地时间为 2049-12-31T16:30:00-08:00
        val expectedNotBefore = Instant.parse("2050-01-01T00:30:00Z")
        val nowMs = expectedNotBefore.toEpochMilli() + ONE_DAY_MS

        withDefaultTimeZone("GMT-8") {
            val (keyPair, cert) = SelfSignedCertGenerator.generate("Boundary-2050", nowMs)
            cert.verify(keyPair.public)

            val (notBeforeEl, notAfterEl) = extractValidityTimes(cert)
            assertEquals("UTC 2050 必须编码为 GeneralizedTime", TAG_GENERALIZED_TIME, notBeforeEl.tag)
            assertEquals("20500101003000Z", String(notBeforeEl.value, Charsets.US_ASCII))
            assertEquals(expectedNotBefore, cert.notBefore.toInstant())

            assertEquals("20 年后（2070）必须编码为 GeneralizedTime", TAG_GENERALIZED_TIME, notAfterEl.tag)
            assertEquals(
                Instant.ofEpochMilli(nowMs + TWENTY_YEARS_MS),
                cert.notAfter.toInstant(),
            )
        }
    }

    @Test
    fun `notAfter crossing 2049 to 2050 boundary respects UTC under positive and negative offsets`() {
        val endOf2049 = Instant.parse("2049-12-31T23:59:59Z")
        val startOf2050 = Instant.parse("2050-01-01T00:00:00Z")

        withDefaultTimeZone("GMT+12") {
            val (keyPair, cert) = SelfSignedCertGenerator.generate(
                "NotAfter-2049",
                endOf2049.toEpochMilli() - TWENTY_YEARS_MS,
            )
            cert.verify(keyPair.public)
            val (notBeforeEl, notAfterEl) = extractValidityTimes(cert)
            assertEquals(TAG_UTC_TIME, notBeforeEl.tag)
            assertEquals("notAfter 在 UTC 2049 必须编码为 UTCTime", TAG_UTC_TIME, notAfterEl.tag)
            assertEquals("491231235959Z", String(notAfterEl.value, Charsets.US_ASCII))
            assertEquals(endOf2049, cert.notAfter.toInstant())
        }

        withDefaultTimeZone("GMT-12") {
            val (keyPair, cert) = SelfSignedCertGenerator.generate(
                "NotAfter-2050",
                startOf2050.toEpochMilli() - TWENTY_YEARS_MS,
            )
            cert.verify(keyPair.public)
            val (notBeforeEl, notAfterEl) = extractValidityTimes(cert)
            assertEquals(TAG_UTC_TIME, notBeforeEl.tag)
            assertEquals("notAfter 在 UTC 2050 必须编码为 GeneralizedTime", TAG_GENERALIZED_TIME, notAfterEl.tag)
            assertEquals("20500101000000Z", String(notAfterEl.value, Charsets.US_ASCII))
            assertEquals(startOf2050, cert.notAfter.toInstant())
        }
    }

    companion object {
        private const val TAG_UTC_TIME = 0x17
        private const val TAG_GENERALIZED_TIME = 0x18
        private const val TAG_SEQUENCE = 0x30
        private const val LONG_LEN_MASK = 0x80
        private const val SHORT_LEN_MAX = 0x7F
        private const val BYTE_MASK = 0xFF
        private const val SHIFT_8 = 8
        private const val TBS_FIELDS_BEFORE_VALIDITY = 4
        private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        private const val TWENTY_YEARS_MS = 20L * 365L * 24L * 60L * 60L * 1000L
    }
}
