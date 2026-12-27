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

    /**
     * 失败态（issue #396 OBS-2）。
     *
     * @param retry 用户点「重试」时该走哪条路径：[UpdateRetry.REINSTALL] 直接重试安装本地
     *              已校验包（不重新下载），[UpdateRetry.RECHECK] 重新检查更新。
     * @param version 安装阶段失败时保留的版本号；[UpdateRetry.REINSTALL] 靠它回到 Installing。
     * @param silentOnMain 为 true 表示后台自动检查失败，主界面横幅静默隐藏，但设置页「关于」仍可见。
     */
    data class Error(
        val message: String,
        val retry: UpdateRetry = UpdateRetry.RECHECK,
        val version: String? = null,
        val silentOnMain: Boolean = false,
    ) : UpdateState()

    /**
     * 缺少「安装未知应用」权限时的独立恢复态：本地已校验包仍在磁盘上，
     * 用户从系统授权页返回前台后由 [UpdateManager.onAppResumed] 自动续装。
     */
    data class PermissionRequired(
        val version: String,
        val message: String,
    ) : UpdateState()
}

/** `Error` 状态「重试」的语义（issue #396 OBS-2）。 */
enum class UpdateRetry { RECHECK, REINSTALL }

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
        is UpdateState.Idle, is UpdateState.UpToDate, is UpdateState.Available -> UpdateState.Checking
        // 只有「检查/下载失败」的 Error 允许重新检查；「安装失败」的 Error 与 PermissionRequired 本地已校验包还在，
        // 自动重查会把它删掉重下（issue #396 OBS-2），必须由用户点「重试」走 REINSTALL。
        is UpdateState.Error -> if (state.retry == UpdateRetry.RECHECK) UpdateState.Checking else null
        else -> null
    }

    fun checkFoundNewer(state: UpdateState, version: String, sizeBytes: Long, notes: String): UpdateState? =
        if (state is UpdateState.Checking) UpdateState.Available(version, sizeBytes, notes) else null

    fun checkUpToDate(state: UpdateState, version: String): UpdateState? =
        if (state is UpdateState.Checking) UpdateState.UpToDate(version) else null

    fun checkFailed(state: UpdateState, message: String, silentOnMain: Boolean = false): UpdateState? =
        if (state is UpdateState.Checking) {
            UpdateState.Error(message, UpdateRetry.RECHECK, silentOnMain = silentOnMain)
        } else {
            null
        }

    fun startDownload(state: UpdateState): UpdateState? =
        (state as? UpdateState.Available)?.let { UpdateState.Downloading(0, it.version) }

    fun downloadProgress(state: UpdateState, percent: Int): UpdateState? =
        (state as? UpdateState.Downloading)?.let {
            UpdateState.Downloading(percent.coerceIn(0, 100), it.version)
        }

    fun downloadReady(state: UpdateState): UpdateState? =
        (state as? UpdateState.Downloading)?.let { UpdateState.ReadyToInstall(it.version) }

    fun downloadFailed(state: UpdateState, message: String): UpdateState? =
        if (state is UpdateState.Downloading) UpdateState.Error(message, UpdateRetry.RECHECK) else null

    fun startInstall(state: UpdateState): UpdateState? =
        (state as? UpdateState.ReadyToInstall)?.let { UpdateState.Installing(it.version) }

    fun installFinished(state: UpdateState): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.UpToDate(it.version) }

    fun installReturnedToReady(state: UpdateState): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.ReadyToInstall(it.version) }

    fun installNeedsPermission(state: UpdateState, message: String): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.PermissionRequired(it.version, message) }

    fun installFailed(
        state: UpdateState,
        message: String,
        retry: UpdateRetry = UpdateRetry.REINSTALL,
    ): UpdateState? =
        (state as? UpdateState.Installing)?.let { UpdateState.Error(message, retry, it.version) }

    /**
     * 从「安装失败或等待授权但本地已校验包还在」的状态直接重试安装（issue #396 OBS-2）：
     * 不重新检查、不重新下载，只把状态推回 [UpdateState.Installing]。
     */
    fun startRetryInstall(state: UpdateState): UpdateState? = when (state) {
        is UpdateState.Error ->
            if (state.retry == UpdateRetry.REINSTALL && !state.version.isNullOrBlank()) {
                UpdateState.Installing(state.version)
            } else {
                null
            }
        is UpdateState.PermissionRequired ->
            if (state.version.isNotBlank()) UpdateState.Installing(state.version) else null
        else -> null
    }

    /**
     * 忽略当前错误/授权提示：
     * - [UpdateRetry.RECHECK] 错误直接清回 [UpdateState.Idle]；
     * - [UpdateRetry.REINSTALL] 错误与 [UpdateState.PermissionRequired] 在本地已校验包仍在时
     *   退回 [UpdateState.ReadyToInstall]（保留安装包不重下），包已缺失时退回 [UpdateState.Idle]。
     */
    fun dismissError(state: UpdateState, hasVerifiedApk: Boolean): UpdateState? = when (state) {
        is UpdateState.Error -> when (state.retry) {
            UpdateRetry.RECHECK -> UpdateState.Idle
            UpdateRetry.REINSTALL ->
                if (hasVerifiedApk && !state.version.isNullOrBlank()) {
                    UpdateState.ReadyToInstall(state.version)
                } else {
                    UpdateState.Idle
                }
        }
        is UpdateState.PermissionRequired ->
            if (hasVerifiedApk && state.version.isNotBlank()) {
                UpdateState.ReadyToInstall(state.version)
            } else {
                UpdateState.Idle
            }
        else -> null
    }

    /** 仅当处于等待「安装未知应用」权限且系统已授予该权限时，返回前台后自动续装。 */
    fun shouldAutoResumeInstall(state: UpdateState, canRequestPackageInstalls: Boolean): Boolean =
        state is UpdateState.PermissionRequired && canRequestPackageInstalls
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
        cooldownMs: Long = CHECK_COOLDOWN_MS,
    ): Boolean = when {
        !enabled -> false
        lastCheckMs <= 0L || nowMs < lastCheckMs -> true
        else -> nowMs - lastCheckMs >= cooldownMs
    }

    /** 已下载字节数占总大小的百分比（0..100；大小未知时返回 0）。 */
    fun progressPercent(downloaded: Long, total: Long): Int {
        if (total <= 0L) return 0
        return ((downloaded.coerceIn(0L, total) * 100L) / total).toInt()
    }
}

