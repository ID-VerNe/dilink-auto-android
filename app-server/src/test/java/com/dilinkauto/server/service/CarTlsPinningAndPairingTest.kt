package com.dilinkauto.server.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.CONNECTION_METHOD_SHIZUKU
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.server.AppIconCache
import com.dilinkauto.server.R
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.decoder.AudioPlayer
import com.dilinkauto.server.decoder.VideoDecoder
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket

/**
 * 车机端 TLS 证书固定、显式配对确认闸门、握手响应 fail-closed 校验与配对失败暂停盲目重试回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CarTlsPinningAndPairingTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private var logWriter: CarLogWriter? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(
            Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, _ -> },
        )
        ServerApp::class.java.getDeclaredField("iconCache").apply {
            isAccessible = true
            set(null, AppIconCache(File(context.cacheDir, "icon-cache-test")))
        }
        CarTlsStore.resetForTesting()
        File(context.filesDir, "tls").deleteRecursively()
    }

    @After
    fun tearDown() {
        logWriter = null
        scope.cancel()
        CarTlsStore.resetForTesting()
        File(context.filesDir, "tls").deleteRecursively()
    }

    private class StubSslSocket : SSLSocket() {
        override fun getSupportedCipherSuites(): Array<String> = emptyArray()
        override fun getEnabledCipherSuites(): Array<String> = emptyArray()
        override fun setEnabledCipherSuites(suites: Array<out String>?) = Unit
        override fun getSupportedProtocols(): Array<String> = emptyArray()
        override fun getEnabledProtocols(): Array<String> = emptyArray()
        override fun setEnabledProtocols(protocols: Array<out String>?) = Unit
        override fun getSession(): SSLSession? = null
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun startHandshake() = Unit
        override fun setUseClientMode(mode: Boolean) = Unit
        override fun getUseClientMode(): Boolean = true
        override fun setNeedClientAuth(need: Boolean) = Unit
        override fun getNeedClientAuth(): Boolean = false
        override fun setWantClientAuth(want: Boolean) = Unit
        override fun getWantClientAuth(): Boolean = false
        override fun setEnableSessionCreation(flag: Boolean) = Unit
        override fun getEnableSessionCreation(): Boolean = true
        override fun close() = Unit
    }

    private fun fakeTlsConnection(fingerprint: String, sasCode: String): Connection {
        val conn = allocateInstance(Connection::class.java)
        setField(conn, "connected", AtomicBoolean(false))
        setField(conn, "sslSocket", StubSslSocket())
        setField(conn, "peerCertificateFingerprint", fingerprint)
        setField(conn, "pairingSasCode", sasCode)
        return conn
    }

    @Test
    fun carTlsStore_defaultsAllowTofuFalseWhenTrustedPhonesExist() {
        assertFalse("初始信任库应为空", CarTlsStore.hasTrustedPhones(context))
        val firstRunCfg = CarTlsStore.buildClientTlsConfig(context)
        assertTrue("首次配对（无已信任手机）应允许 TOFU", firstRunCfg.allowTofu)

        CarTlsStore.pinPhone(context, "a".repeat(64), "Phone-1")
        assertTrue("写入后应存在已信任手机", CarTlsStore.hasTrustedPhones(context))

        val strictCfg = CarTlsStore.buildClientTlsConfig(context)
        assertFalse("存在已信任手机时默认必须严格校验 allowTofu=false", strictCfg.allowTofu)

        val pairingCfg = CarTlsStore.buildClientTlsConfig(context, allowPairingMode = true)
        assertTrue("显式 allowPairingMode=true 时应放行单次配对 TOFU", pairingCfg.allowTofu)
    }

    @Test
    fun coordinator_autoDiscoveryNeverEnablesPairingModeWhenTrustedPhonesExist() {
        CarTlsStore.pinPhone(context, "b".repeat(64), "Phone-1")
        val coordinator = newCoordinator()

        assertFalse(
            "自动发现存在已信任手机时不得自动进入配对模式",
            coordinator.consumePairingModeForAttempt(manualAttempt = false),
        )

        setField(coordinator, "pairingModeActive", true)
        assertFalse(
            "自动发现不得消费手动配对模式令牌",
            coordinator.consumePairingModeForAttempt(manualAttempt = false),
        )
        assertTrue(
            "显式手动连接应消费一次配对模式",
            coordinator.consumePairingModeForAttempt(manualAttempt = true),
        )
        assertFalse(
            "单次配对模式消费后必须自动复位",
            coordinator.consumePairingModeForAttempt(manualAttempt = true),
        )
    }

    @Test
    fun coordinator_handshakeResponseFailsClosedOnRejectedOrInvalidToken() {
        val pinned = mutableListOf<Pair<String, String>>()
        val coordinator = newCoordinator().apply {
            phoneTrustChecker = { true }
            phonePinner = { fp, name -> pinned.add(fp to name) }
        }

        coordinator.handleHandshakeResponse(
            HandshakeResponse(
                accepted = false,
                deviceName = "FakePhone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = 1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = VdSessionAuth.newAuthToken(),
            ),
        )
        assertEquals(CarConnectionService.State.IDLE, coordinator.state.value)
        assertTrue("accepted=false 不得写入固定指纹", pinned.isEmpty())

        coordinator.handleHandshakeResponse(
            HandshakeResponse(
                accepted = true,
                deviceName = "FakePhone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = 1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = "invalid-token",
            ),
        )
        assertEquals(CarConnectionService.State.IDLE, coordinator.state.value)
        assertTrue("非法 sessionAuthToken 不得写入固定指纹", pinned.isEmpty())
    }

    @Test
    fun coordinator_unpinnedTlsPeerRequiresExplicitConfirmationBeforePinning() {
        val pinned = mutableListOf<Pair<String, String>>()
        val coordinator = newCoordinator().apply {
            phoneTrustChecker = { false }
            phonePinner = { fp, name -> pinned.add(fp to name) }
        }
        val fp = "c".repeat(64)
        coordinator.controlConnection = fakeTlsConnection(fp, "123456")

        coordinator.handleHandshakeResponse(
            HandshakeResponse(
                accepted = true,
                deviceName = "NewPhone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = 1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = VdSessionAuth.newAuthToken(),
            ),
        )
        assertTrue("未固定 TLS 对端必须暂停等待用户显式确认", coordinator.awaitingPairingConfirmation.value)
        assertTrue("确认前不得固定手机证书指纹", pinned.isEmpty())

        coordinator.confirmPairing()
        assertFalse("确认后应退出等待配对确认状态", coordinator.awaitingPairingConfirmation.value)
        assertEquals(listOf(fp to "NewPhone"), pinned)
        assertEquals("NewPhone", coordinator.phoneName.value)
    }

    @Test
    fun coordinator_declinePairingDoesNotPinAndDisconnects() {
        val pinned = mutableListOf<Pair<String, String>>()
        val coordinator = newCoordinator().apply {
            phoneTrustChecker = { false }
            phonePinner = { fp, name -> pinned.add(fp to name) }
        }
        coordinator.controlConnection = fakeTlsConnection("d".repeat(64), "654321")

        coordinator.handleHandshakeResponse(
            HandshakeResponse(
                accepted = true,
                deviceName = "UntrustedPhone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = 1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = VdSessionAuth.newAuthToken(),
            ),
        )
        assertTrue(coordinator.awaitingPairingConfirmation.value)

        coordinator.declinePairing()
        assertFalse(coordinator.awaitingPairingConfirmation.value)
        assertNull(coordinator.pairingSasCode.value)
        assertTrue("用户拒绝配对后绝不得固定证书", pinned.isEmpty())
        assertEquals(CarConnectionService.State.IDLE, coordinator.state.value)
    }

    @Test
    fun coordinator_preHandshakePairingDisconnectPausesAutoRetry() {
        val coordinator = newCoordinator().apply {
            phoneTrustChecker = { false }
        }
        coordinator.controlConnection = fakeTlsConnection("e".repeat(64), "999888")

        coordinator.handleHandshakeResponse(
            HandshakeResponse(
                accepted = true,
                deviceName = "Phone",
                displayWidth = 1280,
                displayHeight = 720,
                virtualDisplayId = 1,
                connectionMethod = CONNECTION_METHOD_SHIZUKU,
                sessionAuthToken = VdSessionAuth.newAuthToken(),
            ),
        )

        coordinator.handleDisconnect(scheduleAutoRetry = true)

        assertEquals(CarConnectionService.State.IDLE, coordinator.state.value)
        assertEquals(
            "配对阶段断开应暂停盲目自动重试并提示手动重试",
            context.getString(R.string.status_pairing_failed),
            coordinator.statusMessage.value,
        )
        assertNull(coordinator.pairingSasCode.value)
        assertFalse(coordinator.awaitingPairingConfirmation.value)
    }

    private fun newCoordinator(): CarSessionCoordinator {
        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val writer = CarLogWriter("CarTlsTest") { null }.also { logWriter = it }
        return CarSessionCoordinator(
            context = context,
            scope = scope,
            carPrefs = CarPrefs(InMemoryPrefs()),
            videoDecoder = VideoDecoder(),
            audioPlayer = AudioPlayer(),
            touchSender = CarTouchSender(
                inputConnectionProvider = { null },
                stateProvider = { CarConnectionService.State.IDLE },
                log = { _, _ -> },
            ),
            logWriter = writer,
            appListReceiver = CarAppListReceiver(context),
            adbTrackerProvider = { adbTracker },
            deployVdServer = {},
            updateNotification = {},
            onPhoneStatus = {},
            onPhoneScreenHidden = {},
        )
    }
}
