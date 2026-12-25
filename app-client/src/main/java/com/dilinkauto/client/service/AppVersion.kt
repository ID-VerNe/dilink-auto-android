package com.dilinkauto.client.service

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager

/**
 * Read an installed app's version label as a string, with a versionCode
 * fallback for pre-semver peers.
 *
 * Extracted from [ConnectionService] (which built this string at multiple
 * sites: car-install version check and app-info data) and from
 * [com.dilinkauto.client.ui.SettingsScreen]'s about card. The
 * `versionName ?: longVersionCode.toString()` shape was duplicated at each site.
 *
 * @param preferCode when true, return versionCode as a string (used when the
 *                   peer only speaks versionCode integers — pre-0.17.0 cars).
 */
object AppVersion {
    /**
     * The app's versionName, falling back to versionCode when name is null.
     *
     * Defaults to the calling app's own package; pass [packageName] to read
     * another app (e.g. when the car reports its package in a handshake).
     */
    fun label(context: Context, preferCode: Boolean = false, packageName: String = context.packageName): String =
        label(context.packageManager.getPackageInfo(packageName, 0), preferCode)

    /** 供 JVM 单测直接验证版本格式化逻辑，避免引入 Robolectric/Mockito。 */
    internal fun label(pi: PackageInfo, preferCode: Boolean = false): String =
        if (preferCode) {
            pi.longVersionCode.toString()
        } else {
            pi.versionName ?: pi.longVersionCode.toString()
        }

    /** versionName or empty string — used by AppInfoDataMessage and the about card. */
    fun nameOrEmpty(context: Context, packageName: String = context.packageName): String =
        try {
            context.packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        }
}

