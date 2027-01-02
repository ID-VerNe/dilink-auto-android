package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.LauncherConfigMessage
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机同步启动器配置帧解析与首次连接默认启动应用自动拉起策略单测。
 */
class StartupAppAutoLaunchTest {

    private fun newCoordinator(
        state: CarConnectionService.State = CarConnectionService.State.CONNECTED,
        phoneName: String = "Pixel 9",
        allowedPackages: Set<String> = emptySet(),
    ): CarSessionCoordinator {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val coordinator = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, CarSessionCoordinator::class.java) as CarSessionCoordinator

        fun setField(name: String, value: Any?) {
            val f = CarSessionCoordinator::class.java.getDeclaredField(name).apply { isAccessible = true }
            f.set(coordinator, value)
        }

        setField("logWriter", CarLogWriter("test-startup", { 0L }, { null }))
        setField("_state", MutableStateFlow(state))
        setField("_phoneName", MutableStateFlow(phoneName))
        setField("_syncedLauncherOrder", MutableStateFlow<List<String>>(emptyList()))
        setField("_autoResumedApp", MutableSharedFlow<String>(extraBufferCapacity = 4))
        setField("handshakeAllowedPackages", allowedPackages)
        setField("monoClockMsProvider", { 20_000L })
        setField("startupAutoLaunchConsumed", false)
        setField("syncedDefaultStartupPackage", null)
        setField("pendingReconnectSnapshot", null)
        return coordinator
    }

    @Test
    fun `decodes valid LAUNCHER_CONFIG and ignores malformed payload`() {
        val coordinator = newCoordinator()
        val msg = LauncherConfigMessage(
            orderedPackages = listOf("com.autonavi.minimap", "com.netease.cloudmusic"),
            defaultStartupPackage = "com.autonavi.minimap",
        )
        coordinator.handleDataFrame(
            FrameCodec.Frame(Channel.DATA, DataMsg.LAUNCHER_CONFIG, msg.encode()),
            0L,
        )
        assertEquals(listOf("com.autonavi.minimap", "com.netease.cloudmusic"), coordinator.syncedLauncherOrder.value)
        assertEquals("com.autonavi.minimap", coordinator.syncedDefaultStartupPackage)

        // 畸形帧直接丢弃，不覆盖已同步状态
        coordinator.handleDataFrame(
            FrameCodec.Frame(Channel.DATA, DataMsg.LAUNCHER_CONFIG, byteArrayOf(0x00, 0x05)),
            0L,
        )
        assertEquals(listOf("com.autonavi.minimap", "com.netease.cloudmusic"), coordinator.syncedLauncherOrder.value)
        assertEquals("com.autonavi.minimap", coordinator.syncedDefaultStartupPackage)
    }

    @Test
    fun `auto launches default startup app once on fresh connect`() {
        val coordinator = newCoordinator(
            state = CarConnectionService.State.CONNECTED,
            allowedPackages = setOf("com.autonavi.minimap", "com.netease.cloudmusic"),
        )
        coordinator.syncedDefaultStartupPackage = "com.autonavi.minimap"

        val launched = coordinator.tryConsumeStartupAutoLaunch(
            setOf("com.autonavi.minimap", "com.netease.cloudmusic"),
        )
        assertEquals("com.autonavi.minimap", launched)
        assertTrue(coordinator.startupAutoLaunchConsumed)

        // 同会话内再次调用不会重复自动拉起
        assertNull(
            coordinator.tryConsumeStartupAutoLaunch(
                setOf("com.autonavi.minimap", "com.netease.cloudmusic"),
            ),
        )
    }

    @Test
    fun `reconnect continuity within 2 minutes takes precedence over default startup app`() {
        val coordinator = newCoordinator(
            state = CarConnectionService.State.CONNECTED,
            phoneName = "Pixel 9",
            allowedPackages = setOf("com.autonavi.minimap", "com.netease.cloudmusic"),
        )
        coordinator.syncedDefaultStartupPackage = "com.autonavi.minimap"
        coordinator.pendingReconnectSnapshot = ReconnectAppSnapshot(
            packageName = "com.netease.cloudmusic",
            phoneName = "Pixel 9",
            capturedAtMonoMs = 10_000L,
        )

        val available = setOf("com.autonavi.minimap", "com.netease.cloudmusic")
        coordinator.onAppListUpdated(available)

        // 短时断连恢复快照已消费并抑制同会话默认启动应用
        assertNull(coordinator.pendingReconnectSnapshot)
        assertTrue(coordinator.startupAutoLaunchConsumed)
        assertNull(coordinator.tryConsumeStartupAutoLaunch(available))
    }

    @Test
    fun `rejects invalid or unavailable default startup package`() {
        val coordinator = newCoordinator(
            state = CarConnectionService.State.CONNECTED,
            allowedPackages = setOf("com.autonavi.minimap"),
        )
        coordinator.syncedDefaultStartupPackage = "bad;pkg"
        assertNull(coordinator.tryConsumeStartupAutoLaunch(setOf("com.autonavi.minimap")))
        assertTrue(coordinator.startupAutoLaunchConsumed)

        // 重置消费标记后测试不在白名单/可用列表的包
        coordinator.startupAutoLaunchConsumed = false
        coordinator.syncedDefaultStartupPackage = "com.other.app"
        assertNull(coordinator.tryConsumeStartupAutoLaunch(setOf("com.autonavi.minimap")))
        assertTrue(coordinator.startupAutoLaunchConsumed)
    }

    @Test
    fun `does not consume startup auto launch before session is connected`() {
        val coordinator = newCoordinator(state = CarConnectionService.State.CONNECTING)
        coordinator.syncedDefaultStartupPackage = "com.autonavi.minimap"

        assertNull(coordinator.tryConsumeStartupAutoLaunch(setOf("com.autonavi.minimap")))
        assertFalse(coordinator.startupAutoLaunchConsumed)
    }
}
