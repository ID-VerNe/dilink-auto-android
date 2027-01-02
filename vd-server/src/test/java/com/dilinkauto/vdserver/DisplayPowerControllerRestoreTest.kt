package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * DisplayPowerController 的 IME/屏幕设置恢复单测（S-M10 哨兵回落）。
 *
 * saveCurrentIme/restoreIme 走两个注入的 lambda（execShellOutput 读快照、execShell 写回），
 * 不需要 Android —— 恢复路径是"上个会话被 SIGKILL 后别把永不息屏哨兵写回去、别把读取失败
 * 标记写回去"的最后防线，此前零覆盖。
 */
class DisplayPowerControllerRestoreTest {

    /** 捕获持久 sh 的写入行（ShellExec.execShell 写的是 "cmd\n"）。 */
    private class CapturingShell : OutputStream() {
        val sb = StringBuilder()
        override fun write(b: ByteArray, off: Int, len: Int) {
            sb.append(String(b, off, len))
        }
        override fun write(b: Int) {
            sb.append(b.toChar())
        }
        fun lines(): List<String> = sb.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 每个测试实例独立的临时存档：默认路径在 Windows JVM 上会落到 C:\sdcard\...（跨测试污染）。 */
    private fun tempSnapshotFile(): TimeoutSnapshotFile {
        val dir = Files.createTempDirectory("dpc-snapshot").toFile()
        return TimeoutSnapshotFile(File(dir, "screen-timeout.snapshot").absolutePath)
    }

    /** 每个测试实例独立的 IME 存档（issue #337）：不注入就会落到 Windows 的 C:\sdcard\... 互相污染。 */
    private fun tempImeSnapshotFile(): ImeSnapshotFile {
        val dir = Files.createTempDirectory("dpc-ime-snapshot").toFile()
        return ImeSnapshotFile(File(dir, "vd-server.ime").absolutePath)
    }

    private fun dpc(
        shell: CapturingShell,
        snap: TimeoutSnapshotFile = tempSnapshotFile(),
        imeSnap: ImeSnapshotFile = tempImeSnapshotFile(),
        dpi: (String) -> String?,
    ) = DisplayPowerController(
        shellProvider = { shell },
        execShellOutput = dpi,
        logErr = { },
        snapshotFile = snap,
        imeSnapshotFile = imeSnap,
    )

    @Test
    fun `sentinel screen off timeout is restored to sixty seconds not the sentinel`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.google.android.inputmethod.latin/.LatinIME"
                cmd.contains("screen_off_timeout") -> "2147483647" // 上个会话被 kill 留下的哨兵
                cmd.contains("lift_wakeup_enabled") -> "1"
                cmd.contains("proximity_wakeup_enabled") -> "1"
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertTrue("必须回落 60s", lines.any { it == "settings put system screen_off_timeout 60000" })
        assertFalse("绝不能把哨兵写回去", lines.any { it.contains("2147483647") })
    }

