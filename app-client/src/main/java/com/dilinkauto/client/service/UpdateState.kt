package com.dilinkauto.client.service

/**
 * 手机端自更新的运行时状态（issue #391）。
 *
 * 状态迁移规则集中在 [UpdateStateMachine]（纯函数，JVM 单测直接覆盖），
 * 网络/文件/安装副作用由 [UpdateManager] 负责。
 */
sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class Available(val version: String, val sizeBytes: Long, val notes: String = "") : UpdateState()
    data class Downloading(val progress: Int, val version: String) : UpdateState()
    data class ReadyToInstall(val version: String) : UpdateState()
    data class Installing(val version: String) : UpdateState()
    data class UpToDate(val version: String) : UpdateState()
    data class Error(val message: String) : UpdateState()
}

/** 检查结果的判定：远端严格更新才算有更新，相等/更旧一律按已是最新处理。 */
internal enum class CheckDisposition { NEWER, UP_TO_DATE }

/**
 * 更新状态机的合法迁移表。
 *
 * 每个函数接受当前状态、返回迁移后的状态；当前状态不允许该动作时返回 null
 * （`UpdateManager` 据此拒绝并发/乱序触发，例如下载中点「检查更新」、
 * 已就绪时自动检查再次覆盖状态）。
 */
internal object UpdateStateMachine {

    fun startCheck(state: UpdateState): UpdateState? = when (state) {
        is UpdateState.Idle, is UpdateState.UpToDate, is UpdateState.Error, is UpdateState.Available -> UpdateState.Checking
        else -> null
    }

    fun checkFoundNewer(state: UpdateState, version: String, sizeBytes: Long, notes: String): UpdateState? =
        if (state is UpdateState.Checking) UpdateState.Available(version, sizeBytes, notes) else null

    fun checkUpToDate(state: UpdateState, version: String): UpdateState? =
        if (state is UpdateState.Checking) UpdateState.UpToDate(version) else null

    fun checkFailed(state: UpdateState, message: String): UpdateState? =
        if (state is UpdateState.Checking) UpdateState.Error(message) else null

    fun startDownload(state: UpdateState): UpdateState? =
        (state as? UpdateState.Available)?.let { UpdateState.Downloading(0, it.version) }

    fun downloadProgress(state: UpdateState, percent: Int): UpdateState? =
        (state as? UpdateState.Downloading)?.let {
            UpdateState.Downloading(percent.coerceIn(0, 100), it.version)
        }

    fun downloadReady(state: UpdateState): UpdateState? =
        (state as? UpdateState.Downloading)?.let { UpdateState.ReadyToInstall(it.version) }

    fun downloadFailed(state: UpdateState, message: String): UpdateState? =
        if (state is UpdateState.Downloading) UpdateState.Error(message) else null

    fun startInstall(state: UpdateState): UpdateState? =
        (state as? UpdateState.ReadyToInstall)?.let { UpdateState.Installing(it.version) }

    fun installFinished(state: UpdateState): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.UpToDate(it.version) }

    fun installReturnedToReady(state: UpdateState): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.ReadyToInstall(it.version) }

    fun installFailed(state: UpdateState, message: String): UpdateState? =
        if (state is UpdateState.Installing) UpdateState.Error(message) else null
}

/** 与 Android API 无关的更新判定：版本新旧、6h 冷却、下载进度。 */
internal object UpdatePolicy {
    /** 自动检查冷却：6 小时。 */
    const val CHECK_COOLDOWN_MS = 6 * 60 * 60 * 1000L

    fun checkDisposition(remote: String, current: String): CheckDisposition =
        if (compareVersions(remote, current) > 0) CheckDisposition.NEWER else CheckDisposition.UP_TO_DATE

    /**
     * 自动检查（非手动）是否允许发起。
     *
     * - 开关关闭：不允许；
     * - 从未检查过（<=0）：允许；
     * - 系统时钟被回拨（now < last）：按允许处理，避免长期卡在冷却里；
     * - 距上次成功检查满 [cooldownMs]：允许；否则冷却中。
     */
    fun autoCheckAllowed(
        enabled: Boolean,
        lastCheckMs: Long,
        nowMs: Long,
        cooldownMs: Long = CHECK_COOLDOWN_MS
    ): Boolean {
        if (!enabled) return false
        if (lastCheckMs <= 0L) return true
        if (nowMs < lastCheckMs) return true
        return nowMs - lastCheckMs >= cooldownMs
    }

    /** 已下载字节数占总大小的百分比（0..100；大小未知时返回 0）。 */
    fun progressPercent(downloaded: Long, total: Long): Int {
        if (total <= 0L) return 0
        return ((downloaded.coerceIn(0L, total) * 100L) / total).toInt()
    }
}