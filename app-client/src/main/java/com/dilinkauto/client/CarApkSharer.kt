package com.dilinkauto.client

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.dilinkauto.client.service.AppVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 把内嵌的车机端 APK 交给系统分享面板（LocalSend 等），用于无法走 ADB 安装时
 * 手动把车机包发送到车机安装（issue #525）。
 */
object CarApkSharer {

    private const val TAG = "CarApkSharer"
    private const val ASSET_NAME = "app-server.apk"
    private const val SHARE_DIR_NAME = "share"
    private const val MIME_TYPE = "application/vnd.android.package-archive"
    private val prepareLock = Any()

    /**
     * 在后台把 `assets/app-server.apk` 复制成 cache 里的分享副本，再在主线程拉起
     * 系统 Chooser。失败时只 toast 提示并写日志，不抛出。
     */
    fun share(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val shareFile = prepareShareFile(appContext)
            withContext(Dispatchers.Main) {
                if (shareFile == null) {
                    android.widget.Toast.makeText(
                        appContext,
                        appContext.getString(R.string.car_install_status_car_apk_not_found),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    return@withContext
                }
                val uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    shareFile,
                )
                try {
                    context.startActivity(
                        Intent.createChooser(
                            buildShareIntent(uri),
                            context.getString(R.string.share_car_apk),
                        ),
                    )
                } catch (e: ActivityNotFoundException) {
                    FileLog.w(TAG, "未找到可分享车机包的应用: ${e.message}")
                    android.widget.Toast.makeText(
                        appContext,
                        appContext.getString(R.string.share_no_app_available),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    /** 构造 APK 的 ACTION_SEND Intent；抽成纯函数方便单元测试断言。 */
    internal fun buildShareIntent(uri: Uri): Intent = Intent(Intent.ACTION_SEND).apply {
        type = MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        // 部分接收端只读 ClipData 的 URI 授权，显式补上以防分享目标拿不到读权限。
        clipData = ClipData.newRawUri(ASSET_NAME, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** 分享副本文件名：`DiLinkAuto-Car-<version>.apk`，版本名中的非法字符替换为 `_`。 */
    internal fun sharedFileName(versionLabel: String): String {
        val safe = versionLabel.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "unknown" }
        return "DiLinkAuto-Car-$safe.apk"
    }

    internal fun prepareShareFile(context: Context): File? = synchronized(prepareLock) {
        val shareDir = File(context.cacheDir, SHARE_DIR_NAME)
        if (!shareDir.exists() && !shareDir.mkdirs()) {
            FileLog.w(TAG, "无法创建分享缓存目录: ${shareDir.absolutePath}")
            return null
        }
        val shareFile = File(shareDir, sharedFileName(AppVersion.label(context)))
        var tmpFile: File? = null
        try {
            tmpFile = File.createTempFile("car-apk-", ".tmp", shareDir)
            context.assets.open(ASSET_NAME).use { input ->
                tmpFile.outputStream().use { out -> input.copyTo(out) }
            }
            moveAtomically(tmpFile, shareFile)
            // 原子替换成功后再清理旧版本副本，避免写入中途删除正在分享的文件。
            shareDir.listFiles()
                ?.filter { it.isFile && it.name != shareFile.name && !it.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
            shareFile
        } catch (e: IOException) {
            tmpFile?.delete()
            FileLog.w(TAG, "读取内嵌车机包失败: ${e.message}")
            null
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
