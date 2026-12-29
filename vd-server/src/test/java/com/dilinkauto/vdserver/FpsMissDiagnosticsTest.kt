package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #539：活跃窗口掉帧归因与刷新率请求口径的纯 JVM 契约测试。
 *
 * 统计值取自主仓现场日志 `debug-logs/live-20261119-1713/vd-server.log`：
 *  - `:1826-1827` 30fps 会话：`W [Fps] target 30 not reached: newFps=16.5`，同窗口
 *    `winMs=4000 winFrames=65 winTicks=120 winIdle=54 winKeepAlive=0 winTexUpdates=66 winCb=66`，
 *    累计 `578 frames ... tex=541 cb=541 ... ticks=1320`，VD `2560x1402`；
 *  - `:1709-1714` 刷新率请求：Builder setter 设上后 `DisplayManagerGlobal.createVirtualDisplay`
 *    报 `NoSuchMethodException`，落 `DisplayManager` 兜底发 `Surface.setFrameRate`。
 *
 * 期望串逐字写出，不由被测函数反推。
 */
class FpsMissDiagnosticsTest {

    @Suppress("LongParameterList")
    private fun window(
        ticks: Long = 120,
        frames: Long = 65,
        idleSkips: Long = 54,
        keepAlives: Long = 0,
        texUpdates: Long = 66,
        callbacks: Long = 66,
        windowMs: Long = 4000,
    ): PipelineWindow = PipelineWindow(
        ticks = ticks,
        frames = frames,
        idleSkips = idleSkips,
        keepAlives = keepAlives,
        texUpdates = texUpdates,
        callbacks = callbacks,
        windowMs = windowMs,
    )

    private fun logLine1826Totals(): PipelineSnapshot = PipelineSnapshot(
        frames = 578,
        bitrateMbps = 2,
        keys = 7,
        texUpdates = 541,
        callbacks = 541,
        swapFails = 0,
        queued = 0,
        sendDrops = 0,
        maxWriteMs = 0,
        timestamp = 646242172598266L,
        glError = 0,
        ticks = 1320,
        idleSkips = 759,
        keepAlives = 20,
    )

    // ── 活跃窗口判定：沿用 activeEnough（winIdle × 2 ≤ winTicks） ──

    @Test
    fun `active window boundary matches the legacy activeEnough formula`() {
        assertTrue("恰好一半跳过仍算活跃（winIdle×2 == winTicks）", FpsMissDiagnostics.isActiveWindow(window(idleSkips = 60)))
        assertFalse("跳过超过一半不算活跃", FpsMissDiagnostics.isActiveWindow(window(idleSkips = 61)))
        assertFalse("零拍窗口不算活跃", FpsMissDiagnostics.isActiveWindow(window(ticks = 0, idleSkips = 0)))
        assertTrue("有内容且少量跳过算活跃", FpsMissDiagnostics.isActiveWindow(window(idleSkips = 0)))
    }

    // ── 归因：源帧不足 / 消费积压 / 编码积压 / 混合 ──

    @Test
    fun `replayed log window 1827 is source limited because callbacks equal tex updates below target`() {
        // winCb(66) == winTexUpdates(66)：回调全部被消费、无积压；66 + winIdle(54) == winTicks(120)；
        // 66 帧 / 4s = 16.5fps < 30 × 0.9。瓶颈在 VD/SF 交付侧，不是 GL/编码排空。
        assertEquals(FpsMissDiagnostics.Cause.SOURCE_LIMITED, FpsMissDiagnostics.classify(window(), 30))
    }

    @Test
    fun `callbacks piling up beyond texture updates is consume lag`() {
        // 回调 120 帧 / 4s = 30fps 已到目标，但只消费了 60 次纹理（15fps）：管线没跟上。
        val win = window(ticks = 120, frames = 30, idleSkips = 0, texUpdates = 60, callbacks = 120)
        assertEquals(FpsMissDiagnostics.Cause.CONSUME_LAG, FpsMissDiagnostics.classify(win, 30))
        val line = FpsMissDiagnostics.warningLine(30, 3, win, logLine1826Totals(), 0.0)
        assertTrue("W 行必须标出 cause=consume-lag：$line", line.contains("cause=consume-lag"))
    }

