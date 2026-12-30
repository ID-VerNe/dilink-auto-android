package com.dilinkauto.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 导航转向动作枚举（用于 [DataMsg.NAVIGATION_STATE] 载荷）。
 *
 * 线编码固定为 1 字节无符号码值，未知码值解码时安全回落为 [UNKNOWN]。
 */
@Suppress("MagicNumber")
enum class NavigationManeuver(val code: Byte) {
    UNKNOWN(0),
    STRAIGHT(1),
    TURN_LEFT(2),
    TURN_RIGHT(3),
    SLIGHT_LEFT(4),
    SLIGHT_RIGHT(5),
    SHARP_LEFT(6),
    SHARP_RIGHT(7),
    UTURN(8),
    ROUNDABOUT(9),
    ARRIVE(10),
    MERGE(11),
    EXIT(12),
    KEEP_LEFT(13),
    KEEP_RIGHT(14),
    ;

    companion object {
        fun fromCode(code: Byte): NavigationManeuver =
            entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/**
 * Phone → Car 实时导航引导状态（[DataMsg.NAVIGATION_STATE]，opcode `0x20`）。
 *
 * 二进制布局（大端序）：
 * - `flags`: 1 字节（bit 0 = [isActive]）
 * - `maneuver`: 1 字节（见 [NavigationManeuver.code]）
 * - `timestampMs`: 8 字节（Unix 毫秒时间戳）
 * - `distanceText`: 2 字节长度前缀 + UTF-8（上限 [MAX_TEXT_BYTES]）
 * - `roadName`: 2 字节长度前缀 + UTF-8（上限 [MAX_TEXT_BYTES]）
 * - `etaText`: 2 字节长度前缀 + UTF-8（上限 [MAX_TEXT_BYTES]）
 * - `sourcePackage`: 2 字节长度前缀 + UTF-8（上限 [MAX_TEXT_BYTES]，非空时须为合法包名）
 */
data class NavigationState(
    val isActive: Boolean,
    val maneuver: NavigationManeuver = NavigationManeuver.UNKNOWN,
    val distanceText: String = "",
    val roadName: String = "",
    val etaText: String = "",
    val sourcePackage: String = "",
    val timestampMs: Long = 0L,
) {
    fun encode(): ByteArray {
        val distanceBytes = distanceText.toByteArray(Charsets.UTF_8)
        val roadBytes = roadName.toByteArray(Charsets.UTF_8)
        val etaBytes = etaText.toByteArray(Charsets.UTF_8)
        val pkgBytes = sourcePackage.toByteArray(Charsets.UTF_8)
        validateEncodedLength("distanceText", distanceBytes.size)
        validateEncodedLength("roadName", roadBytes.size)
        validateEncodedLength("etaText", etaBytes.size)
        validateEncodedLength("sourcePackage", pkgBytes.size)

        val totalSize = HEADER_BYTES +
            LENGTH_PREFIX_BYTES * STRING_FIELD_COUNT +
            distanceBytes.size + roadBytes.size + etaBytes.size + pkgBytes.size

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.put(if (isActive) FLAG_ACTIVE else 0)
        buf.put(maneuver.code)
        buf.putLong(timestampMs)
        buf.putShortPrefixed(distanceBytes)
        buf.putShortPrefixed(roadBytes)
        buf.putShortPrefixed(etaBytes)
        buf.putShortPrefixed(pkgBytes)
        return buf.array()
    }

    companion object {
        private const val FLAG_ACTIVE: Byte = 0x01
        private const val HEADER_BYTES = 1 + 1 + 8
        private const val LENGTH_PREFIX_BYTES = 2
        private const val STRING_FIELD_COUNT = 4
        private const val UNSIGNED_SHORT_MASK = 0xFFFF
        const val MAX_TEXT_BYTES = 256
        const val MAX_PAYLOAD_BYTES = HEADER_BYTES + (LENGTH_PREFIX_BYTES + MAX_TEXT_BYTES) * STRING_FIELD_COUNT

        fun inactive(sourcePackage: String = "", timestampMs: Long = 0L): NavigationState =
            NavigationState(
                isActive = false,
                maneuver = NavigationManeuver.UNKNOWN,
                sourcePackage = sourcePackage,
                timestampMs = timestampMs,
            )

        @Suppress("ThrowsCount")
        fun decode(data: ByteArray): NavigationState {
            if (data.size < HEADER_BYTES) {
                throw ProtocolDecodeException(
                    "NavigationState truncated: need at least $HEADER_BYTES bytes, got ${data.size}",
                )
            }
            if (data.size > MAX_PAYLOAD_BYTES) {
                throw ProtocolDecodeException(
                    "NavigationState too large: ${data.size} bytes (max $MAX_PAYLOAD_BYTES)",
                )
            }
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            val flags = buf.get().toInt()
            val maneuver = NavigationManeuver.fromCode(buf.get())
            val timestampMs = buf.getLong()
            val distanceText = buf.readBoundedString("distanceText")
            val roadName = buf.readBoundedString("roadName")
            val etaText = buf.readBoundedString("etaText")
            val rawPackage = buf.readBoundedString("sourcePackage")
            val sourcePackage = if (rawPackage.isEmpty()) {
                ""
            } else {
                try {
                    requirePackageName(rawPackage)
                } catch (e: IllegalArgumentException) {
                    throw ProtocolDecodeException("Invalid navigation sourcePackage: ${e.message}").apply {
                        initCause(e)
                    }
                }
            }
            return NavigationState(
                isActive = (flags and FLAG_ACTIVE.toInt()) != 0,
                maneuver = maneuver,
                distanceText = distanceText,
                roadName = roadName,
                etaText = etaText,
                sourcePackage = sourcePackage,
                timestampMs = timestampMs,
            )
        }

        private fun validateEncodedLength(field: String, byteLen: Int) {
            require(byteLen <= MAX_TEXT_BYTES) {
                "NavigationState.$field exceeds $MAX_TEXT_BYTES UTF-8 bytes ($byteLen)"
            }
        }

        private fun ByteBuffer.putShortPrefixed(bytes: ByteArray) {
            putShort(bytes.size.toShort())
            put(bytes)
        }

        @Suppress("ThrowsCount")
        private fun ByteBuffer.readBoundedString(field: String): String {
            if (remaining() < LENGTH_PREFIX_BYTES) {
                throw ProtocolDecodeException("NavigationState truncated before $field length")
            }
            val len = getShort().toInt() and UNSIGNED_SHORT_MASK
            if (len > MAX_TEXT_BYTES) {
                throw ProtocolDecodeException("NavigationState.$field length $len exceeds max $MAX_TEXT_BYTES")
            }
            if (remaining() < len) {
                throw ProtocolDecodeException(
                    "NavigationState.$field truncated: need $len bytes, have ${remaining()}",
                )
            }
            val bytes = ByteArray(len)
            get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}
