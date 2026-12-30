package com.dilinkauto.server.service

/**
 * 进程内断线重连前台应用恢复快照（仅内存，不持久化，冷启动为空）。
 *
 * 仅在非用户主动断开（`!userDisconnected`）且当前有前台镜像应用时记录，
 * 用于在同设备短时抖动重连后一次性恢复先前打开的应用。
 */
internal data class ReconnectAppSnapshot(
    val packageName: String,
    val phoneName: String,
    val capturedAtMonoMs: Long,
)

/**
 * 断线重连前台应用恢复纯策略：校验同设备、有效期窗口、包名仍在应用列表及白名单内。
 */
internal object ReconnectContinuityPolicy {

    /** 恢复快照有效期：2 分钟。超过该窗口视为新行程，不再自动拉起旧应用。 */
    const val DEFAULT_EXPIRY_MS = 120_000L

    @Suppress("LongParameterList")
    fun shouldRestoreApp(
        snapshot: ReconnectAppSnapshot?,
        currentPhoneName: String,
        nowMonoMs: Long,
        availablePackages: Set<String>,
        allowedPackages: Set<String>,
        expiryMs: Long = DEFAULT_EXPIRY_MS,
    ): Boolean {
        if (snapshot == null) return false
        val elapsedMs = nowMonoMs - snapshot.capturedAtMonoMs
        return snapshot.packageName.isNotBlank() &&
            snapshot.phoneName.isNotBlank() &&
            snapshot.phoneName == currentPhoneName &&
            elapsedMs in 0L..expiryMs &&
            snapshot.packageName in availablePackages &&
            (allowedPackages.isEmpty() || snapshot.packageName in allowedPackages)
    }
}
