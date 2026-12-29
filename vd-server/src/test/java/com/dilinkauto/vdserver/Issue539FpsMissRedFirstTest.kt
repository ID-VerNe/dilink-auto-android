package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #539 的红基线（墓碑）：**只依赖基线（67b2993a）已存在的 API**，在 pristine 源码上
 * 可编译、在测试执行阶段按断言失败，失败签名与 issue 症状同型：
 *
 *  - 现场回放：主仓 `debug-logs/live-20261119-1713/vd-server.log:1827`
 *    `W [Fps] target 30 not reached: newFps=16.5 for 3 windows (winMs=4000 winFrames=65 winTicks=120)`
 *    同一窗口的周期行（`:1826`）实际已带 `mpixPerSec=58.3 tex=541 cb=541 ... winIdle=54
 *    winKeepAlive=0 winTexUpdates=66 winCb=66`，但 W 行只有 `newFps/winMs/winFrames/winTicks`，
 *    看不出是「VD/SF 源帧不足（内容没变或刷新率请求未兑现）」还是「合成/编码跟不上」。
 *  - 刷新率：`VirtualDisplayCreator.kt:213` 的旧文案只写「requested via Surface.setFrameRate」，
 *    没有机器可判读的 `request=sent|not-sent` / `path=` 口径（#539 当时标 `effective=unverified`，#559 已改为实测值）。
 *
 * 补丁后的纯函数在 `FpsMissDiagnostics` / `RefreshRateDiagnostics` 两个 object 上；基线没有
 * 这两个类，这里用反射探测，缺失时退回基线旧输出（GlPipeline.kt:452-456 /
 * VirtualDisplayCreator.kt:213 的内联文案），因此同一份用例在基线红、打补丁后绿。
 */
class Issue539FpsMissRedFirstTest {

    /** 现场日志 `:1827` 的 W 行 + 同窗口周期行（`:1826`）的统计值，原样回放。 */
    private fun logLine1827Window(): PipelineWindow = PipelineWindow(
        ticks = 120,
        frames = 65,
        idleSkips = 54,
        keepAlives = 0,
        texUpdates = 66,
        callbacks = 66,
        windowMs = 4000,
    )

    /** 现场日志 `:1826` 的累计字段（`Pipeline: 578 frames ... tex=541 cb=541 ... ticks=1320`）。 */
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

    /** 现场会话的 VD 尺寸（`wm size -d 8` → `Physical size: 2560x1402`）。 */
    private fun mpixOf(win: PipelineWindow, width: Int, height: Int): Double =
        pipelineMpixPerSec(win.frames, width, height, win.windowMs)

    /**
     * 调补丁后的 `FpsMissDiagnostics.warningLine`；基线（没有该 object）时返回
     * `GlPipeline.kt:452-456` 的旧格式。
     */
    private fun warningLine(
        targetFps: Int,
        windows: Long,
        win: PipelineWindow,
        totals: PipelineSnapshot,
    ): String {
        val patched = runCatching {
            val cls = Class.forName("com.dilinkauto.vdserver.FpsMissDiagnostics")
            val method = cls.declaredMethods.first {
                it.name == "warningLine" || it.name.startsWith("warningLine$")
            }
            method.isAccessible = true
            val instance = cls.getField("INSTANCE").get(null)
            method.invoke(instance, targetFps, windows, win, totals, mpixOf(win, 2560, 1402)) as String
        }.getOrNull()
        if (patched != null) return patched
        val newFps = pipelineFps(win.texUpdates, win.windowMs)
        return "W [Fps] target $targetFps not reached: newFps=${pipelineFpsText(newFps)} " +
            "for $windows windows (winMs=${win.windowMs} winFrames=${win.frames} winTicks=${win.ticks})"
    }

    /** 调补丁后的 `FpsMissDiagnostics.classify` 取 `cause` label；基线（没有该 object）时返回 null。 */
    private fun causeOf(win: PipelineWindow, targetFps: Int): String? = runCatching {
        val cls = Class.forName("com.dilinkauto.vdserver.FpsMissDiagnostics")
        val method = cls.declaredMethods.first {
            it.name == "classify" || it.name.startsWith("classify$")
        }
        method.isAccessible = true
        val cause = method.invoke(cls.getField("INSTANCE").get(null), win, targetFps)
        cause.javaClass.getMethod("getLabel").invoke(cause) as String
    }.getOrNull()

