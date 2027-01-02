package com.dilinkauto.client.service

import android.content.Context
import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.AppListMessage
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.LauncherConfigMessage
import com.dilinkauto.protocol.ProtocolDecodeException
import com.dilinkauto.protocol.requirePackageName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Builds and sends the car-visible app list on behalf of [ConnectionService].
 *
 * The user's allowlist (see [com.dilinkauto.client.AllowlistScreen]) is resolved
 * first and passed into [AppInfoProvider.build] so component checks, metadata
 * lookups, and 192×192 PNG icon encoding run only for allowlisted packages.
 * Icon data is sent once per package per session ([IconHashGate]); the car's
 * AppIconCache persists them across sessions.
 *
 * List assembly lives in [AppInfoProvider] and the icon suppression in
 * [IconHashGate] (audit R3-SRP-18); this class resolves the allowlist and
 * performs the send.
 */
internal class AppListBuilder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val appInfoProvider: AppInfoProvider = AppInfoProvider(context),
    private val allowlistRepo: AllowlistRepository = AllowlistRepository(context),
    private val iconGate: IconHashGate = IconHashGate(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val jobLock = Any()
    private var pendingJob: Job? = null
    private val sendMutex = Mutex()

    /**
     * Re-send the app list to the car. No-op if [conn] is null.
     *
     * 采用「最新触发优先」策略：新触发会取消尚未发出的旧构建任务，并在 [debounceMs] > 0 时
     * 防抖合并连续触发；真正写链路前由 [sendMutex] 串行化，且仅在 `conn.sendData` 成功后
     * 按重置代数提交 [IconHashGate]，避免取消/失败/断连重置污染缓存。
     */
    fun sendAppList(conn: Connection?, debounceMs: Long = 0L) {
        if (conn == null) return

        synchronized(jobLock) {
            pendingJob?.cancel()
            pendingJob = scope.launch(ioDispatcher) {
                try {
                    if (debounceMs > 0L) {
                        delay(debounceMs)
                    }
                    sendMutex.withLock {
                        val generation = iconGate.currentGeneration()
                        val stagedHashes = HashMap<String, String>()
                        val orderedAllowed = allowlistRepo.getOrderedAllowedPackages(
                            context.packageManager,
                            seedIfUnconfigured = true,
                        )
                        val allowed = orderedAllowed?.toCollection(LinkedHashSet())
                        val apps = appInfoProvider.build(
                            iconGate = iconGate,
                            allowedPackages = allowed,
                            stagedHashes = stagedHashes,
                            orderedPackages = orderedAllowed,
                        )
                        ensureActive()
                        val payload = AppListMessage(apps).encode()
                        ensureActive()
                        conn.sendData(DataMsg.APP_LIST, payload)
                        iconGate.commitIfGeneration(generation, stagedHashes)
                        val launcherConfig = buildLauncherConfig(apps.map { it.packageName })
                        if (launcherConfig != null) {
                            ensureActive()
                            conn.sendData(DataMsg.LAUNCHER_CONFIG, launcherConfig.encode())
                        }
                        val skipped = apps.count { it.iconPng.isEmpty() }
                        FileLog.i(
                            TAG,
                            "App list sent: ${apps.size} apps ($skipped icons skipped/unchanged, " +
                                "startup=${launcherConfig?.defaultStartupPackage ?: "<none>"})",
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLog.e(TAG, "Failed to send app list", e)
                }
            }
        }
    }

    /**
     * 当前「允许上车」的包名集合；`null` = 从未配置（全量放行）。
     *
     * issue #21：引擎（shell UID 的 vd-server）读不到本 App 的 prefs，所以部署引擎时
     * 由 [com.dilinkauto.client.service.ConnectionService] 取这份集合、经 argv 下传，
     * 让建屏恢复（`ensureContent`）只在车机 App 列表内挑选目标。与 [sendAppList]
     * 共用同一份读取/首启播种逻辑，保证「引擎看到的集合」= 「发给车机的集合」。
     */
    internal fun allowedPackages(): Set<String>? = allowlistRepo.getAllowedPackages(context.packageManager, seedIfUnconfigured = true)

    private fun buildLauncherConfig(sentPackages: List<String>): LauncherConfigMessage? {
        val safeOrder = sentPackages.mapNotNull { pkg ->
            try {
                requirePackageName(pkg)
            } catch (_: ProtocolDecodeException) {
                null
            }
        }
        val sentSet = safeOrder.toHashSet()
        val startupPkg = allowlistRepo.getDefaultStartupPackage()?.takeIf { it in sentSet }
        return LauncherConfigMessage(
            orderedPackages = safeOrder,
            defaultStartupPackage = startupPkg,
        )
    }

    /** Clear the icon-hash cache so the next [sendAppList] re-sends every icon. */
    fun resetIconHashes() {
        iconGate.reset()
    }

    companion object {
        private const val TAG = "AppListBuilder"

        /** 白名单界面连续勾选时的防抖窗口（毫秒）。 */
        const val ALLOWLIST_DEBOUNCE_MS = 250L
    }
}
