package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内存级短时断连续接策略（[ReconnectContinuityPolicy]）与导航状态帧接收单测。
 */
class ReconnectContinuityPolicyTest {

    private val samplePackages = setOf(
        "com.autonavi.minimap",
        "com.netease.cloudmusic",
    )

    @Test
    fun `restores foreground app when same phone reconnects within 2 minutes`() {
        val snapshot = ReconnectAppSnapshot(
            packageName = "com.autonavi.minimap",
            phoneName = "Pixel 9",
            capturedAtMonoMs = 10_000L,
        )
        assertTrue(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = snapshot,
                currentPhoneName = "Pixel 9",
                nowMonoMs = 10_000L + 60_000L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
    }

    @Test
    fun `does not restore when snapshot expired beyond 2 minutes`() {
        val snapshot = ReconnectAppSnapshot(
            packageName = "com.autonavi.minimap",
            phoneName = "Pixel 9",
            capturedAtMonoMs = 10_000L,
        )
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = snapshot,
                currentPhoneName = "Pixel 9",
                nowMonoMs = 10_000L + ReconnectContinuityPolicy.DEFAULT_EXPIRY_MS + 1L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
    }

    @Test
    fun `does not restore when connected phone differs`() {
        val snapshot = ReconnectAppSnapshot(
            packageName = "com.autonavi.minimap",
            phoneName = "Pixel 9",
            capturedAtMonoMs = 10_000L,
        )
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = snapshot,
                currentPhoneName = "Xiaomi 15",
                nowMonoMs = 20_000L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
    }

    @Test
    fun `does not restore when app missing from app list or allowlist`() {
        val snapshot = ReconnectAppSnapshot(
            packageName = "com.autonavi.minimap",
            phoneName = "Pixel 9",
            capturedAtMonoMs = 10_000L,
        )
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = snapshot,
                currentPhoneName = "Pixel 9",
                nowMonoMs = 20_000L,
                availablePackages = emptySet(),
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = snapshot,
                currentPhoneName = "Pixel 9",
                nowMonoMs = 20_000L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.netease.cloudmusic"),
            ),
        )
    }

    @Test
    fun `does not restore when snapshot is null or blank`() {
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = null,
                currentPhoneName = "Pixel 9",
                nowMonoMs = 20_000L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
        assertFalse(
            ReconnectContinuityPolicy.shouldRestoreApp(
                snapshot = ReconnectAppSnapshot("", "Pixel 9", 10_000L),
                currentPhoneName = "Pixel 9",
                nowMonoMs = 20_000L,
                availablePackages = samplePackages,
                allowedPackages = setOf("com.autonavi.minimap"),
            ),
        )
    }

    @Test
    fun `coordinator decodes valid navigation state frame and ignores malformed payload`() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val coordinator = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, CarSessionCoordinator::class.java) as CarSessionCoordinator

        fun setField(name: String, value: Any?) {
            val f = CarSessionCoordinator::class.java.getDeclaredField(name).apply { isAccessible = true }
            f.set(coordinator, value)
        }

        val navFlow = MutableStateFlow<NavigationState?>(null)
        setField("logWriter", CarLogWriter("test-nav", { 0L }, { null }))
        setField("mediaSessionGeneration", 0L)
        setField("_navigationState", navFlow)

        val activeNav = NavigationState(
            isActive = true,
            maneuver = NavigationManeuver.TURN_LEFT,
            distanceText = "200m",
            roadName = "Main St",
            etaText = "12 min",
            sourcePackage = "com.autonavi.minimap",
            timestampMs = 1_700_000_000_000L,
        )
        coordinator.handleDataFrame(
            FrameCodec.Frame(Channel.DATA, DataMsg.NAVIGATION_STATE, activeNav.encode()),
            0L,
        )
        assertNotNull(navFlow.value)
        assertEquals(activeNav, navFlow.value)

        // Malformed payload must be dropped without crashing or overwriting active state
        coordinator.handleDataFrame(
            FrameCodec.Frame(Channel.DATA, DataMsg.NAVIGATION_STATE, byteArrayOf(0x01, 0x02)),
            0L,
        )
        assertEquals(activeNav, navFlow.value)

        // Inactive navigation state clears to null
        coordinator.handleDataFrame(
            FrameCodec.Frame(
                Channel.DATA,
                DataMsg.NAVIGATION_STATE,
                NavigationState.inactive("com.autonavi.minimap", 1_700_000_001_000L).encode(),
            ),
            0L,
        )
        assertNull(navFlow.value)
    }
}
