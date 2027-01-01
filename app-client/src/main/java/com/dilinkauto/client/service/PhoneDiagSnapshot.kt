package com.dilinkauto.client.service

import android.content.Context
import android.os.SystemClock
import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.AndroidDiagSampler
import com.dilinkauto.protocol.DiagSnapshot
import com.dilinkauto.protocol.DiagTrigger
import com.dilinkauto.protocol.DiagTriggerGate
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 手机端卡顿 / 控制断流现场自动快照（issue #533）。
 *
 * 触发（30s 去抖，判据与去抖在 protocol-core 的 [DiagTriggerGate]）：
 *  - 控制帧 `0x4`（HEARTBEAT_ACK）间隙 > 6s（`onControlFrame`，由 `ConnectionService` 一行委托）；
 *  - `CarLog rx > 2000ms`（`onCarLogRx`，延迟来自 `CarLogClockBridge.lastAnnotatedDelayMs`）。
 *
 * 命中后交给一次性后台线程采样（[AndroidDiagSampler]），拼成单行 `[DiagSnapshot] src=phone ...`：
 *  - 主落盘：`FileLog.w(..., force = true)` → `client.log`（绕过 `enabled`，release 默认关日志时也抓得到）；
 *  - 备份落盘：`filesDir/diag/<yyyyMMdd-HHmmss-SSS>.txt`，环形只保留最新 20 条，
 *    并随「分享日志」一起打包（`FileLog.zipLogs`）。
 *
 * 任何异常就地吞掉：诊断能力绝不能反过来影响控制帧 / 日志接收主链路。
 * `ConnectionService` 只允许出现 2 行纯委托（issue #533 与 #538-b 并行修改约束），初始化放
 * `ClientApp.onCreate`。
 */
object PhoneDiagSnapshot {

    private const val TAG = "DiagSnapshot"
    private const val DIAG_DIR_NAME = "diag"
    private const val DIAG_FILE_SUFFIX = ".txt"
    private const val INITIAL_FIELDS = 40
    private val RING_FILE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)

    private val gate = DiagTriggerGate()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var sampler: AndroidDiagSampler? = null

    /** 由 `ClientApp.onCreate` 调用（Application 上下文，进程内只调一次）。 */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        sampler = AndroidDiagSampler(app, includeForegroundApp = true)
    }

    /** 控制帧入口（`ConnectionService.handleControlFrame` 一行委托）。 */
    fun onControlFrame(type: Byte) {
        dispatch(gate.onControlFrame(type, SystemClock.elapsedRealtime()))
    }

    /** 车机日志落盘延迟 `rx=`（`ConnectionService.handleDataFrame` 一行委托）；未知传 null。 */
    fun onCarLogRx(delayMs: Long?) {
        dispatch(gate.onCarLogRx(delayMs, SystemClock.elapsedRealtime()))
    }

    /** 随「分享日志」一起打包的 `filesDir/diag/` 下 `*.txt`（最多 20 条，按文件名排序）。 */
    fun diagFiles(): List<File> {
        val dir = diagDir()
        val files = if (dir == null) {
            null
        } else {
            dir.listFiles { file -> file.isFile && file.name.endsWith(DIAG_FILE_SUFFIX) }
        }
        return files?.sortedBy { it.name } ?: emptyList()
    }

    private fun dispatch(trigger: DiagTrigger?) {
        if (trigger == null || appContext == null) return
        try {
            Thread({ capture(trigger) }, "DiagSnapshot").apply {
                isDaemon = true
                start()
            }
        } catch (_: Exception) {
            // 起线程失败只丢这一次快照，不得影响控制帧/日志接收主链路（issue #533）
        }
    }

    private fun capture(trigger: DiagTrigger) {
        try {
            val activeSampler = sampler ?: return
            val fields = ArrayList<Pair<String, String>>(INITIAL_FIELDS)
            fields += "src" to "phone"
            fields += "reason" to trigger.reason
            fields += trigger.fields
            val skipped = activeSampler.sample(fields)
            fields += "skipped" to skipped.toString()
            val line = DiagSnapshot.format(fields)
            FileLog.w(TAG, line, force = true)
            writeRingFile(line)
        } catch (_: Exception) {
            // 采集/落盘任何异常都就地吞掉（issue #533）
        }
    }

    /** 备份环形：写 `filesDir/diag/<ts>.txt`，按 [DiagSnapshot.ringPrune] 只留最新 20 条。 */
    private fun writeRingFile(line: String) {
        try {
            val dir = diagDir() ?: return
            if (!dir.exists() && !dir.mkdirs()) return
            val name = LocalDateTime.now().format(RING_FILE_FORMATTER) + DIAG_FILE_SUFFIX
            File(dir, name).writeText(line + "\n", Charsets.UTF_8)
            val names = dir.list()?.filter { it.endsWith(DIAG_FILE_SUFFIX) } ?: emptyList()
            for (stale in DiagSnapshot.ringPrune(names)) {
                File(dir, stale).delete()
            }
        } catch (_: Exception) {
            // 文件环形只是备份通道，写失败不影响日志行
        }
    }

    private fun diagDir(): File? {
        val context = appContext ?: return null
        return File(context.filesDir, DIAG_DIR_NAME)
    }
}
