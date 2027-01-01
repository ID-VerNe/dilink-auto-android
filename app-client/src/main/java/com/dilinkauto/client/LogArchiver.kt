package com.dilinkauto.client

import android.util.Log
import com.dilinkauto.protocol.VdDeploy
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Rotation, pruning and packaging of the client's log files.
 *
 * Extracted from [FileLog] (docs/audit-srp-dry.md SRP-6). Writing a line and
 * deciding what to do with yesterday's file are unrelated responsibilities that
 * had ended up in one object; the archiver is pure filesystem work with no
 * writer-thread or queue state, so it can be reasoned about on its own.
 *
 * Everything here is best-effort: a failure to rotate or zip must never take
 * down the app, so each entry point swallows and logs.
 */
internal class LogArchiver(
    private val logDir: File,
    /** Prefix identifying archives of this app's own logs. */
    private val archivePrefix: String = "client-",
    /**
     * Number of archives to keep. Total on disk = keep + the live file.
     *
     * 9 → 30（issue #72）：长时间导航中途反复断线重连，每次服务重启都会轮转一份
     * 归档，9 份在几小时内就会被删光，早期现场反而留不下来。
     */
    private val keepArchives: Int = 30,
) {
    private val zipLock = Any()

    /**
     * Moves the current log aside and prunes old archives.
     *
     * @param currentFile the live log; renamed to `<prefix><timestamp>.log`.
     * @return the archive that was created, or null when there was nothing to
     *   archive or the operation failed.
     */
    fun rotate(currentFile: File): File? = try {
        if (currentFile.exists() && currentFile.length() > 0) {
            val archive = File(
                logDir,
                archivePrefix + LocalDateTime.now().format(ARCHIVE_TIMESTAMP_FORMATTER) + ".log",
            )
            if (!currentFile.renameTo(archive)) {
                Log.e(TAG, "Failed to rename ${currentFile.name} to ${archive.name}")
                null
            } else {
                prune()
                archive
            }
        } else {
            // Nothing worth keeping (empty or absent) — still prune, so a long
            // silent-stdout run cannot accumulate archives indefinitely.
            prune()
            null
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to rotate log file: ${e.message}")
        null
    }

    /** Deletes all but the newest [keepArchives] archives. */
    private fun prune() {
        val archived = logDir.listFiles { f ->
            f.name.startsWith(archivePrefix) && f.name.endsWith(".log")
        }?.sortedByDescending { it.name } ?: return
        archived.drop(keepArchives).forEach { it.delete() }
    }

    /**
     * Bundles every log in [logDir] plus, if present, the vd-server log written
     * by the shell process into a single zip.
     *
     * @return the archive, or null on failure.
     */
    fun zip(extraFiles: List<File> = emptyList()): File? = synchronized(zipLock) {
        var tmpFile: File? = null
        try {
            val logFiles = logDir.listFiles { f -> f.isFile && f.name.endsWith(".log") } ?: emptyArray()
            val readableExtras = extraFiles.filter { it.exists() && it.isFile && it.canRead() }
            if (logFiles.isEmpty() && readableExtras.isEmpty()) {
                null
            } else {
                if (!logDir.exists()) logDir.mkdirs()
                val zipFile = File(logDir, ZIP_NAME)
                tmpFile = File.createTempFile("logs-", ".zip.tmp", logDir)
                writeZipEntries(tmpFile, logFiles, readableExtras)
                moveAtomically(tmpFile, zipFile)
                zipFile
            }
        } catch (e: Exception) {
            tmpFile?.delete()
            Log.e(TAG, "Failed to zip logs: ${e.message}")
            null
        }
    }

    private fun writeZipEntries(dest: File, logFiles: Array<File>, readableExtras: List<File>) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(dest))).use { zos ->
            val staged = mutableSetOf<String>()
            for (file in logFiles) {
                if (staged.add(file.absolutePath)) {
                    appendFileToZip(zos, file)
                }
            }
            // 无 MANAGE_EXTERNAL_STORAGE 时，外部共享目录的 vd-server.log 可能不可读；
            // 逐个校验并捕获异常跳过，确保应用私有日志仍可正常打包分享。
            for (file in readableExtras) {
                if (staged.add(file.absolutePath)) {
                    appendFileToZip(zos, file)
                }
            }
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

    private fun appendFileToZip(zos: ZipOutputStream, file: File) {
        try {
            // 先打开输入流再写入 ZipEntry，避免不可读文件在压缩包里留下空条目。
            file.inputStream().use { input ->
                zos.putNextEntry(ZipEntry(file.name))
                input.copyTo(zos)
                zos.closeEntry()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Skipping unreadable log file ${file.name}: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "LogArchiver"
        const val ZIP_NAME = "dilinkauto-logs.zip"
        private val ARCHIVE_TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

        /**
         * Where the vd-server shell process writes its log — the same path the
         * deploy command redirects to (audit A-L23: this used to point at
         * /data/local/tmp, a file the engine never writes on this build, so
         * every archived zip contained a stale/absent log).
         */
        val VD_SERVER_LOG = File(VdDeploy.LOG_PATH)
    }
}
