package com.dilinkauto.client.service

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.dilinkauto.client.BuildConfig
import com.dilinkauto.client.FileLog
import com.dilinkauto.client.R
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.protocol.AppPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 手机端自更新编排器（issue #391）。
 *
 * 链路：`update.json`（#390 自动发版产出）→ 版本比较 → 下载到
 * `filesDir/update.apk.tmp` → 大小 + SHA-256 + 包名/版本/签名校验 →
 * 改名 `filesDir/update.apk` → Shizuku / dadb / 系统安装器安装。
 *
 * 纯逻辑（清单解析、校验、状态迁移、6h 冷却）拆在 [UpdateManifest.kt] /
 * [UpdateState.kt]，本对象只负责 SharedPreferences、网络、文件与安装副作用。
 */
object UpdateManager {
    private const val TAG = "UpdateManager"
    private const val KEY_LAST_CHECK_MS = "update_last_check_ms"

    // 待安装包元数据（issue #396 OBS-1）：与 filesDir/update.apk 配套落盘，进程重启后据此恢复 ReadyToInstall。
    // 与插件偏好不同，这三个键只描述「磁盘上那个包」，不登记 docs/FLAGS.md。
    private const val KEY_PENDING_VERSION = "update_pending_version"
    private const val KEY_PENDING_SIZE = "update_pending_size"
    private const val KEY_PENDING_SHA256 = "update_pending_sha256"
    private const val KEY_DISMISSED_VERSION = "update_dismissed_version"
    private const val APK_TMP_NAME = "update.apk.tmp"
    private const val APK_NAME = "update.apk"
    private const val SHIZUKU_TMP_PATH = "/data/local/tmp/update.apk"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val CHECK_READ_TIMEOUT_MS = 15_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 60_000
    private const val MAX_MANIFEST_BYTES = 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _dismissedVersion = MutableStateFlow<String?>(null)
    val dismissedVersion: StateFlow<String?> = _dismissedVersion.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var latestManifest: UpdateManifest? = null

    @Volatile
    private var downloadedFile: File? = null

    @Volatile
    private var restoreJob: Job? = null

    @Volatile
    private var checkJob: Job? = null

    @Volatile
    internal var manifestFetcherForTest: (() -> UpdateManifest)? = null

    private var restoreGeneration: Long = 0L

    /** 携带用户可见/可映射错误文案的内部失败。 */
    private sealed class UpdateFailure(message: String) : Exception(message) {
        class Http(val code: Int) : UpdateFailure("HTTP $code")
        data object InvalidManifest : UpdateFailure("invalid manifest")
        class UserVisible(message: String) : UpdateFailure(message)
    }

