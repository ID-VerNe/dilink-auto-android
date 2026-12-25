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

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var latestManifest: UpdateManifest? = null

    @Volatile
    private var downloadedFile: File? = null

    /** 携带用户可见/可映射错误文案的内部失败。 */
    private sealed class UpdateFailure(message: String) : Exception(message) {
        class Http(val code: Int) : UpdateFailure("HTTP $code")
        data object InvalidManifest : UpdateFailure("invalid manifest")
        class UserVisible(message: String) : UpdateFailure(message)
    }

    /** 在 Application.onCreate 调用：初始化偏好并清理上次残留的更新包。 */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
        synchronized(stateLock) {
            try { File(app.filesDir, APK_TMP_NAME).delete() } catch (_: Exception) {}
            try { File(app.filesDir, APK_NAME).delete() } catch (_: Exception) {}
            latestManifest = null
            downloadedFile = null
            _updateState.value = UpdateState.Idle
        }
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
        val app = appContext ?: return
        val p = prefs ?: return
        if (!force && !UpdatePolicy.autoCheckAllowed(
                enabled = isAutoCheckEnabled(),
                lastCheckMs = p.getLong(KEY_LAST_CHECK_MS, 0L),
                nowMs = System.currentTimeMillis(),
                cooldownMs = UpdatePolicy.CHECK_COOLDOWN_MS
            )
        ) {
            return
        }
        if (transition { UpdateStateMachine.startCheck(it) } == null) return

        FileLog.i(TAG, "Checking for update (force=$force)")
        scope.launch {
            try {
                val manifest = fetchLatestManifest()
                val current = BuildConfig.VERSION_NAME
                if (current.isBlank()) {
                    failCheck(app.getString(R.string.update_no_version))
                    return@launch
                }
                when (UpdatePolicy.checkDisposition(manifest.version, current)) {
                    CheckDisposition.NEWER -> {
                        latestManifest = manifest
                        transition {
                            UpdateStateMachine.checkFoundNewer(it, manifest.version, manifest.phoneApk.size, manifest.notes)
                        }
                        FileLog.i(TAG, "Update available: $current -> ${manifest.version} (${manifest.phoneApk.size} bytes)")
                        p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                        if (isAutoDownloadEnabled()) downloadUpdate()
                    }
                    CheckDisposition.UP_TO_DATE -> {
                        latestManifest = null
                        transition { UpdateStateMachine.checkUpToDate(it, current) }
                        FileLog.i(TAG, "Up to date: current=$current latest=${manifest.version}")
                        p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLog.e(TAG, "Update check failed", e)
                failCheck(checkErrorMessage(e, app))
            }
        }
    }

    private fun failCheck(message: String) {
        transition { UpdateStateMachine.checkFailed(it, message) }
    }

    private fun checkErrorMessage(e: Exception, app: Context): String = when (e) {
        is UpdateFailure.Http ->
            if (e.code == 403 || e.code == 429) app.getString(R.string.update_rate_limit)
            else app.getString(R.string.update_check_failed, "HTTP ${e.code}")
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
                try { conn.errorStream?.close() } catch (_: Exception) {}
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
                transition { UpdateStateMachine.downloadReady(it) }
                FileLog.i(TAG, "Update ${manifest.version} verified: ${apk.absolutePath} (${apk.length()} bytes)")
            } catch (e: CancellationException) {
                try { tmp.delete() } catch (_: Exception) {}
                throw e
            } catch (e: Exception) {
                FileLog.e(TAG, "Update download failed", e)
                try { tmp.delete() } catch (_: Exception) {}
                val message = when (e) {
                    is UpdateFailure.UserVisible -> e.message ?: app.getString(R.string.update_download_failed, "unknown")
                    is UpdateFailure.Http ->
                        if (e.code == 403 || e.code == 429) app.getString(R.string.update_rate_limit)
                        else app.getString(R.string.update_download_http_error, e.code)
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
                try { conn.errorStream?.close() } catch (_: Exception) {}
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
        if (candidate == null || installed == null ||
            !signerDigestsMatch(
                installed.map { it.toByteArray() },
                candidate.map { it.toByteArray() }
            )
        ) {
            throw UpdateFailure.UserVisible(app.getString(R.string.update_signature_mismatch))
        }
    }

    // ─── 安装 ───

    /**
     * 安装已校验的更新包：Shizuku（静默）→ dadb 自连（静默兜底）→ 系统安装器。
     *
     * 系统安装器成功拉起后状态回到 [UpdateState.ReadyToInstall]，用户取消安装可
     * 直接再点一次；Shizuku/dadb 安装成功清理更新包并进入 [UpdateState.UpToDate]。
     */
    fun installUpdate() {
        val app = appContext ?: return
        val installing = transition { UpdateStateMachine.startInstall(it) } as? UpdateState.Installing ?: return
        val version = installing.version
        val apk = downloadedFile ?: File(app.filesDir, APK_NAME)
        if (!apk.exists()) {
            transition { UpdateStateMachine.installFailed(it, app.getString(R.string.update_file_not_found)) }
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
                        app.getString(R.string.update_install_failed, e.message ?: "unknown")
                    )
                }
            }
        }
    }

    private fun launchSystemOrRestore(app: Context, apk: File) {
        val error = launchSystemInstaller(app, apk)
        if (error != null) {
            FileLog.w(TAG, "System installer launch failed: $error")
            transition {
                UpdateStateMachine.installFailed(it, app.getString(R.string.update_installer_error, error))
            }
        } else {
            FileLog.i(TAG, "System installer launched")
            transition { UpdateStateMachine.installReturnedToReady(it) }
        }
    }

    private fun markInstalled(app: Context) {
        downloadedFile?.delete()
        downloadedFile = null
        latestManifest = null
        try { File(app.filesDir, APK_NAME).delete() } catch (_: Exception) {}
        transition { UpdateStateMachine.installFinished(it) }
    }
}