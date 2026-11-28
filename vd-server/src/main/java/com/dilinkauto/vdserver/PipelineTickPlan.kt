package com.dilinkauto.vdserver

import com.dilinkauto.protocol.ComposeDecision

/**
 * 管线周期日志的触发间隔（帧循环拍数，issue #206 / #244）。
 *
 * 20fps 下 120 拍 = 6s，30fps 下 = 4s。按**拍数**而不是编码帧数触发 ——
 * 静止短路时 frames 不涨，按帧数会让周期日志迟迟不来（issue #153-PA）。
 */
internal const val PIPELINE_LOG_TICK_INTERVAL = 120L

/**
 * 管线循环「一拍」的执行计划（issue #244）。
 *
 * issue #153-PA 的静止短路只允许跳过 **GL 合成那一小段**。其余五项维护动作
 * （[drainEncoderOutput] / [sampleSenderStats] / [applyAdaptiveBitrate] /
 * [consumeSyncRequest] / [checkSenderFailure]）恒为 true；第六项 [periodicLog]
 * 不是常量，而是按拍数（[PIPELINE_LOG_TICK_INTERVAL]）触发 —— 两者都只取决于
 * 拍序，与 [compose] 的取值**无关**。否则车机的 IDR 请求、补帧与写线程断线都会
 * 没人处理。这段契约原先只写在 `GlPipeline.pipelineLoop` 的注释里
 * （「短路范围到此为止」），现在变成可测结构。
 *
 * @see ComposeDecision 决定本拍是 DRAW / KEEP_ALIVE / SKIP。
 */
internal data class PipelineTickPlan(
    /** 本拍是否合成，以及用哪种方式（DRAW / KEEP_ALIVE / SKIP）。 */
    val compose: ComposeDecision.Action,
    /** 是否 `updateTexImage()` 取新纹理；只有 DRAW 才取。 */
    val updateTexture: Boolean,
    /** 排空编码器输出（`dequeueOutputBuffer`）。 */
    val drainEncoderOutput: Boolean,
    /** 采样写线程统计（`VideoFrameSender.sampleStats`）。 */
    val sampleSenderStats: Boolean,
    /** 按采样结果做自适应码率 / 丢帧后的 IDR 补偿（消费点在 [sampleSenderStats] 块内）。 */
    val applyAdaptiveBitrate: Boolean,
    /** 消费车机的 IDR 补帧请求。 */
    val consumeSyncRequest: Boolean,
    /** 检查写线程是否已在 5s 无进展后退出。 */
    val checkSenderFailure: Boolean,
    /** 本拍是否打周期统计行。 */
    val periodicLog: Boolean,
)

/**
 * 计算管线循环一拍的计划（issue #244）。
 *
 * [PipelineTickPlan.compose] 直接委托 [ComposeDecision.decide]，不复制决策逻辑；
 * 五项维护动作恒为 true，[PipelineTickPlan.periodicLog] 按
 * `tickCount - lastLogTick >= [logEveryTicks]` 触发，二者都与画面是否静止无关。
 *
 * @param tickCount 本拍序号（从 1 开始，调用方在进入本函数之前自增）。
 * @param lastLogTick 上次打周期日志时的拍序号。
 */
internal fun planPipelineTick(
    hasNewFrame: Boolean,
    nowNanos: Long,
    lastComposeNanos: Long,
    keepAliveIntervalNanos: Long,
    tickCount: Long,
    lastLogTick: Long,
    logEveryTicks: Long = PIPELINE_LOG_TICK_INTERVAL,
): PipelineTickPlan {
    val compose = ComposeDecision.decide(
        hasNewFrame = hasNewFrame,
        nowNanos = nowNanos,
        lastComposeNanos = lastComposeNanos,
        keepAliveIntervalNanos = keepAliveIntervalNanos,
    )
    return PipelineTickPlan(
        compose = compose,
        updateTexture = compose == ComposeDecision.Action.DRAW,
        // 以下五项恒为 true；周期日志按拍数触发 —— 都与 compose 正交（issue #153-PA / #244）。
        drainEncoderOutput = true,
        sampleSenderStats = true,
        applyAdaptiveBitrate = true,
        consumeSyncRequest = true,
        checkSenderFailure = true,
        periodicLog = tickCount - lastLogTick >= logEveryTicks,
    )
}
