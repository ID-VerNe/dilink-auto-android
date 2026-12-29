package com.dilinkauto.vdserver

import com.dilinkauto.protocol.COMPONENT_REGEX
import com.dilinkauto.protocol.VdDeploy
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * 无 UI IME 切换前的原默认输入法跨进程存档（issue #337，默认
 * `/data/local/tmp/dilink-auto/vd-server.ime`）。
 *
 * 与 [TimeoutSnapshotFile] 同样的动机与安全隔离：切到 `HeadlessImeService` 后进程若被
 * SIGKILL / watchdog `Runtime.halt(1)` 杀掉，内存里的 `savedDefaultIme` 会丢，
 * 下个会话读到的 `default_input_method` 已是 Headless（被恢复守卫拒绝），
 * 用户的真实输入法就会被永久留成无 UI 服务。落盘到 shell（UID 2000）私有目录
 * （目录 `0700`、文件 `0600`、拒绝符号链接），避免共享外部存储 `/sdcard` 被篡改。
 *
 * 与 timeout 存档的差异：**恢复成功后删除**（[delete]）—— 残留的 IME 快照
 * 会让「当前默认还是合法 IME」时也去读旧值，语义不如 timeout 的"最近已知原值"。
 *
 * 读失败返回 null、写/删失败静默，任何文件异常都退化为纯内存快照。
 */
internal class ImeSnapshotFile(
    private val path: String = VdDeploy.IME_SNAPSHOT_PATH,
) {
    /** 读取存档 IME；缺失 / 符号链接 / 非常规文件 / 非法组件名 / 读失败均返回 null。 */
    fun read(): String? = runCatching {
        val file = File(path)
        val filePath = file.toPath()
        if (!PrivateStateFiles.isRegularNonSymlink(filePath)) {
            null
        } else {
            file.readText().trim().takeIf { it.isNotEmpty() && COMPONENT_REGEX.matches(it) }
        }
    }.getOrNull()

    /** 覆盖写入存档 IME，强制目录 `0700` 与文件 `0600` 权限并拒绝符号链接；写失败静默。 */
    fun write(value: String) {
        runCatching {
            val file = File(path)
            val filePath = file.toPath()
            val parent = file.parentFile
            val invalidParent = parent != null && !PrivateStateFiles.ensurePrivateDirectory(parent)
            if (Files.isSymbolicLink(filePath) || invalidParent) {
                return
            }
            if (!Files.exists(filePath, LinkOption.NOFOLLOW_LINKS)) {
                PrivateStateFiles.createPrivateFile(file)
            }
            if (Files.isSymbolicLink(filePath) || !Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
                return
            }
            PrivateStateFiles.applyPermissions(file, isDirectory = false)
            file.writeText(value)
        }
    }

    /** 删除存档（不跟随符号链接）；失败静默（幂等）。 */
    fun delete() {
        runCatching {
            val filePath = File(path).toPath()
            val parent = filePath.parent
            if ((parent != null && Files.isSymbolicLink(parent)) || Files.isSymbolicLink(filePath)) {
                return
            }
            Files.deleteIfExists(filePath)
        }
    }
}