    @Test
    fun `texture updates outpacing sent frames is encode lag`() {
        // 纹理 100 次 / 4s = 25fps（未达 27），但只发出 30 帧（7.5fps）：编码/排空跟不上。
        val win = window(ticks = 120, frames = 30, idleSkips = 20, texUpdates = 100, callbacks = 100)
        assertEquals(FpsMissDiagnostics.Cause.ENCODE_LAG, FpsMissDiagnostics.classify(win, 30))
        val line = FpsMissDiagnostics.warningLine(30, 3, win, logLine1826Totals(), 0.0)
        assertTrue("W 行必须标出 cause=encode-lag：$line", line.contains("cause=encode-lag"))
    }

    @Test
    fun `spread losses within tolerance are mixed rather than a single bottleneck`() {
        // 目标 120 帧 / 4s，slack=12：回调-纹理=8、纹理-已发=5 都在 slack 内，回调 108 未低于 120×0.9=108。
        val win = window(ticks = 120, frames = 95, idleSkips = 0, texUpdates = 100, callbacks = 108)
        assertEquals(FpsMissDiagnostics.Cause.MIXED, FpsMissDiagnostics.classify(win, 30))
    }

    @Test
    fun `backlog exactly at slack is not treated as lag but one frame over is`() {
        // 目标 120 帧 / 4s → slack = max(2, 12) = 12；回调=72、纹理=60：差 12 不判积压。
        val atSlack = window(ticks = 120, frames = 60, idleSkips = 0, texUpdates = 60, callbacks = 72)
        assertEquals(FpsMissDiagnostics.Cause.SOURCE_LIMITED, FpsMissDiagnostics.classify(atSlack, 30))
        val overSlack = window(ticks = 120, frames = 60, idleSkips = 0, texUpdates = 60, callbacks = 73)
        assertEquals(FpsMissDiagnostics.Cause.CONSUME_LAG, FpsMissDiagnostics.classify(overSlack, 30))
    }

    @Test
    fun `short windows use the two frame minimum slack`() {
        // windowMs=100、target 30 → 期望 3 帧，slack = max(2, 0.3) = 2。
        val atMinSlack = window(ticks = 3, frames = 3, idleSkips = 0, texUpdates = 3, callbacks = 5, windowMs = 100)
        assertEquals(FpsMissDiagnostics.Cause.MIXED, FpsMissDiagnostics.classify(atMinSlack, 30))
        val overMinSlack = window(ticks = 3, frames = 3, idleSkips = 0, texUpdates = 3, callbacks = 6, windowMs = 100)
        assertEquals(FpsMissDiagnostics.Cause.CONSUME_LAG, FpsMissDiagnostics.classify(overMinSlack, 30))
    }

    @Test
    fun `invalid target or window length degrades to mixed`() {
        assertEquals(FpsMissDiagnostics.Cause.MIXED, FpsMissDiagnostics.classify(window(), 0))
        assertEquals(FpsMissDiagnostics.Cause.MIXED, FpsMissDiagnostics.classify(window(), -30))
        assertEquals(FpsMissDiagnostics.Cause.MIXED, FpsMissDiagnostics.classify(window(windowMs = 0), 30))
    }

    // ── W 行格式：逐字钉住字段顺序与口径 ──

    @Test
    fun `warning line for replayed log window carries the full breakdown`() {
        val mpix = pipelineMpixPerSec(65, 2560, 1402, 4000)
        assertEquals(
            "W [Fps] target 30 not reached: newFps=16.5 effFps=16.3 cbFps=16.5 for 3 windows " +
                "(winMs=4000 winFrames=65 winTicks=120 winIdle=54 winKeepAlive=0 winTexUpdates=66 winCb=66) " +
                "reqRate=30.0 mpixPerSec=58.3 tex=541 cb=541 cause=source-limited",
            FpsMissDiagnostics.warningLine(30, 3, window(), logLine1826Totals(), mpix),
        )
    }

    @Test
    fun `warning line renders consume lag window with its own numbers`() {
        val totals = PipelineSnapshot(
            frames = 100, bitrateMbps = 3, keys = 9, texUpdates = 70, callbacks = 130,
            swapFails = 1, queued = 2, sendDrops = 4, maxWriteMs = 5, timestamp = 123456789L,
            glError = 0, ticks = 480, idleSkips = 10, keepAlives = 2,
        )
        val win = window(ticks = 120, frames = 30, idleSkips = 0, keepAlives = 2, texUpdates = 60, callbacks = 120)
        // 30 帧 × 1920×1080 ÷ 4s = 15.552 MPix/s → 15.6
        val mpix = pipelineMpixPerSec(30, 1920, 1080, 4000)
        assertEquals(
            "W [Fps] target 30 not reached: newFps=15.0 effFps=7.5 cbFps=30.0 for 4 windows " +
                "(winMs=4000 winFrames=30 winTicks=120 winIdle=0 winKeepAlive=2 winTexUpdates=60 winCb=120) " +
                "reqRate=30.0 mpixPerSec=15.6 tex=70 cb=130 cause=consume-lag",
            FpsMissDiagnostics.warningLine(30, 4, win, totals, mpix),
        )
    }

