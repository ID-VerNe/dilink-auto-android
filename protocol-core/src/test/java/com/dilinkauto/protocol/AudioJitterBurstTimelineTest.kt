package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * issue #536 的突发到达时间线与墓碑（纯 JVM，无 Android 依赖）。
 *
 * 实车 2h45m 会话里 `Jitter queue full` 累计丢 3540 帧、`starved` 3484 —— 满与空几乎对称地
 * 同时发生，说明到达是**成簇**的：队列有底仓时一簇突发帧挤进来，旧策略丢最旧（连同马上
 * 要播的队首）→ 播放内容在突发窗口里直接向前跳过 N 帧（每次 21.33 ms 跳剪）。
 *
 * 主场景是脚本化到达时间线「有底仓时来一簇突发」：
 *  - 第 0 拍一次到齐帧 0..15（填满 16 槽）；
 *  - 第 1..8 拍按节拍各消费 1 帧（播出 0..8，队列剩 9..15 共 7 帧）；
 *  - 第 9 拍一次到齐帧 16..31（16 帧突发），之后只消费不到达。
 *
 * 冻结的数字（期望值写字面量，不用被测函数反推）：
 * | 策略 | 容量 | 丢弃 | 欠载拍 | 中段跳变 | 播出序列 |
 * |---|---|---|---|---|---|
 * | DROP_OLDEST（旧默认） | 16 | droppedOldest=7 | 35 | 1（8 → 16） | …8, 16…31 |
 * | DROP_NEWEST | 16 | droppedNewest=7 | 35 | 0 | 0..24 连续 |
 * | DROP_NEWEST + 容量余量 | 24 | 0 | 28 | 0 | 0..31 连续 |
 *
 * 另附重复场景「10 个周期，每周期 60 拍 = 1280 ms」：周期起点到 16 帧、周期第 9 拍到 16 帧
 * （即主场景重复 10 遍，均值 32 帧 / 60 拍 略低于消费节拍，队列每周期都能排空）：
 * DROP_OLDEST 丢 70 帧 / 欠载 350 拍 / 中段跳变 10 次；DROP_NEWEST 丢 70 帧（droppedNewest）/
 * 欠载 350 拍 / 中段跳变 0；容量余量 24 时丢弃 0 / 欠载 280 拍 / 跳变 0。
 */
class AudioJitterBurstTimelineTest {

    /** 一次模拟的结果（全部由 [AudioJitterBuffer] 的公开口径量出来）。 */
    private data class SimResult(
        val droppedOldest: Long,
        val droppedNewest: Long,
        val starved: Int,
        val timelineSkips: Int,
        val polled: List<Int>,
    )

    /**
     * 按到达表 + 固定节拍消费驱动缓冲。
     *
     * `timelineSkips` 只数「两次真实帧之间、中间没有欠载拍」的帧号跳变（且帧号不连续 = 跳过了
     * 真实内容）—— 欠载静音之后的跳变属于自然缺口，不算中段跳剪。
     */
    private fun simulate(
        buffer: AudioJitterBuffer<Int>,
        arrivals: Map<Int, List<Int>>,
        ticks: Int,
    ): SimResult {
        var starved = 0
        var skips = 0
        var lastReal: Int? = null
        var starvedSinceLastReal = false
        val polled = ArrayList<Int>()
        for (tick in 0 until ticks) {
            arrivals[tick]?.forEach { buffer.enqueue(it) }
            val frame = buffer.poll()
            if (frame == null) {
                starved++
                starvedSinceLastReal = true
            } else {
                polled += frame
                val prev = lastReal
                if (prev != null && !starvedSinceLastReal && frame != prev + 1) skips++
                lastReal = frame
                starvedSinceLastReal = false
            }
        }
        return SimResult(buffer.droppedOldest, buffer.droppedNewest, starved, skips, polled)
    }

    /** 有 7 帧底仓（队列 9..15）时来一簇 16 帧突发（16..31）。 */
    private val burstWhileBacklogged: Map<Int, List<Int>> = mapOf(
        0 to (0..15).toList(),
        9 to (16..31).toList(),
    )

    /** 主场景重复 10 遍：每 60 拍一个周期，周期起点到 16 帧、第 9 拍到 16 帧。 */
    private val repeatedBursts: Map<Int, List<Int>> = buildMap {
        var seq = 0
        for (period in 0 until REPEAT_PERIODS) {
            val base = period * REPEAT_PERIOD_TICKS
            put(base, (seq until seq + 16).toList())
            seq += 16
            put(base + 9, (seq until seq + 16).toList())
            seq += 16
        }
    }

