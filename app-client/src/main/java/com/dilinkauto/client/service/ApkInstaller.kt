package com.dilinkauto.client.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.dilinkauto.client.FileLog
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.protocol.Ports
import dadb.Dadb
import java.io.File

/**
 * 手机端自更新的 APK 安装辅助（issue #391，重建自 90d9068a 删除的旧实现）。
 *
 * 每个函数只做一件事并通过返回值/异常报告结果；状态机与降级顺序由
 * [UpdateManager] 负责：Shizuku 静默安装 → dadb 自连（127.0.0.1:5555）
 * → 系统安装器（FileProvider）。
 */

/** 不走系统安装器的安装结果。 */
internal sealed class InstallOutcome {
    /** 安装成功。 */
    data object Success : InstallOutcome()

    /** ADB 自连安装失败，调用方应回退到系统安装器。 */
    data object NeedsSystemInstaller : InstallOutcome()
}

/**
 * 先把 [apkFile] 直接拷贝到 [tmpPath]（默认 `/data/local/tmp/update.apk`）；
 * 直接拷贝失败（应用无该路径写权限，通常如此）时回退 Shizuku 的 shell stdin 管道。
 */
internal fun stageApkForShizuku(apkFile: File, tmpPath: String = "/data/local/tmp/update.apk"): Boolean {
    val tmpFile = File(tmpPath)
    val directCopy = try {
        apkFile.copyTo(tmpFile, overwrite = true)
        tmpFile.setReadable(true, false)
        true
    } catch (_: Exception) {
        false
    }
    if (directCopy) return true
    return ShizukuManager.copyToFile(apkFile, tmpPath)
}

/**
 * 通过自连本机 ADB（127.0.0.1:5555）推送 APK 并执行 `pm install -r`。
 *
 * Shizuku 安装失败或不可用时的静默兜底；连接/推送/安装任一步失败都返回
 * [InstallOutcome.NeedsSystemInstaller] 让调用方继续降级到系统安装器。
 */
internal suspend fun tryDadbInstall(appContext: Context, apkFile: File, version: String): InstallOutcome {
    val tag = "UpdateManager"
    return try {
        val keyPair = AdbKeyUtil.ensureAdbKeyPair(appContext.filesDir)
        val dadb: Dadb? = AdbKeyUtil.dadbCreateWithTimeout(
            tag, "127.0.0.1", Ports.ADB_PORT, keyPair, 10L
        )
        if (dadb == null) {
            FileLog.w(tag, "Dadb self-connect failed, falling back to system installer")
            return InstallOutcome.NeedsSystemInstaller
        }
        try {
            FileLog.i(tag, "Dadb self-install ($version): pushing APK...")
            val remotePath = "/data/local/tmp/update.apk"
            dadb.push(apkFile, remotePath)
            val result = dadb.shell("pm install -r $remotePath").allOutput
            FileLog.i(tag, "Dadb self-install result: ${result.trim()}")
            if (result.contains("Success")) {
                InstallOutcome.Success
            } else {
                FileLog.w(tag, "Dadb self-install failed: ${result.trim()}, falling back to system installer")
                InstallOutcome.NeedsSystemInstaller
            }
        } finally {
            dadb.close()
        }
    } catch (e: Exception) {
        FileLog.e(tag, "Dadb self-install error, falling back to system installer", e)
        InstallOutcome.NeedsSystemInstaller
    }
}

/** 系统安装器兜底路径的拉起结果（issue #396 OBS-3）。 */
internal sealed class SystemInstallResult {
    /** 系统包安装器已拉起（用户取消后会回到 ReadyToInstall）。 */
    data object InstallerLaunched : SystemInstallResult()

    /** 未授予「安装未知应用」，已跳到本应用的授权页，等待用户授权后重试。 */
    data object UnknownSourcesSettingsOpened : SystemInstallResult()

    /** 拉起失败，[reason] 由调用方包装成 `update_installer_error`。 */
    data class Failed(val reason: String) : SystemInstallResult()
}

/**
 * 打开本应用的「安装未知应用」授权页（`ACTION_MANAGE_UNKNOWN_APP_SOURCES`，issue #396 OBS-3）。
 *
 * 返回 true 表示授权页已拉起；否则返回 false（调用方按失败处理）。
 */
internal fun openUnknownSourcesSettings(context: Context): Boolean {
    return try {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        true
    } catch (e: Exception) {
        FileLog.e("UpdateManager", "Open unknown-sources settings failed", e)
        false
    }
}

/**
 * 用系统包安装器打开 [apkFile]（FileProvider `content://` URI + 读权限授权）。
 *
 * 拉起前先查 `canRequestPackageInstalls()`：未授权时不直接拉安装器（会被系统
 * 「禁止安装未知应用」拦住且 App 侧无指引），改为跳到授权页并返回
 * [SystemInstallResult.UnknownSourcesSettingsOpened]（issue #396 OBS-3）。
 */
internal fun launchSystemInstaller(context: Context, apkFile: File): SystemInstallResult {
    return try {
        if (!context.packageManager.canRequestPackageInstalls()) {
            return if (openUnknownSourcesSettings(context)) {
                SystemInstallResult.UnknownSourcesSettingsOpened
            } else {
                SystemInstallResult.Failed("unknown sources permission required")
            }
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        SystemInstallResult.InstallerLaunched
    } catch (e: Exception) {
        FileLog.e("UpdateManager", "System installer failed", e)
        SystemInstallResult.Failed(e.message ?: "unknown")
    }
}
