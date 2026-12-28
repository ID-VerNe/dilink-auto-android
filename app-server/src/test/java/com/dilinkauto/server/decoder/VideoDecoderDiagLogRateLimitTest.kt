package com.dilinkauto.server.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * VideoDecoder 微重同步诊断日志的确定性用例（issue #535，假时钟驱动）。
 *
 * 覆盖：
 *  - `Reference chain broken` 行对每个触发来源都带 `src=` 与 `queue=`，冷启动保持独立措辞并标 `src=coldStart`；
 *  - `Resync: dropped P-frame at receive`、`Queue full — dropped incoming P-frame`、
 *    `Queue full — evicted for KEYFRAME` 三类日志按 1s 时间窗口限流，放行行带
 *    `src=` 与 `suppressed=`（窗口内被吞条数）；
 *  - `feedSkip` 在 `start()` 内的局部函数里（无 MediaCodec 不能直接驱动），由源码守卫 +
 *    [LogRateLimiterTest] 覆盖。
 */
class VideoDecoderDiagLogRateLimitTest {

    /** 4 字节起始码 + NAL type 1（非 IDR 的编码条带）。 */
    private val pFrame = byteArrayOf(0, 0, 0, 1, 0x41, 0x0A, 0x10, 0x20)

    /** 4 字节起始码 + NAL type 5（IDR）。 */
    private val idrFrame = byteArrayOf(0, 0, 0, 1, 0x65, 0x0A, 0x10, 0x20)

    private var nowMs = 0L
    private val logs = mutableListOf<String>()

    private fun decoder(): VideoDecoder = VideoDecoder().apply {
        logSink = { logs += it }
        running.set(true)
        diagClockMs = { nowMs }
    }

    private fun gapLines(): List<String> = logs.filter { it.contains("Reference chain broken") }

    @Test
    fun `noteGap 各触发来源都带 src 与 queue`() {
        val sources = listOf(
            DIAG_SRC_QUEUE_FULL_P,
            DIAG_SRC_QUEUE_EVICT,
            DIAG_SRC_INPUT_FAIL,
            DIAG_SRC_LINK_GAP,
        )
        for (src in sources) {
            logs.clear()
            val d = decoder()
            assertTrue("首次缺口应返回 true（src=$src）", d.noteGap(src = src))
            val line = gapLines().single()
            assertTrue("断链行必须带 src=$src，实际：$line", line.contains("src=$src"))
            assertTrue("断链行必须带 queue=，实际：$line", Regex("""queue=\d+""").containsMatchIn(line))
        }
    }

    @Test
    fun `冷启动断链行保持独立措辞并标注 src=coldStart`() {
        val d = decoder()
        assertTrue(d.noteGap(coldStart = true))

        val line = logs.single()
        assertTrue("冷启动必须保留独立措辞：$line", line.contains("冷启动") && line.contains("首个 IDR"))
        assertTrue("冷启动行也必须带 src=coldStart：$line", line.contains("src=$DIAG_SRC_COLD_START"))
        assertTrue("冷启动行也必须带 queue=：$line", line.contains("queue="))
        assertTrue("冷启动不得混成真实断链行：$line", gapLines().isEmpty())
    }

    @Test
    fun `接收丢弃日志按 1 秒窗口限流并带被吞条数`() {
        val d = decoder()
        assertTrue(d.noteGap())

        // 同一个时间窗内连丢 5 帧：只放行 #1，#2..#5 被吞。
        repeat(5) { d.onFrameReceived(isConfig = false, data = pFrame) }

        fun recvLines() = logs.filter { it.contains("Resync: dropped P-frame at receive") }
        assertEquals("窗口内只能打 1 条：${recvLines()}", 1, recvLines().size)
        assertTrue(recvLines()[0].contains("#1 "))
        assertTrue(recvLines()[0].contains("src=$DIAG_SRC_RESYNC_RECV"))
        assertTrue(recvLines()[0].contains("suppressed=0"))
        assertTrue("接收丢弃行保留原有 queue=：${recvLines()[0]}", recvLines()[0].contains("queue=0"))

        // 600ms 后到达 #6：仍在窗口内，被吞。
        nowMs = 600L
        d.onFrameReceived(isConfig = false, data = pFrame)
        assertEquals("窗口内第 6 条仍被吞：${recvLines()}", 1, recvLines().size)

        // 到 1s 边界到达 #7：放行，并带上被吞的 5 条（#2..#6）。
        nowMs = 1_000L
        d.onFrameReceived(isConfig = false, data = pFrame)
        assertEquals("跨过 1s 窗口后必须再放行一条：${recvLines()}", 2, recvLines().size)
        val second = recvLines()[1]
        assertTrue("放行的是第 7 条：$second", second.contains("#7 "))
        assertTrue("必须带上窗口内被吞的 5 条：$second", second.contains("suppressed=5"))
        assertTrue(second.contains("src=$DIAG_SRC_RESYNC_RECV"))
        assertTrue("断链行只打首次：${gapLines()}", gapLines().size == 1)
    }

