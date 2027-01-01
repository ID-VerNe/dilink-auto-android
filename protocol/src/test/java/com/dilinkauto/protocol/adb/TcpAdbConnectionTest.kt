package com.dilinkauto.protocol.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TcpAdbConnection 的纯逻辑单测：CNXN 最大载荷协商 + 报文读取/解析/CRC 校验。
 * 这两段已从实例方法提取为 companion 纯函数（可注入 InputStream），故无需 socket/线程即可覆盖。
 */
class TcpAdbConnectionTest {
    private fun cnxnBanner(
        version: Int,
        peerMax: Int,
    ): ByteArray =
        ByteBuffer
            .allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(version)
            .putInt(peerMax)
            .array()

    // ---- negotiateMaxPayload ----

    @Test
    fun `negotiate takes the peer max when under the ceiling`() {
        assertEquals(0x1000, TcpAdbConnection.negotiateMaxPayload(cnxnBanner(0x01000000, 0x1000)))
    }

    @Test
    fun `negotiate clamps to protocol ceiling for a huge peer max`() {
        assertEquals(AdbProtocol.MAX_PAYLOAD, TcpAdbConnection.negotiateMaxPayload(cnxnBanner(0, 0x7FFFFFFF.toInt())))
    }

    @Test
    fun `negotiate falls back to ceiling when peer reports zero`() {
        // 有敌意/损坏的对端报 0 → 不能停摆，回落 MAX_PAYLOAD
        assertEquals(AdbProtocol.MAX_PAYLOAD, TcpAdbConnection.negotiateMaxPayload(cnxnBanner(0x01000000, 0)))
    }

    @Test
    fun `negotiate falls back when banner is missing or too short`() {
        assertEquals(AdbProtocol.MAX_PAYLOAD, TcpAdbConnection.negotiateMaxPayload(null))
        assertEquals(AdbProtocol.MAX_PAYLOAD, TcpAdbConnection.negotiateMaxPayload(ByteArray(4)))
    }

    // ---- readMessageFrom ----

    @Test
    fun `read message parses header and payload`() {
        val payload = "hello".toByteArray()
        val wire = AdbProtocol.encode(AdbProtocol.A_WRTE, 7, 9, payload)
        val msg = TcpAdbConnection.readMessageFrom(ByteArrayInputStream(wire))
        assertEquals(AdbProtocol.A_WRTE, msg.command)
        assertEquals(7, msg.arg0)
        assertEquals(9, msg.arg1)
        assertArrayEquals(payload, msg.data)
    }

    @Test
    fun `read message with empty payload returns null data`() {
        val wire = AdbProtocol.encodeClose(3, 4)
        val msg = TcpAdbConnection.readMessageFrom(ByteArrayInputStream(wire))
        assertEquals(AdbProtocol.A_CLSE, msg.command)
        assertNull(msg.data)
    }

