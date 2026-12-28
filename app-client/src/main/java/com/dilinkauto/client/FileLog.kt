package com.dilinkauto.client

import android.util.Log
import com.dilinkauto.client.service.PhoneDiagSnapshot
import com.dilinkauto.protocol.AppPrefs
import com.dilinkauto.protocol.VdDeploy
import java.io.File

/**
 * File-based logger that bypasses Android logcat filtering.
 * Writes to /sdcard/DiLinkAuto/client.log and also calls android.util.Log.
 *
 * On rotate(), the current log is renamed with a timestamp and a fresh log starts.
 * Old session logs accumulate in the folder (client-YYYYMMDD-HHmmss.log).
 * Thread-safe: delegates all file opens, 16 KiB buffered writes, adaptive flushes,
 * and rotations to [FileLogWriter]'s single background writer thread.
 */
object FileLog {

    /** Toggled from Settings. When false, no file writes or logcat output. */
    @Volatile var enabled = true

    // Same literal path the vd-server engine writes to (VdDeploy.DIR_PATH —
    // audit A-L23). Environment.getExternalStorageDirectory() resolved to a
    // *different* directory on this ROM (the code's own comments recorded the
    // divergence), so log sharing showed client logs from one folder while
    // the engine's log lived in another. One constant, one place.
    private val logDir = File(VdDeploy.DIR_PATH)
    private val logFile = File(logDir, "client.log")
    private val archiver = LogArchiver(logDir)

    /** 单线程缓冲写入器：不在 object init 中执行任何文件 I/O，首次写入或轮转时再懒启动。 */
    private val writer = FileLogWriter(
        logDir = logDir,
        logFile = logFile,
        archiver = archiver,
    )

    /**
     * Read enabled state from SharedPreferences. Call on service start.
     * Default: ON for debug/pre-release builds, OFF for release builds.
     * Once user explicitly toggles, that choice persists regardless of build type.
     */
    fun loadEnabled(prefs: android.content.SharedPreferences) {
        enabled = isEnabledIn(prefs)
    }

    /**
     * 「开关是否真的在落盘」的唯一判定入口（issue #72）。
     *
     * 设置页此前直接读 `getBoolean(LOG_ENABLED, true)`：release 构建下用户没设过
     * 开关时 UI 显示「开」，而 [loadEnabled] 按 [BuildConfig.DEBUG] 算出来是「关」，
     * 于是开关在撒谎。UI 与运行时现在都走这一个入口，规则只有一份。
     *
     * 注意：默认仍然关闭，不为长时间导航的常态 I/O 增加发烫风险。
     */
    fun isEnabledIn(prefs: android.content.SharedPreferences): Boolean =
        resolveLogEnabled(
            userSet = prefs.getBoolean(AppPrefs.LOG_ENABLED_USER_SET, false),
            userValue = prefs.getBoolean(AppPrefs.LOG_ENABLED, false),
            debugBuild = com.dilinkauto.client.BuildConfig.DEBUG,
        )

    /**
     * Rotate: rename current log with timestamp, start fresh.
     * Keeps at most 30 log files (29 archived + current). Oldest are deleted.
     * 立即返回调用线程，所有磁盘操作由后台写线程串行完成。
     */
    fun rotate() {
        writer.rotate()
    }

    /** 等待当前已入队的日志全部刷盘（用于分享打包与服务退出收尾）。 */
    fun flushBlocking(timeoutMs: Long = FileLogWriter.DEFAULT_FLUSH_TIMEOUT_MS): Boolean =
        writer.flushBlocking(timeoutMs)

    fun i(tag: String, msg: String) {
        if (enabled) {
            Log.i(tag, msg)
            write("I", tag, msg)
        }
    }
    fun d(tag: String, msg: String) {
        if (enabled) {
            Log.d(tag, msg)
            write("D", tag, msg)
        }
    }

    /**
     * @param force 绕过 [enabled] 强制落盘（issue #533 现场快照）：release 包默认关闭日志
     *   （[resolveLogEnabled]），但卡顿/断流快照必须事后在 `client.log` 里抓得到 ——
     *   口径同车机 `CarLogWriter.sendUnconditional`（#188 / #200）。
     */
    fun w(tag: String, msg: String, force: Boolean = false) {
        if (enabled || force) {
            Log.w(tag, msg)
            write("W", tag, msg)
        }
    }
    fun e(tag: String, msg: String, t: Throwable? = null) {
        if (!enabled) return
        if (t != null) Log.e(tag, msg, t) else Log.e(tag, msg)
        write("E", tag, "$msg${t?.let { " | ${it.message}" } ?: ""}")
    }

    /** 打包日志：会话日志 + vd-server 日志 + 最近 20 条现场快照文件（issue #533）。 */
    fun zipLogs(): File? = writer.zipLogs(
        extraFiles = listOf(LogArchiver.VD_SERVER_LOG) + PhoneDiagSnapshot.diagFiles(),
    )

    private fun write(level: String, tag: String, msg: String) {
        writer.enqueue(level, tag, msg)
    }
}

/**
 * 诊断日志开关的判定规则（issue #72）。
 *
 * 抽成纯函数是为了能被 JVM 单测直接覆盖：`FileLog` 是持有 writer 线程的对象，
 * 在单测里构造它会真的开文件。
 *
 * @param userSet 用户是否在设置页显式切换过开关
 * @param userValue 用户显式选择的值
 * @param debugBuild 当前构建是否为 debug/pre-release
 * @return 最终是否落盘
 */
internal fun resolveLogEnabled(userSet: Boolean, userValue: Boolean, debugBuild: Boolean): Boolean =
    if (userSet) userValue else debugBuild
