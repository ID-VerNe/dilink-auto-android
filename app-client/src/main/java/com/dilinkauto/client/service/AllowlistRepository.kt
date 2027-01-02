package com.dilinkauto.client.service

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.dilinkauto.protocol.ProtocolDecodeException
import com.dilinkauto.protocol.requirePackageName

/**
 * Encapsulates read/write access and update notifications for the car app allowlist.
 *
 * Centralizes the SharedPreferences storage (`dilinkauto_allowlist`), first-run
 * map seeding, ordered launcher list + default startup app persistence, and live
 * notification to [ConnectionService].
 */
class AllowlistRepository internal constructor(
    private val context: Context,
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    private val seeder: AllowlistSeeder = AllowlistSeeder(KEY_PACKAGES, KEY_CONFIGURED),
    private val isServiceRunning: () -> Boolean = { ConnectionService.serviceState.value != SessionState.IDLE },
) {
    /**
     * Reads the set of allowed packages, or `null` if unconfigured (allow all).
     * If [seedIfUnconfigured] is true and [pm] is provided, seeds defaults on first run.
     */
    fun getAllowedPackages(pm: PackageManager? = null, seedIfUnconfigured: Boolean = false): Set<String>? =
        getOrderedAllowedPackages(pm, seedIfUnconfigured)?.toCollection(LinkedHashSet())

    /**
     * 按手机端自定义顺序读取允许上车的包名列表；未配置时返回 `null`（全量放行）。
     *
     * 首次读取若仅存在旧版无序 [KEY_PACKAGES]，一次性按字母序迁移并落盘至 [KEY_ORDERED_PACKAGES]。
     */
    fun getOrderedAllowedPackages(pm: PackageManager? = null, seedIfUnconfigured: Boolean = false): List<String>? {
        if (seedIfUnconfigured && pm != null && !isConfigured()) {
            seeder.seedIfNeeded(pm, prefs)
        }
        return if (prefs.contains(KEY_ORDERED_PACKAGES)) {
            decodeOrderedPackages(prefs.getString(KEY_ORDERED_PACKAGES, "").orEmpty())
        } else {
            prefs.getStringSet(KEY_PACKAGES, null)?.let { legacy ->
                val migrated = legacy.asSequence()
                    .filter { it.isNotBlank() }
                    .sorted()
                    .distinct()
                    .toList()
                prefs.edit()
                    .putString(KEY_ORDERED_PACKAGES, encodeOrderedPackages(migrated))
                    .apply()
                migrated
            }
        }
    }

    /**
     * Whether the user or seeder has configured the allowlist at least once.
     */
    fun isConfigured(): Boolean = prefs.getBoolean(KEY_CONFIGURED, false)

    /**
     * 读取手机端配置的默认启动应用包名；未配置或已不在白名单内时返回 `null`。
     */
    fun getDefaultStartupPackage(): String? {
        val raw = prefs.getString(KEY_DEFAULT_STARTUP_PACKAGE, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val safePkg = runCatching { requirePackageName(raw) }.getOrNull()
        val allowed = getOrderedAllowedPackages()
        return safePkg?.takeIf { allowed == null || it in allowed }
    }

    /**
     * 保存默认启动应用包名（传 `null` 或空白表示清除），并在需要时通知 [ConnectionService] 实时同步。
     */
    fun saveDefaultStartupPackage(packageName: String?, notifyService: Boolean = true) {
        val cleaned = packageName?.trim()?.takeIf { it.isNotEmpty() }
        val safePkg = if (cleaned != null) {
            try {
                requirePackageName(cleaned)
            } catch (_: ProtocolDecodeException) {
                return
            }
        } else {
            null
        }
        prefs.edit().apply {
            if (safePkg == null) {
                remove(KEY_DEFAULT_STARTUP_PACKAGE)
            } else {
                putString(KEY_DEFAULT_STARTUP_PACKAGE, safePkg)
            }
        }.apply()

        if (notifyService) {
            notifyServiceUpdated()
        }
    }

    /**
     * Persists the selected packages, marks configured, and optionally notifies
     * [ConnectionService] if a session is currently active.
     *
     * 保留已有条目的自定义顺序，并将新增条目按字母序追加到末尾。
     */
    fun saveAllowedPackages(packages: Set<String>, notifyService: Boolean = true) {
        val existingOrder = getOrderedAllowedPackages().orEmpty()
        val retained = existingOrder.filter { it in packages }
        val retainedSet = retained.toHashSet()
        val added = packages.asSequence()
            .filter { it.isNotBlank() && it !in retainedSet }
            .sorted()
            .toList()
        saveOrderedAllowedPackages(retained + added, notifyService = notifyService)
    }

    /**
     * 按自定义顺序持久化允许上车的应用列表，同时维护旧键 [KEY_PACKAGES] 兼容，
     * 若当前默认启动应用已被移除则自动清除。
     */
    fun saveOrderedAllowedPackages(packages: List<String>, notifyService: Boolean = true) {
        val ordered = packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        val orderedSet = ordered.toHashSet()
        val currentStartup = prefs.getString(KEY_DEFAULT_STARTUP_PACKAGE, null)
        val clearStartup = currentStartup != null && currentStartup !in orderedSet
        prefs.edit().apply {
            putString(KEY_ORDERED_PACKAGES, encodeOrderedPackages(ordered))
            putStringSet(KEY_PACKAGES, orderedSet)
            putBoolean(KEY_CONFIGURED, true)
            if (clearStartup) {
                remove(KEY_DEFAULT_STARTUP_PACKAGE)
            }
        }.apply()

        if (notifyService) {
            notifyServiceUpdated()
        }
    }

    /**
     * Notifies [ConnectionService] that the allowlist has changed so the car grid
     * updates live, provided the service is running.
     */
    fun notifyServiceUpdated() {
        if (isServiceRunning()) {
            val intent = Intent(context, ConnectionService::class.java).apply {
                action = ACTION_ALLOWLIST_UPDATED
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                // Ignore if context cannot start service (e.g. background restrictions)
            }
        }
    }

    companion object {
        const val PREFS_NAME = "dilinkauto_allowlist"
        const val KEY_PACKAGES = "allowed_packages"
        const val KEY_ORDERED_PACKAGES = "allowed_packages_ordered"
        const val KEY_DEFAULT_STARTUP_PACKAGE = "default_startup_package"
        const val KEY_CONFIGURED = "allowlist_configured"
        const val ACTION_ALLOWLIST_UPDATED = "com.dilinkauto.client.ALLOWLIST_UPDATED"

        internal fun encodeOrderedPackages(packages: List<String>): String =
            packages.joinToString("\n")

        internal fun decodeOrderedPackages(raw: String): List<String> =
            if (raw.isEmpty()) {
                emptyList()
            } else {
                raw.split('\n')
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .toList()
            }
    }
}
