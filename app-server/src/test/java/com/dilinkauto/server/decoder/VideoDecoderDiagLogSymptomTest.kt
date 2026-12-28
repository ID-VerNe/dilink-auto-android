package com.dilinkauto.server.decoder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 微重同步丢弃日志的现场症状回归（issue #535）。
 *
 * 2026-12-27 实车日志 #10 会话 21:00–21:36 出现 13 次参考链断裂（drops 累计 16 → 251），
 * 但 `Queue full — dropped incoming P-frame` 全日志只有 1 条（19:55:45 的 #4）：
 * 四处日志条件都是「小计数 ≤N 或计数取模」，13 次断链的丢弃计数全部落进 `>N && %M != 0`
 * 的缝里，原始现场一行没留下。
 *
 * 本文件只用 base 上已有的 API（不碰 MediaCodec、不依赖新增测试钩子），保证在**未打补丁**
 * 的源码上就能跑出红：
 *  1. 真实单调时钟跨秒到达的第 6、第 7 条接收丢弃必须各自留痕（旧条件 `%60` 会把它们吞掉）；
 *  2. `Reference chain broken` 行必须自解释触发来源 `src=` 与队列深度 `queue=`；
 *  3. 四处「计数取模」旧条件不得残留。
 */
class VideoDecoderDiagLogSymptomTest {

    /** 4 字节起始码 + NAL type 1（非 IDR 的编码条带）。 */
    private val pFrame = byteArrayOf(0, 0, 0, 1, 0x41, 0x0A, 0x10, 0x20)

    @Test
    fun `跨秒到达的第 6 与第 7 条接收丢弃必须各自留痕`() {
        val logs = mutableListOf<String>()
        val d = VideoDecoder().apply {
            logSink = { logs += it }
            running.set(true)
        }
        assertTrue("先进入等待 IDR 的重同步状态", d.noteGap())

        // 前 5 条在同一个时间窗内到达：新旧条件都会打（旧条件 `<= 5`，新条件首条放行）。
        repeat(5) { d.onFrameReceived(isConfig = false, data = pFrame) }

        // 实车 13 次断链的间隔是秒级：第 6、第 7 条跨过 1s 窗口后到达。
        Thread.sleep(WINDOW_GAP_SLEEP_MS)
        d.onFrameReceived(isConfig = false, data = pFrame) // #6
        Thread.sleep(WINDOW_GAP_SLEEP_MS)
        d.onFrameReceived(isConfig = false, data = pFrame) // #7

        val recvLines = logs.filter { it.contains("Resync: dropped P-frame at receive") }
        assertTrue(
            "第 6 条接收丢弃必须留痕（旧条件 6 <= 5 为假、6 % 60 != 0 也没打）：$recvLines",
            recvLines.any { it.contains("receive #6 ") },
        )
        assertTrue(
            "第 7 条接收丢弃必须留痕（旧条件 7 <= 5 为假、7 % 60 != 0 也没打）：$recvLines",
            recvLines.any { it.contains("receive #7 ") },
        )
    }

    @Test
    fun `参考链断裂行必须带触发来源与队列深度`() {
        val logs = mutableListOf<String>()
        val d = VideoDecoder().apply {
            logSink = { logs += it }
            running.set(true)
        }
        // 填满 8 槽队列后，P 帧入队失败触发 queueFullP 断链。
        repeat(VideoDecoder.FRAME_QUEUE_CAPACITY) { d.onFrameReceived(isConfig = false, data = pFrame) }
        d.onFrameReceived(isConfig = false, data = pFrame)

        val gapLine = logs.firstOrNull { it.contains("Reference chain broken") }
        assertTrue("必须打出断链行，实际日志：$logs", gapLine != null)
        assertTrue(
            "断链行必须带触发来源 src=queueFullP，实际：$gapLine",
            gapLine!!.contains("src=queueFullP"),
        )
        assertTrue(
            "断链行必须带队列深度 queue=，实际：$gapLine",
            gapLine.contains("queue=${VideoDecoder.FRAME_QUEUE_CAPACITY}"),
        )
    }

    @Test
    fun `四处微重同步丢弃日志不得再用计数取模`() {
        val src = sourceOf(DECODER_PATH)
        val legacyConditions = listOf(
            "skipCount <= 5 || skipCount % 30 == 0L",
            "resyncSkippedFrames <= 5 || resyncSkippedFrames % 60 == 0L",
            "droppedNow.dropped <= 3 || droppedNow.dropped % 60 == 0L",
            "droppedNow.dropped <= 5 || droppedNow.dropped % 60 == 0L",
        )
        for (legacy in legacyConditions) {
            assertFalse(
                "计数取模条件不得残留（issue #535）：$legacy",
                src.contains(legacy),
            )
        }
        val dropSites = listOf(
            "diagDropLog.feedSkip(",
            "diagDropLog.resyncRecv(",
            "diagDropLog.queueEvict(",
            "diagDropLog.queueFullP(",
        )
        for (site in dropSites) {
            assertTrue(
                "丢弃日志必须走时间窗口限流出口：$site",
                src.contains(site),
            )
        }
        val loggerSrc = sourceOf(DIAG_DROP_LOGGER_PATH)
        val limiterKeys = listOf(
            "DIAG_SRC_FEED_SKIP",
            "DIAG_SRC_RESYNC_RECV",
            "DIAG_SRC_QUEUE_EVICT",
            "DIAG_SRC_QUEUE_FULL_P",
        )
        for (key in limiterKeys) {
            assertTrue(
                "限流出口必须按事件调用限流器（key=$key）",
                loggerSrc.contains("limiter.onEvent($key)"),
            )
        }
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录（同其他源码守卫测试）。 */
    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }

    private companion object {
        const val DECODER_PATH =
            "app-server/src/main/java/com/dilinkauto/server/decoder/VideoDecoder.kt"
        const val DIAG_DROP_LOGGER_PATH =
            "app-server/src/main/java/com/dilinkauto/server/decoder/DiagDropLogger.kt"
        const val WINDOW_GAP_SLEEP_MS = 1_050L
    }
}
