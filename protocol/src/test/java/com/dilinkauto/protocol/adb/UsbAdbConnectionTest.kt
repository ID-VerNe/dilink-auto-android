package com.dilinkauto.protocol.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [UsbAdbConnection] 的 JVM 单元测试：通过包内可见钩子 `sendRaw` / `handleMessage`
 * 在无 USB 硬件环境下驱动 `A_OPEN` / `A_OKAY` / `A_WRTE` / `A_CLSE` 状态机，
 * 验证流关闭唤醒哨兵、残余输出排空以及超时上界行为。
 */
class UsbAdbConnectionTest {
    private data class ScriptedResponse(
        val outputChunks: List<String> = emptyList(),
        val delayBeforeCloseMs: Long = 20L,
        val sendClose: Boolean = true,
        val delayBeforeOutputMs: Long = 0L,
        val sendOpenOkay: Boolean = true,
        val rejectOpenWithClose: Boolean = false,
    )

    private class FakeUsbAdbConnection(
        private val onOpen: (localId: Int, destination: String) -> ScriptedResponse,
    ) : UsbAdbConnection(null) {
        private val executor = Executors.newSingleThreadExecutor()
        private val nextRemoteId = AtomicInteger(100)
        private val remoteToLocal = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        private val localToRemote = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        private val streamResponses = java.util.concurrent.ConcurrentHashMap<Int, ScriptedResponse>()
        private val receivedStdin = java.util.concurrent.ConcurrentHashMap<Int, java.io.ByteArrayOutputStream>()

        fun stdinFor(localId: Int): ByteArray = receivedStdin[localId]?.toByteArray() ?: ByteArray(0)

        fun shutdown() {
            executor.shutdownNow()
        }

        override fun sendRaw(data: ByteArray) {
            val header = AdbProtocol.parseHeader(data) ?: return
            val command = header[0]
            val arg0 = header[1]
            val arg1 = header[2]
            val dataLen = header[3]
            val payload =
                if (dataLen > 0) {
                    data.copyOfRange(AdbProtocol.HEADER_SIZE, AdbProtocol.HEADER_SIZE + dataLen)
                } else {
                    ByteArray(0)
                }

            when (command) {
                AdbProtocol.A_OPEN -> {
                    val localId = arg0
                    val remoteId = nextRemoteId.getAndIncrement()
                    val dest = String(payload, StandardCharsets.UTF_8).trimEnd('\u0000')
                    val response = onOpen(localId, dest)
                    localToRemote[localId] = remoteId
                    remoteToLocal[remoteId] = localId
                    streamResponses[localId] = response

                    // 根据脚本决定建流行为：正常回 A_OKAY、直接 A_CLSE 拒流，或静默超时
                    executor.execute {
                        when {
                            response.rejectOpenWithClose ->
                                handleMessage(AdbProtocol.A_CLSE, remoteId, localId, null)
                            response.sendOpenOkay -> {
                                handleMessage(AdbProtocol.A_OKAY, remoteId, localId, null)
                                if (!dest.contains("stdin-mode")) {
                                    deliverOutputAndClose(remoteId, localId, response)
                                }
                            }
                        }
                    }
                }
                AdbProtocol.A_WRTE -> {
                    val localId = arg0
                    val remoteId = arg1
                    receivedStdin.computeIfAbsent(localId) { java.io.ByteArrayOutputStream() }.write(payload)
                    val response = streamResponses[localId]
                    executor.execute {
                        // 回 A_OKAY 放行 stdin 流控
                        handleMessage(AdbProtocol.A_OKAY, remoteId, localId, null)
                        if (response != null) {
                            deliverOutputAndClose(remoteId, localId, response)
                        }
                    }
                }
            }
        }

        private fun deliverOutputAndClose(
            remoteId: Int,
            localId: Int,
            response: ScriptedResponse,
        ) {
            if (response.delayBeforeOutputMs > 0) {
                Thread.sleep(response.delayBeforeOutputMs)
            }
            for (chunk in response.outputChunks) {
                handleMessage(
                    AdbProtocol.A_WRTE,
                    remoteId,
                    localId,
                    chunk.toByteArray(StandardCharsets.UTF_8),
                )
            }
            if (response.delayBeforeCloseMs > 0) {
                Thread.sleep(response.delayBeforeCloseMs)
            }
            if (response.sendClose) {
                handleMessage(AdbProtocol.A_CLSE, remoteId, localId, null)
            }
        }
    }