/** 落盘的待安装包元数据（issue #396 OBS-1）：进程重启后据此判定能否恢复 ReadyToInstall。 */
data class PendingUpdateMeta(val version: String, val sizeBytes: Long, val sha256: String)

/**
 * 进程重启后对上次遗留更新包的处置（issue #396 OBS-1；系统安装器成功后按已装版本收口）。
 *
 * 只有元数据齐全、包仍在且大小与 SHA-256 都与元数据一致，**且当前已安装版本仍低于待安装版本**
 * 时，才恢复 [UpdateState.ReadyToInstall]；任一条件不满足都返回 null，由调用方删除残留包、
 * 清理元数据并回到 [UpdateState.Idle]。
 *
 * `installedVersion` 条件覆盖「系统安装器拉起成功 → 系统覆盖安装 → 进程被替换重启」：
 * 此时 `filesDir/update.apk` 与 `update_pending_*` 仍保留，仅凭哈希校验会把**已安装的同一版本**
 * 误恢复成 `ReadyToInstall`（无忽略入口且 `startCheck` 拒绝 `ReadyToInstall`，会卡住后续检查），
 * 所以已装版本 >= 待安装版本一律按无效残留清理。
 */
internal object UpdatePendingPolicy {
    private val SHA256_HEX = Regex("""^[0-9a-fA-F]{64}$""")

    /**
     * 哈希计算前的廉价元数据/版本/大小预校验：任一条件不满足即可直接跳过昂贵的 SHA-256 流式读取。
     */
    fun canRestoreMetadata(
        meta: PendingUpdateMeta?,
        apkExists: Boolean,
        apkSize: Long,
        installedVersion: String,
    ): Boolean =
        meta != null &&
            apkExists &&
            meta.version.isNotBlank() &&
            meta.sizeBytes > 0L &&
            SHA256_HEX.matches(meta.sha256) &&
            // 已安装版本不低于待安装版本（相等 = 系统安装器已装成功；更新 = 外部已装更新版本）→ 不恢复。
            !(installedVersion.isNotBlank() && compareVersions(installedVersion, meta.version) >= 0) &&
            apkSize == meta.sizeBytes

    fun restore(
        meta: PendingUpdateMeta?,
        apkExists: Boolean,
        apkSize: Long,
        apkSha256: String?,
        installedVersion: String,
    ): UpdateState? {
        if (!canRestoreMetadata(meta, apkExists, apkSize, installedVersion)) return null
        val pending = meta ?: return null
        if (apkSha256 == null || !apkSha256.equals(pending.sha256, ignoreCase = true)) return null
        return UpdateState.ReadyToInstall(pending.version)
    }
}
