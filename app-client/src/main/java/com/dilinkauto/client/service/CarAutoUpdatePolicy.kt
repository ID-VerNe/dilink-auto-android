package com.dilinkauto.client.service

/**
 * 握手阶段「车机 App 版本落后 → 自动推送内嵌车机包」的纯判定（issue #392）。
 *
 * 只有初始握手（非 STREAMING）才可能触发；判定本身不碰 Android / 协程 / 文件系统，
 * 副作用（读 prefs、触发 [CarAppInstallHost]、断开会话）留在 `ConnectionService`。
 */
internal enum class CarAutoUpdateDecision {
    /** 开关 `car_auto_update` 关闭（默认）。 */
    DISABLED,

    /** 流式会话中途（如旋转重握手）：绝不中途打断（issue #392 明确不做）。 */
    STREAMING,

    /** 车机未上报版本（老车机空串）或手机版本为空，无法比较，不猜。 */
    CAR_VERSION_UNKNOWN,

    /** 车机版本 >= 手机版本，无需推送。 */
    CAR_CURRENT,

    /** 内嵌 `filesDir/app-server.apk` 不存在，无从推送。 */
    APK_MISSING,

    /** 已有安装在进行（手动按钮或上一次自动推送），不并发。 */
    IN_FLIGHT,

    /** 距离上次自动推送尝试不足冷却窗口，避免失败/未生效时反复重试死循环。 */
    COOLDOWN,

    /** 触发自动推送。 */
    TRIGGER,
}

internal object CarAutoUpdatePolicy {
    /** 自动推送冷却窗口（与旧 `autoUpdateFailedAt` 的 5 分钟口径一致）。 */
    const val FAILURE_COOLDOWN_MS = 5 * 60 * 1000L

    fun decide(
        enabled: Boolean,
        streaming: Boolean,
        phoneVersionName: String,
        carVersionName: String,
        embeddedApkExists: Boolean,
        installInFlight: Boolean,
        nowMs: Long,
        lastAttemptAtMs: Long,
    ): CarAutoUpdateDecision {
        if (!enabled) return CarAutoUpdateDecision.DISABLED
        if (streaming) return CarAutoUpdateDecision.STREAMING
        if (phoneVersionName.isBlank() || carVersionName.isBlank()) {
            return CarAutoUpdateDecision.CAR_VERSION_UNKNOWN
        }
        // 只有手机版本严格高于车机版本才推送；相等/车机更新一律不动。
        if (compareVersions(phoneVersionName, carVersionName) <= 0) {
            return CarAutoUpdateDecision.CAR_CURRENT
        }
        if (!embeddedApkExists) return CarAutoUpdateDecision.APK_MISSING
        if (installInFlight) return CarAutoUpdateDecision.IN_FLIGHT
        if (lastAttemptAtMs > 0L && nowMs - lastAttemptAtMs < FAILURE_COOLDOWN_MS) {
            return CarAutoUpdateDecision.COOLDOWN
        }
        return CarAutoUpdateDecision.TRIGGER
    }
}
