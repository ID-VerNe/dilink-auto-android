package com.dilinkauto.client.service

/**
 * 「未连接时自动退出」的纯判据（issue #306）。
 *
 * 背景：手机端是**被动监听端**（车机主动连 9637），从启动起就是前台服务 +
 * 无限监听，没有任何空闲退出分支；`START_STICKY` 又保证被系统杀掉后重启。
 * 用户实测近一月前台服务时长 139 小时 / 启动 413 次，通知栏长期挂「等待连接」，
 * 进程常驻阻碍系统进入 Doze。
 *
 * 语义（2026-12-02 与发起人确认）：
 *  - 自动拉起（`MainActivity.onCreate`）：短窗口 2 分钟，打开 App 看一眼就退出；
 *  - 手动点「开始」：用户明确表达「我要等车机」，给更长的窗口，默认 10 分钟，
 *    设置页可配 5 / 10 / 15 分钟；
 *  - 已连接 / 投屏中：不退出（本类不参与，走既有保活）。
 *
 * 纯逻辑、不依赖 Android，JVM 单测直接覆盖。
 */
object IdleExitPolicy {

    /** 自动拉起的空闲退出窗口：2 分钟。 */
    const val AUTO_START_TIMEOUT_MS = 2 * 60_000L

    /** 手动点「开始」的默认等待窗口（分钟）。 */
    const val DEFAULT_MANUAL_TIMEOUT_MIN = 10

    /** 手动等待窗口允许配置的下限（分钟）。 */
    const val MIN_MANUAL_TIMEOUT_MIN = 5

    /** 手动等待窗口允许配置的上限（分钟）。 */
    const val MAX_MANUAL_TIMEOUT_MIN = 15

    /**
     * 把持久化的配置值夹到合法区间。
     *
     * 0 / 负数（key 缺失、旧版本残留、手改 prefs）一律回落到默认值，
     * 避免「配置坏了等于永不退出」把 #306 又带回来。
     */
    fun sanitizeManualTimeoutMin(rawMin: Int): Int =
        if (rawMin <= 0) DEFAULT_MANUAL_TIMEOUT_MIN
        else rawMin.coerceIn(MIN_MANUAL_TIMEOUT_MIN, MAX_MANUAL_TIMEOUT_MIN)

    /**
     * 本轮监听的空闲退出时长。
     *
     * @param manualStart true = 用户手动点「开始」；false = App 自动拉起或
     *   `START_STICKY` 系统重启（无用户操作，按自动语义处理）
     * @param manualTimeoutMin 设置页配置的手动等待分钟数；调用方通常直接传
     *   prefs 里的原始值，越界由 [sanitizeManualTimeoutMin] 兜底
     */
    fun timeoutMs(manualStart: Boolean, manualTimeoutMin: Int): Long =
        if (manualStart) sanitizeManualTimeoutMin(manualTimeoutMin) * 60_000L
        else AUTO_START_TIMEOUT_MS
}
