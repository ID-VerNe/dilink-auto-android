package com.dilinkauto.vdserver

/**
 * issue #370（#244 第 6 项）：帧级 PTS 单调性分析纯函数。
 *
 * 只看时间戳序列，不碰 EGL/Android；相邻时间戳相等不算回退。空序列视为单调。
 */
internal object PtsMonotonic {
    data class Report(
        val points: Int,
        val backtracks: Int,
        val monotonic: Boolean,
        val firstPtsNanos: Long,
        val lastPtsNanos: Long,
        val maxBacktrackNanos: Long,
    )

    fun analyze(points: List<Long>): Report {
        if (points.isEmpty()) {
            return Report(0, 0, true, 0L, 0L, 0L)
        }
        var backtracks = 0
        var maxDrop = 0L
        var prev = points[0]
        for (i in 1 until points.size) {
            val cur = points[i]
            if (cur < prev) {
                backtracks++
                val drop = prev - cur
                if (drop > maxDrop) maxDrop = drop
            }
            prev = cur
        }
        return Report(
            points = points.size,
            backtracks = backtracks,
            monotonic = backtracks == 0,
            firstPtsNanos = points.first(),
            lastPtsNanos = points.last(),
            maxBacktrackNanos = maxDrop,
        )
    }
}

/** 窗口帧率纯函数：帧数 / 窗口毫秒 → 每秒帧数。窗口时长非法时返回 0。 */
internal object PtsWindowFps {
    fun fps(frames: Long, windowMs: Long): Double =
        if (windowMs <= 0) 0.0 else frames * 1_000.0 / windowMs
}

/**
 * issue #370：可开关的一次性 PTS 诊断采样器。
 *
 * 开启时由 [GlPipeline] 在合成帧与编码器输出两路记录时间戳；缓冲有界（默认 256 帧，
 * 超限覆盖最旧），不写逐帧常驻日志。开关关闭时 [GlPipeline] 持有 `null` 实例，
 * 帧路径不调用任何记录方法，行为与现状一致。
 */
class PtsDiagSampler(private val capacity: Int = 256) {
    private val presentation = ArrayDeque<Long>()
    private val encoderBuffer = ArrayDeque<Long>()

    /** 记录 EGL 呈现时间戳（纳秒），对应 `eglPresentationTimeANDROID` 入参。 */
    fun recordPresentation(ptsNanos: Long) {
        append(presentation, ptsNanos)
    }

    /** 记录编码器输出 buffer 时间戳（微秒 → 纳秒），对应 `MediaCodec.BufferInfo.presentationTimeUs`。 */
    fun recordEncoderBuffer(ptsUs: Long) {
        append(encoderBuffer, ptsUs * 1_000L)
    }

    fun presentationSnapshot(): List<Long> = presentation.toList()
    fun encoderBufferSnapshot(): List<Long> = encoderBuffer.toList()

    private fun append(buf: ArrayDeque<Long>, value: Long) {
        buf.addLast(value)
        while (buf.size > capacity) buf.removeFirst()
    }
}
