package com.dilinkauto.vdserver

import com.dilinkauto.protocol.FrameRateBudget
import java.util.Locale

/**
 * 活跃窗口「`W [Fps] target N not reached`」告警的归因与字段拆分（issue #539）。
 *
 * 背景：`vd-server.log` 告警行只有 `newFps / winMs / winFrames / winTicks`，而同一窗口的
 * 周期行其实已有 `mpixPerSec / tex / cb / winIdle / winKeepAlive / winTexUpdates / winCb`，
 * 告警里却看不到 —— 无法区分「内容没变 / VD 交付不到目标（空闲或刷新率请求未兑现）」与
 * 「合成 / 编码跟不上」。这里把三段链路摆进同一条 W 行并给出 [Cause]：
 *
 *  - 回调（`onFrameAvailable`）→ 纹理（`updateTexImage`）：回调显著多于纹理 = 新帧到了但管线
 *    没来得及消费（[Cause.CONSUME_LAG]）；
 *  - 纹理 → 已发帧：纹理显著多于编码输出 = 合成出来了但编码 / 排空跟不上（[Cause.ENCODE_LAG]）；
 *  - 回调被全部消费、但回调数仍不到目标帧数的 90%：瓶颈在 VD / SurfaceFlinger 交付侧
 *    （[Cause.SOURCE_LIMITED]）—— 要么内容没变（静止画面，`winIdle` 占比高），要么
 *    `VirtualDisplayCreator` 的刷新率请求（兜底 `Surface.setFrameRate`）没有被采纳。
 *
 * 口径与 `pipelineStatLine` 一致：全部用本窗口增量 + 墙钟 `winMs`；活跃窗口判定
 * [isActiveWindow] 原样沿用 `activeEnough` 公式（`winIdle × 2 ≤ winTicks`），不改变任何
 * 触发阈值或计数逻辑，只补诊断输出。
 */
internal object FpsMissDiagnostics {

    /** 活跃窗口「target N not reached」的归因。 */
    enum class Cause(val label: String) {
        /** 回调被消费完，但交付的新帧率不到目标 90%：内容没变，或 VD / SF 刷新节奏低于请求。 */
        SOURCE_LIMITED("source-limited"),

        /** 回调显著多于 `updateTexImage`：新帧到达了但管线没来得及取（合成 / 交换跟不上）。 */
        CONSUME_LAG("consume-lag"),

        /** 新纹理显著多于已发帧：合成出来了但编码 / 排空跟不上。 */
        ENCODE_LAG("encode-lag"),

        /** 三段各有少量损失、没有单点显著积压。 */
        MIXED("mixed"),
    }

    /** 积压判定阈值：目标帧数的 10%，至少 2 帧（容忍回调与消费跨拍、编码输出认领滞后）。 */
    private const val BACKLOG_RATIO = 0.1
    private const val MIN_BACKLOG_FRAMES = 2.0
    private const val MILLIS_PER_SECOND = 1000.0

    /**
     * 本窗口是否算「活跃」窗口（issue #203 的 `activeEnough`，issue #539 抽成纯函数便于钉边界）。
     *
     * 与原内联表达式 `win.ticks > 0 && win.idleSkips * 2 <= win.ticks` 完全等价：静止画面里
     * 多数拍被 idleSkip 短路（没有内容可发），不算帧率不达标；恰好一半跳过仍算活跃。
     */
    fun isActiveWindow(win: PipelineWindow): Boolean = win.ticks > 0L && win.idleSkips * 2L <= win.ticks

    /**
     * 给不达标的活跃窗口归因（issue #539 候选 B）。
     *
     * 判定顺序（先看链路里有没有积压，再看源头够不够）：
     *  1. `winCb - winTexUpdates > slack` → [Cause.CONSUME_LAG]；
     *  2. `winTexUpdates - winFrames > slack` → [Cause.ENCODE_LAG]；
     *  3. `winCb < 本窗口目标帧数 × 0.9`（沿用 [FrameRateBudget.ACHIEVED_TOLERANCE]）→
     *     [Cause.SOURCE_LIMITED]；
     *  4. 其余 → [Cause.MIXED]。
     *
     * 实车日志回放（`debug-logs/live-20261119-1713/vd-server.log:1827` 窗口：`winCb=66`、
     * `winTexUpdates=66`、`winTicks=120`、`winIdle=54`、`winMs=4000`、target 30）落在
     * [Cause.SOURCE_LIMITED]：回调被全部消费、管线没积压，是 VD / SF 只交付 16.5 帧/s。
     */
    fun classify(win: PipelineWindow, targetFps: Int): Cause {
        if (targetFps <= 0 || win.windowMs <= 0L) return Cause.MIXED
        val expected = targetFps.toDouble() * win.windowMs / MILLIS_PER_SECOND
        val slack = maxOf(MIN_BACKLOG_FRAMES, expected * BACKLOG_RATIO)
        return when {
            (win.callbacks - win.texUpdates).toDouble() > slack -> Cause.CONSUME_LAG
            (win.texUpdates - win.frames).toDouble() > slack -> Cause.ENCODE_LAG
            win.callbacks < expected * FrameRateBudget.ACHIEVED_TOLERANCE -> Cause.SOURCE_LIMITED
            else -> Cause.MIXED
        }
    }

    /**
     * 组装 `W [Fps] target N not reached` 告警行（issue #539）。
     *
     * 保留原有前缀与 `newFps / winMs / winFrames / winTicks`，新增：
     *  - `effFps`（已发帧率）、`cbFps`（VD 交付的新帧到达率，对照 `reqRate` 判刷新率请求是否兑现）；
     *  - 括号内窗口拆分 `winIdle / winKeepAlive / winTexUpdates / winCb`；
     *  - 括号后 `reqRate`（请求刷新率，即 `PipelineServer.kt:232` 传给 `VirtualDisplayCreator` 的 fps）、
     *    `mpixPerSec`（与周期行同一口径）、累计 `tex / cb` 与 `cause` 归因。
     *
     * @param mpixPerSec 由调用方按 `pipelineMpixPerSec(win.frames, displayWidth, displayHeight, win.windowMs)`
     *   算好传入，保证与周期行的 mpixPerSec 同一口径。
     */
    fun warningLine(
        targetFps: Int,
        windows: Long,
        win: PipelineWindow,
        totals: PipelineSnapshot,
        mpixPerSec: Double,
    ): String {
        val mpix = String.format(Locale.US, "%.1f", mpixPerSec)
        return "W [Fps] target $targetFps not reached: " +
            "newFps=${pipelineFpsText(pipelineFps(win.texUpdates, win.windowMs))} " +
            "effFps=${pipelineFpsText(pipelineFps(win.frames, win.windowMs))} " +
            "cbFps=${pipelineFpsText(pipelineFps(win.callbacks, win.windowMs))} " +
            "for $windows windows (winMs=${win.windowMs} winFrames=${win.frames} winTicks=${win.ticks} " +
            "winIdle=${win.idleSkips} winKeepAlive=${win.keepAlives} " +
            "winTexUpdates=${win.texUpdates} winCb=${win.callbacks}) " +
            "reqRate=${pipelineFpsText(targetFps.toDouble())} mpixPerSec=$mpix " +
            "tex=${totals.texUpdates} cb=${totals.callbacks} cause=${classify(win, targetFps).label}"
    }
}
