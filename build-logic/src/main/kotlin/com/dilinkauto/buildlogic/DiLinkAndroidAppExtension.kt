package com.dilinkauto.buildlogic

import org.gradle.api.Project

/**
 * Android 应用模块约定插件（`dilink.android.app`）的配置扩展。
 *
 * 用于在 `app-client` 与 `app-server` 之间声明少量模块级差异（如是否用正式签名签署 debug 变体），
 * 并向模块脚本暴露统一的 release 构建判定函数，避免重复判断任务名。
 */
open class DiLinkAndroidAppExtension(private val project: Project) {
    /**
     * 正式签名环境变量齐全时，是否同时将 `release` signingConfig 应用到 `debug` 变体。
     *
     * 默认 `false`（仅签署 release 变体，如 `app-server`）；
     * `app-client` 设为 `true`，以保证手机端 debug 与 release 包可互相覆盖安装。
     */
    var signDebugWithReleaseKey: Boolean = false

    // 单点惰性求值：同一模块内签名守卫与 embedServerApk 共享同一判定结果。
    private val releaseBuildRequested: Boolean by lazy {
        project.gradle.startParameter.taskNames.any {
            it.contains("release", ignoreCase = true)
        }
    }

    /** 本次 Gradle 调用是否请求了 release 变体（任务名包含 release，忽略大小写）。 */
    fun isReleaseBuildRequested(): Boolean = releaseBuildRequested
}
