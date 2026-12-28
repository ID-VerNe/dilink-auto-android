package com.dilinkauto.server.diag

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 车机端快照接线守卫（issue #533，源码文本断言 —— 同 [com.dilinkauto.server.decoder.StallEscalationWiringTest] 的做法）。
 *
 * [VideoDecoder] / [AudioPlayer] 依赖 MediaCodec / AudioTrack，JVM 单测驱动不了真实触发，
 * 所以用源码断言钉住三件事：
 *  1. `STALL` / `STALLED` 与抖动缓冲丢帧处各只有一行委托，且 `LINK GAP`（1.5s）不触发；
 *  2. `CarConnectionService` 把两处回调与流水线快照供给接上，且回传走 `sendUnconditional`
 *     （release 下 `CarLogWriter` 默认关闭，普通 `send` 会把快照丢掉）；
 *  3. 采集内容覆盖 issue 要求的 Wi-Fi 链路 / socket 队列 / GC-内存 / CPU / `/proc` 指标。
 */
class CarDiagSnapshotWiringTest {

    private val decoder = sourceOf(DECODER_PATH)
    private val audioPlayer = sourceOf(AUDIO_PLAYER_PATH)
    private val carService = sourceOf(CAR_SERVICE_PATH)
    private val snapshot = sourceOf(SNAPSHOT_PATH)
    private val sampler = sourceOf(SAMPLER_PATH)

    @Test
    fun `STALL 与 STALLED 各接一行委托 且 LINK GAP 不触发`() {
        val stallBlock = decoder.substringAfter("logW(\"STALL ").substringBefore("stallEscalation.onTick")
        assertTrue(
            "STALL 行之后必须委托 onDiagStall(stalled=false)（≥ 2s 由 gate 判）",
            stallBlock.contains("onDiagStall?.invoke(r.gapMs, false)"),
        )
        val gapAndStalled = decoder
            .substringAfter("StallEscalationPolicy.Level.GAP ->")
            .substringBefore("var frame = frameQueue.poll()")
        val gapBranch = gapAndStalled.substringBefore("StallEscalationPolicy.Level.STALLED")
        assertFalse("LINK GAP（1.5s）不得触发快照", gapBranch.contains("onDiagStall"))
        assertTrue(
            "STALLED 行之后必须委托 onDiagStall(stalled=true)",
            gapAndStalled.contains("onDiagStall?.invoke(r.gapMs, true)"),
        )
        assertTrue(
            "流水线计数必须可被快照读取（renderCount 放宽到模块内只读，intake/queuedFrames 已是 internal）",
            decoder.contains("internal var renderCount = 0L"),
        )
    }

    @Test
    fun `抖动缓冲每帧入队结果都上报给 onDiagJitter`() {
        assertTrue(
            "onFrame 必须在 buf.enqueue 之后立刻回调 dropped（连续计数依赖每帧结果）",
            audioPlayer.contains(
                "val dropped = buf.enqueue(frame)\n        onDiagJitter?.invoke(dropped)",
            ),
        )
        assertTrue(
            "原 Jitter queue full 日志保持原样（不改既有日志语义）",
            audioPlayer.contains("logW(\"Jitter queue full — dropped \$dropped oldest frame(s)"),
        )
    }

    @Test
    fun `CarConnectionService 必须接线且回传走 sendUnconditional`() {
        assertTrue("必须初始化快照采集", carService.contains("CarDiagSnapshot.init("))
        assertTrue(
            "回传必须绕过 enabled（release 默认关日志）",
            carService.contains("emit = { line -> logWriter.sendUnconditional(line, \"W\") }"),
        )
        assertTrue(
            "必须注入视频流水线只读源",
            carService.contains("videoDecoder = videoDecoder,"),
        )
        val stallHook = "videoDecoder.onDiagStall = { gapMs, stalled -> " +
            "CarDiagSnapshot.onStall(gapMs, stalled) }"
        assertTrue("必须接视频停顿回调", carService.contains(stallHook))
        assertTrue(
            "必须接音频丢帧回调",
            carService.contains("audioPlayer.onDiagJitter = { dropped -> CarDiagSnapshot.onJitter(dropped) }"),
        )
    }

    @Test
    fun `CarDiagSnapshot 的判据来自 gate 且输出单行格式`() {
        assertTrue(snapshot.contains("gate.onStall(gapMs, now)"))
        assertTrue(snapshot.contains("gate.onStalled(gapMs, now)"))
        assertTrue(snapshot.contains("gate.onJitterEnqueue(dropped, SystemClock.elapsedRealtime())"))
        assertTrue("必须用 protocol-core 的格式化", snapshot.contains("DiagSnapshot.format(fields)"))
        assertTrue("必须标注来源 src=car", snapshot.contains("\"src\" to \"car\""))
        assertTrue("必须带 renders", snapshot.contains("\"renders\" to decoder.renderCount.toString()"))
        assertTrue("必须带 recv/fed/drops", snapshot.contains("\"drops\" to snap.dropped.toString()"))
        assertTrue("必须带 queue", snapshot.contains("\"queue\" to decoder.queuedFrames.toString()"))
        assertTrue("跳过计数必须入行", snapshot.contains("\"skipped\" to skipped.toString()"))
        assertTrue("流水线计数必须经 intake 台账快照", snapshot.contains("decoder.intake.snapshot()"))
    }

    @Test
    fun `车机采集覆盖 Wi-Fi 链路 socket 队列 内存 CPU 与 proc 指标`() {
        assertTrue("Wi-Fi 链路指标", sampler.contains("wifi?.connectionInfo"))
        assertTrue("活动网络", sampler.contains("cm?.activeNetwork"))
        assertTrue("linkAddresses", sampler.contains("linkAddresses"))
        assertTrue("TrafficStats 收发字节", sampler.contains("TrafficStats.getUidRxBytes(uid)"))
        assertTrue("TrafficStats 增量", sampler.contains("\"rxDelta\" to"))
        assertTrue("内存", sampler.contains("runtime.totalMemory()"))
        assertTrue("CPU", sampler.contains("Process.getElapsedCpuTime()"))
        assertTrue("/proc/self/stat", sampler.contains("parseProcStat(File(\"/proc/self/stat\")"))
        assertTrue("/proc/self/schedstat", sampler.contains("parseSchedStat(File(\"/proc/self/schedstat\")"))
        assertTrue("/proc/net/tcp 本 uid", sampler.contains("parseOwnTcp(File(\"/proc/net/tcp\")"))
        assertFalse("车机裁剪掉 fgPkg 字段（车机前台恒为本应用）", sampler.contains("\"fgPkg\" to"))
        assertFalse("车机不枚举前台进程", sampler.contains("runningAppProcesses"))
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
        const val AUDIO_PLAYER_PATH =
            "app-server/src/main/java/com/dilinkauto/server/decoder/AudioPlayer.kt"
        const val CAR_SERVICE_PATH =
            "app-server/src/main/java/com/dilinkauto/server/service/CarConnectionService.kt"
        const val SNAPSHOT_PATH =
            "app-server/src/main/java/com/dilinkauto/server/diag/CarDiagSnapshot.kt"
        const val SAMPLER_PATH =
            "app-server/src/main/java/com/dilinkauto/server/diag/CarDiagSampler.kt"
    }
}