    @Test
    fun `read message rejects a payload crc mismatch`() {
        // 正确 magic、故意写错 data_crc：必须因 CRC 不符抛 IOException（WiFi 损坏类）
        val payload = ByteArray(4) { 0x7F }
        val header =
            ByteBuffer
                .allocate(AdbProtocol.HEADER_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(AdbProtocol.A_WRTE)
                .putInt(1)
                .putInt(2)
                .putInt(payload.size)
                .putInt(999)
                .putInt(AdbProtocol.A_WRTE xor -1)
                .array()
        var threw: IOException? = null
        try {
            TcpAdbConnection.readMessageFrom(ByteArrayInputStream(header + payload))
        } catch (e: IOException) {
            threw = e
        }
        assertTrue("CRC 不符必须抛 IOException", threw != null)
        assertTrue(threw!!.message!!.contains("CRC mismatch"))
    }

    @Test
    fun `read message rejects a bad magic`() {
        val wire = AdbProtocol.encode(AdbProtocol.A_OPEN, 1, 2, null)
        wire[20] = (wire[20].toInt() xor 0xFF).toByte() // corrupt magic
        var threw: IOException? = null
        try {
            TcpAdbConnection.readMessageFrom(ByteArrayInputStream(wire))
        } catch (e: IOException) {
            threw = e
        }
        assertTrue("坏 magic 必须抛 IOException", threw != null)
        assertTrue(threw!!.message!!.contains("Malformed"))
    }

    @Test
    fun `shellBackground output does not contaminate subsequent shell command`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "adb_test_${System.currentTimeMillis()}")
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)

            val serverThread =
                Thread {
                    val client = server.accept()
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    // 1. Read CNXN
                    TcpAdbConnection.readMessageFrom(inp)
                    // Send CNXN response
                    out.write(AdbProtocol.encode(AdbProtocol.A_CNXN, 0x01000000, 4096, "device::\u0000".toByteArray()))
                    out.flush()

                    // 2. Read A_OPEN for shellBackground
                    val openBg = TcpAdbConnection.readMessageFrom(inp)
                    assertEquals(AdbProtocol.A_OPEN, openBg.command)
                    val bgLocalId = openBg.arg0 // localId of client
                    val bgRemoteId = 100
                    // Send A_OKAY
                    out.write(AdbProtocol.encode(AdbProtocol.A_OKAY, bgRemoteId, bgLocalId, null))
                    out.flush()

                    // Send background stream WRTE
                    out.write(AdbProtocol.encode(AdbProtocol.A_WRTE, bgRemoteId, bgLocalId, "bg output\n".toByteArray()))
                    out.flush()

                    // 3. 客户端 reader 线程回背景流 A_OKAY 与主线程发同步 shell A_OPEN 并发，
                    //    TCP 上到达顺序不固定，mock server 按到达顺序分别处理两条消息。
                    var bgAcked = false
                    var openSync: TcpAdbConnection.AdbMessage? = null
                    while (!bgAcked || openSync == null) {
                        val msg = TcpAdbConnection.readMessageFrom(inp)
                        when {
                            msg.command == AdbProtocol.A_OKAY && !bgAcked -> {
                                bgAcked = true
                                out.write(AdbProtocol.encodeClose(bgRemoteId, bgLocalId))
                                out.flush()
                            }
                            msg.command == AdbProtocol.A_OPEN && openSync == null -> {
                                openSync = msg
                            }
                            else -> throw AssertionError("Unexpected ADB command while awaiting bg A_OKAY and sync A_OPEN: ${msg.command}")
                        }
                    }

                    val syncLocalId = openSync.arg0
                    val syncRemoteId = 101
                    out.write(AdbProtocol.encode(AdbProtocol.A_OKAY, syncRemoteId, syncLocalId, null))
                    out.flush()

                    out.write(AdbProtocol.encode(AdbProtocol.A_WRTE, syncRemoteId, syncLocalId, "sync output\n".toByteArray()))
                    out.flush()

                    val ackSyncWrte = TcpAdbConnection.readMessageFrom(inp)
                    assertEquals(AdbProtocol.A_OKAY, ackSyncWrte.command)

                    out.write(AdbProtocol.encodeClose(syncRemoteId, syncLocalId))
                    out.flush()
                }
            serverThread.start()

            try {
                assertTrue("connect must succeed", conn.connect())
                val bgId = conn.shellBackground("logcat")
                assertTrue("shellBackground must succeed with valid stream id", bgId > 0)

                // Now execute synchronous shell command
                val syncOutput = StringBuilder()
                val rc = conn.shell("echo hello", syncOutput)
                assertEquals("shell must succeed (rc=0) despite background stream output", 0, rc)
                assertEquals("sync output\n", syncOutput.toString())
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    @Test
    fun `shell returns 0 and drains output when A_OKAY A_WRTE A_CLSE arrive back-to-back`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "adb_test_fast_${System.nanoTime()}")
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)

            val serverThread =
                Thread {
                    val client = server.accept()
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    TcpAdbConnection.readMessageFrom(inp)
                    out.write(AdbProtocol.encode(AdbProtocol.A_CNXN, 0x01000000, 4096, "device::\u0000".toByteArray()))
                    out.flush()

                    // 连续多次短命令：单次 flush 连续下发 A_OKAY + A_WRTE + A_CLSE，放大建流即关闭的时序窗口
                    repeat(20) { idx ->
                        val open = TcpAdbConnection.readMessageFrom(inp)
                        assertEquals(AdbProtocol.A_OPEN, open.command)
                        val localId = open.arg0
                        val remoteId = 200 + idx
                        out.write(AdbProtocol.encode(AdbProtocol.A_OKAY, remoteId, localId, null))
                        out.write(AdbProtocol.encode(AdbProtocol.A_WRTE, remoteId, localId, "fast-$idx\n".toByteArray()))
                        out.write(AdbProtocol.encodeClose(remoteId, localId))
                        out.flush()

                        val ack = TcpAdbConnection.readMessageFrom(inp)
                        assertEquals(AdbProtocol.A_OKAY, ack.command)
                    }
                }
            serverThread.start()

            try {
                assertTrue("connect must succeed", conn.connect())
                repeat(20) { idx ->
                    val out = StringBuilder()
                    val rc = conn.shell("echo fast-$idx", out)
                    assertEquals("第 $idx 次短命令必须返回 0", 0, rc)
                    assertEquals("fast-$idx\n", out.toString())
                }
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    @Test
    fun `shell returns -1 when peer rejects A_OPEN with A_CLSE`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "adb_test_reject_${System.nanoTime()}")
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)

            val serverThread =
                Thread {
                    val client = server.accept()
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    TcpAdbConnection.readMessageFrom(inp)
                    out.write(AdbProtocol.encode(AdbProtocol.A_CNXN, 0x01000000, 4096, "device::\u0000".toByteArray()))
                    out.flush()

                    val open = TcpAdbConnection.readMessageFrom(inp)
                    assertEquals(AdbProtocol.A_OPEN, open.command)
                    // 未回 A_OKAY 直接回 A_CLSE 表示拒绝建流
                    out.write(AdbProtocol.encodeClose(300, open.arg0))
                    out.flush()
                }
            serverThread.start()

            try {
                assertTrue("connect must succeed", conn.connect())
                val rc = conn.shell("echo rejected")
                assertEquals("对端直接 A_CLSE 拒绝建流时必须返回 -1", -1, rc)
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    // ---- shellWithInput（issue #470：车机经 ADB shell stdin 暂存 vd-server.jar）----

    private fun startFakeAdbServer(
        server: java.net.ServerSocket,
        peerMaxPayload: Int,
        input: ByteArray,
        output: String,
        closeEarlyAfterFirstChunk: Boolean,
    ): Pair<Thread, java.util.concurrent.atomic.AtomicReference<ByteArray>> {
        val received = java.util.concurrent.atomic.AtomicReference(ByteArray(0))
        val thread =
            Thread {
                val client = server.accept()
                val inp = client.getInputStream()
                val out = client.getOutputStream()
                TcpAdbConnection.readMessageFrom(inp)
                out.write(
                    AdbProtocol.encode(
                        AdbProtocol.A_CNXN,
                        0x01000000,
                        peerMaxPayload,
                        "device::\u0000".toByteArray(),
                    ),
                )
                out.flush()

                val open = TcpAdbConnection.readMessageFrom(inp)
                assertEquals(AdbProtocol.A_OPEN, open.command)
                val openDest = String(open.data ?: ByteArray(0), Charsets.UTF_8)
                assertTrue("shellWithInput 必须走 shell: 流: $openDest", openDest.startsWith("shell:"))
                val localId = open.arg0
                val remoteId = 500
                out.write(AdbProtocol.encode(AdbProtocol.A_OKAY, remoteId, localId, null))
                out.flush()

                val buffer = java.io.ByteArrayOutputStream()
                var closedEarly = false
                while (buffer.size() < input.size && !closedEarly) {
                    val msg = TcpAdbConnection.readMessageFrom(inp)
                    if (msg.command == AdbProtocol.A_WRTE) {
                        assertEquals("WRTE 的 localId 必须是本流", localId, msg.arg0)
                        assertEquals("WRTE 的 remoteId 必须是建流 A_OKAY 给的对端 id", remoteId, msg.arg1)
                        val data = msg.data ?: ByteArray(0)
                        assertTrue(
                            "单块 WRTE 不得超过协议 maxPayload=${AdbProtocol.MAX_PAYLOAD}（实际 ${data.size}）",
                            data.size <= AdbProtocol.MAX_PAYLOAD,
                        )
                        buffer.write(data)
                        if (closeEarlyAfterFirstChunk) {
                            out.write(AdbProtocol.encodeClose(remoteId, localId))
                            out.flush()
                            closedEarly = true
                        } else {
                            // 流控：每消费一块回一个 A_OKAY
                            out.write(AdbProtocol.encode(AdbProtocol.A_OKAY, remoteId, localId, null))
                            out.flush()
                        }
                    }
                }
                received.set(buffer.toByteArray())
                if (!closedEarly) {
                    out.write(AdbProtocol.encode(AdbProtocol.A_WRTE, remoteId, localId, output.toByteArray()))
                    out.write(AdbProtocol.encodeClose(remoteId, localId))
                    out.flush()
                }
            }
        thread.start()
        return thread to received
    }

    @Test
    fun `shellWithInput chunks by negotiated maxPayload honors A_OKAY flow control and returns output`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "adb_test_input_${System.nanoTime()}")
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)
            // 300_000 > MAX_PAYLOAD(256KiB)：强制拆成两块，覆盖分块 + 每块 A_OKAY 流控
            val payload = ByteArray(300_000) { (it % 251).toByte() }
            val (serverThread, received) =
                startFakeAdbServer(
                    server = server,
                    peerMaxPayload = 4096,
                    input = payload,
                    output = "VD_STAGE_OK\n",
                    closeEarlyAfterFirstChunk = false,
                )
            try {
                assertTrue("connect must succeed", conn.connect())
                val out = StringBuilder()
                val rc =
                    conn.shellWithInput(
                        "head -c 300000 > /data/local/tmp/dilink-auto/vd-server.jar.tmp",
                        payload,
                        out,
                    )
                assertEquals("写满 stdin 且命令正常结束必须返回 0", 0, rc)
                assertEquals("必须收集到命令输出", "VD_STAGE_OK\n", out.toString())
                assertArrayEquals("分块写出的字节必须与输入完全一致", payload, received.get())
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    @Test
    fun `shellWithInput returns minus one when peer closes stream before all bytes are written`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir =
                java.io.File(System.getProperty("java.io.tmpdir"), "adb_test_input_close_${System.nanoTime()}")
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)
            val payload = ByteArray(300_000) { 0x5A }
            val (serverThread, _) =
                startFakeAdbServer(
                    server = server,
                    peerMaxPayload = 4096,
                    input = payload,
                    output = "",
                    closeEarlyAfterFirstChunk = true,
                )
            try {
                assertTrue("connect must succeed", conn.connect())
                val rc = conn.shellWithInput("head -c 300000 > /tmp/x", payload)
                assertEquals("对端提前 A_CLSE 必须返回 -1（fail-closed）", -1, rc)
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    private fun assertAllStreamMapsEmpty(conn: TcpAdbConnection) {
        val mapFields =
            listOf(
                "streamData",
                "streamPeerIds",
                "streamOpened",
                "streamClosed",
                "streamOpenLatch",
                "streamOkays",
            )
        for (name in mapFields) {
            val field = TcpAdbConnection::class.java.getDeclaredField(name)
            field.isAccessible = true
            val map = field.get(conn) as java.util.Map<*, *>
            assertEquals("建流失败后 $name 必须清空，避免内存泄漏", 0, map.size())
        }
    }

    @Test
    fun `open rejection cleans up all stream maps across shell shellWithInput and shellBackground`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir =
                java.io.File(
                    System.getProperty("java.io.tmpdir"),
                    "adb_test_reject_maps_${System.nanoTime()}",
                )
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)

            val serverThread =
                Thread {
                    val client = server.accept()
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    TcpAdbConnection.readMessageFrom(inp)
                    out.write(AdbProtocol.encode(AdbProtocol.A_CNXN, 0x01000000, 4096, "device::\u0000".toByteArray()))
                    out.flush()

                    repeat(3) { idx ->
                        val open = TcpAdbConnection.readMessageFrom(inp)
                        assertEquals(AdbProtocol.A_OPEN, open.command)
                        out.write(AdbProtocol.encodeClose(400 + idx, open.arg0))
                        out.flush()
                    }
                }
            serverThread.start()

            try {
                assertTrue("connect must succeed", conn.connect())

                assertEquals(-1, conn.shell("reject-shell"))
                assertAllStreamMapsEmpty(conn)

                assertEquals(-1, conn.shellWithInput("reject-input", "abc".toByteArray()))
                assertAllStreamMapsEmpty(conn)

                assertEquals(-1, conn.shellBackground("reject-bg"))
                assertAllStreamMapsEmpty(conn)
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }

    @Test
    fun `open timeout cleans up all stream maps across shell shellWithInput and shellBackground`() {
        java.net.ServerSocket(0).use { server ->
            val tempDir =
                java.io.File(
                    System.getProperty("java.io.tmpdir"),
                    "adb_test_timeout_maps_${System.nanoTime()}",
                )
            tempDir.mkdirs()
            val conn = TcpAdbConnection("127.0.0.1", server.localPort, tempDir)
            conn.openTimeoutMs = 60L

            val serverThread =
                Thread {
                    val client = server.accept()
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    TcpAdbConnection.readMessageFrom(inp)
                    out.write(AdbProtocol.encode(AdbProtocol.A_CNXN, 0x01000000, 4096, "device::\u0000".toByteArray()))
                    out.flush()

                    // 读走 3 次 A_OPEN 但不回任何响应，触发建流超时
                    repeat(3) {
                        val open = TcpAdbConnection.readMessageFrom(inp)
                        assertEquals(AdbProtocol.A_OPEN, open.command)
                    }
                }
            serverThread.start()

            try {
                assertTrue("connect must succeed", conn.connect())

                assertEquals(-1, conn.shell("timeout-shell"))
                assertAllStreamMapsEmpty(conn)

                assertEquals(-1, conn.shellWithInput("timeout-input", "abc".toByteArray()))
                assertAllStreamMapsEmpty(conn)

                assertEquals(-1, conn.shellBackground("timeout-bg"))
                assertAllStreamMapsEmpty(conn)
            } finally {
                conn.close()
                serverThread.join(5000)
                tempDir.deleteRecursively()
            }
        }
    }
}
