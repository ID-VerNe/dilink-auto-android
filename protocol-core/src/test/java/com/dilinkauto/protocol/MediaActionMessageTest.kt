package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaActionMessageTest {

    @Test
    fun `non-seek actions encode as single byte and round-trip`() {
        for (action in listOf(MediaAction.PLAY, MediaAction.PAUSE, MediaAction.NEXT, MediaAction.PREVIOUS)) {
            val msg = MediaActionMessage(action)
            val encoded = msg.encode()
            assertEquals(1, encoded.size)
            assertEquals(action.id, encoded[0])

            val decoded = MediaActionMessage.decode(encoded)
            assertEquals(action, decoded.action)
            assertNull(decoded.positionMs)
        }
    }

    @Test
    fun `seek encodes action byte plus 8-byte big-endian positionMs and round-trips`() {
        val targets = listOf(0L, 1_500L, 123_456L, 3_661_789L, Long.MAX_VALUE)
        for (pos in targets) {
            val msg = MediaActionMessage(MediaAction.SEEK, pos)
            val encoded = msg.encode()
            assertEquals(9, encoded.size)

            val expected = ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN)
                .put(MediaAction.SEEK.id)
                .putLong(pos)
                .array()
            assertArrayEquals(expected, encoded)

            val decoded = MediaActionMessage.decode(encoded)
            assertEquals(MediaAction.SEEK, decoded.action)
            assertEquals(pos, decoded.positionMs)
        }
    }

    @Test
    fun `decode rejects empty, unknown, truncated, oversized, and negative seek payloads`() {
        // Empty payload
        expectDecodeFailure(ByteArray(0))

        // Unknown action id
        expectDecodeFailure(byteArrayOf(99))

        // SEEK missing timestamp (1 byte only)
        expectDecodeFailure(byteArrayOf(MediaAction.SEEK.id))

        // SEEK truncated timestamp (5 bytes total)
        expectDecodeFailure(byteArrayOf(MediaAction.SEEK.id, 0, 0, 0, 1))

        // SEEK oversized payload (10 bytes total)
        expectDecodeFailure(ByteArray(10).also { it[0] = MediaAction.SEEK.id })

        // SEEK negative positionMs
        val negSeek = ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN)
            .put(MediaAction.SEEK.id)
            .putLong(-1L)
            .array()
        expectDecodeFailure(negSeek)

        // Non-SEEK with trailing bytes
        expectDecodeFailure(byteArrayOf(MediaAction.PLAY.id, 0))
    }

    @Test
    fun `constructor validates seek positionMs invariants`() {
        try {
            MediaActionMessage(MediaAction.SEEK, null)
            fail("SEEK without positionMs must throw")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            MediaActionMessage(MediaAction.SEEK, -10L)
            fail("SEEK with negative positionMs must throw")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            MediaActionMessage(MediaAction.PAUSE, 1000L)
            fail("Non-SEEK with positionMs must throw")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun expectDecodeFailure(payload: ByteArray) {
        try {
            MediaActionMessage.decode(payload)
            fail("Expected ProtocolDecodeException for payload of size ${payload.size}")
        } catch (_: ProtocolDecodeException) {
            // expected
        }
    }
}
