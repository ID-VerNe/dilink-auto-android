package com.dilinkauto.client.service

import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationStateExtractorTest {

    @Test
    fun `extracts amap chinese turn by turn notification`() {
        val state = NavigationStateExtractor.extract(
            packageName = NavigationStateExtractor.PKG_AMAP,
            title = "200米后左转进入深南大道",
            text = "剩余 15分钟 · 8.5公里",
            nowMs = 1_000L,
        )
        assertNotNull(state)
        assertTrue(state!!.isActive)
        assertEquals(NavigationManeuver.TURN_LEFT, state.maneuver)
        assertEquals("200米", state.distanceText)
        assertEquals("深南大道", state.roadName)
        assertEquals("剩余 15分钟", state.etaText)
        assertEquals(NavigationStateExtractor.PKG_AMAP, state.sourcePackage)
    }

    @Test
    fun `extracts google maps english notification`() {
        val state = NavigationStateExtractor.extract(
            packageName = NavigationStateExtractor.PKG_GOOGLE_MAPS,
            title = "350 m · Turn right onto Market St",
            text = "12 min · 14:35",
            nowMs = 2_000L,
        )
        assertNotNull(state)
        assertEquals(NavigationManeuver.TURN_RIGHT, state!!.maneuver)
        assertEquals("350 m", state.distanceText)
        assertEquals("Market St", state.roadName)
        assertEquals("12 min", state.etaText)
    }

    @Test
    fun `extracts baidu and tencent maps notifications`() {
        val baidu = NavigationStateExtractor.extract(
            packageName = NavigationStateExtractor.PKG_BAIDU_MAPS,
            title = "前方1.2公里掉头",
            text = "约20分钟",
            nowMs = 3_000L,
        )
        assertEquals(NavigationManeuver.UTURN, baidu!!.maneuver)
        assertEquals("1.2公里", baidu.distanceText)

        val tencent = NavigationStateExtractor.extract(
            packageName = NavigationStateExtractor.PKG_TENCENT_MAP,
            title = "500米后进入环岛",
            text = "10分钟",
            nowMs = 4_000L,
        )
        assertEquals(NavigationManeuver.ROUNDABOUT, tencent!!.maneuver)
    }

    @Test
    fun `ignores unsupported packages and empty notifications`() {
        assertNull(
            NavigationStateExtractor.extract(
                packageName = "com.tencent.mm",
                title = "左转",
                text = "200米",
            ),
        )
        assertNull(
            NavigationStateExtractor.extract(
                packageName = NavigationStateExtractor.PKG_AMAP,
                title = "   ",
                text = "",
            ),
        )
    }

    @Test
    fun `throttle deduplicates identical frames and enforces minimum interval`() {
        val throttle = NavigationStateThrottle(minIntervalMs = 1_000L)
        val first = NavigationState(
            isActive = true,
            maneuver = NavigationManeuver.TURN_LEFT,
            distanceText = "200米",
            roadName = "深南大道",
            sourcePackage = NavigationStateExtractor.PKG_AMAP,
            timestampMs = 100L,
        )
        assertTrue(throttle.shouldSend(first, 1_000L))
        throttle.markSent(first, 1_000L)

        // Content identical (only timestamp differs) -> suppressed
        assertFalse(throttle.shouldSend(first.copy(timestampMs = 5_000L), 5_000L))

        // Different content within interval -> suppressed
        val second = first.copy(distanceText = "150米")
        assertFalse(throttle.shouldSend(second, 1_500L))

        // Different content after interval -> allowed
        assertTrue(throttle.shouldSend(second, 2_000L))
        throttle.markSent(second, 2_000L)

        // Active -> inactive transition always allowed immediately
        val inactive = NavigationState.inactive(sourcePackage = NavigationStateExtractor.PKG_AMAP)
        assertTrue(throttle.shouldSend(inactive, 2_100L))
    }
}
