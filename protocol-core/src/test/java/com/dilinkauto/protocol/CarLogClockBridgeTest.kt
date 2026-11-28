package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

/**
 * issue #276：CarLog 跨端时钟基准的纯函数单测。
 *
 * 覆盖偏移换算、负延迟钳制、跨会话重建不串基准、行尾标注、老车机透传。
 * 墙钟格式化器注入确定性实现，避免测试依赖本机时区/真实时间。
 */
class CarLogClockBridgeTest {

    /** 车机握手：开机 1s、墙钟 1_000_000；手机收到时为开机 5s、墙钟 2_000_000。 */
    private fun bridge(formatter: (Long) -> String = { "T$it" }) = CarLogClockBridge(
        carMonoAtBaselineMs = 1_000,
        carWallAtBaselineMs = 1_000_000,
        phoneMonoAtBaselineMs = 5_000,
        phoneWallAtBaselineMs = 2_000_000,
        wallClockFormatter = formatter,
    )

    @Test
    fun `延迟按单调时钟偏移换算，不用两端墙钟相减`() {
        val b = bridge()
        assertEquals(4_000L, b.monoOffsetMs)
        // 车机在 mono=1500 产生，手机在 mono=6200 落盘：真实延迟 700ms。
        assertEquals(700L, b.delayMs(carMonoMs = 1_500, phoneMonoNowMs = 6_200))
        // 若误用墙钟相减会得到 2_000_000-1_000_000 量级的荒谬值；这里钉住不是那个口径。
        assertNotEquals(
            b.phoneWallAtBaselineMs - b.carWallAtBaselineMs,
            b.delayMs(carMonoMs = 1_500, phoneMonoNowMs = 6_200),
        )
    }

    @Test
    fun `负延迟保留符号，不与真 0 混淆`() {
        val b = bridge()
        // 行产生于基准之前 / 采样误差导致的负数，保留符号才能与「真 0」区分（issue #294）。
        assertEquals(-2_800L, b.delayMs(carMonoMs = 5_000, phoneMonoNowMs = 6_200))
        assertEquals(-2_500L, b.delayMs(carMonoMs = 4_000, phoneMonoNowMs = 5_500))
        // 标注行同样带负号，现场 grep `rx=-` 即可定位晶振漂移/采样误差。
        assertEquals(
            "[T2004000][I] early [mono=5000] rx=-2800ms",
            b.annotate("[12:00:00.000][I] early [mono=5000]", phoneMonoNowMs = 6_200),
        )
    }

    @Test
    fun `重复注解幂等`() {
        val b = bridge()
        val once = b.annotate("[12:00:00.000][I] hello [mono=1500]", phoneMonoNowMs = 6_200)
        // 二次调用不得再追加一个 ` rx=`（issue #294）。
        assertEquals(once, b.annotate(once, phoneMonoNowMs = 9_999))
    }

    @Test
    fun `墙钟格式化固定 Locale US，不受系统默认 locale 影响`() {
        val old = Locale.getDefault()
        try {
            // ar-EG 下默认 formatter 会渲染阿拉伯-印度数字，issue 复现正则失配。
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals(
                "00:33:20.500",
                CarLogClockBridge.formatWallClock(2_000_500L, ZoneId.of("UTC")),
            )
        } finally {
            Locale.setDefault(old)
        }
    }

    @Test
    fun `产生时刻换算到手机墙钟`() {
        val b = bridge()
        // 手机墙钟基线 + 车机侧经过的时间：1500-1000=500ms。
        assertEquals(2_000_500L, b.translateWallClockMs(1_500))
    }

    @Test
    fun `行尾标注改写行首时间并追加 rx`() {
        val b = bridge()
        val annotated = b.annotate("[12:00:00.000][I] hello [mono=1500]", phoneMonoNowMs = 6_200)
        assertEquals("[T2000500][I] hello [mono=1500] rx=700ms", annotated)
    }

    @Test
    fun `行首时间戳换算后等于手机侧产生时刻`() {
        val b = bridge(formatter = { ms -> CarLogClockBridge.formatWallClock(ms, ZoneId.of("UTC")) })
        val annotated = b.annotate("[12:00:00.000][W] backlog [mono=1500]", phoneMonoNowMs = 6_200)
        // 2_000_500ms epoch = 00:33:20.500 UTC。
        assertTrue("时间戳必须被换算：$annotated", annotated.startsWith("[00:33:20.500][W] backlog"))
        assertTrue("必须带 rx：$annotated", annotated.endsWith("[mono=1500] rx=700ms"))
    }

    @Test
    fun `老车机没有 mono 尾字段时原样透传`() {
        val b = bridge()
        val legacy = "[12:00:00.000][I] legacy line"
        assertEquals(legacy, b.annotate(legacy, phoneMonoNowMs = 6_200))
    }

    @Test
    fun `行首格式不认识时不改写`() {
        val b = bridge()
        val weird = "no leading timestamp [mono=1500]"
        assertEquals(weird, b.annotate(weird, phoneMonoNowMs = 6_200))
    }

    @Test
    fun `跨会话重建基准后旧偏移不参与换算`() {
        val sessionA = bridge()
        // 车机重启后单调时钟归零：新会话必须用新基准，不能沿用 sessionA 的 4000ms 偏移。
        val sessionB = CarLogClockBridge(
            carMonoAtBaselineMs = 100_000,
            carWallAtBaselineMs = 3_000_000,
            phoneMonoAtBaselineMs = 900_000,
            phoneWallAtBaselineMs = 4_000_000,
        )
        assertEquals(800_000L, sessionB.monoOffsetMs)
        assertEquals(500L, sessionB.delayMs(carMonoMs = 100_500, phoneMonoNowMs = 901_000))
        assertNotEquals(
            sessionA.delayMs(carMonoMs = 100_500, phoneMonoNowMs = 901_000),
            sessionB.delayMs(carMonoMs = 100_500, phoneMonoNowMs = 901_000),
        )
    }

    @Test
    fun `老车机握手不带时钟字段时不建立基准`() {
        // 完全没有单调时钟（老版本）→ 不做换算。
        assertNull(CarLogClockBridge.fromHandshake(0, 0, 5_000, 2_000_000))
        assertNull(CarLogClockBridge.fromHandshake(0, 1_000_000, 5_000, 2_000_000))
        val built = CarLogClockBridge.fromHandshake(1_000, 1_000_000, 5_000, 2_000_000)
        assertEquals(4_000L, built?.monoOffsetMs)
    }

    @Test
    fun `车机没有墙钟时仍按单调时钟建基准`() {
        // 无 RTC 的 ROM：carWall=0 不影响延迟与产生时刻换算（公式不依赖 carWall）。
        val b = CarLogClockBridge.fromHandshake(1_000, 0, 5_000, 2_000_000)
        assertNotNull(b)
        assertEquals(700L, b!!.delayMs(carMonoMs = 1_500, phoneMonoNowMs = 6_200))
        assertEquals(2_000_500L, b.translateWallClockMs(1_500))
        assertNull(b.wallSkewMs)
        assertTrue(b.describe(), b.describe().contains("wallSkew=NA"))
    }

    @Test
    fun `基线行包含反推原始时间所需的字段`() {
        val desc = bridge().describe()
        assertTrue(desc, desc.contains("carMono=1000ms"))
        assertTrue(desc, desc.contains("monoOffset=4000ms"))
        assertTrue(desc, desc.contains("wallSkew=1000000ms"))
    }
}
