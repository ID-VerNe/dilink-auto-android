package com.dilinkauto.server.service

import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.SyncRequestGate
import com.dilinkauto.protocol.VideoConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 持续黑屏自动重建触顶后的定向恢复状态机单测：
 * 1. `blackScreenRebuilds` 达到上限（2）后发布 `videoRecoveryAlert`，不再无限静默重建；
 * 2. 手动 `requestSyncFrame("user_manual")` 仍严格经过共享 `syncRequestGate` 限流；
 * 3. `dismissVideoRecoveryAlert()` 仅清除告警不断开会话；
 * 4. `reconnectForBlackScreen()` 清除告警并归零 `blackScreenRebuilds`。
 */
class BlackScreenRecoveryCoordinatorTest {

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateInstance(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun getField(obj: Any, name: String): Any? {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                return f.get(obj)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun createCoordinator(): CarSessionCoordinator {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val alertFlow = MutableStateFlow<VideoRecoveryAlert?>(null)
        val ignoreHandler = CoroutineExceptionHandler { _, _ -> }
        setField(coordinator, "scope", CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ignoreHandler))
        setField(coordinator, "_state", MutableStateFlow(CarConnectionService.State.STREAMING))
        setField(coordinator, "_videoRecoveryAlert", alertFlow)
        setField(coordinator, "videoRecoveryAlert", alertFlow)
        setField(coordinator, "handshakeDone", true)
        setField(coordinator, "reHandshakeInFlight", false)
        setField(coordinator, "blackScreenRecoveryInFlight", false)
        setField(coordinator, "blackScreenRebuilds", 0)
        setField(coordinator, "logWriter", CarLogWriter("test-black-screen") { null })
        setField(
            coordinator,
            "syncRequestGate",
            AtomicReference(
                SyncRequestGate(
                    windowMs = VideoConfig.SYNC_FRAME_REQUEST_WINDOW_MS,
                    maxPerWindow = VideoConfig.SYNC_FRAME_REQUEST_MAX_PER_WINDOW,
                ),
            ),
        )
        return coordinator
    }

    @Test
    fun `rebuild limit emits videoRecoveryAlert and dismiss clears without disconnecting`() {
        val coordinator = createCoordinator()
        setField(coordinator, "blackScreenRebuilds", CarConnectionService.MAX_BLACK_SCREEN_REBUILDS)

        coordinator.handleSustainedBlackScreen()

        val alert = coordinator.videoRecoveryAlert.value
        assertNotNull("达到自动重建上限后必须发布 videoRecoveryAlert", alert)
        assertEquals(CarConnectionService.MAX_BLACK_SCREEN_REBUILDS, alert!!.rebuildCount)
        assertEquals(CarConnectionService.MAX_BLACK_SCREEN_REBUILDS, alert.maxRebuilds)
        assertEquals(CarConnectionService.MAX_BLACK_SCREEN_REBUILDS, getField(coordinator, "blackScreenRebuilds"))

        coordinator.dismissVideoRecoveryAlert()
        assertNull("点击继续观看后必须清除告警", coordinator.videoRecoveryAlert.value)
        assertEquals(
            "点击继续观看不得断开会话",
            CarConnectionService.State.STREAMING,
            (getField(coordinator, "_state") as MutableStateFlow<*>).value,
        )
    }

    @Test
    fun `requestSyncFrame honors syncRequestGate for user_manual refresh`() {
        val coordinator = createCoordinator()
        val fakeConn = allocateInstance(Connection::class.java)
        setField(fakeConn, "connected", AtomicBoolean(true))
        setField(coordinator, "controlConnection", fakeConn)

        // 窗口内允许最多 SYNC_FRAME_REQUEST_MAX_PER_WINDOW (2) 次，第 3 次必须被闸门拦截返回 false
        assertTrue(coordinator.requestSyncFrame("user_manual"))
        assertTrue(coordinator.requestSyncFrame("user_manual"))
        assertFalse("连续第 3 次手动刷新必须受 syncRequestGate 限流", coordinator.requestSyncFrame("user_manual"))
    }

    @Test
    fun `reconnectForBlackScreen resets blackScreenRebuilds and clears alert`() {
        val coordinator = createCoordinator()
        setField(coordinator, "blackScreenRebuilds", CarConnectionService.MAX_BLACK_SCREEN_REBUILDS)
        coordinator.handleSustainedBlackScreen()
        assertNotNull(coordinator.videoRecoveryAlert.value)

        // 控制连接不可用时走重连路径；这里只验证重连入口先归零计数并清除告警
        setField(coordinator, "controlConnection", null)
        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(coordinator, "carPrefs", allocateInstance(CarPrefs::class.java))
        setField(
            coordinator,
            "_connectionFeedback",
            MutableStateFlow<ConnectionFeedbackState>(ConnectionFeedbackState.Idle),
        )

        runCatching { coordinator.reconnectForBlackScreen() }

        assertNull("重新连接入口必须清除 videoRecoveryAlert", coordinator.videoRecoveryAlert.value)
        assertEquals("重新连接入口必须归零 blackScreenRebuilds", 0, getField(coordinator, "blackScreenRebuilds"))
    }
}
