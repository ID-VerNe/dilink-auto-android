package com.dilinkauto.server.decoder

/**
 * 音频帧到达间距的窗口统计（issue #536 候选 A），纯逻辑、无 Android 依赖。
 *
 * 为什么需要：实车 2h45m 的 `client.log` 里 `Jitter queue full`（`droppedOldest=3540`）与
 * `starved=3484` 几乎等量、同时发生——只有「到达成簇 + 簇间空档」才会把 16 槽队列同时打满
 * 0 与上限两端，但既有诊断只有累计计数，看不出簇有多大、间隔多长。本类在 `AudioPlayer.onFrame`
 * 入口按到达时刻记帧间间隔，用**固定 6 桶直方图**（只占 6 个 Long，零逐帧分配、有界）回答：
 *
 * - b0（< 5 ms）：同一次唤醒 / 异步派发的成簇帧（#536 修复前 `Connection` 对 AUDIO 逐帧
 *   `scope.launch` 到车机主线程 Looper 并发投递；#536 第二代已改为 Dispatchers.IO 单消费者串行派发）；
 * - b2（15–30 ms）：≈ 正常 1 帧节拍（21.333 ms）；
 * - b4 / b5（≥ 60 / ≥ 150 ms）：簇间空档，直接对应 `starved`（欠载补静音）风险。
 *
 * 线程模型：网络线程 [onFrame]、播放线程 [consumeWindow]（2.5 s 周期行），内部一把锁；
 * 窗口值取走即清零、上一帧时刻保留（跨窗口的第一帧仍记它与上一帧的真实间隔）。
 * 时间由调用方注入（[onFrame] 的 `nowNanos`），单测用假时钟即可覆盖全部桶。
 */
internal class AudioArrivalStats {

    private val lock = Any()
    private var lastArrivalNanos: Long? = null
    private var frames = 0
    private var maxGapMs = 0L
    private val buckets = LongArray(BUCKET_COUNT)

    /** 记一帧到达（网络线程调用；`nowNanos` 用单调时钟，如 `System.nanoTime()`）。 */
    fun onFrame(nowNanos: Long) {
        synchronized(lock) {
            frames++
            val prev = lastArrivalNanos
            lastArrivalNanos = nowNanos
            if (prev != null) {
                val gapMs = ((nowNanos - prev) / NANOS_PER_MS).coerceAtLeast(0L)
                if (gapMs > maxGapMs) maxGapMs = gapMs
                buckets[bucketOf(gapMs)]++
            }
        }
    }

    /** 取走本窗口并清零（不清上一帧时刻，跨窗口间隔算进下一窗口）。 */
    fun consumeWindow(): AudioArrivalWindow = synchronized(lock) {
        val window = AudioArrivalWindow(
            frames = frames,
            maxGapMs = maxGapMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            buckets = buckets.toList(),
        )
        frames = 0
        maxGapMs = 0L
        buckets.fill(0L)
        window
    }

    /** 新会话开始：窗口计数与上一帧时刻全部复位。 */
    fun reset() {
        synchronized(lock) {
            lastArrivalNanos = null
            frames = 0
            maxGapMs = 0L
            buckets.fill(0L)
        }
    }

    private fun bucketOf(gapMs: Long): Int {
        for (i in BUCKET_UPPER_MS.indices) {
            if (gapMs < BUCKET_UPPER_MS[i]) return i
        }
        return BUCKET_COUNT - 1
    }

    companion object {
        /** 间隔 ≤ 该值（毫秒）的到达算「同簇」（b0）。 */
        const val BURST_GAP_MAX_MS = 5L

        /** 直方图桶数：`<5`、`5–14`、`15–29`、`30–59`、`60–149`、`≥150`（毫秒）。 */
        const val BUCKET_COUNT = 6

        private const val NANOS_PER_MS = 1_000_000L

        /** 前 5 个桶的上界（毫秒）：第 i 桶为 `[上界[i-1], 上界[i])`，第 6 桶为 `≥ 上界[4]`。 */
        private val BUCKET_UPPER_MS = longArrayOf(5L, 15L, 30L, 60L, 150L)
    }
}

/**
 * 一个统计窗口（默认 2.5 s，与 `AudioPlayer` 周期行同节奏）内的到达间距快照（issue #536）。
 *
 * [frames] 含窗口内首帧；[buckets] 只统计「有上一帧可比」的间隔，故稳态下
 * `buckets.sum() == frames - 1`（会话首帧 / [AudioArrivalStats.reset] 后首帧除外）。
 */
internal data class AudioArrivalWindow(
    val frames: Int,
    val maxGapMs: Int,
    val buckets: List<Long>,
)

/**
 * 到达间距窗口行（issue #536，2.5 s 一行，`AudioArrival rx` 前缀便于 `grep -F`）：
 *
 * ```
 * AudioArrival rx frames=47 maxGapMs=312 b0=3 b1=5 b2=20 b3=8 b4=9 b5=2
 * ```
 *
 * `b0..b5` 依次对应帧间间隔 `<5`、`5–14`、`15–29`、`30–59`、`60–149`、`≥150` ms。
 * 与 `[AudioPlayer]` 周期行、`AudioDiag rx` 行并列输出，**不改**那两行的既有契约。
 */
internal fun audioArrivalLine(window: AudioArrivalWindow): String {
    val sb = StringBuilder("AudioArrival rx frames=")
    sb.append(window.frames)
    sb.append(" maxGapMs=").append(window.maxGapMs)
    for (i in 0 until AudioArrivalStats.BUCKET_COUNT) {
        sb.append(" b").append(i).append('=').append(window.buckets.getOrElse(i) { 0L })
    }
    return sb.toString()
}
