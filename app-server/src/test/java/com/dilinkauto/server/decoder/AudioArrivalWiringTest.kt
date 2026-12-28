package com.dilinkauto.server.decoder

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #536 的车机侧接线守卫（源码文本断言，同 `CarDiagSnapshotWiringTest` 的做法）。
 *
 * `AudioPlayer` 依赖 `MediaCodec` / `AudioTrack`，JVM 单测起不了播放线程，因此用源码断言钉住：
 *  1. `AudioPlayer` 默认启用 `DROP_NEWEST`（保时间轴），构造缓冲时透传策略与容量覆盖旋钮；
 *  2. 到达间距观测必须在入队**之前**记录，并在 `emitStatLine` 输出 `AudioArrival rx` 窗口行；
 *  3. `DROP_NEWEST` 的溢出日志如实写 incoming、沿用 `≤ 3 / 每 60` 的有界采样；
 *  4. `protocol-core` 的缓冲确实有 `DROP_NEWEST` 分支与 `capacityFrames` 解耦旋钮。
 */
class AudioArrivalWiringTest {

    private val audioPlayer = sourceOf(AUDIO_PLAYER_PATH)
    private val audioArrivalStats = sourceOf(AUDIO_ARRIVAL_STATS_PATH)
    private val jitterBuffer = sourceOf(JITTER_BUFFER_PATH)

    @Test
    fun `AudioPlayer 默认启用 DROP_NEWEST 并透传容量旋钮`() {
        assertTrue(
            "默认策略必须是 DROP_NEWEST（回滚旧行为只需改成 DROP_OLDEST）",
            audioPlayer.contains(
                "private val overflowPolicy: AudioJitterOverflowPolicy = AudioJitterOverflowPolicy.DROP_NEWEST,",
            ),
        )
        assertTrue(
            "start() 建缓冲必须透传策略与容量覆盖（候选 C 的解耦旋钮）",
            audioPlayer.contains(
                "AudioJitterBuffer<AudioPayload.Frame>(bufferMs, overflowPolicy, jitterCapacityFrames)",
            ),
        )
    }

    @Test
    fun `到达间距观测在入队前记录且周期行输出 AudioArrival rx`() {
        val onFrame = audioPlayer
            .substringAfter("fun onFrame(frame: AudioPayload.Frame)")
            .substringBefore("private fun onJitterOverflow")
        val statIdx = onFrame.indexOf("arrivalStats.onFrame(System.nanoTime())")
        val enqueueIdx = onFrame.indexOf("val dropped = buf.enqueue(frame)")
        assertTrue("onFrame 必须在入队前记到达间距", statIdx >= 0 && enqueueIdx > statIdx)
        assertTrue(
            "emitStatLine 必须输出 AudioArrival rx 窗口行（取走即清零）",
            audioPlayer.contains("emitDiag(audioArrivalLine(arrivalStats.consumeWindow()))"),
        )
        assertTrue("start() 必须复位到达统计", audioPlayer.contains("arrivalStats.reset()"))
        assertTrue(
            "统计类必须提供注入时钟入口（纯逻辑可单测）",
            audioArrivalStats.contains("fun onFrame(nowNanos: Long)") &&
                audioArrivalStats.contains("fun consumeWindow(): AudioArrivalWindow"),
        )
    }

    @Test
    fun `DROP_NEWEST 溢出日志如实写 incoming 且沿用有界采样`() {
        assertTrue(
            "新分支必须如实写新到帧（不能把 incoming 误报成 oldest）",
            audioPlayer.contains("\"Jitter queue full — dropped \$dropped incoming frame(s) \""),
        )
        assertTrue(
            "溢出日志沿用 ≤3 / 每 60 次 的有界采样",
            audioPlayer.contains(
                "if (droppedNewestValue <= DROPPED_LOG_FIRST || droppedNewestValue % DROPPED_LOG_EVERY == 0L) {",
            ),
        )
        assertTrue(
            "旧 DROP_OLDEST 日志原文保留（#533 源码守卫兼容）",
            audioPlayer.contains("logW(\"Jitter queue full — dropped \$dropped oldest frame(s)"),
        )
    }

    @Test
    fun `AudioJitterBuffer 具备 DROP_NEWEST 分支与容量解耦构造参数`() {
        assertTrue(jitterBuffer.contains("enum class AudioJitterOverflowPolicy {"))
        assertTrue(
            jitterBuffer.contains(
                "if (queue.size >= capacity && overflowPolicy == AudioJitterOverflowPolicy.DROP_NEWEST) {",
            ),
        )
        assertTrue(jitterBuffer.contains("capacityFrames: Int? = null,"))
        assertTrue(jitterBuffer.contains("var droppedNewest: Long = 0L"))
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
        const val AUDIO_PLAYER_PATH =
            "app-server/src/main/java/com/dilinkauto/server/decoder/AudioPlayer.kt"
        const val AUDIO_ARRIVAL_STATS_PATH =
            "app-server/src/main/java/com/dilinkauto/server/decoder/AudioArrivalStats.kt"
        const val JITTER_BUFFER_PATH =
            "protocol-core/src/main/java/com/dilinkauto/protocol/AudioJitterBuffer.kt"
    }
}
