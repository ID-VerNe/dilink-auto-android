package com.dilinkauto.vdserver

import java.util.Locale

/**
 * 虚拟屏刷新率请求的结果分类（issue #539）。
 *
 * 建屏有两条路径（见 [VirtualDisplayCreator]）：
 *  - Builder 路径：`DisplayManagerGlobal` + `VirtualDisplayConfig.Builder.setRequestedRefreshRate`；
 *    本机 ROM 上 setter 能设上（实车日志 `refresh-rate setter: setRequestedRefreshRate`），但
 *    `DisplayManagerGlobal.createVirtualDisplay` 的候选签名都不存在，最终仍落到兜底分支。
 *  - 兜底路径：`DisplayManager.createVirtualDisplay` 没有刷新率形参，只能在 VD 输出 Surface 上
 *    调 `Surface.setFrameRate(FIXED_SOURCE)`。该方法返回 void，**调用成功不代表生效**。
 *
 * 因此这里只把「请求发没发出、走的哪条路」写成机器可判读的字段（`request=sent|not-sent`、
 * `path=…`、`effective=unverified`），真正的生效值由 `GlPipeline` 的周期行 `newFps / cbFps`
 * 与告警行 `reqRate` 对照给出（issue #539 候选 A）。
 */
internal object RefreshRateDiagnostics {

    /** 一次刷新率请求实际走到哪一步。 */
    enum class Outcome(val sent: Boolean, val path: String) {
        /** Builder 接受了刷新率请求（setter 调用成功）。 */
        BUILDER_ACCEPTED(sent = true, path = "builder"),

        /** Builder 上没有刷新率 setter 或调用失败，未发出请求（随后由兜底分支尝试 Surface.setFrameRate）。 */
        BUILDER_UNAVAILABLE(sent = false, path = "builder-unavailable"),

        /** 兜底分支已调用 `Surface.setFrameRate(FIXED_SOURCE)` —— 只是提示。 */
        SURFACE_SENT(sent = true, path = "surface.setFrameRate(FIXED_SOURCE)"),

        /** 兜底分支也没能发出请求（API < 30 或 Surface 拒绝调用）。 */
        SURFACE_NOT_SENT(sent = false, path = "none"),
    }

    /**
     * 组装刷新率请求结果的一行诊断日志（issue #539）。
     *
     * @param requestedRate 期望刷新率（Hz），即调用方传入的 `fps`。
     * @param outcome 请求实际走到哪一步。
     * @param sdkInt 设备 API 级别（生产传 `Build.VERSION.SDK_INT`，便于单测覆盖各分支）。
     */
    fun requestLine(
        requestedRate: Float,
        outcome: Outcome,
        sdkInt: Int,
    ): String {
        val rate = String.format(Locale.US, "%.1f", requestedRate)
        val request = if (outcome.sent) "sent" else "not-sent"
        val note = when (outcome) {
            Outcome.BUILDER_ACCEPTED -> "builder 已接受请求"
            Outcome.BUILDER_UNAVAILABLE -> "本 ROM 的 Builder 无刷新率 setter，未发出请求"
            Outcome.SURFACE_SENT -> "Surface.setFrameRate 仅提示且无返回值"
            Outcome.SURFACE_NOT_SENT -> "API $sdkInt 不满足或 Surface 拒绝，未发出请求"
        }
        return "VD refreshRate=$rate request=$request path=${outcome.path} sdk=$sdkInt " +
            "effective=unverified（$note；是否兑现以 Pipeline 周期行 newFps/cbFps 对照 target=$rate 为准）"
    }
}
