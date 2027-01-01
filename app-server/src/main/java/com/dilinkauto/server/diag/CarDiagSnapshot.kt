package com.dilinkauto.server.diag

import android.content.Context
import android.os.SystemClock
import com.dilinkauto.protocol.AndroidDiagSampler
import com.dilinkauto.protocol.DiagSnapshot
import com.dilinkauto.protocol.DiagTrigger
import com.dilinkauto.protocol.DiagTriggerGate
import com.dilinkauto.server.decoder.VideoDecoder

/**
 * 车机端卡顿 / 断流现场自动快照（issue #533）。
 *
 * 触发（30s 去抖，判据与去抖在 protocol-core 的 [DiagTriggerGate]）：
 *  - `VideoDecoder` 的 `STALL ≥ 2000ms` 与 `STALLED`（[onStall]）；
 *  - `AudioPlayer` 抖动缓冲连续 ≥ 3 帧丢最旧帧（[onJitter]）。
 *
 * 命中后交给一次性后台线程采样（[AndroidDiagSampler] + 视频流水线只读快照
 * `renders/recv/fed/drops/queue`），拼成单行 `[DiagSnapshot] src=car ...` 经注入的 [emit]
 * （`CarConnectionService` 接到 `CarLogWriter.sendUnconditional`，release 下也回传）写入手机
 * `client.log`。任何异常就地吞掉：诊断能力绝不能反过来影响解码 / 音频主链路。
 *
 * 流水线计数直接从 [VideoDecoder] 的只读口径取（`renderCount` 为 `@Volatile`、`intake`
 * 自带同步、`queuedFrames` 线程安全）：采集线程在喂帧线程之外读到的只是近似值，够诊断用，
 * 也不给 `VideoDecoder` 增加方法（避免触发 detekt `LargeClass`）。
 */
object CarDiagSnapshot {

    private const val INITIAL_FIELDS = 48

    private val gate = DiagTriggerGate()

    @Volatile
    private var sampler: AndroidDiagSampler? = null

    @Volatile
    private var emit: ((String) -> Unit)? = null

    @Volatile
    private var videoDecoder: VideoDecoder? = null

    /** 由 `CarConnectionService.onCreate` 接线（同 `videoDecoder.diagSink` 的位置）。 */
    fun init(context: Context, emit: (String) -> Unit, videoDecoder: VideoDecoder) {
        sampler = AndroidDiagSampler(context.applicationContext, includeForegroundApp = false)
        this.emit = emit
        this.videoDecoder = videoDecoder
    }

    /** `VideoDecoder` 的 `STALL`（`stalled=false`，≥ 2s 由 gate 判）与 `STALLED`（`true`）。 */
    fun onStall(gapMs: Long, stalled: Boolean) {
        val now = SystemClock.elapsedRealtime()
        dispatch(if (stalled) gate.onStalled(gapMs, now) else gate.onStall(gapMs, now))
    }

    /** `AudioPlayer` 每帧入队结果；连续 ≥ 3 帧被丢最旧帧时触发（由 gate 判）。 */
    fun onJitter(dropped: Int) {
        dispatch(gate.onJitterEnqueue(dropped, SystemClock.elapsedRealtime()))
    }

    private fun dispatch(trigger: DiagTrigger?) {
        if (trigger == null || sampler == null) return
        try {
            Thread({ capture(trigger) }, "DiagSnapshot").apply {
                isDaemon = true
                start()
            }
        } catch (_: Exception) {
            // 起线程失败只丢这一次快照，不得影响解码/音频主链路（issue #533）
        }
    }

    private fun capture(trigger: DiagTrigger) {
        try {
            val activeSampler = sampler ?: return
            val sink = emit ?: return
            val fields = ArrayList<Pair<String, String>>(INITIAL_FIELDS)
            fields += "src" to "car"
            fields += "reason" to trigger.reason
            fields += trigger.fields
            val skipped = activeSampler.sample(fields)
            videoDecoder?.let { decoder ->
                val snap = decoder.intake.snapshot()
                fields += "renders" to decoder.renderCount.toString()
                fields += "recv" to snap.received.toString()
                fields += "fed" to snap.fed.toString()
                fields += "drops" to snap.dropped.toString()
                fields += "queue" to decoder.queuedFrames.toString()
            }
            fields += "skipped" to skipped.toString()
            sink(DiagSnapshot.format(fields))
        } catch (_: Exception) {
            // 采集/回传任何异常都就地吞掉（issue #533）
        }
    }
}