    @Test
    fun `P帧队满丢弃按 1 秒窗口限流并带被吞条数`() {
        val d = decoder()
        repeat(VideoDecoder.FRAME_QUEUE_CAPACITY) { d.onFrameReceived(isConfig = false, data = pFrame) }

        // 第 9 帧：队满丢弃 #1（t=0 放行），并触发 queueFullP 断链。
        d.onFrameReceived(isConfig = false, data = pFrame)
        // 模拟 IDR 到达解除重同步（队列仍满）。
        d.resync.reset()
        nowMs = 400L
        d.onFrameReceived(isConfig = false, data = pFrame) // #2：窗口内被吞
        d.resync.reset()
        nowMs = 1_000L
        d.onFrameReceived(isConfig = false, data = pFrame) // #3：放行，带被吞的 1 条

        val lines = logs.filter { it.contains("Queue full — dropped incoming P-frame") }
        assertEquals("窗口内 #2 不单独打印：$lines", 2, lines.size)
        assertTrue("#1 行：${lines[0]}", lines[0].contains("#1 "))
        assertTrue("#1 行 src：${lines[0]}", lines[0].contains("src=$DIAG_SRC_QUEUE_FULL_P"))
        assertTrue("#1 行 suppressed：${lines[0]}", lines[0].contains("suppressed=0"))
        assertTrue("#3 行：${lines[1]}", lines[1].contains("#3 ") && lines[1].contains("suppressed=1"))
        assertTrue(
            "断链行必须标 queueFullP 且带 queue=：${gapLines()}",
            gapLines().isNotEmpty() &&
                gapLines().all {
                    it.contains("src=$DIAG_SRC_QUEUE_FULL_P") &&
                        it.contains("queue=${VideoDecoder.FRAME_QUEUE_CAPACITY}")
                },
        )
    }

    @Test
    fun `关键帧驱逐丢弃按 1 秒窗口限流并带被吞条数`() {
        val d = decoder()
        repeat(VideoDecoder.FRAME_QUEUE_CAPACITY) { d.onFrameReceived(isConfig = false, data = pFrame) }

        d.onFrameReceived(isConfig = false, data = idrFrame) // t=0：驱逐 P #1，放行
        d.resync.reset()
        nowMs = 400L
        d.onFrameReceived(isConfig = false, data = idrFrame) // #2：窗口内被吞
        d.resync.reset()
        nowMs = 1_000L
        d.onFrameReceived(isConfig = false, data = idrFrame) // #3：放行，带被吞的 1 条

        val lines = logs.filter { it.contains("Queue full — evicted for KEYFRAME") }
        assertEquals("窗口内 #2 不单独打印：$lines", 2, lines.size)
        assertTrue("#1 行：${lines[0]}", lines[0].contains("#1 ") && lines[0].contains("src=$DIAG_SRC_QUEUE_EVICT"))
        assertTrue("#1 行 suppressed：${lines[0]}", lines[0].contains("suppressed=0"))
        assertTrue("#3 行：${lines[1]}", lines[1].contains("#3 ") && lines[1].contains("suppressed=1"))
        assertTrue("#1 行保留 keys_dropped：${lines[0]}", lines[0].contains("keys_dropped="))

        assertEquals("每次重新断链都应各留一行，不受丢弃行限流影响", 3, gapLines().size)
        assertTrue(
            "驱逐触发的断链行必须带 src=queueEvict 与 queue=：${gapLines()}",
            gapLines().all {
                it.contains("src=$DIAG_SRC_QUEUE_EVICT") && it.contains("queue=")
            },
        )
    }

    @Test
    fun `四处丢弃点与断链来源必须显式接线`() {
        val src = sourceOf(DECODER_PATH)
        assertTrue("队满驱逐断链必须传 queueEvict", src.contains("noteGap(src = DIAG_SRC_QUEUE_EVICT)"))
        assertTrue("P 帧队满断链必须传 queueFullP", src.contains("noteGap(src = DIAG_SRC_QUEUE_FULL_P)"))
        assertTrue("输入缓冲失败断链必须传 inputFail", src.contains("noteGap(src = DIAG_SRC_INPUT_FAIL)"))
        assertTrue("LINK GAP 预置断链必须传 linkGap", src.contains("noteGap(src = DIAG_SRC_LINK_GAP)"))
        assertTrue("喂帧跳过必须接入限流出口 feedSkip", src.contains("diagDropLog.feedSkip("))
        val loggerSrc = sourceOf(DIAG_DROP_LOGGER_PATH)
        assertTrue("限流出口必须对 feedSkip 调用限流器", loggerSrc.contains("limiter.onEvent(DIAG_SRC_FEED_SKIP)"))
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
    }
}
