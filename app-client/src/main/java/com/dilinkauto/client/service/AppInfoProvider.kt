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
        orderedPackages: List<String>? = null,
    ): List<AppInfo> {
        val pm = context.packageManager
        // Hidden-component and early allowlist filtering live in LauncherApps (audit R3-DRY-08).
        val apps = LauncherApps.queryEnabled(pm, allowedPackages).map { info ->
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
        }
        return sortAppInfos(apps, orderedPackages)
    }

    private fun packageHash(pm: PackageManager, pkg: String): String = try {
        pm.getPackageInfo(pkg, 0).lastUpdateTime.toString()
    } catch (_: Exception) {
        ""
    }

    companion object {
        /**
         * 若手机端配置了自定义顺序，则优先按 [orderedPackages] 顺序排列；
         * 未在列表中的兜底条目保持按类别 ID 升序。
         */
        internal fun sortAppInfos(apps: List<AppInfo>, orderedPackages: List<String>?): List<AppInfo> {
            if (orderedPackages.isNullOrEmpty()) {
                return apps.sortedBy { it.category.id }
            }
            val orderIndex = HashMap<String, Int>(orderedPackages.size)
            orderedPackages.forEachIndexed { index, pkg ->
                orderIndex.putIfAbsent(pkg, index)
            }
            return apps.sortedWith(
                compareBy<AppInfo> { orderIndex[it.packageName] ?: Int.MAX_VALUE }
                    .thenBy { it.category.id },
            )
        }
    }
}
