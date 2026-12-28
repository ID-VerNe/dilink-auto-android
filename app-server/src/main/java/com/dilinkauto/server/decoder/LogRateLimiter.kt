package com.dilinkauto.server.decoder

/**
 * 微重同步丢弃日志的限流键与断链 `src=` 标识（issue #535）。
 *
 * 前四个同时是四处限流条件（丢弃行里的 `src=`）；`resyncRecv` / `feedSkip` 只发生在
 * 已经 `awaitingIdr` 之后，不会成为新断链的触发源，只出现在各自的丢弃行里。
 * `inputFail` / `linkGap` / `coldStart` 是 `noteGap()` 的另外几个真实调用点。
 */
internal const val DIAG_SRC_FEED_SKIP = "feedSkip"
internal const val DIAG_SRC_RESYNC_RECV = "resyncRecv"
internal const val DIAG_SRC_QUEUE_EVICT = "queueEvict"
internal const val DIAG_SRC_QUEUE_FULL_P = "queueFullP"
internal const val DIAG_SRC_INPUT_FAIL = "inputFail"
internal const val DIAG_SRC_LINK_GAP = "linkGap"
internal const val DIAG_SRC_COLD_START = "coldStart"
internal const val DIAG_SRC_UNKNOWN = "unknown"

/**
 * 诊断日志的时间窗口限流器（issue #535）。
 *
 * 背景：微重同步的丢弃日志原来用「计数取模 / 小计数」决定是否打印
 * （`<= 5 || % 60 == 0`），现场 13 次参考链断裂对应的 drops 累计值（16 → 251）
 * 全部落进 `>N && %M != 0` 的缝隙里：`Queue full` / `Resync dropped` 原始行零条，
 * 只能靠累计数反推。计数取模还有第二个毛病 —— 每个条件各自一套阈值，没法回答
 * 「这段时间到底被吞了多少条」。
 *
 * 这里改成时间窗口：每个条件（key）在 [windowMs] 内最多放行 1 条，放行时通过
 * [Decision.suppressed] 带上自上次放行以来被吞掉的条数，让「没刷屏」与「确实丢了
 * 多少」在同一行里都能看见。窗口判定只看相邻两次放行的间隔（≥ 1s 才再放行），
 * 不是固定时间桶，所以跨秒到达的每次丢弃都会各自留痕。
 *
 * 时间由调用方注入（生产用 `System.nanoTime()`，单调且本地单测下也会推进），便于
 * 单测确定性推进窗口。线程模型：`VideoDecoder` 的丢弃点分布在网络线程与喂帧线程，
 * 所有读写都在 `synchronized(this)` 内。
 */
internal class LogRateLimiter(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long,
) {

    /**
     * 一次事件判决。
     *
     * @property shouldLog 本次是否放行打印。
     * @property suppressed 仅当 [shouldLog] 为 true 时有意义：自上次放行以来被本窗口
     *   吞掉的同条件事件条数（首条为 0）。
     */
    data class Decision(val shouldLog: Boolean, val suppressed: Long)

    private val lastLogAtMs = HashMap<String, Long>()
    private val suppressed = HashMap<String, Long>()

    /** 记录一次事件并判决是否放行；未放行时只累加 [suppressed]。 */
    @Synchronized
    fun onEvent(key: String): Decision {
        val now = clock()
        val last = lastLogAtMs[key]
        // now < last：时钟回退/重置，当作新窗口放行，避免该条件永久静默。
        if (last == null || now < last || now - last >= windowMs) {
            val swallowed = suppressed[key] ?: 0L
            suppressed[key] = 0L
            lastLogAtMs[key] = now
            return Decision(shouldLog = true, suppressed = swallowed)
        }
        suppressed[key] = (suppressed[key] ?: 0L) + 1L
        return Decision(shouldLog = false, suppressed = 0L)
    }

    /** 会话边界（`VideoDecoder.start()`）复位：每个条件重新从「首条立即放行」起算。 */
    @Synchronized
    fun reset() {
        lastLogAtMs.clear()
        suppressed.clear()
    }

    companion object {
        /** 同一条件相邻两条日志的最小间隔：issue #535 要求的 ≥1s。 */
        const val DEFAULT_WINDOW_MS = 1_000L
    }
}
