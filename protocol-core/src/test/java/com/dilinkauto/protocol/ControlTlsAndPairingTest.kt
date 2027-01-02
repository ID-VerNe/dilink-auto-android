package com.dilinkauto.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 控制通道（端口 9637）双向 TLS、TOFU 配对准入、撤销阻断、SAS 一致性与
 * Shizuku 模式省略 `lifecycleToken` 的 JVM 单元测试。
 */
class ControlTlsAndPairingTest {

    private fun newIdentity(cn: String): TlsIdentity {
        val (pair, cert) = SelfSignedCertGenerator.generate(cn)
        return TlsIdentity(pair.private, cert)
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun sasDerivation_isSymmetricSixDigitsAndSensitiveToCerts() {
        val phone = newIdentity("Phone")
        val car = newIdentity("Car")
        val other = newIdentity("Other")

        val phoneSas = TlsIdentity.deriveSasCode(phone.certificate, car.certificate)
        val carSas = TlsIdentity.deriveSasCode(car.certificate, phone.certificate)

        assertEquals(6, phoneSas.length)
        assertTrue(phoneSas.all(Char::isDigit))
        assertEquals("手机与车机派生出的 6 位 SAS 必须完全一致", phoneSas, carSas)
        assertNotEquals(
            "不同证书组合应派生不同 SAS（极低碰撞概率外）",
            phoneSas,
            TlsIdentity.deriveSasCode(phone.certificate, other.certificate),
        )
    }

    @Test
    fun shizukuMode_omitsLifecycleTokenInHandshakeResponse() {
        val token = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken())
        assertEquals(
            "",
            HandshakePolicy.responseLifecycleToken(CONNECTION_METHOD_SHIZUKU, token),
        )
        assertEquals(
            token,
            HandshakePolicy.responseLifecycleToken(CONNECTION_METHOD_USB_ADB, token),
        )
    }

    @Test
    fun unpairedClient_rejectedBeforeHandshakeAndTokenMinting() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phoneId = newIdentity("Phone")
        val attackerId = newIdentity("Attacker")
        val phoneTrust = InMemoryTrustedPeerStore()
        val gate = PeerAuthorizationGate(phoneTrust)
        val port = freePort()
        val tokenMinted = AtomicBoolean(false)