    @Test
    fun `warning line formats a target 20 window from the log without rounding drift`() {
        // 现场 `:4728` 那一窗（20fps 会话）：winMs=5994 winFrames=84 winTicks=120 winIdle=38
        // winKeepAlive=2 winTexUpdates=80 winCb=79 → newFps=80×1000/5994=13.3。
        val win = window(
            ticks = 120,
            frames = 84,
            idleSkips = 38,
            keepAlives = 2,
            texUpdates = 80,
            callbacks = 79,
            windowMs = 5994,
        )
        val mpix = pipelineMpixPerSec(84, 2560, 1402, 5994)
        val line = FpsMissDiagnostics.warningLine(20, 3, win, logLine1826Totals(), mpix)
        assertEquals(
            "W [Fps] target 20 not reached: newFps=13.3 effFps=14.0 cbFps=13.2 for 3 windows " +
                "(winMs=5994 winFrames=84 winTicks=120 winIdle=38 winKeepAlive=2 winTexUpdates=80 winCb=79) " +
                "reqRate=20.0 mpixPerSec=50.3 tex=541 cb=541 cause=source-limited",
            line,
        )
    }

    // ── 刷新率请求与实测结果行：逐字格式（issue #559 把 effective 改为实测值） ──

    private fun measuredTail(target: String): String =
        "effective 为建屏后实测 VD 刷新率（display.mode.refreshRate），非请求值；" +
            "若与 target=$target 不同说明 ROM 虚拟屏 mode 未兑现目标刷新率"

    @Test
    fun `builder accepted line marks request sent and measured effective`() {
        assertEquals(
            "VD refreshRate=30.0 request=sent path=builder sdk=34 displayId=8 actual=30.0 effective=30.0" +
                "（DMG overload 带 setRequestedRefreshRate 的 VirtualDisplayConfig 建屏；${measuredTail("30.0")}）",
            RefreshRateDiagnostics.requestLine(30f, RefreshRateDiagnostics.Outcome.BUILDER_ACCEPTED, 34, 30f, 8),
        )
    }

    @Test
    fun `builder unavailable line marks request not sent and shows measured 60hz`() {
        assertEquals(
            "VD refreshRate=30.0 request=not-sent path=builder-unavailable sdk=34 " +
                "displayId=8 actual=60.0 effective=60.0" +
                "（Builder 无可用刷新率 setter，未在 config 中设置刷新率；${measuredTail("30.0")}）",
            RefreshRateDiagnostics.requestLine(30f, RefreshRateDiagnostics.Outcome.BUILDER_UNAVAILABLE, 34, 60f, 8),
        )
    }

    @Test
    fun `surface fallback line marks hint path and unknown when measurement fails`() {
        assertEquals(
            "VD refreshRate=30.0 request=sent path=surface.setFrameRate(FIXED_SOURCE) sdk=34 " +
                "displayId=9 actual=unknown effective=unverified" +
                "（公开 DM 无刷新率参数，Surface.setFrameRate 仅提示不改 display mode；" +
                "实测读取失败；请用 dumpsys display 的 renderFrameRate 与 Pipeline 周期行 newFps/cbFps 核对）",
            RefreshRateDiagnostics.requestLine(30f, RefreshRateDiagnostics.Outcome.SURFACE_SENT, 34, null, 9),
        )
    }

    @Test
    fun `surface fallback unavailable line reports api level and measured rate`() {
        assertEquals(
            "VD refreshRate=20.0 request=not-sent path=none sdk=29 displayId=9 actual=60.0 effective=60.0" +
                "（未发出 Surface 帧率请求（rate<=0、API 29<30 或 Surface 拒绝）；${measuredTail("20.0")}）",
            RefreshRateDiagnostics.requestLine(20f, RefreshRateDiagnostics.Outcome.SURFACE_NOT_SENT, 29, 60f, 9),
        )
    }
}
