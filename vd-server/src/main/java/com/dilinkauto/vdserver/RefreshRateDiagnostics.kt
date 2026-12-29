package com.dilinkauto.vdserver

import java.util.Locale

/**
 * 虚拟屏刷新率请求与实测生效值诊断（issue #539 起，issue #559 改为输出实测值）。
 *
 * 建屏有两条路径（见 [VirtualDisplayCreator]）：
 *  - 带 `VirtualDisplayConfig` 的路径：`DisplayManagerGlobal.createVirtualDisplay` overload
 *    或 `DisplayManager` 的 `VirtualDisplayConfig` overload，Builder 上调用
 *    `setRequestedRefreshRate` 后随 config 一起交给 SurfaceFlinger 建虚拟显示；
 *  - 公开 `DisplayManager.createVirtualDisplay(String, …)` 兜底：没有刷新率形参，只能在 VD
 *    输出 Surface 上调用 `Surface.setFrameRate(FIXED_SOURCE)`，该方法返回 void 且不改 display mode。
 *
 * 因此 [requestLine] 同时输出「请求发没发出 / 走的哪条路」（`request=`、`path=`）与
 * 「建屏后单次实测刷新率」（`actual=` 与 `effective=`）：实测成功时 `effective=<实测Hz>`，
 * 只有实测读取失败才回落 `effective=unverified`，不再把未核对的猜测当结论。
 */
internal object RefreshRateDiagnostics {

    /** 一次刷新率请求实际走到哪一步。 */
    enum class Outcome(val sent: Boolean, val path: String) {
        /** DMG overload 用已设置 `setRequestedRefreshRate` 的 Builder config 建屏成功。 */
        BUILDER_ACCEPTED(sent = true, path = "builder"),

        /** Builder 上没有刷新率 setter 或调用失败，未发出请求。 */
        BUILDER_UNAVAILABLE(sent = false, path = "builder-unavailable"),

        /** `DisplayManager` 的 `VirtualDisplayConfig` overload 带刷新率 config 建屏成功。 */
        DM_CONFIG_ACCEPTED(sent = true, path = "displayManager.config"),

        /** 使用了 Builder config 建屏，但未设置刷新率（rate<=0 或 setter 缺失）。 */
        CONFIG_NO_RATE(sent = false, path = "config.default-rate"),

        /** 兜底分支已调用 `Surface.setFrameRate(FIXED_SOURCE)` —— 只是提示，不改 display mode。 */
        SURFACE_SENT(sent = true, path = "surface.setFrameRate(FIXED_SOURCE)"),

        /** 兜底分支也没能发出请求（rate<=0、API < 30 或 Surface 拒绝调用）。 */
        SURFACE_NOT_SENT(sent = false, path = "none"),
    }

    /**
     * 组装刷新率请求与实测结果的一行诊断日志（issue #559）。
     *
     * 格式示例：
     * `VD refreshRate=20.0 request=sent path=builder sdk=35 displayId=25 actual=20.0 effective=20.0（…）`
     * 其中 `effective` 即 VD display 的实测刷新率（数值与 `actual` 相同，便于机器解析 `effective=<Hz>`），
     * 与 `VD refreshRate=` 请求值对照即可判断是否兑现；查询失败时为 `actual=unknown effective=unverified`。
     *
     * @param requestedRate 期望刷新率（Hz），即调用方传入的 `fps`（0 = 未请求）。
     * @param outcome 实际建屏与请求路径。
     * @param sdkInt 设备 API 级别（生产传 `Build.VERSION.SDK_INT`）。
     * @param actualRate 建屏后从 `vd.display`（或单次 dumpsys 回退）读到的实测刷新率，读不到传 null。
     * @param displayId 新建 VD 的 displayId。
     */
    fun requestLine(
        requestedRate: Float,
        outcome: Outcome,
        sdkInt: Int,
        actualRate: Float?,
        displayId: Int,
    ): String {
        val rate = formatRate(requestedRate)
        val request = if (outcome.sent) "sent" else "not-sent"
        val measured = actualRate?.takeIf { it.isFinite() && it > 0f }
        val actualText = measured?.let(::formatRate) ?: "unknown"
        val effectiveText = measured?.let(::formatRate) ?: "unverified"
        val note = outcomeNote(outcome, sdkInt)
        val tail = if (measured != null) {
            "effective 为建屏后实测 VD 刷新率（display.mode.refreshRate），非请求值；" +
                "若与 target=$rate 不同说明 ROM 虚拟屏 mode 未兑现目标刷新率"
        } else {
            "实测读取失败；请用 dumpsys display 的 renderFrameRate 与 Pipeline 周期行 newFps/cbFps 核对"
        }
        return "VD refreshRate=$rate request=$request path=${outcome.path} sdk=$sdkInt " +
            "displayId=$displayId actual=$actualText effective=$effectiveText（$note；$tail）"
    }

    internal fun formatRate(rate: Float): String = String.format(Locale.US, "%.1f", rate)

    /**
     * 从 `dumpsys display` 输出解析指定 displayId 的实测刷新率（`renderFrameRate`，缺失时退 `mRefreshRate`）。
     * 同一 display 同时有 `mBaseDisplayInfo` 与 `mOverrideDisplayInfo` 时优先取 override（当前生效值）。
     */
    fun parseDumpsysRefreshRate(dump: String?, displayId: Int): Float? {
        if (dump.isNullOrBlank() || displayId < 0) return null
        val tag = Regex("""displayId[= ]$displayId\b""")
        val lines = dump.lineSequence().filter { tag.containsMatchIn(it) }.toList()
        val ordered = lines.filter { it.contains("mOverrideDisplayInfo=") } + lines
        return ordered.firstNotNullOfOrNull(::extractRateFromDisplayLine)
    }

    private fun extractRateFromDisplayLine(line: String): Float? {
        val patterns = listOf(
            Regex("""renderFrameRate[=\s]+([0-9]+(?:\.[0-9]+)?)"""),
            Regex("""mRefreshRate[=\s]+([0-9]+(?:\.[0-9]+)?)"""),
        )
        return patterns.firstNotNullOfOrNull { regex ->
            regex.find(line)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }
        }
    }

    private fun outcomeNote(outcome: Outcome, sdkInt: Int): String = when (outcome) {
        Outcome.BUILDER_ACCEPTED -> "DMG overload 带 setRequestedRefreshRate 的 VirtualDisplayConfig 建屏"
        Outcome.BUILDER_UNAVAILABLE -> "Builder 无可用刷新率 setter，未在 config 中设置刷新率"
        Outcome.DM_CONFIG_ACCEPTED -> "DisplayManager config overload 带刷新率 VirtualDisplayConfig 建屏"
        Outcome.CONFIG_NO_RATE -> "经 VirtualDisplayConfig 建屏但未设置刷新率，保持系统默认"
        Outcome.SURFACE_SENT -> "公开 DM 无刷新率参数，Surface.setFrameRate 仅提示不改 display mode"
        Outcome.SURFACE_NOT_SENT -> "未发出 Surface 帧率请求（rate<=0、API $sdkInt<30 或 Surface 拒绝）"
    }
}
