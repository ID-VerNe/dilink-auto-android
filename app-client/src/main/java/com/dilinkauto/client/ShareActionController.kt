package com.dilinkauto.client

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 生命周期感知的分享控制器：统一管理「分享车机 APK」与「分享日志」两条链路。
 *
 * - 绑定宿主 Activity 的 `lifecycleScope`，避免使用游离的 `CoroutineScope(Dispatchers.IO)`；
 * - 为每个分享动作维护独立 `StateFlow` 加载态与原子防重入锁，连点不会触发并发落盘或重复弹窗；
 * - 启动系统分享面板前校验宿主 Activity 未处于 finishing/destroyed，并捕获 `ActivityNotFoundException`。
 */
@Suppress("LongParameterList")
class ShareActionController internal constructor(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isHostAlive: () -> Boolean,
    private val prepareCarApk: () -> File?,
    private val prepareLogs: () -> File?,
    private val uriForFile: (File) -> Uri,
    private val buildCarApkChooser: (Uri) -> Intent,
    private val buildLogsChooser: (Uri) -> Intent,
    private val launchIntent: (Intent) -> Unit,
    private val showToast: (Int) -> Unit,
) {
    constructor(activity: ComponentActivity) : this(
        scope = activity.lifecycleScope,
        ioDispatcher = Dispatchers.IO,
        isHostAlive = { !activity.isFinishing && !activity.isDestroyed },
        prepareCarApk = { CarApkSharer.prepareShareFile(activity.applicationContext) },
        prepareLogs = { FileLog.zipLogs() },
        uriForFile = { file ->
            val app = activity.applicationContext
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        },
        buildCarApkChooser = { uri ->
            Intent.createChooser(
                CarApkSharer.buildShareIntent(uri),
                activity.getString(R.string.share_car_apk),
            )
        },
        buildLogsChooser = { uri ->
            Intent.createChooser(
                LogSharer.buildShareIntent(uri),
                activity.getString(R.string.share_logs_title),
            )
        },
        launchIntent = { intent -> activity.startActivity(intent) },
        showToast = { msgRes ->
            Toast.makeText(activity, activity.getString(msgRes), Toast.LENGTH_SHORT).show()
        },
    )

    private val carApkInFlight = AtomicBoolean(false)
    private val logsInFlight = AtomicBoolean(false)

    private val _isSharingCarApk = MutableStateFlow(false)
    val isSharingCarApk: StateFlow<Boolean> = _isSharingCarApk.asStateFlow()

    private val _isSharingLogs = MutableStateFlow(false)
    val isSharingLogs: StateFlow<Boolean> = _isSharingLogs.asStateFlow()

    fun shareCarApk() {
        runShare(
            inFlight = carApkInFlight,
            state = _isSharingCarApk,
            prepare = prepareCarApk,
            missingFileMsgRes = R.string.car_install_status_car_apk_not_found,
            buildChooser = buildCarApkChooser,
        )
    }

    fun shareLogs() {
        runShare(
            inFlight = logsInFlight,
            state = _isSharingLogs,
            prepare = prepareLogs,
            missingFileMsgRes = R.string.share_logs_no_logs,
            buildChooser = buildLogsChooser,
        )
    }

    private fun runShare(
        inFlight: AtomicBoolean,
        state: MutableStateFlow<Boolean>,
        prepare: () -> File?,
        missingFileMsgRes: Int,
        buildChooser: (Uri) -> Intent,
    ) {
        if (!isHostAlive() || !scope.isActive || !inFlight.compareAndSet(false, true)) return
        state.value = true
        val job = scope.launch {
            try {
                val file = withContext(ioDispatcher) { prepare() }
                if (isHostAlive()) {
                    if (file == null) {
                        showToast(missingFileMsgRes)
                    } else {
                        launchShareChooser(buildChooser(uriForFile(file)))
                    }
                }
            } finally {
                state.value = false
                inFlight.set(false)
            }
        }
        job.invokeOnCompletion {
            state.value = false
            inFlight.set(false)
        }
    }

    private fun launchShareChooser(chooser: Intent) {
        try {
            launchIntent(chooser)
        } catch (e: ActivityNotFoundException) {
            FileLog.w(TAG, "No activity found to handle share intent: ${e.message}")
            showToast(R.string.share_no_app_available)
        }
    }

    private companion object {
        const val TAG = "ShareActionController"
    }
}
