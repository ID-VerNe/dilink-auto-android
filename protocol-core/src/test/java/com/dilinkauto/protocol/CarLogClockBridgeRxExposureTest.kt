package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `CarLogClockBridge.annotate` 把算出的 `rx=` 延迟暴露给调用方（issue #533）。
 *
 * 手机侧 `CarLog rx > 2000ms` 触发现场快照时需要这个值；从 `annotate` 直接带出来，
 * 不必回头解析日志文本。原样返回（无 `[mono]` / 已带 ` rx=`）时必须清空，
 * 否则上一行的旧延迟会被算到下一行头上。
 */
class CarLogClockBridgeRxExposureTest {

    private fun bridge() = CarLogClockBridge(
        carMonoAtBaselineMs = 10_000L,
        carWallAtBaselineMs = 1_700_000_000_000L,
        phoneMonoAtBaselineMs = 20_000L,
        phoneWallAtBaselineMs = 1_700_000_000_500L,
        wallClockFormatter = { "12:00:00.000" },
    )

    @Test
    fun `annotate 暴露本次算出的延迟并保留符号`() {
        val bridge = bridge()
        assertNull("未调用前没有值", bridge.lastAnnotatedDelayMs)
        bridge.annotate("[12:00:01.000][I] hello [mono=11000]", phoneMonoNowMs = 23_500L)
        assertEquals(2_500L, bridge.lastAnnotatedDelayMs)
        bridge.annotate("[12:00:01.000][I] jitter [mono=11000]", phoneMonoNowMs = 20_000L)
        assertEquals("负延迟保留符号", -1_000L, bridge.lastAnnotatedDelayMs)
    }

    @Test
    fun `原样返回的行不留下旧延迟`() {
        val bridge = bridge()
        bridge.annotate("[12:00:01.000][I] hello [mono=11000]", phoneMonoNowMs = 23_500L)
        assertEquals(2_500L, bridge.lastAnnotatedDelayMs)
        bridge.annotate("[12:00:01.000][I] already [mono=11000] rx=5ms", phoneMonoNowMs = 30_000L)
        assertNull("幂等分支必须清空", bridge.lastAnnotatedDelayMs)
        bridge.annotate("[12:00:01.000][I] hello [mono=11000]", phoneMonoNowMs = 23_500L)
        bridge.annotate("老车机没有 mono 标记的行", phoneMonoNowMs = 30_000L)
        assertNull("无 mono 标记必须清空", bridge.lastAnnotatedDelayMs)
    }
}
