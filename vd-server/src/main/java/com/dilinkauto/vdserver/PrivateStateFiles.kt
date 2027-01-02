package com.dilinkauto.vdserver

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * Shell 私有状态文件的权限与符号链接校验辅助（目录 `0700`、文件 `0600`）。
 *
 * 统一服务于 [ProcessWatchdog]（PID/session 原子写与哨兵读取）、[ImeSnapshotFile] 及 [TimeoutSnapshotFile]，
 * 在非 POSIX 文件系统上自动退化为属主独占的 `File.setReadable`/`setWritable`/`setExecutable`。
 */
internal object PrivateStateFiles {
    private val DIR_PERMISSIONS = PosixFilePermissions.fromString("rwx------")
    private val FILE_PERMISSIONS = PosixFilePermissions.fromString("rw-------")

    fun isRegularNonSymlink(filePath: Path): Boolean {
        val parent = filePath.parent
        val parentIsSymlink = parent != null && Files.isSymbolicLink(parent)
        return !parentIsSymlink &&
            !Files.isSymbolicLink(filePath) &&
            Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)
    }

    fun ensurePrivateDirectory(dir: File): Boolean {
        val dirPath = dir.toPath()
        if (Files.isSymbolicLink(dirPath)) return false
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectories(dirPath, PosixFilePermissions.asFileAttribute(DIR_PERMISSIONS))
            } catch (_: UnsupportedOperationException) {
                dir.mkdirs()
            }
        }
        val valid = !Files.isSymbolicLink(dirPath) && Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)
        if (valid) {
            applyPermissions(dir, isDirectory = true)
        }
        return valid
    }

    fun createPrivateFile(file: File) {
        try {
            Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(FILE_PERMISSIONS))
        } catch (_: FileAlreadyExistsException) {
            // 并发已创建，后续统一校验非符号链接并收紧权限
        } catch (_: UnsupportedOperationException) {
            file.createNewFile()
        }
    }

    fun createPrivateTempFile(dir: File, prefix: String): File {
        val tmpPath = try {
            Files.createTempFile(
                dir.toPath(),
                prefix,
                ".tmp",
                PosixFilePermissions.asFileAttribute(FILE_PERMISSIONS),
            )
        } catch (_: UnsupportedOperationException) {
            Files.createTempFile(dir.toPath(), prefix, ".tmp")
        }
        val tmp = tmpPath.toFile()
        applyPermissions(tmp, isDirectory = false)
        return tmp
    }

    fun applyPermissions(target: File, isDirectory: Boolean) {
        try {
            Files.setPosixFilePermissions(
                target.toPath(),
                if (isDirectory) DIR_PERMISSIONS else FILE_PERMISSIONS,
            )
        } catch (_: UnsupportedOperationException) {
            target.setReadable(false, false)
            target.setWritable(false, false)
            target.setExecutable(false, false)
            target.setReadable(true, true)
            target.setWritable(true, true)
            if (isDirectory) {
                target.setExecutable(true, true)
            }
        }
    }
}
