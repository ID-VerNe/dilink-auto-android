package com.dilinkauto.client

import android.content.Context
import android.util.Log
import com.dilinkauto.client.service.PhoneDiagSnapshot
import com.dilinkauto.protocol.AppPrefs
import java.io.File

/**
 * 基于文件的客户端日志记录器（绕过 Android logcat 过滤）。
 * 写入应用私有目录 `filesDir/logs/client.log` 并同步输出到 `android.util.Log`，
 * 不依赖 `MANAGE_EXTERNAL_STORAGE` 权限。
 *
 * 轮转时将当前日志按时间戳重命名（`client-YYYYMMDD-HHmmss.log`）并开启新文件。
 * 线程安全：所有打开、16 KiB 缓冲写入、刷盘与轮转均委派给 [FileLogWriter] 单一后台写线程。
 */
@Suppress("TooManyFunctions")
object FileLog {

    private const val PRIVATE_LOGS_DIR_NAME = "logs"
    private const val CLIENT_LOG_NAME = "client.log"

    /** Toggled from Settings. When false, no file writes or logcat output. */
    @Volatile var enabled = true

    private val writerLock = Any()

    @Volatile private var configuredLogDir: File? = null

    @Volatile private var writerInstance: FileLogWriter? = null

    /**
     * 绑定应用私有日志目录 `filesDir/logs`（由 `ClientApp.onCreate` / `ConnectionService.onCreate` 调用）。
     * 若在首次写入前已指向同一目录则幂等跳过。
     */
    fun init(context: Context) {
        val targetDir = File(context.applicationContext.filesDir, PRIVATE_LOGS_DIR_NAME)
        synchronized(writerLock) {
            if (configuredLogDir?.absolutePath == targetDir.absolutePath) return
            configuredLogDir = targetDir
            // 若此前在未初始化时懒创建过临时写入器，安全收尾并切到正式私有目录。
            writerInstance?.close()
            writerInstance = null
        }
    }

    private val activeWriter: FileLogWriter
        get() {
            writerInstance?.let { return it }
            return synchronized(writerLock) {
                writerInstance ?: run {
                    val dir = configuredLogDir ?: File(System.getProperty("java.io.tmpdir"), "dilinkauto-logs")
                    val archiver = LogArchiver(dir)
                    FileLogWriter(
                        logDir = dir,
                        logFile = File(dir, CLIENT_LOG_NAME),
                        archiver = archiver,
                    ).also { writerInstance = it }
                }
            }
        }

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
        activeWriter.rotate()
    }

    /** 等待当前已入队的日志全部刷盘（用于分享打包与服务退出收尾）。 */
    fun flushBlocking(timeoutMs: Long = FileLogWriter.DEFAULT_FLUSH_TIMEOUT_MS): Boolean =
        activeWriter.flushBlocking(timeoutMs)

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

    /** 打包日志：应用私有会话日志 + 可读时的 vd-server 日志 + 最近 20 条现场快照文件（issue #533）。 */
    fun zipLogs(): File? = activeWriter.zipLogs(
        extraFiles = listOf(LogArchiver.VD_SERVER_LOG) + PhoneDiagSnapshot.diagFiles(),
    )

    private fun write(level: String, tag: String, msg: String) {
        activeWriter.enqueue(level, tag, msg)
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