    @Test
    fun `healthy ime is restored via the shared command list`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.google.android.inputmethod.latin/.LatinIME"
                else -> "300000"
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertTrue(lines.any { it == "ime enable 'com.google.android.inputmethod.latin/.LatinIME'" })
        assertTrue(lines.any { it == "ime set 'com.google.android.inputmethod.latin/.LatinIME'" })
        assertTrue(lines.any { it == "settings put secure default_input_method 'com.google.android.inputmethod.latin/.LatinIME'" })
    }

    @Test
    fun `linkpc ime snapshot is not restored`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.foo/.linkpc.IME" // 自家 linkpc 输入法
                else -> "300000"
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertFalse("linkpc IME 绝不能被设回默认", lines.any { it.startsWith("ime enable") || it.contains("default_input_method") })
    }

    @Test
    fun `reading failure markers are never written back`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "300000" // 健康的，应该写回
                cmd.contains("lift_wakeup_enabled") -> "null" // 读取失败标记
                cmd.contains("proximity_wakeup_enabled") -> "undefined"
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertFalse("null 标记不得写回", lines.any { it.contains("lift_wakeup_enabled") })
        assertFalse("undefined 标记不得写回", lines.any { it.contains("proximity_wakeup_enabled") })
        assertTrue(lines.any { it == "settings put system screen_off_timeout 300000" })
    }

    @Test
    fun `missing snapshots fall back to safe defaults`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { null } // 全部读取失败 → saveCurrentIme 用 ?: 默认
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertTrue(lines.any { it == "settings put system screen_off_timeout 60000" })
        assertTrue(lines.any { it == "settings put system lift_wakeup_enabled 1" })
        assertTrue(lines.any { it == "settings put system proximity_wakeup_enabled 1" })
    }

    // ── 文件存档（2026-10-17 S19 真机实证的 kill 路径修正）──
    // 修复前的缺陷：快照只存内存，会话被 SIGKILL 后丢失 → 下个会话 fallback 60000，
    // 用户的 300000 被永久覆盖（vd-server.log 行 148→161→205 逐字可见）。

    private fun dpcWithFile(
        shell: CapturingShell,
        snap: TimeoutSnapshotFile,
        imeSnap: ImeSnapshotFile = tempImeSnapshotFile(),
        dpi: (String) -> String?,
    ) = DisplayPowerController(
        shellProvider = { shell },
        execShellOutput = dpi,
        logErr = { },
        snapshotFile = snap,
        imeSnapshotFile = imeSnap,
    )

    @Test
    fun `kill-path snapshot file rescues the real original value`() {
        val dir = Files.createTempDirectory("timeout-snapshot-rescue").toFile()
        try {
            val snap = TimeoutSnapshotFile(File(dir, "screen-timeout.snapshot").absolutePath)
            snap.write("300000") // 上个会话被 kill 前留下的存档
            val shell = CapturingShell()
            val dpc = dpcWithFile(shell, snap) { cmd ->
                when {
                    cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                    cmd.contains("screen_off_timeout") -> "2147483647" // 被 kill 留下的哨兵
                    else -> "1"
                }
            }
            dpc.saveCurrentIme()
            dpc.restoreIme()
            val lines = shell.lines()
            assertTrue(
                "应从文件存档恢复真实原值 300000（而非 fallback 60000）",
                lines.any { it == "settings put system screen_off_timeout 300000" },
            )
            assertFalse("绝不能回落 60000", lines.any { it == "settings put system screen_off_timeout 60000" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `sentinel without a snapshot file still falls back to sixty seconds`() {
        val dir = Files.createTempDirectory("timeout-snapshot-absent").toFile()
        try {
            val snap = TimeoutSnapshotFile(File(dir, "screen-timeout.snapshot").absolutePath)
            val shell = CapturingShell()
            val dpc = dpcWithFile(shell, snap) { cmd ->
                when {
                    cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                    cmd.contains("screen_off_timeout") -> "2147483647"
                    else -> "1"
                }
            }
            dpc.saveCurrentIme()
            dpc.restoreIme()
            assertTrue(
                "无存档时保持修复前语义（哨兵 → 60000）",
                shell.lines().any { it == "settings put system screen_off_timeout 60000" },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `healthy session archives the original value to the file`() {
        val dir = Files.createTempDirectory("timeout-snapshot-archive").toFile()
        try {
            val path = File(dir, "screen-timeout.snapshot").absolutePath
            val snap = TimeoutSnapshotFile(path)
            val shell = CapturingShell()
            val dpc = dpcWithFile(shell, snap) { cmd ->
                when {
                    cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                    cmd.contains("screen_off_timeout") -> "300000"
                    else -> "1"
                }
            }
            dpc.saveCurrentIme()
            assertEquals("会话开始即落盘原值", "300000", File(path).readText().trim())
            dpc.restoreIme()
            assertTrue(
                "正常结束路径照常恢复 300000",
                shell.lines().any { it == "settings put system screen_off_timeout 300000" },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── issue #230：lift/proximity 的合法 0 必须原样写回 ──
    //
    // 会话期 VirtualDisplayCreator.configureDisplayEnvironment 无条件把这两个开关写 0，
    // 收尾恢复时旧守卫「数值 <= 0 就 return」把 0 当"无效快照"拒写——
    // 这两个键的合法值域是 {0, 1}，0 是最常见的用户选择，拒写即恢复永远不生效。

    @Test
    fun `zero lift and proximity wakeup snapshots are written back as-is`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "300000"
                cmd.contains("lift_wakeup_enabled") -> "0" // 用户本来就关着（合法 0）
                cmd.contains("proximity_wakeup_enabled") -> "0" // 同上
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertTrue(
            "lift_wakeup 的合法 0 必须原样写回（issue #230）",
            lines.any { it == "settings put system lift_wakeup_enabled 0" },
        )
        assertTrue(
            "proximity_wakeup 的合法 0 必须原样写回（issue #230）",
            lines.any { it == "settings put system proximity_wakeup_enabled 0" },
        )
    }

    @Test
    fun `zero screen off timeout snapshot is still not written back`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "0" // 0 不是有效超时，必须继续拒写
                cmd.contains("lift_wakeup_enabled") -> "1"
                cmd.contains("proximity_wakeup_enabled") -> "1"
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        assertFalse(
            "screen_off_timeout 的 0 仍不是有效快照，不得写回",
            shell.lines().any { it == "settings put system screen_off_timeout 0" },
        )
    }

    @Test
    fun `negative lift wakeup snapshot is still not written back`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "300000"
                cmd.contains("lift_wakeup_enabled") -> "-1" // 负值不是合法开关，仍拒写
                cmd.contains("proximity_wakeup_enabled") -> "0"
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertFalse("负值不得写回", lines.any { it == "settings put system lift_wakeup_enabled -1" })
        assertTrue(
            "proximity 的合法 0 写回不受负值拒写影响",
            lines.any { it == "settings put system proximity_wakeup_enabled 0" },
        )
    }

    // ── 篡改快照与非数字设置值的命令注入防护（CWE-78 / CWE-732）──

    @Test
    fun `tampered snapshot file emits no settings put command`() {
        val payloads = listOf(
            "not-a-number",
            "300000 60000",
            "300000\nid",
            "300000\r\nid",
            "300000; touch /data/local/tmp/pwn",
            "300000 && id",
            "300000 | id",
            "\$(id)",
            "`id`",
            "0",
            "-100",
            "99999999999999999999999999",
        )
        val dir = Files.createTempDirectory("timeout-snapshot-tampered").toFile()
        try {
            val file = File(dir, "screen-timeout.snapshot")
            val snap = TimeoutSnapshotFile(file.absolutePath)
            for (payload in payloads) {
                file.writeText(payload)
                assertNull("被篡改快照 '$payload' 在 read() 时必须返回 null", snap.read())

                val shell = CapturingShell()
                val dpc = dpcWithFile(shell, snap) { null }
                // 不调用 saveCurrentIme，直接触发 restoreIme（纯走篡改后的文件快照）
                dpc.restoreIme()
                val lines = shell.lines()
                assertFalse(
                    "被篡改快照 '$payload' 不得触发任何 settings put 命令，实际: $lines",
                    lines.any { it.contains("settings put") },
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `non-numeric and shell-injection setting snapshots are rejected by restoreSetting`() {
        val shell = CapturingShell()
        val dpc = dpc(shell) { cmd ->
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "300000; id"
                cmd.contains("lift_wakeup_enabled") -> "1 && touch /data/local/tmp/pwn"
                cmd.contains("proximity_wakeup_enabled") -> "1\nid"
                else -> null
            }
        }
        dpc.saveCurrentIme()
        dpc.restoreIme()
        val lines = shell.lines()
        assertFalse(
            "含注入载荷的 system 设置不得发出任何 settings put system 命令，实际: $lines",
            lines.any { it.contains("settings put system") },
        )
    }

    @Test
    fun `timeout snapshot default path uses private data local tmp directory`() {
        assertEquals(
            "/data/local/tmp/dilink-auto/screen-timeout.snapshot",
            TimeoutSnapshotFile.DEFAULT_PATH,
        )
        assertFalse(
            "默认路径不得落在共享外部存储 /sdcard",
            TimeoutSnapshotFile.DEFAULT_PATH.startsWith("/sdcard"),
        )
    }

    @Test
    fun `timeout snapshot write sets restrictive permissions on posix filesystems`() {
        val baseDir = Files.createTempDirectory("timeout-snapshot-perms").toFile()
        try {
            val privateDir = File(baseDir, "dilink-auto")
            val snapshotFile = File(privateDir, "screen-timeout.snapshot")
            val snap = TimeoutSnapshotFile(snapshotFile.absolutePath)
            snap.write("300000")
            assertEquals("300000", snap.read())
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                assertEquals(
                    "rwx------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(privateDir.toPath())),
                )
                assertEquals(
                    "rw-------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(snapshotFile.toPath())),
                )
            }
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `timeout snapshot refuses symlinks on read and write`() {
        val baseDir = Files.createTempDirectory("timeout-snapshot-symlink").toFile()
        try {
            val victim = File(baseDir, "victim.txt").apply { writeText("300000") }
            val fileLink = File(baseDir, "screen-timeout.snapshot").toPath()
            val createdFileLink = runCatching { Files.createSymbolicLink(fileLink, victim.toPath()) }.isSuccess
            if (createdFileLink) {
                val snap = TimeoutSnapshotFile(fileLink.toString())
                assertNull("符号链接文件不得被 read() 读取", snap.read())
                snap.write("600000")
                assertEquals("符号链接目标不得被 write() 覆盖", "300000", victim.readText())
                assertTrue("符号链接本身在拒绝路径中不得被跟随", Files.isSymbolicLink(fileLink))
            }

            val realDir = File(baseDir, "real-dir").apply { mkdirs() }
            val dirLink = File(baseDir, "link-dir").toPath()
            val createdDirLink = runCatching { Files.createSymbolicLink(dirLink, realDir.toPath()) }.isSuccess
            if (createdDirLink) {
                val snapInLinkDir = TimeoutSnapshotFile(File(dirLink.toFile(), "screen-timeout.snapshot").absolutePath)
                snapInLinkDir.write("300000")
                assertFalse("父目录为符号链接时不得写入", File(realDir, "screen-timeout.snapshot").exists())
                File(realDir, "screen-timeout.snapshot").writeText("300000")
                assertNull("父目录为符号链接时不得读取", snapInLinkDir.read())
            }
        } finally {
            baseDir.deleteRecursively()
        }
    }
}