    @Test
    fun `legacy drop oldest skips ahead inside the burst window`() {
        // 不传策略 = 旧默认 DROP_OLDEST（协议层公开行为兼容，既有 AudioJitterBufferTest 依赖）
        val buffer = AudioJitterBuffer<Int>(150)
        val r = simulate(buffer, burstWhileBacklogged, ticks = 60)
        assertEquals(1, r.timelineSkips)
        assertEquals(
            listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 16, 17, 18),
            r.polled.take(12),
        )
        assertEquals((0..8).toList() + (16..31).toList(), r.polled)
        assertEquals(7L, r.droppedOldest)
        assertEquals(0L, r.droppedNewest)
        assertEquals(35, r.starved)
    }

    @Test
    fun `drop newest keeps the playback timeline continuous on a burst while queue non-empty`() {
        val buffer = AudioJitterBuffer<Int>(150, AudioJitterOverflowPolicy.DROP_NEWEST)
        val r = simulate(buffer, burstWhileBacklogged, ticks = 60)
        assertEquals(
            "突发窗口内不得跳过仍可播放的帧（旧策略会让播出序列 8 之后直接跳到 16）",
            0,
            r.timelineSkips,
        )
        assertEquals((0..24).toList(), r.polled)
        assertEquals(0L, r.droppedOldest)
        assertEquals(7L, r.droppedNewest)
        assertEquals(35, r.starved)
    }

    @Test
    fun `capacity headroom absorbs the same burst without dropping frames`() {
        // 候选 C：容量与目标水位解耦 —— targetFrames 仍是 8（150 ms 起播水位不变），只加突发余量。
        val buffer = AudioJitterBuffer<Int>(
            150,
            AudioJitterOverflowPolicy.DROP_NEWEST,
            capacityFrames = 24,
        )
        assertEquals(8, buffer.targetFrames)
        assertEquals(24, buffer.capacity)
        val r = simulate(buffer, burstWhileBacklogged, ticks = 60)
        assertEquals(0L, r.droppedOldest)
        assertEquals(0L, r.droppedNewest)
        assertEquals(0, r.timelineSkips)
        assertEquals(28, r.starved)
        assertEquals((0..31).toList(), r.polled)
    }

    @Test
    fun `repeated burst sequence bounds drops starved and skips under each policy`() {
        val ticks = REPEAT_PERIODS * REPEAT_PERIOD_TICKS

        val legacy = AudioJitterBuffer<Int>(150)
        val legacyResult = simulate(legacy, repeatedBursts, ticks)
        assertEquals(70L, legacyResult.droppedOldest)
        assertEquals(0L, legacyResult.droppedNewest)
        assertEquals(350, legacyResult.starved)
        assertEquals(10, legacyResult.timelineSkips)

        val newest = AudioJitterBuffer<Int>(150, AudioJitterOverflowPolicy.DROP_NEWEST)
        val newestResult = simulate(newest, repeatedBursts, ticks)
        assertEquals(0L, newestResult.droppedOldest)
        assertEquals(70L, newestResult.droppedNewest)
        // 欠载拍数守恒（损失总量不变）：差别只在跳变形态——旧策略 10 次中段跳剪，新策略 0 次
        assertEquals(350, newestResult.starved)
        assertEquals(0, newestResult.timelineSkips)

        val headroom = AudioJitterBuffer<Int>(
            150,
            AudioJitterOverflowPolicy.DROP_NEWEST,
            capacityFrames = 24,
        )
        val headroomResult = simulate(headroom, repeatedBursts, ticks)
        assertEquals(0L, headroomResult.droppedOldest)
        assertEquals(0L, headroomResult.droppedNewest)
        assertEquals(280, headroomResult.starved)
        assertEquals(0, headroomResult.timelineSkips)
    }

    private companion object {
        /** 重复场景的周期（拍）：60 拍 ≈ 1280 ms（每周期内队列可排空回 0）。 */
        const val REPEAT_PERIOD_TICKS = 60

        /** 重复周期数（共 600 拍 ≈ 12.8 s 的注入时间线）。 */
        const val REPEAT_PERIODS = 10
    }
}
