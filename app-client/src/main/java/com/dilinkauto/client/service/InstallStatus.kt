package com.dilinkauto.client.service

import com.dilinkauto.client.R

/**
 * Classification of the car-app install status string produced by
 * [ConnectionService.installCarApp].
 *
 * The status is a free-form string surfaced to the UI; the UI needs to know
 * whether to show a spinner, a success check, an error, or an auth-needed
 * retry. Parsing is centralized here so [OnboardingScreen], [CarInstallCard],
 * and [InstallStatusCard] agree on the classification instead of each
 * re-implementing the `status.contains(...)` chain.
 *
 * Stage labels ([stageKeywords]) are exposed as `Pair<String, Int>` (keyword,
 * string-resource id) so callers can resolve them in a @Composable context
 * with `stringResource`. The keyword is matched case-insensitively against
 * the status string to find the current stage index.
 */
enum class InstallStatus {
    IDLE,
    SEARCHING,
    CONNECTING,
    CHECKING,
    PUSHING,
    INSTALLING,
    LAUNCHING,
    AUTH_NEEDED,
    DONE,
    ERROR;

    val isInProgress: Boolean
        get() = this == SEARCHING || this == CONNECTING || this == CHECKING ||
            this == PUSHING || this == INSTALLING || this == LAUNCHING

    val isTerminal: Boolean
        get() = this == DONE || this == ERROR || this == AUTH_NEEDED

    /** 当前枚举对应的 6 阶段序号（0..5），非安装中阶段返回 -1，不依赖本地化文案。 */
    val stageIndex: Int
        get() = when (this) {
            SEARCHING -> 0
            CONNECTING -> 1
            CHECKING -> 2
            PUSHING -> 3
            INSTALLING -> 4
            LAUNCHING -> 5
            else -> -1
        }

    companion object {
        /**
         * 6 个安装阶段按执行顺序排列，由结构化枚举直接映射到本地化文案资源 ID，
         * 供阶段进度清单使用（不再依赖英文子串匹配）。
         */
        val stages: List<Pair<InstallStatus, Int>> = listOf(
            SEARCHING to R.string.car_install_status_searching,
            CONNECTING to R.string.car_install_status_connecting,
            CHECKING to R.string.car_install_status_checking_version,
            PUSHING to R.string.car_install_status_pushing,
            INSTALLING to R.string.car_install_status_installing_stage,
            LAUNCHING to R.string.car_install_status_launching
        )

        /**
         * 旧版英文关键词表（兜底兼容历史串与既有测试，主路径请使用 [stages] 与 [stageIndex(InstallStatus)]）。
         */
        val stageKeywords: List<Pair<String, Int>> = listOf(
            "Searching" to R.string.car_install_status_searching,
            "Connecting" to R.string.car_install_status_connecting,
            "Checking" to R.string.car_install_status_checking_version,
            "Push" to R.string.car_install_status_pushing,
            "Install" to R.string.car_install_status_installing_stage,
            "Launching" to R.string.car_install_status_launching
        )

        fun parse(status: String): InstallStatus {
            if (status.isEmpty()) return IDLE
            fun has(kw: String) = status.contains(kw, ignoreCase = true)
            return when {
                has("Success") || has("installed") || has("up-to-date") -> DONE
                has("Authorization") -> AUTH_NEEDED
                has("Error") || has("Failed") || has("not found") -> ERROR
                has("Searching") -> SEARCHING
                has("Connecting") -> CONNECTING
                has("Checking") -> CHECKING
                has("Push") -> PUSHING
                has("Install") -> INSTALLING
                has("Launching") -> LAUNCHING
                else -> IDLE
            }
        }

        /** 按结构化枚举计算阶段序号（0..5），非安装中状态返回 -1。 */
        fun stageIndex(status: InstallStatus): Int = status.stageIndex

        /** 兜底旧串接口：按英文关键词匹配阶段序号，仅在无结构化枚举时使用。 */
        fun stageIndex(status: String): Int =
            stageKeywords.indexOfLast { status.contains(it.first, ignoreCase = true) }
    }
}
