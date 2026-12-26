package com.dilinkauto.vdserver

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * `screen_off_timeout` 原值的跨进程存档（默认 `/data/local/tmp/dilink-auto/screen-timeout.snapshot`）。
 *
 * 为什么需要它（2026-10-17 S19 真机实证）：会话快照原本只存内存
 * （[DisplayPowerController.saveCurrentIme] 的字段），会话被 SIGKILL
 * （黑屏重建 / 看门狗 `Runtime.halt(1)` / Eject 竞态）后丢失，下个会话
 * `settings get` 读回哨兵、只能 fallback 60s——用户的息屏设置被改小且
 * 无法找回（vd-server.log 行 205/206 逐字可见）。把原值落盘后，kill 路径
 * 下个会话也能恢复真实原值。
 *
 * 安全隔离：存档放在 shell（UID 2000）私有目录 [DEFAULT_DIR_PATH]（目录 `0700`、
 * 文件 `0600`），避免落到共享外部存储 `/sdcard` 被第三方应用篡改；[read] 仅接受
 * 合法正整数并返回规范十进制串。
 *
 * 文件语义 = 「最近一次已知的用户原值」：每次会话开始都覆盖写入（读到哨兵时
 * 先用旧存档修正再写，见 [SessionScreenTimeout.effectiveSnapshot]）。**故意不删**
 * ——残留无害（下个会话开始即覆盖），且正常结束路径的恢复也读它兜底。
 *
 * 读失败一律返回 null、写失败一律吞掉：settings 面/文件面任何一侧坏掉时，
 * 调用方按"无存档"退化（= 修复前的行为），绝不让本机制成为新的故障点。
 *
 * **单测注意**：默认路径在 JVM 单测里会按工作目录解析，必须注入临时路径
 * （见 `DisplayPowerControllerRestoreTest` 的 `tempSnapshotFile()`），
 * 否则跨测试互相污染（2026-10-17 实测：healthy 测试写入的值被 sentinel 测试读到）。
 */
internal class TimeoutSnapshotFile(
    private val path: String = DEFAULT_PATH,
) {
    /** 读取存档值；缺失 / 空 / 非正整数 / 读失败均返回 null，合法时返回规范整数串。 */
    fun read(): String? = try {
        File(path).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.toString()
    } catch (_: Exception) {
        null
    }

    /** 覆盖写入存档值，并收紧目录（0700）与文件（0600）权限；写失败静默（退化为无存档）。 */
    fun write(value: String) {
        try {
            val file = File(path)
            file.parentFile?.let { ensurePrivateDirectory(it) }
            if (!file.exists()) {
                try {
                    Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(FILE_PERMISSIONS))
                } catch (_: FileAlreadyExistsException) {
                    // 并发已创建，后续统一收紧权限并覆盖内容
                } catch (_: UnsupportedOperationException) {
                    file.createNewFile()
                }
            }
            applyPermissions(file, isDirectory = false)
            file.writeText(value)
        } catch (_: Exception) {
        }
    }

    private fun ensurePrivateDirectory(dir: File) {
        if (!dir.exists()) {
            try {
                Files.createDirectories(dir.toPath(), PosixFilePermissions.asFileAttribute(DIR_PERMISSIONS))
            } catch (_: UnsupportedOperationException) {
                dir.mkdirs()
            }
        }
        applyPermissions(dir, isDirectory = true)
    }

    private fun applyPermissions(target: File, isDirectory: Boolean) {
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

    companion object {
        /** shell 私有目录：避免落到共享外部存储 `/sdcard/DiLinkAuto`。 */
        const val DEFAULT_DIR_PATH = "/data/local/tmp/dilink-auto"
        const val DEFAULT_PATH = "$DEFAULT_DIR_PATH/${SessionScreenTimeout.SNAPSHOT_FILE_NAME}"
        private val DIR_PERMISSIONS = PosixFilePermissions.fromString("rwx------")
        private val FILE_PERMISSIONS = PosixFilePermissions.fromString("rw-------")
    }
}