        try {
            val serverDeferred = async {
                val conn = Connection.acceptTls(
                    port = port,
                    tlsConfig = ControlTlsConfig(phoneId, phoneTrust, allowTofu = true),
                    scope = scope,
                )
                val approved = gate.authorize(
                    peerFingerprint = conn.peerCertificateFingerprint,
                    sasCode = conn.pairingSasCode,
                    deviceName = "UnknownPeer",
                    requestPairingApproval = { false }, // 用户拒绝配对
                )
                if (!approved) {
                    conn.disconnect()
                    return@async false
                }
                tokenMinted.set(true)
                true
            }
            delay(150)
            val clientConn = Connection.connectTls(
                host = "127.0.0.1",
                port = port,
                tlsConfig = ControlTlsConfig(attackerId, InMemoryTrustedPeerStore(), allowTofu = true),
                scope = scope,
            )
            try {
                val accepted = withTimeout(5_000) { serverDeferred.await() }
                assertFalse("未配对且被拒绝的对端必须被拦截", accepted)
                assertFalse("被拦截前不得生成会话令牌", tokenMinted.get())
                assertFalse("被拒对端不得写入信任白名单", phoneTrust.isTrusted(attackerId.fingerprintSha256))
            } finally {
                clientConn.disconnect()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pairedClient_acceptedOverMtlsAndExchangesFrames() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phoneId = newIdentity("Phone")
        val carId = newIdentity("BYD-Car")
        val phoneTrust = InMemoryTrustedPeerStore(listOf(PairedDevice(carId.fingerprintSha256, "BYD-Car", 1_000L)))
        val carTrust = InMemoryTrustedPeerStore(listOf(PairedDevice(phoneId.fingerprintSha256, "Phone", 1_000L)))
        val gate = PeerAuthorizationGate(phoneTrust)
        val port = freePort()
        val promptShown = AtomicBoolean(false)

        try {
            val serverDeferred = async {
                Connection.acceptTls(port, ControlTlsConfig(phoneId, phoneTrust, allowTofu = false), scope)
            }
            delay(150)
            val clientConn = Connection.connectTls(
                host = "127.0.0.1",
                port = port,
                tlsConfig = ControlTlsConfig(carId, carTrust, allowTofu = false, phoneId.fingerprintSha256),
                scope = scope,
            )
            val serverConn = withTimeout(5_000) { serverDeferred.await() }
            try {
                assertTrue(serverConn.isTls)
                assertTrue(clientConn.isTls)
                assertEquals(carId.fingerprintSha256, serverConn.peerCertificateFingerprint)
                assertEquals(phoneId.fingerprintSha256, clientConn.peerCertificateFingerprint)
                assertEquals(serverConn.pairingSasCode, clientConn.pairingSasCode)

                val authorized = gate.authorize(
                    peerFingerprint = serverConn.peerCertificateFingerprint,
                    sasCode = serverConn.pairingSasCode,
                    deviceName = "BYD-Car",
                    requestPairingApproval = {
                        promptShown.set(true)
                        false
                    },
                )
                assertTrue("已配对设备应直接放行", authorized)
                assertFalse("已配对设备回连不得弹出配对审批", promptShown.get())

                val resp = exchangeShizukuHandshakeResponse(serverConn, clientConn)
                assertTrue(resp.accepted)
                assertEquals("", resp.lifecycleToken)
            } finally {
                clientConn.disconnect()
                serverConn.disconnect()
            }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun exchangeShizukuHandshakeResponse(
        serverConn: Connection,
        clientConn: Connection,
    ): HandshakeResponse {
        val received = CompletableDeferred<HandshakeResponse>()
        clientConn.onFrames(Channel.CONTROL) { frame ->
            if (frame.messageType == ControlMsg.HANDSHAKE_RESPONSE) {
                received.complete(HandshakeResponse.decode(frame.payload))
            }
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)
        val token = VdSessionAuth.newAuthToken()
        serverConn.sendControl(
            ControlMsg.HANDSHAKE_RESPONSE,
            HandshakeResponse(
                accepted = true,
                deviceName = "TestPhone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = -1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = token,
                lifecycleToken = HandshakePolicy.responseLifecycleToken(CONNECTION_METHOD_SHIZUKU, "deadbeef"),
            ).encode(),
        )
        return withTimeout(5_000) { received.await() }.also {
            assertEquals(token, it.sessionAuthToken)
        }
    }

    @Test
    fun revokedDevice_blockedOnNextReconnect() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phoneId = newIdentity("Phone")
        val carId = newIdentity("BYD-Car")
        val phoneTrust = InMemoryTrustedPeerStore(
            listOf(PairedDevice(carId.fingerprintSha256, "BYD-Car", 1_000L)),
        )
        assertTrue(phoneTrust.revoke(carId.fingerprintSha256))
        assertFalse(phoneTrust.isTrusted(carId.fingerprintSha256))

        val port = freePort()
        try {
            val serverDeferred = async {
                runCatching {
                    Connection.acceptTls(
                        port = port,
                        tlsConfig = ControlTlsConfig(phoneId, phoneTrust, allowTofu = false),
                        scope = scope,
                    )
                }
            }
            delay(150)
            val clientResult = runCatching {
                Connection.connectTls(
                    host = "127.0.0.1",
                    port = port,
                    tlsConfig = ControlTlsConfig(carId, InMemoryTrustedPeerStore(), allowTofu = true),
                    scope = scope,
                    timeoutMs = 3_000L,
                )
            }
            val serverResult = withTimeout(5_000) { serverDeferred.await() }
            assertTrue("撤销后的设备在严格校验下应被拒连", serverResult.isFailure)
            clientResult.getOrNull()?.disconnect()
            serverResult.getOrNull()?.disconnect()
        } finally {
            scope.cancel()
        }
        Unit
    }

    @Test
    fun plaintextProbe_failsClosedOnTlsAccept() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phoneId = newIdentity("Phone")
        val port = freePort()

        try {
            val serverDeferred = async {
                runCatching {
                    Connection.acceptTls(
                        port = port,
                        tlsConfig = ControlTlsConfig(phoneId, InMemoryTrustedPeerStore(), allowTofu = true),
                        scope = scope,
                        handshakeTimeoutMs = 2_000L,
                    )
                }
            }
            delay(150)
            SocketChannel.open().use { plain ->
                plain.connect(InetSocketAddress("127.0.0.1", port))
                plain.write(java.nio.ByteBuffer.wrap("GET / HTTP/1.1\r\n\r\n".toByteArray()))
                val serverResult = withTimeout(5_000) { serverDeferred.await() }
                assertTrue("明文 TCP 探针必须被 fail-closed 拒绝", serverResult.isFailure)
                serverResult.getOrNull()?.disconnect()
            }
        } finally {
            scope.cancel()
        }
        Unit
    }

    @Test
    fun fileStores_persistIdentityAndTrustedPeersAcrossReloads() {
        val dir = Files.createTempDirectory("dilink-tls-test").toFile()
        try {
            val store1 = FileTlsIdentityStore(dir, "TestPhone")
            val id1 = store1.loadOrCreate()
            val store2 = FileTlsIdentityStore(dir, "TestPhone")
            val id2 = store2.loadOrCreate()
            assertEquals("重启后设备指纹应保持稳定", id1.fingerprintSha256, id2.fingerprintSha256)

            val peerFile = File(dir, "paired_devices.json")
            val peerStore1 = FileTrustedPeerStore(peerFile)
            peerStore1.trust(PairedDevice(id1.fingerprintSha256, "BYD Han", 123_456L))

            val peerStore2 = FileTrustedPeerStore(peerFile)
            assertTrue(peerStore2.isTrusted(id1.fingerprintSha256))
            assertNotNull(peerStore2.find(id1.fingerprintSha256))
            assertEquals("BYD Han", peerStore2.find(id1.fingerprintSha256)?.deviceName)

            assertTrue(peerStore2.revoke(id1.fingerprintSha256))
            val peerStore3 = FileTrustedPeerStore(peerFile)
            assertFalse(peerStore3.isTrusted(id1.fingerprintSha256))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun strictPinning_rejectsUnexpectedPhoneCertificate() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val expectedPhone = newIdentity("ExpectedPhone")
        val mitmPhone = newIdentity("MitmPhone")
        val carId = newIdentity("BYD-Car")
        val carTrust = InMemoryTrustedPeerStore(
            listOf(PairedDevice(expectedPhone.fingerprintSha256, "ExpectedPhone", 1_000L)),
        )
        val port = freePort()
        try {
            val serverDeferred = async {
                runCatching {
                    Connection.acceptTls(
                        port = port,
                        tlsConfig = ControlTlsConfig(mitmPhone, InMemoryTrustedPeerStore(), allowTofu = true),
                        scope = scope,
                        handshakeTimeoutMs = 3_000L,
                    )
                }
            }
            delay(150)
            val clientResult = runCatching {
                Connection.connectTls(
                    host = "127.0.0.1",
                    port = port,
                    tlsConfig = ControlTlsConfig(carId, carTrust, allowTofu = false),
                    scope = scope,
                    timeoutMs = 3_000L,
                )
            }
            val serverResult = withTimeout(5_000) { serverDeferred.await() }
            assertTrue("严格固定模式必须拒绝未受信任的伪造手机证书", clientResult.isFailure)
            clientResult.getOrNull()?.disconnect()
            serverResult.getOrNull()?.disconnect()
        } finally {
            scope.cancel()
        }
        Unit
    }
}
