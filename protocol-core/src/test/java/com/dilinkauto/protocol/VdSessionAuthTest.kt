package com.dilinkauto.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class VdSessionAuthTest {

    @Test
    fun `newAuthToken generates unique 256-bit hex tokens`() {
        val t1 = VdSessionAuth.newAuthToken()
        val t2 = VdSessionAuth.newAuthToken()
        assertEquals(64, t1.length)
        assertEquals(64, t2.length)
        assertNotEquals(t1, t2)
        assertTrue(VdSessionAuth.isValidAuthToken(t1))
        assertTrue(VdSessionAuth.isValidAuthToken(t2))
    }

    @Test
    fun `isValidAuthToken enforces minimum 128-bit hex entropy`() {
        assertFalse(VdSessionAuth.isValidAuthToken(null))
        assertFalse(VdSessionAuth.isValidAuthToken(""))
        assertFalse(VdSessionAuth.isValidAuthToken("   "))
        assertFalse(VdSessionAuth.isValidAuthToken("a".repeat(31)))
        assertFalse(VdSessionAuth.isValidAuthToken("z".repeat(32)))
        assertFalse(VdSessionAuth.isValidAuthToken("a".repeat(129)))
        assertTrue(VdSessionAuth.isValidAuthToken("0123456789abcdef0123456789abcdef"))
        assertTrue(VdSessionAuth.isValidAuthToken("0123456789ABCDEF".repeat(4)))
    }

    @Test
    fun `verifyTokenConstantTime fails closed when expected token is missing or invalid`() {
        val valid = VdSessionAuth.newAuthToken()
        val validBytes = valid.toByteArray(Charsets.UTF_8)
        assertTrue(VdSessionAuth.verifyTokenConstantTime(valid, validBytes))
        assertFalse(VdSessionAuth.verifyTokenConstantTime(null, validBytes))
        assertFalse(VdSessionAuth.verifyTokenConstantTime("", validBytes))
        assertFalse(VdSessionAuth.verifyTokenConstantTime("short", "short".toByteArray(Charsets.UTF_8)))

        val wrong = VdSessionAuth.newAuthToken()
        assertFalse(VdSessionAuth.verifyTokenConstantTime(valid, wrong.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `client and server handshake succeeds over loopback when tokens match`() = runBlocking {
        val token = VdSessionAuth.newAuthToken()
        val server = ServerSocketChannel.open().apply {
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val port = (server.localAddress as InetSocketAddress).port
            val serverFuture = executor.submit<Boolean> {
                val accepted = server.accept()
                accepted.use { ch ->
                    ch.configureBlocking(false)
                    VdSessionAuth.readAndVerifyServerHandshake(ch, token, timeoutMs = 2_000L)
                }
            }

            SocketChannel.open().use { client ->
                client.connect(InetSocketAddress("127.0.0.1", port))
                client.configureBlocking(false)
                VdSessionAuth.writeClientHandshakeAndAwaitAck(client, token, timeoutMs = 2_000L)
            }

            assertTrue("服务端应验签通过", serverFuture.get(3, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
            runCatching { server.close() }
        }
    }

    @Test
    fun `server rejects wrong token and closes channel`() = runBlocking {
        val serverToken = VdSessionAuth.newAuthToken()
        val wrongToken = VdSessionAuth.newAuthToken()
        val server = ServerSocketChannel.open().apply {
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val port = (server.localAddress as InetSocketAddress).port
            val serverFuture = executor.submit<Boolean> {
                val accepted = server.accept()
                accepted.use { ch ->
                    ch.configureBlocking(false)
                    VdSessionAuth.readAndVerifyServerHandshake(ch, serverToken, timeoutMs = 2_000L)
                }
            }

            var clientThrew = false
            SocketChannel.open().use { client ->
                client.connect(InetSocketAddress("127.0.0.1", port))
                client.configureBlocking(false)
                try {
                    VdSessionAuth.writeClientHandshakeAndAwaitAck(client, wrongToken, timeoutMs = 2_000L)
                } catch (_: IOException) {
                    clientThrew = true
                }
            }

            assertFalse("服务端应拒绝错误密钥", serverFuture.get(3, TimeUnit.SECONDS))
            assertTrue("客户端在服务端拒连后应抛出 IOException", clientThrew)
        } finally {
            executor.shutdownNow()
            runCatching { server.close() }
        }
    }

    @Test
    fun `server rejects truncated or unauthenticated payload`() {
        val serverToken = VdSessionAuth.newAuthToken()
        val server = ServerSocketChannel.open().apply {
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val port = (server.localAddress as InetSocketAddress).port
            val serverFuture = executor.submit<Boolean> {
                val accepted = server.accept()
                accepted.use { ch ->
                    ch.configureBlocking(false)
                    VdSessionAuth.readAndVerifyServerHandshake(ch, serverToken, timeoutMs = 500L)
                }
            }

            SocketChannel.open().use { client ->
                client.connect(InetSocketAddress("127.0.0.1", port))
                // 发送非法魔数后立刻关闭
                client.write(ByteBuffer.wrap(byteArrayOf(0x44, 0x4C, 0x00, 0x01, 0x00, 0x00)))
            }

            assertFalse("服务端应拒绝伪造/截断握手", serverFuture.get(3, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
            runCatching { server.close() }
        }
    }

    @Test
    fun `HandshakeResponse round-trips sessionAuthToken and preserves legacy omission when blank`() {
        val token = VdSessionAuth.newAuthToken()
        val withToken = HandshakeResponse(
            accepted = true,
            deviceName = "Phone",
            displayWidth = 1920,
            displayHeight = 1080,
            allowedPackages = setOf("com.example.nav"),
            sessionAuthToken = token,
        )
        val decodedWithToken = HandshakeResponse.decode(withToken.encode())
        assertEquals(token, decodedWithToken.sessionAuthToken)
        assertEquals(setOf("com.example.nav"), decodedWithToken.allowedPackages)

        val legacy = HandshakeResponse(
            accepted = true,
            deviceName = "Phone",
            displayWidth = 1920,
            displayHeight = 1080,
            allowedPackages = setOf("com.example.nav"),
            sessionAuthToken = "",
        )
        val decodedLegacy = HandshakeResponse.decode(legacy.encode())
        assertEquals("", decodedLegacy.sessionAuthToken)
        assertTrue(
            "sessionAuthToken 为空时不应增加线缆字节",
            legacy.encode().size < withToken.encode().size,
        )
    }

    @Test
    fun `VdLifecycle encodes and validates app uninstall request payload`() {
        val encoded = VdLifecycle.encodeAppUninstallRequest("com.example.music")
        assertEquals("com.example.music", VdLifecycle.decodeAppUninstallRequest(encoded))
        assertNull(VdLifecycle.decodeAppUninstallRequest(ByteArray(0)))
        assertNull(VdLifecycle.decodeAppUninstallRequest("com.bad;rm -rf /".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `VdDeploy passes authToken via environment variable and never in app_process args`() {
        val token = VdSessionAuth.newAuthToken()
        val plan = VdDeploy.buildDeployPlan(
            jarPath = VdDeploy.JAR_PATH,
            logPath = VdDeploy.LOG_PATH,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            encodeWidth = 1920,
            encodeHeight = 1080,
            phoneHost = "127.0.0.1",
            fps = 60,
            bitrate = 4_000_000,
            background = false,
            carHost = "192.168.1.50",
            allowedPackages = setOf("com.example.nav"),
            authToken = token,
        )
        assertTrue(
            "启动命令必须通过环境变量 ${VdSessionAuth.ENV_AUTH_TOKEN} 注入密钥",
            plan.launchCommand.contains("${VdSessionAuth.ENV_AUTH_TOKEN}='$token' "),
        )
        assertFalse(
            "密钥不得出现在 app_process 参数列表中",
            plan.args.contains(token),
        )
        assertFalse(
            "密钥不得写入 /sdcard/ 路径",
            plan.launchCommand.contains("/sdcard/$token"),
        )
    }
}