    @Test
    fun `shell wakes promptly on A_CLSE without preceding A_WRTE`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(outputChunks = emptyList(), delayBeforeCloseMs = 20L)
            }
        try {
            val startNs = System.nanoTime()
            val output = conn.shell("true")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertEquals("", output)
            assertTrue(
                "silent shell() should wake promptly on A_CLSE (<500ms), actual=${elapsedMs}ms",
                elapsedMs < 500L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `shell wakes promptly on A_CLSE after A_WRTE and preserves output`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(
                    outputChunks = listOf("GONE\n"),
                    delayBeforeCloseMs = 20L,
                )
            }
        try {
            val startNs = System.nanoTime()
            val output = conn.shell("probe")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertEquals("GONE\n", output)
            assertTrue(
                "shell() with A_WRTE + delayed A_CLSE should finish <500ms, actual=${elapsedMs}ms",
                elapsedMs < 500L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `shell drains all buffered A_WRTE chunks arriving before back-to-back A_CLSE`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(
                    outputChunks = listOf("part1-", "part2-", "part3"),
                    delayBeforeCloseMs = 0L,
                )
            }
        try {
            val startNs = System.nanoTime()
            val output = conn.shell("multi-chunk")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertEquals("part1-part2-part3", output)
            assertTrue(
                "back-to-back A_WRTE + A_CLSE should finish <500ms, actual=${elapsedMs}ms",
                elapsedMs < 500L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `shellWithInput wakes promptly on A_CLSE with and without output`() {
        val conn =
            FakeUsbAdbConnection { _, dest ->
                if (dest.contains("silent")) {
                    ScriptedResponse(outputChunks = emptyList(), delayBeforeCloseMs = 20L)
                } else {
                    ScriptedResponse(outputChunks = listOf("STAGE_OK\n"), delayBeforeCloseMs = 20L)
                }
            }
        try {
            val payload = "jar-bytes".toByteArray(StandardCharsets.UTF_8)

            val start1 = System.nanoTime()
            val out1 = conn.shellWithInput("stdin-mode stage", payload)
            val elapsed1 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start1)
            assertEquals("STAGE_OK\n", out1)
            assertTrue(
                "shellWithInput() with output should finish <500ms, actual=${elapsed1}ms",
                elapsed1 < 500L,
            )

            val start2 = System.nanoTime()
            val out2 = conn.shellWithInput("stdin-mode silent", payload)
            val elapsed2 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start2)
            assertEquals("", out2)
            assertTrue(
                "shellWithInput() silent should finish <500ms, actual=${elapsed2}ms",
                elapsed2 < 500L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `six command deploy sequence completes under 500ms`() {
        val conn =
            FakeUsbAdbConnection { _, dest ->
                when {
                    dest.contains("stdin-mode") ->
                        ScriptedResponse(outputChunks = listOf("STAGED\n"), delayBeforeCloseMs = 20L)
                    dest.contains("probe") ->
                        ScriptedResponse(outputChunks = listOf("GONE\n"), delayBeforeCloseMs = 20L)
                    else ->
                        ScriptedResponse(outputChunks = listOf("OK\n"), delayBeforeCloseMs = 20L)
                }
            }
        try {
            val startNs = System.nanoTime()
            assertEquals("OK\n", conn.shell("verify-1"))
            assertEquals("STAGED\n", conn.shellWithInput("stdin-mode stage", "data".toByteArray()))
            assertEquals("OK\n", conn.shell("verify-2"))
            assertEquals("OK\n", conn.shell("graceful-stop"))
            assertEquals("GONE\n", conn.shell("probe-1"))
            assertEquals("GONE\n", conn.shell("probe-2"))
            val totalMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertTrue(
                "6-command deploy sequence should complete <500ms, actual=${totalMs}ms",
                totalMs < 500L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `shellWithInput respects short timeout without blocking full 5s poll slice`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(outputChunks = emptyList(), delayBeforeCloseMs = 0L, sendClose = false)
            }
        try {
            val startNs = System.nanoTime()
            val out = conn.shellWithInput("stdin-mode hang", "data".toByteArray(), 150L)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertNull(out)
            assertTrue(
                "shellWithInput(timeoutMs=150) should return null well before 5s, actual=${elapsedMs}ms",
                elapsedMs < 1_000L,
            )
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `awaitConnected wakes within 20ms of A_CNXN without 100ms polling delay`() {
        val conn = FakeUsbAdbConnection { _, _ -> ScriptedResponse() }
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            var deliveredAtNs = 0L
            scheduler.schedule(
                {
                    deliveredAtNs = System.nanoTime()
                    conn.handleMessage(
                        AdbProtocol.A_CNXN,
                        0x01000000,
                        AdbProtocol.MAX_PAYLOAD,
                        "device::".toByteArray(),
                    )
                },
                30L,
                TimeUnit.MILLISECONDS,
            )
            val ok = conn.awaitConnected(5_000L)
            val wakeupMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - deliveredAtNs)

            assertTrue("收到 A_CNXN 后 awaitConnected 应返回 true", ok)
            assertTrue(
                "收到 A_CNXN 后应在 20ms 内唤醒（无 100ms 轮询延迟），实际=${wakeupMs}ms",
                wakeupMs < 20L,
            )
        } finally {
            scheduler.shutdownNow()
            conn.shutdown()
        }
    }

    @Test
    fun `awaitConnected returns false immediately when close runs before A_CNXN`() {
        val conn = FakeUsbAdbConnection { _, _ -> ScriptedResponse() }
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            var closedAtNs = 0L
            scheduler.schedule(
                {
                    closedAtNs = System.nanoTime()
                    conn.close()
                },
                30L,
                TimeUnit.MILLISECONDS,
            )
            val ok = conn.awaitConnected(30_000L)
            val wakeupMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closedAtNs)

            assertTrue("close() 早于 A_CNXN 时应返回 false", !ok)
            assertTrue(
                "close() 后应立即解除等待 (<50ms)，实际=${wakeupMs}ms",
                wakeupMs < 50L,
            )
        } finally {
            scheduler.shutdownNow()
            conn.shutdown()
        }
    }

    @Test
    fun `awaitConnected returns false when timeout expires without A_CNXN`() {
        val conn = FakeUsbAdbConnection { _, _ -> ScriptedResponse() }
        try {
            val startNs = System.nanoTime()
            val ok = conn.awaitConnected(60L)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertTrue("未收到 A_CNXN 时应超时返回 false", !ok)
            assertTrue("应遵守给定超时而非 30s 挂死，实际=${elapsedMs}ms", elapsedMs < 500L)
        } finally {
            conn.shutdown()
        }
    }

    private fun assertAllStreamMapsEmpty(conn: UsbAdbConnection) {
        val mapFields =
            listOf(
                "streamData",
                "streamPeerIds",
                "streamClosed",
                "pendingOpens",
                "streamOkays",
            )
        for (name in mapFields) {
            val field = UsbAdbConnection::class.java.getDeclaredField(name)
            field.isAccessible = true
            val map = field.get(conn) as java.util.Map<*, *>
            assertEquals("建流失败后 $name 必须清空，避免内存泄漏", 0, map.size())
        }
    }

    @Test
    fun `open rejection cleans up all five stream maps including streamOkays`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(sendOpenOkay = false, rejectOpenWithClose = true)
            }
        try {
            assertNull(conn.shell("reject-shell"))
            assertAllStreamMapsEmpty(conn)

            assertNull(conn.shellWithInput("stdin-mode reject", "payload".toByteArray()))
            assertAllStreamMapsEmpty(conn)

            assertEquals(-1, conn.shellNoWait("reject-nowait"))
            assertAllStreamMapsEmpty(conn)
        } finally {
            conn.shutdown()
        }
    }

    @Test
    fun `open timeout cleans up all five stream maps including streamOkays`() {
        val conn =
            FakeUsbAdbConnection { _, _ ->
                ScriptedResponse(sendOpenOkay = false, rejectOpenWithClose = false)
            }
        conn.openTimeoutMs = 60L
        try {
            assertNull(conn.shell("timeout-shell"))
            assertAllStreamMapsEmpty(conn)

            assertNull(conn.shellWithInput("stdin-mode timeout", "payload".toByteArray()))
            assertAllStreamMapsEmpty(conn)

            assertEquals(-1, conn.shellNoWait("timeout-nowait"))
            assertAllStreamMapsEmpty(conn)
        } finally {
            conn.shutdown()
        }
    }
}