    /**
     * 在 Application.onCreate 调用：初始化偏好并处理上次遗留的更新包。
     *
     * issue #396 OBS-1：不再无条件删除 `filesDir/update.apk`。落盘的待安装元数据齐全、
     * 包仍在且大小与 SHA-256 都对得上、**且当前已装版本仍低于待安装版本**时恢复
     * [UpdateState.ReadyToInstall]（重启后主界面直接出现「准备安装」横幅，不被 6h 冷却遮住）；
     * 否则视为无效残留（含系统安装器已装成功后的同版本残留），删包清元数据回 Idle。
     */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val p = app.getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
        prefs = p
        synchronized(stateLock) {
            restoreJob?.cancel()
            checkJob?.cancel()
            val generation = ++restoreGeneration
            latestManifest = null
            downloadedFile = null
            _updateState.value = UpdateState.Idle
            _dismissedVersion.value = p.getString(KEY_DISMISSED_VERSION, null)
            restoreJob = scope.launch {
                try {
                    File(app.filesDir, APK_TMP_NAME).delete()
                } catch (_: Exception) {}
                if (!isCurrentRestoreGeneration(generation)) return@launch
                val apk = File(app.filesDir, APK_NAME)
                val restored = restorePendingPackage(p, apk)
                val published = synchronized(stateLock) {
                    if (restoreGeneration != generation) {
                        false
                    } else {
                        downloadedFile = if (restored != null) apk else null
                        _updateState.value = restored ?: UpdateState.Idle
                        true
                    }
                }
                if (published && restored == null) {
                    try {
                        apk.delete()
                    } catch (_: Exception) {}
                    clearPendingMeta(p)
                }
            }
        }
    }

    private fun isCurrentRestoreGeneration(generation: Long): Boolean =
        synchronized(stateLock) { restoreGeneration == generation }

    internal suspend fun awaitStartupRestore() {
        restoreJob?.join()
    }

    internal suspend fun awaitCheck() {
        checkJob?.join()
    }

    /** 读落盘元数据并交给 [UpdatePendingPolicy] 判定；一致才恢复 [UpdateState.ReadyToInstall]。 */
    private fun restorePendingPackage(
        p: SharedPreferences,
        apk: File,
    ): UpdateState.ReadyToInstall? {
        val version = p.getString(KEY_PENDING_VERSION, null)
        val sha = p.getString(KEY_PENDING_SHA256, null)
        val meta = if (version != null && sha != null) {
            PendingUpdateMeta(version, p.getLong(KEY_PENDING_SIZE, -1L), sha)
        } else {
            null
        }
        val exists = apk.exists()
        val apkSize = if (exists) apk.length() else 0L
        val actualSha = if (
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                exists,
                apkSize,
                BuildConfig.VERSION_NAME,
            )
        ) {
            try {
                sha256Hex(apk)
            } catch (e: Exception) {
                FileLog.w(TAG, "Hashing pending update failed: ${e.message}")
                null
            }
        } else {
            null
        }
        val restored = UpdatePendingPolicy.restore(
            meta,
            exists,
            apkSize,
            actualSha,
            BuildConfig.VERSION_NAME,
        ) as? UpdateState.ReadyToInstall
        if (restored != null) {
            FileLog.i(TAG, "Restored pending update ${restored.version}: ${apk.absolutePath} ($apkSize bytes)")
        } else if (meta != null) {
            // 系统安装器成功 → 进程被替换重启后，已装版本 >= 待安装版本会走到这里（按无效残留清理）。
            FileLog.i(TAG, "Discarding pending update ${meta.version} (installed=${BuildConfig.VERSION_NAME}, exists=$exists)")
        }
        return restored
    }

    private fun persistPendingMeta(p: SharedPreferences, version: String, size: Long, sha256: String) {
        p.edit()
            .putString(KEY_PENDING_VERSION, version)
            .putLong(KEY_PENDING_SIZE, size)
            .putString(KEY_PENDING_SHA256, sha256)
            .apply()
    }

    private fun clearPendingMeta(p: SharedPreferences?) {
        p?.edit()?.remove(KEY_PENDING_VERSION)?.remove(KEY_PENDING_SIZE)?.remove(KEY_PENDING_SHA256)?.apply()
    }

    /**
     * 记录一次检查尝试（成功与失败都刷新，issue #396 OBS-4）：否则检查失败后
     * [UpdateState.Error] 允许自动重查，离线时每次回前台都会重新发起 15s 超时的清单请求。
     * 手动「检查更新/重试」走 `force = true`，不受该时间戳约束。
     */
    private fun recordCheckAttempt(p: SharedPreferences) {
        p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
    }

    // ─── 设置页持久化偏好（产品持久偏好，见 docs/FLAGS.md） ───

    fun isAutoCheckEnabled(): Boolean =
        prefs?.getBoolean(AppPrefs.UPDATE_AUTO_CHECK, true) ?: true

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(AppPrefs.UPDATE_AUTO_CHECK, enabled)?.apply()
    }

    fun isAutoDownloadEnabled(): Boolean =
        prefs?.getBoolean(AppPrefs.UPDATE_AUTO_DOWNLOAD, true) ?: true

    fun setAutoDownloadEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(AppPrefs.UPDATE_AUTO_DOWNLOAD, enabled)?.apply()
    }

    /** 记录用户已忽略的新版本号，跨导航/旋转/重启保持隐藏，直到发现更新版本或手动重查。 */
    fun dismissAvailableVersion(version: String) {
        synchronized(stateLock) {
            _dismissedVersion.value = version
        }
        prefs?.edit()?.putString(KEY_DISMISSED_VERSION, version)?.apply()
    }

    /** 清除已忽略的版本记录（手动触发检查或发现更新版本时调用）。 */
    fun clearDismissedVersion() {
        synchronized(stateLock) {
            _dismissedVersion.value = null
        }
        prefs?.edit()?.remove(KEY_DISMISSED_VERSION)?.apply()
    }

    // ─── 状态机辅助 ───

    private fun transition(next: (UpdateState) -> UpdateState?): UpdateState? =
        synchronized(stateLock) {
            val updated = next(_updateState.value) ?: return null
            _updateState.value = updated
            updated
        }

    // ─── 检查更新 ───

    /**
     * 检查最新 Release 清单。
     *
     * @param force false = 自动检查（受 auto_check 开关与 6h 冷却约束）；
     *              true = 用户手动点「检查更新」/「重试」，绕过开关与冷却。
     */
    fun checkForUpdate(force: Boolean = false) {
        if (force) {
            clearDismissedVersion()
        }
        val app = appContext ?: return
        val p = prefs ?: return
        checkJob = scope.launch {
            restoreJob?.join()
            if (shouldSkipAutoCheck(force, p)) return@launch
            if (transition { UpdateStateMachine.startCheck(it) } == null) return@launch

            FileLog.i(TAG, "Checking for update (force=$force)")
            try {
                val manifest = manifestFetcherForTest?.invoke() ?: fetchLatestManifest()
                val current = BuildConfig.VERSION_NAME
                if (current.isBlank()) {
                    recordCheckAttempt(p)
                    failCheck(app.getString(R.string.update_no_version), silentOnMain = !force)
                    return@launch
                }
                when (UpdatePolicy.checkDisposition(manifest.version, current)) {
                    CheckDisposition.NEWER -> {
                        latestManifest = manifest
                        clearDismissedIfVersionChanged(manifest.version)
                        transition {
                            UpdateStateMachine.checkFoundNewer(it, manifest.version, manifest.phoneApk.size, manifest.notes)
                        }
                        FileLog.i(TAG, "Update available: $current -> ${manifest.version} (${manifest.phoneApk.size} bytes)")
                        recordCheckAttempt(p)
                        if (isAutoDownloadEnabled()) downloadUpdate()
                    }
                    CheckDisposition.UP_TO_DATE -> {
                        latestManifest = null
                        transition { UpdateStateMachine.checkUpToDate(it, current) }
                        FileLog.i(TAG, "Up to date: current=$current latest=${manifest.version}")
                        recordCheckAttempt(p)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失败也记冷却（issue #396 OBS-4），避免离线时每次回前台都重新打网络。
                recordCheckAttempt(p)
                FileLog.e(TAG, "Update check failed", e)
                failCheck(checkErrorMessage(e, app), silentOnMain = !force)
            }
        }
    }

    private fun shouldSkipAutoCheck(force: Boolean, p: SharedPreferences): Boolean =
        !force &&
            !UpdatePolicy.autoCheckAllowed(
                enabled = isAutoCheckEnabled(),
                lastCheckMs = p.getLong(KEY_LAST_CHECK_MS, 0L),
                nowMs = System.currentTimeMillis(),
                cooldownMs = UpdatePolicy.CHECK_COOLDOWN_MS,
            )

    private fun clearDismissedIfVersionChanged(newVersion: String) {
        if (_dismissedVersion.value != null && _dismissedVersion.value != newVersion) {
            clearDismissedVersion()
        }
    }

    private fun failCheck(message: String, silentOnMain: Boolean = false) {
        transition { UpdateStateMachine.checkFailed(it, message, silentOnMain = silentOnMain) }
    }

    private fun checkErrorMessage(e: Exception, app: Context): String = when (e) {
        is UpdateFailure.Http ->
            if (e.code == 403 || e.code == 429) {
                app.getString(R.string.update_rate_limit)
            } else {
                app.getString(R.string.update_check_failed, "HTTP ${e.code}")
            }
        is UpdateFailure.InvalidManifest -> app.getString(R.string.update_invalid_manifest)
        else -> app.getString(R.string.update_check_failed, e.message ?: "unknown")
    }

    private fun fetchLatestManifest(): UpdateManifest {
        val conn = URL(UpdateManifest.ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = CHECK_READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "DiLink-Auto-Client")
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.connect()
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                try {
                    conn.errorStream?.close()
                } catch (_: Exception) {}
                throw UpdateFailure.Http(code)
            }
            val raw = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_MANIFEST_BYTES) throw UpdateFailure.InvalidManifest
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            return UpdateManifest.parse(String(raw, Charsets.UTF_8))
                ?: throw UpdateFailure.InvalidManifest
        } finally {
            conn.disconnect()
        }
    }

    // ─── 下载与校验 ───

    /** 从当前 [UpdateState.Available] 进入下载；自动下载与设置页「下载更新」共用。 */
    fun downloadUpdate() {
        val app = appContext ?: return
        val manifest = latestManifest ?: return
        if (transition { UpdateStateMachine.startDownload(it) } == null) return

        FileLog.i(TAG, "Downloading update ${manifest.version} (${manifest.phoneApk.size} bytes)")
        scope.launch {
            val tmp = File(app.filesDir, APK_TMP_NAME)
            val apk = File(app.filesDir, APK_NAME)
            try {
                tmp.delete()
                apk.delete()
                clearPendingMeta(prefs)
                downloadToFile(manifest.phoneApk, tmp, app)
                if (tmp.length() != manifest.phoneApk.size) {
                    throw UpdateFailure.UserVisible(app.getString(R.string.update_invalid_apk))
                }
                if (!verifySha256(tmp, manifest.phoneApk.sha256)) {
                    throw UpdateFailure.UserVisible(app.getString(R.string.update_checksum_mismatch))
                }
                verifyApk(tmp, manifest.version, app)
                if (!tmp.renameTo(apk)) {
                    tmp.copyTo(apk, overwrite = true)
                    tmp.delete()
                }
                downloadedFile = apk
                // 先落盘元数据再进 ReadyToInstall：进程此后被杀，下次 init() 也能凭它恢复（issue #396 OBS-1）。
                prefs?.let { persistPendingMeta(it, manifest.version, apk.length(), manifest.phoneApk.sha256) }
                transition { UpdateStateMachine.downloadReady(it) }
                FileLog.i(TAG, "Update ${manifest.version} verified: ${apk.absolutePath} (${apk.length()} bytes)")
            } catch (e: CancellationException) {
                try {
                    tmp.delete()
                } catch (_: Exception) {}
                throw e
            } catch (e: Exception) {
                FileLog.e(TAG, "Update download failed", e)
                try {
                    tmp.delete()
                } catch (_: Exception) {}
                val message = when (e) {
                    is UpdateFailure.UserVisible -> e.message ?: app.getString(R.string.update_download_failed, "unknown")
                    is UpdateFailure.Http ->
                        if (e.code == 403 || e.code == 429) {
                            app.getString(R.string.update_rate_limit)
                        } else {
                            app.getString(R.string.update_download_http_error, e.code)
                        }
                    else -> app.getString(R.string.update_download_failed, e.message ?: "unknown")
                }
                transition { UpdateStateMachine.downloadFailed(it, message) }
            }
        }
    }

    private fun downloadToFile(asset: UpdateAsset, dest: File, app: Context) {
        val conn = URL(asset.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = DOWNLOAD_READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "DiLink-Auto-Client")
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.connect()
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                try {
                    conn.errorStream?.close()
                } catch (_: Exception) {}
                throw UpdateFailure.Http(code)
            }
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastPercent = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > asset.size) {
                            throw UpdateFailure.UserVisible(app.getString(R.string.update_invalid_apk))
                        }
                        output.write(buffer, 0, read)
                        val percent = UpdatePolicy.progressPercent(downloaded, asset.size)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            transition { UpdateStateMachine.downloadProgress(it, percent) }
                        }
                    }
                    output.flush()
                }
            }
            transition { UpdateStateMachine.downloadProgress(it, 100) }
        } finally {
            conn.disconnect()
        }
    }

    /** 校验下载包：包名、versionName 与清单一致，且签名证书与当前安装应用一致。 */
    private fun verifyApk(apk: File, expectedVersion: String, app: Context) {
        val pm = app.packageManager
        val flag = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flag)
            ?: throw UpdateFailure.UserVisible(app.getString(R.string.update_invalid_apk))
        if (archive.packageName != app.packageName) {
            throw UpdateFailure.UserVisible(app.getString(R.string.update_invalid_apk))
        }
        if (archive.versionName != expectedVersion) {
            throw UpdateFailure.UserVisible(app.getString(R.string.update_version_mismatch))
        }
        val candidate = archive.signingInfo?.apkContentsSigners
        val installed = try {
            pm.getPackageInfo(app.packageName, flag).signingInfo?.apkContentsSigners
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        if (candidate == null ||
            installed == null ||
            !signerDigestsMatch(
                installed.map { it.toByteArray() },
                candidate.map { it.toByteArray() },
            )
        ) {
            throw UpdateFailure.UserVisible(app.getString(R.string.update_signature_mismatch))
        }
    }

    // ─── 安装 ───

    /**
     * 安装已校验的更新包：Shizuku（静默）→ dadb 自连（静默兜底）→ 系统安装器。
     *
     * 可从 [UpdateState.ReadyToInstall] 发起，也可从「安装失败但本地包还在」的
     * [UpdateState.Error]（`retry == REINSTALL`）直接重试安装，不重新下载（issue #396 OBS-2）。
     * 系统安装器成功拉起后状态回到 [UpdateState.ReadyToInstall]，用户取消安装可
     * 直接再点一次；Shizuku/dadb 安装成功清理更新包并进入 [UpdateState.UpToDate]。
     */
    fun installUpdate() {
        val app = appContext ?: return
        val installing = transition {
            UpdateStateMachine.startInstall(it) ?: UpdateStateMachine.startRetryInstall(it)
        } as? UpdateState.Installing ?: return
        val version = installing.version
        val apk = downloadedFile ?: File(app.filesDir, APK_NAME)
        if (!apk.exists()) {
            // 包已不在本地：重试安装无从谈起，清掉元数据并改回「重新检查」（issue #396 OBS-2）。
            downloadedFile = null
            clearPendingMeta(prefs)
            transition {
                UpdateStateMachine.installFailed(
                    it,
                    app.getString(R.string.update_file_not_found),
                    UpdateRetry.RECHECK,
                )
            }
            return
        }

        FileLog.i(TAG, "Installing update $version (shizuku=${ShizukuManager.isAvailable})")
        scope.launch {
            try {
                if (ShizukuManager.isAvailable) {
                    val staged = try {
                        stageApkForShizuku(apk, SHIZUKU_TMP_PATH)
                    } catch (e: Exception) {
                        FileLog.w(TAG, "Stage APK for Shizuku failed: ${e.message}")
                        false
                    }
                    if (staged) {
                        val result = ShizukuManager.execAndWait("pm install -r $SHIZUKU_TMP_PATH")
                        runCatching { ShizukuManager.execAndWait("rm -f $SHIZUKU_TMP_PATH") }
                        val output = result?.let { "${it.stdout}\n${it.stderr}".trim() } ?: ""
                        if (result != null && result.stdout.contains("Success")) {
                            FileLog.i(TAG, "Shizuku install succeeded: $output")
                            markInstalled(app)
                            return@launch
                        }
                        FileLog.w(TAG, "Shizuku install failed, trying dadb fallback: $output")
                    } else {
                        FileLog.w(TAG, "Stage APK for Shizuku failed, trying dadb fallback")
                    }
                }
                when (tryDadbInstall(app, apk, version)) {
                    InstallOutcome.Success -> {
                        FileLog.i(TAG, "Dadb install succeeded")
                        markInstalled(app)
                        return@launch
                    }
                    InstallOutcome.NeedsSystemInstaller -> Unit
                }
                launchSystemOrRestore(app, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLog.e(TAG, "Install failed", e)
                transition {
                    UpdateStateMachine.installFailed(
                        it,
                        app.getString(R.string.update_install_failed, e.message ?: "unknown"),
                    )
                }
            }
        }
    }

    private fun launchSystemOrRestore(app: Context, apk: File) {
        when (val result = launchSystemInstaller(app, apk)) {
            SystemInstallResult.InstallerLaunched -> {
                FileLog.i(TAG, "System installer launched")
                transition { UpdateStateMachine.installReturnedToReady(it) }
            }
            // issue #396 OBS-3：未授予「安装未知应用」时已跳到授权页，进入 PermissionRequired，
            // 用户授权后返回前台自动续装，或手动点「打开设置 / 重试」直接重走安装。
            SystemInstallResult.UnknownSourcesSettingsOpened -> {
                FileLog.w(TAG, "Unknown-sources permission missing, opened app settings")
                transition {
                    UpdateStateMachine.installNeedsPermission(
                        it,
                        app.getString(R.string.update_unknown_sources_required),
                    )
                }
            }
            is SystemInstallResult.Failed -> {
                FileLog.w(TAG, "System installer launch failed: ${result.reason}")
                transition {
                    UpdateStateMachine.installFailed(it, app.getString(R.string.update_installer_error, result.reason))
                }
            }
        }
    }

    /**
     * 忽略当前错误或权限提示：
     * - [UpdateRetry.RECHECK] 错误清回 [UpdateState.Idle]；
     * - [UpdateRetry.REINSTALL] 错误与 [UpdateState.PermissionRequired] 在本地已校验包仍在时
     *   恢复为 [UpdateState.ReadyToInstall]，否则清理元数据并回到 [UpdateState.Idle]。
     */
    fun dismissError() {
        val app = appContext
        val apk = downloadedFile ?: app?.let { File(it.filesDir, APK_NAME) }
        val hasApk = apk?.exists() == true
        val updated = transition { UpdateStateMachine.dismissError(it, hasApk) }
        if (updated is UpdateState.Idle && !hasApk) {
            downloadedFile = null
            clearPendingMeta(prefs)
        }
    }

    /** 重新打开本应用的「安装未知应用」系统授权页，不改变当前状态。 */
    fun openUnknownSourcesPermissionSettings() {
        val app = appContext ?: return
        if (!openUnknownSourcesSettings(app)) {
            FileLog.w(TAG, "Failed to reopen unknown-sources permission settings")
        }
    }

    /**
     * 前台恢复钩子（由 MainActivity.onResume 调用）：
     * 若当前正等待「安装未知应用」权限且用户已在系统设置中授予，则自动续装本地已校验包；
     * 若用户未授予权限直接返回，则保持当前提示态，避免陷入无限跳设置循环。
     */
    fun onAppResumed() {
        val app = appContext ?: return
        val canInstall = try {
            app.packageManager.canRequestPackageInstalls()
        } catch (e: Exception) {
            FileLog.w(TAG, "Checking canRequestPackageInstalls failed: ${e.message}")
            false
        }
        if (UpdateStateMachine.shouldAutoResumeInstall(_updateState.value, canInstall)) {
            FileLog.i(TAG, "Unknown-sources permission granted on resume — resuming install")
            installUpdate()
        }
    }

    /** 仅用于同模块单测设置状态。 */
    internal fun setStateForTest(state: UpdateState) {
        synchronized(stateLock) {
            _updateState.value = state
        }
    }

    private fun markInstalled(app: Context) {
        downloadedFile?.delete()
        downloadedFile = null
        latestManifest = null
        try {
            File(app.filesDir, APK_NAME).delete()
        } catch (_: Exception) {}
        clearPendingMeta(prefs)
        transition { UpdateStateMachine.installFinished(it) }
    }
}
