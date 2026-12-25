package com.dilinkauto.client.service

import android.content.Context
import com.dilinkauto.client.FileLog
import com.dilinkauto.client.R
import com.dilinkauto.protocol.Ipv4Validator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Orchestrates car-app APK installation requests.
 *
 * Extracted from [ConnectionService] to decouple APK install concurrency,
 * parameter validation, and background execution orchestration from the core
 * streaming service.
 */
internal class CarAppInstallHost(
    private val context: Context,
    private val scope: CoroutineScope,
    private val connectedCarIp: () -> String?,
    private val onReinstalled: () -> Unit,
    private val ensureAssetsReady: suspend () -> Unit = {},
    private val onStatus: (InstallStatus, String) -> Unit,
    private val apkFile: File = File(context.filesDir, "app-server.apk"),
    private val installer: CarInstaller<dadb.Dadb> = CarAppInstaller(context) { kind, text -> onStatus(kind, text) },
    private val coordinator: CarInstallCoordinator<*> = CarInstallCoordinator(
        context = context,
        apkFile = apkFile,
        installer = installer,
        connectedCarIp = connectedCarIp,
        onReinstalled = onReinstalled,
        status = onStatus,
    ),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val formatString: (Int, Array<out Any?>) -> String = { res, args ->
        context.getString(res, *args) ?: "res:$res(${args.joinToString()})"
    },
) {
    /** Guard against concurrent install runs. */
    val installInFlight = AtomicBoolean(false)

    /**
     * Triggers installation of the car APK over ADB.
     *
     * Validates explicit IP (if provided), guards against duplicate concurrent
     * install requests, clears any prior terminal status, waits for asset
     * readiness, and invokes the underlying [CarInstallCoordinator].
     */
    fun installCarApp(explicitIp: String? = null) {
        val ip = explicitIp?.trim()?.takeIf { it.isNotEmpty() }
        if (ip != null && !Ipv4Validator.isStrict(ip)) {
            onStatus(InstallStatus.ERROR, statusString(R.string.car_install_status_invalid_ip, ip))
            FileLog.w(TAG, "installCarApp: rejecting malformed IP '$ip'")
            return
        }
        if (!installInFlight.compareAndSet(false, true)) {
            onStatus(InstallStatus.INSTALLING, statusString(R.string.car_install_status_already_in_progress))
            FileLog.i(TAG, "installCarApp: already in progress — ignoring")
            return
        }
        // 新一轮安装开始时自动清掉上一轮残留的终态文案。
        onStatus(InstallStatus.IDLE, "")
        scope.launch(ioDispatcher) {
            try {
                ensureAssetsReady()
                coordinator.install(ip)
            } finally {
                installInFlight.set(false)
            }
        }
    }

    private fun statusString(res: Int, vararg args: Any?): String = formatString(res, args)

    companion object {
        private const val TAG = "CarAppInstallHost"
    }
}
