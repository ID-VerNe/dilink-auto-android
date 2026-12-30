package com.dilinkauto.client

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Zips the client log files and hands them to the system share sheet
 * (audit R3-SRP-09: extracted from MainActivity, which was doing routing +
 * service control + permission intents + log sharing all at once).
 */
object LogSharer {

    private const val TAG = "LogSharer"
    private const val MIME_TYPE = "application/zip"

    /**
     * Build the log zip on a background thread, then share it.
     * Pass an Activity context — the chooser and the fallback toast expect a
     * foreground context (this is called straight from the UI).
     */
    fun share(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            val zipFile = FileLog.zipLogs()
            withContext(Dispatchers.Main) {
                if (zipFile != null) {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        zipFile,
                    )
                    try {
                        context.startActivity(
                            Intent.createChooser(
                                buildShareIntent(uri),
                                context.getString(R.string.share_logs_title),
                            ),
                        )
                    } catch (e: ActivityNotFoundException) {
                        FileLog.w(TAG, "No activity found to share logs: ${e.message}")
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.share_no_app_available),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                } else {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.share_logs_no_logs),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    /** 构造日志压缩包的 ACTION_SEND Intent（含 ClipData URI 读授权，与 CarApkSharer 对齐）。 */
    internal fun buildShareIntent(uri: Uri): Intent = Intent(Intent.ACTION_SEND).apply {
        type = MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(LogArchiver.ZIP_NAME, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
