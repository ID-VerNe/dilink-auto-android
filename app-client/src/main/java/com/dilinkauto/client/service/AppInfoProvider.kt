package com.dilinkauto.client.service

import android.content.Context
import android.content.pm.PackageManager
import com.dilinkauto.client.ClientApp
import com.dilinkauto.protocol.AppInfo

/**
 * Assembles the wire-ready [AppInfo] list (audit R3-SRP-18): query the enabled
 * launcher apps (filtered by `allowedPackages` before IPC/icon work), derive
 * each package's change hash, gate the icon through [IconHashGate], categorize
 * and sort.
 *
 * Extracted from `AppListBuilder`, which resolves the allowlist and performs
 * the actual send.
 */
internal class AppInfoProvider(
    private val context: Context,
    private val iconLoader: (PackageManager, String, Int, String) -> ByteArray = { pm, pkg, size, hash ->
        ClientApp.loadIconPng(pm, pkg, size, cacheKey = hash)
    },
) {

    fun build(
        iconGate: IconHashGate,
        allowedPackages: Set<String>? = null,
        stagedHashes: MutableMap<String, String>? = null,
    ): List<AppInfo> {
        val pm = context.packageManager
        // Hidden-component and early allowlist filtering live in LauncherApps (audit R3-DRY-08).
        return LauncherApps.queryEnabled(pm, allowedPackages).map { info ->
            val pkg = info.activityInfo.packageName
            // Use lastUpdateTime as a lightweight change indicator. The car-side
            // AppIconCache handles persistence, multi-size resizing, and
            // in-memory Bitmap caching.
            val hash = packageHash(pm, pkg)
            val iconPng = if (stagedHashes != null) {
                iconGate.iconForStaged(pkg, hash, stagedHashes) { iconLoader(pm, pkg, 192, hash) }
            } else {
                iconGate.iconFor(pkg, hash) { iconLoader(pm, pkg, 192, hash) }
            }
            AppInfo(
                pkg,
                info.loadLabel(pm).toString(),
                AppCategorizer.categorize(pkg),
                iconPng,
                hash,
            )
        }.sortedBy { it.category.id }
    }

    private fun packageHash(pm: PackageManager, pkg: String): String = try {
        pm.getPackageInfo(pkg, 0).lastUpdateTime.toString()
    } catch (_: Exception) {
        ""
    }
}
