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
}
