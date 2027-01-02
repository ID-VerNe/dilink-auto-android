package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.res.Resources
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.server.R
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 验证手动连接端点仅在 `HANDSHAKE_RESPONSE` 成功后持久化，取消/失败/断线时清空且不污染历史记录；
 * 同时验证握手响应更新 `vdSize` 状态流。
 */
class CarSessionCoordinatorManualConnectTest {

    private class FakeStringContext : ContextWrapper(null) {
        private val fakeRes = object : Resources(null, null, null) {
            override fun getString(id: Int): String = when (id) {
                R.string.status_connecting -> "Connecting"
                R.string.status_connect_cancelled -> "Cancelled"
                R.string.status_connected -> "Connected"
                else -> "res#$id"
            }

            override fun getString(id: Int, vararg formatArgs: Any?): String =
                "res#$id(${formatArgs.joinToString()})"
        }

        override fun getResources(): Resources = fakeRes
    }

    @Test
    fun connectManual_defersPersistenceUntilHandshakeResponseAndUpdatesVdSize() {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val remembered = mutableListOf<String>()

        try {
            wireMinimalCoordinator(coordinator, adbTracker, testScope)
            coordinator.manualEndpointRememberer = { remembered += it }
            // 暂不打开真实连接，先直接设置待持久化端点以模拟 connectManual 启动后等待握手
            coordinator.pendingManualEndpoint = "192.168.43.10:19876"
            assertTrue("握手成功前不应提前写入 last_manual_ip", remembered.isEmpty())

            val response = HandshakeResponse(
                accepted = true,
                deviceName = "Pixel 9",
                displayWidth = 1600,
                displayHeight = 900,
                vdDpi = 240,
                sessionAuthToken = VdSessionAuth.newAuthToken(),
            )
            val frame = FrameCodec.Frame(
                channel = Channel.CONTROL,
                messageType = ControlMsg.HANDSHAKE_RESPONSE,
                payload = response.encode(),
            )
            val method = CarSessionCoordinator::class.java.getDeclaredMethod(
                "handleControlFrame",
                FrameCodec.Frame::class.java,
            )
            method.isAccessible = true
            method.invoke(coordinator, frame)

            assertEquals(listOf("192.168.43.10:19876"), remembered)
            assertNull("持久化后应清空 pendingManualEndpoint", coordinator.pendingManualEndpoint)
            assertEquals(1600 to 900, coordinator.vdSize.value)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun cancelConnect_clearsPendingManualEndpointWithoutPersisting() {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val remembered = mutableListOf<String>()

        try {
            wireMinimalCoordinator(coordinator, adbTracker, testScope)
            setField(coordinator, "_state", MutableStateFlow(CarConnectionService.State.CONNECTING))
            coordinator.manualEndpointRememberer = { remembered += it }
            coordinator.pendingManualEndpoint = "192.168.43.88"

            coordinator.cancelConnect()

            assertNull("取消连接后应清空 pendingManualEndpoint", coordinator.pendingManualEndpoint)
            assertTrue("取消连接不得写入 last_manual_ip", remembered.isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun connectManual_setsPendingEndpointAndDoesNotPersistBeforeHandshake() {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val remembered = mutableListOf<String>()
        val blocker = Job()

        try {
            wireMinimalCoordinator(coordinator, adbTracker, testScope)
            coordinator.manualEndpointRememberer = { remembered += it }
            coordinator.connectionOpener = { _, _, _ ->
                blocker.join()
                throw java.io.IOException("aborted")
            }

            coordinator.connectManual("192.168.43.20", Ports.DEFAULT_PORT)

            assertEquals("192.168.43.20", coordinator.pendingManualEndpoint)
            assertTrue("发起手动连接时不应提前保存 IP", remembered.isEmpty())

            coordinator.cancelConnect()
            assertNull(coordinator.pendingManualEndpoint)
            assertTrue(remembered.isEmpty())
        } finally {
            blocker.cancel()
            testScope.cancel()
        }
    }

    private fun wireMinimalCoordinator(
        coordinator: CarSessionCoordinator,
        adbTracker: CarAdbTracker,
        testScope: CoroutineScope,
    ) {
        val prefs = InMemoryPrefs()
        val carPrefs = CarPrefs(prefs)
        setField(adbTracker, "log", { _: String, _: String -> })
        setField(coordinator, "context", FakeStringContext())
        setField(coordinator, "scope", testScope)
        setField(coordinator, "carPrefs", carPrefs)
        setField(coordinator, "logWriter", CarLogWriter("test-manual") { null })
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(coordinator, "audioExecutor", Executors.newSingleThreadExecutor())
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "deployVdServer", { })
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
        setField(coordinator, "surfaceWait", SurfaceWaitLogger())
        setField(
            coordinator,
            "viewportGate",
            ViewportRehandshakeGate(
                debounceMs = 700,
                schedule = { _, _ -> ViewportRehandshakeGate.Cancelable { } },
                request = { },
                isInFlight = { false },
            ),
        )
        setField(coordinator, "_state", MutableStateFlow(CarConnectionService.State.IDLE))
        setField(coordinator, "_statusMessage", MutableStateFlow(""))
        setField(
            coordinator,
            "_connectionFeedback",
            MutableStateFlow<ConnectionFeedbackState>(ConnectionFeedbackState.Idle),
        )
        setField(coordinator, "_videoReady", MutableStateFlow(false))
        setField(coordinator, "_videoRecoveryAlert", MutableStateFlow<VideoRecoveryAlert?>(null))
        setField(coordinator, "_phoneName", MutableStateFlow(""))
        setField(coordinator, "_phoneAudioSupported", MutableStateFlow(false))
        setField(coordinator, "_phoneTextInputSupported", MutableStateFlow(false))
        setField(coordinator, "_phoneNavigationSupported", MutableStateFlow(false))
        setField(coordinator, "_navigationState", MutableStateFlow<com.dilinkauto.protocol.NavigationState?>(null))
        setField(coordinator, "_textInputState", MutableStateFlow(0))
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "_effectiveVdDpi", MutableStateFlow(0))
        setField(coordinator, "_effectiveVdSafeMaxDpi", MutableStateFlow(0))
        setField(coordinator, "_vdSize", MutableStateFlow(1408 to 792))
        setField(coordinator, "_pairingSasCode", MutableStateFlow<String?>(null))
        setField(coordinator, "vdWidth", 1408)
        setField(coordinator, "vdHeight", 792)
        setField(coordinator, "vdServerJarPath", "/data/local/tmp/vd.jar")
        setField(coordinator, "vdServerJarSha256", "")
        setField(coordinator, "handshakeAllowedPackages", emptySet<String>())
        setField(coordinator, "sessionAuthToken", "")
        setField(coordinator, "handshakeLifecycleToken", "")
    }
}