    /**
     * 调补丁后的 `RefreshRateDiagnostics.requestLine`；基线（没有该 object）时返回
     * `VirtualDisplayCreator.kt:213/215` 的旧文案。
     */
    private fun refreshOutcomeLine(rate: Float, outcome: String, sdkInt: Int): String {
        val patched = runCatching {
            val cls = Class.forName("com.dilinkauto.vdserver.RefreshRateDiagnostics")
            val enumCls = Class.forName("com.dilinkauto.vdserver.RefreshRateDiagnostics\$Outcome")
            val method = cls.declaredMethods.first {
                it.name == "requestLine" && it.parameterCount == 5
            }
            method.isAccessible = true
            val constant = enumCls.enumConstants.first { (it as Enum<*>).name == outcome }
            // issue #559：requestLine 增加实测刷新率与 displayId；实测 30.0 时 effective 填实测值。
            method.invoke(cls.getField("INSTANCE").get(null), rate, constant, sdkInt, 30f, 8) as String
        }.getOrNull()
        if (patched != null) return patched
        return when (outcome) {
            "SURFACE_SENT" ->
                "VD refreshRate=$rate requested via Surface.setFrameRate " +
                    "(builder path unavailable, 生效值以 Pipeline effFps/newFps 为准)"
            "SURFACE_NOT_SENT" ->
                "VD refreshRate=$rate NOT applied: no refresh-rate parameter on the DisplayManager fallback " +
                    "and Surface.setFrameRate is unavailable"
            else -> "VD refreshRate=$rate"
        }
    }

    /**
     * 回放 `:1827`：W 行必须补齐 mpixPerSec / tex / cb / winIdle / winCb / cbFps / effFps / reqRate，
     * 且该窗（winCb==winTexUpdates==66，winTexUpdates+winIdle=winTicks=120）判为 source-limited。
     */
    @Test
    fun `replay log window 1827 warning line exposes breakdown and source limited cause`() {
        val line = warningLine(30, 3, logLine1827Window(), logLine1826Totals())
        assertEquals(
            "W 行必须保留原前缀并补 mpixPerSec/tex/cb/winIdle/winCb/cbFps/effFps/reqRate/cause 拆分（issue #539 候选 B）",
            "W [Fps] target 30 not reached: newFps=16.5 effFps=16.3 cbFps=16.5 for 3 windows " +
                "(winMs=4000 winFrames=65 winTicks=120 winIdle=54 winKeepAlive=0 winTexUpdates=66 winCb=66) " +
                "reqRate=30.0 mpixPerSec=58.3 tex=541 cb=541 cause=source-limited",
            line,
        )
    }

    /** 回调堆着没消费（cb=120 远大于 tex=60，且已消费部分已达 15fps）：必须判 consume-lag。 */
    @Test
    fun `callbacks piling up beyond texture updates is classified consume lag`() {
        val win = PipelineWindow(
            ticks = 120,
            frames = 30,
            idleSkips = 0,
            keepAlives = 0,
            texUpdates = 60,
            callbacks = 120,
            windowMs = 4000,
        )
        assertEquals(
            "回调显著多于 updateTexImage 时必须判 consume-lag（合成/消费跟不上），issue #539",
            "consume-lag",
            causeOf(win, 30),
        )
    }

    /** 纹理更新够多、但编码输出只有 30 帧（tex=100）：必须判 encode-lag。 */
    @Test
    fun `texture updates outpacing sent frames is classified encode lag`() {
        val win = PipelineWindow(
            ticks = 120,
            frames = 30,
            idleSkips = 20,
            keepAlives = 0,
            texUpdates = 100,
            callbacks = 100,
            windowMs = 4000,
        )
        assertEquals(
            "新纹理显著多于已发帧时必须判 encode-lag（编码/排空跟不上），issue #539",
            "encode-lag",
            causeOf(win, 30),
        )
    }

    /** 兜底请求行保留 path=/request= 口径；issue #559 起 effective 填单次实测刷新率而非恒 unverified。 */
    @Test
    fun `surface frame rate request line states path and measured effective caliber`() {
        val line = refreshOutcomeLine(30f, "SURFACE_SENT", 34)
        assertTrue("必须显式标注 request=sent：$line", line.contains("request=sent"))
        assertTrue(
            "必须显式标注 path=surface.setFrameRate(FIXED_SOURCE)：$line",
            line.contains("path=surface.setFrameRate(FIXED_SOURCE)"),
        )
        assertTrue("实测成功时 effective 填实测值：$line", line.contains("effective=30.0"))
        assertTrue("同时输出可核对 actual 与 displayId：$line", line.contains("actual=30.0") && line.contains("displayId=8"))
        assertFalse("不再把未实测的 unverified 当常态输出：$line", line.contains("effective=unverified"))
    }

    /** 源码钉子：GlPipeline 的 W 行与 VirtualDisplayCreator 的刷新率日志必须改走新纯函数。 */
    @Test
    fun `pipeline warning and refresh rate log go through tested formatters`() {
        val glSource = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt")
        assertTrue(
            "GlPipeline 的 W 行必须改走 FpsMissDiagnostics.warningLine（issue #539 候选 B）",
            glSource.contains("FpsMissDiagnostics.warningLine("),
        )
        val creatorSource = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/VirtualDisplayCreator.kt")
        assertTrue(
            "VirtualDisplayCreator 的刷新率请求日志必须改走 RefreshRateDiagnostics.requestLine（issue #539 候选 A）",
            creatorSource.contains("RefreshRateDiagnostics.requestLine("),
        )
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
    private fun sourceOf(relativePath: String): String {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${java.io.File(".").absolutePath}")
    }
}
