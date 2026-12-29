package com.dilinkauto.vdserver

import com.dilinkauto.protocol.ImeRestore
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdDeploy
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
 * 无 UI IME 切换/恢复单测（issue #337）。
 *
 * 只走注入的 shell 输出流与 `execShellOutput` lambda，不依赖 Android。
 * 断言钉住四件事：
 *  1. 切换成功要求回读 `default_input_method` 真的变成 Headless（不只发出命令）；
 *  2. 未注册 / 探测失败时绝不改设置（避免默认输入法指向不存在的组件）；
 *  3. 当前已是 Headless 时快照不被覆盖，从文件存档回退；
 *  4. 原 IME 文件存档在 kill 路径下可恢复，恢复成功后删除。
 */
class DisplayPowerControllerHeadlessImeTest {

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

    private val originalIme = "com.baidu.input/.ImeService"
    private val headless = ImeRestore.HEADLESS_IME_COMPONENT
    private val listWithHeadless = "$originalIme\n$headless"

    private fun tempImeSnapshotFile(): Pair<ImeSnapshotFile, File> {
        val dir = Files.createTempDirectory("dpc-headless-ime").toFile()
        val path = File(dir, "vd-server.ime")
        return Pair(ImeSnapshotFile(path.absolutePath), path)
    }

    private fun tempTimeoutSnapshot(): TimeoutSnapshotFile =
        TimeoutSnapshotFile(File(Files.createTempDirectory("dpc-headless-timeout").toFile(), "screen-timeout.snapshot").absolutePath)

    private fun dpc(
        shell: CapturingShell,
        imeSnap: ImeSnapshotFile,
        dpi: (String) -> String?,
    ) = DisplayPowerController(
        shellProvider = { shell },
        execShellOutput = dpi,
        logErr = { },
        snapshotFile = tempTimeoutSnapshot(),
        imeSnapshotFile = imeSnap,
    )

    @Test
    fun `enableHeadlessIme switches to headless and reports READY`() {
        val (imeSnap, snapPath) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> listWithHeadless
                cmd.contains("default_input_method") ->
                    if (shell.lines().any { it == "settings put secure default_input_method '$headless'" }) headless else originalIme
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()
        assertEquals("会话开始即把原 IME 写入文件存档", originalIme, snapPath.readText().trim())

        val state = controller.enableHeadlessIme()

        assertEquals(TextInput.STATE_READY, state)
        val lines = shell.lines()
        assertTrue(lines.contains("ime enable '$headless'"))
        assertTrue(lines.contains("ime set '$headless'"))
        assertTrue(lines.contains("settings put secure default_input_method '$headless'"))
        assertEquals("原 IME 存档不被 Headless 覆盖", originalIme, snapPath.readText().trim())
    }

    @Test
    fun `enableHeadlessIme reports UNSUPPORTED when headless ime is not registered`() {
        val (imeSnap, _) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> originalIme
                cmd.contains("default_input_method") -> originalIme
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()

        val state = controller.enableHeadlessIme()

        assertEquals(TextInput.STATE_UNSUPPORTED, state)
        val lines = shell.lines()
        assertFalse("未注册时不得执行 ime set", lines.any { it.startsWith("ime set") })
        assertFalse(
            "未注册时不得改 default_input_method",
            lines.any { it.startsWith("settings put secure default_input_method") },
        )
    }

    @Test
    fun `enableHeadlessIme tolerates delayed settings readback (Flyme async write)`() {
        val (imeSnap, _) = tempImeSnapshotFile()
        val shell = CapturingShell()
        var readbacks = 0
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> listWithHeadless
                cmd.contains("default_input_method") -> {
                    readbacks++
                    // 前两次回读仍返回旧值（模拟 ROM 异步落盘），第三次才可见新值
                    if (readbacks <= 2) originalIme else headless
                }
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()

        val state = controller.enableHeadlessIme()

        assertEquals(TextInput.STATE_READY, state)
        assertEquals("轮询到新值后立即停止", 3, readbacks)
    }

    @Test
    fun `enableHeadlessIme reports FAILED when read back default is unchanged`() {
        val (imeSnap, _) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> listWithHeadless
                cmd.contains("default_input_method") -> originalIme
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()

        val state = controller.enableHeadlessIme()

        assertEquals(TextInput.STATE_FAILED, state)
        assertTrue(shell.lines().any { it == "ime set '$headless'" })
    }

    @Test
    fun `enableHeadlessIme reports FAILED when registry probe returns nothing`() {
        val (imeSnap, _) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> null
                cmd.contains("default_input_method") -> originalIme
                else -> "300000"
            }
        }
        controller.saveCurrentIme()

        assertEquals(TextInput.STATE_FAILED, controller.enableHeadlessIme())
        assertFalse(shell.lines().any { it.startsWith("ime set") })
    }

    @Test
    fun `repeated enable never overwrites the original ime snapshot`() {
        val (imeSnap, snapPath) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("ime list -a -s") -> listWithHeadless
                cmd.contains("default_input_method") ->
                    if (shell.lines().any { it.startsWith("settings put secure default_input_method") }) headless else originalIme
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()
        assertEquals(TextInput.STATE_READY, controller.enableHeadlessIme())
        assertEquals(TextInput.STATE_READY, controller.enableHeadlessIme())
        assertEquals(originalIme, snapPath.readText().trim())
    }

    @Test
    fun `saveCurrentIme falls back to file snapshot when current default is already headless`() {
        val (imeSnap, snapPath) = tempImeSnapshotFile()
        snapPath.writeText(originalIme)
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("default_input_method") -> headless
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }

        controller.saveCurrentIme()
        controller.restoreIme()

        val lines = shell.lines()
        assertTrue("应恢复文件存档里的原 IME", lines.contains("ime set '$originalIme'"))
        assertFalse("绝不能把 Headless 设回默认", lines.any { it.contains(headless) })
        assertFalse("恢复成功后文件存档应被删除", snapPath.exists())
    }

    @Test
    fun `kill path restores original ime from file snapshot and deletes it`() {
        val (imeSnap, snapPath) = tempImeSnapshotFile()
        snapPath.writeText(originalIme) // 上个会话被 kill 前留下的存档
        val shell = CapturingShell()
        // 新进程：内存快照为空，当前默认已是 Headless
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("default_input_method") -> headless
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }

        controller.restoreIme()

        val lines = shell.lines()
        assertTrue(lines.contains("ime enable '$originalIme'"))
        assertTrue(lines.contains("ime set '$originalIme'"))
        assertTrue(lines.contains("settings put secure default_input_method '$originalIme'"))
        assertFalse(snapPath.exists())
    }

    @Test
    fun `restoreIme is idempotent and deletes snapshot even when called twice`() {
        val (imeSnap, snapPath) = tempImeSnapshotFile()
        val shell = CapturingShell()
        val controller = dpc(shell, imeSnap) { cmd ->
            when {
                cmd.contains("default_input_method") -> originalIme
                cmd.contains("screen_off_timeout") -> "300000"
                else -> "1"
            }
        }
        controller.saveCurrentIme()
        assertTrue(snapPath.exists())
        controller.restoreIme()
        assertNull(imeSnap.read())
        controller.restoreIme()
        assertFalse(snapPath.exists())
    }

    @Test
    fun `ime snapshot path lives under shell-private jar dir and never sdcard`() {
        assertEquals("${VdDeploy.JAR_DIR_PATH}/${VdDeploy.IME_SNAPSHOT_NAME}", VdDeploy.IME_SNAPSHOT_PATH)
        assertTrue(VdDeploy.IME_SNAPSHOT_PATH.startsWith("${VdDeploy.JAR_DIR_PATH}/"))
        assertFalse("IME 快照不得位于共享外部存储 /sdcard", VdDeploy.IME_SNAPSHOT_PATH.startsWith("/sdcard"))
    }

    @Test
    fun `ime snapshot write sets 0700 directory and 0600 file permissions on posix filesystems`() {
        val baseDir = Files.createTempDirectory("ime-snapshot-perms").toFile()
        try {
            val privateDir = File(baseDir, "dilink-auto")
            val snapshotFile = File(privateDir, "vd-server.ime")
            val snap = ImeSnapshotFile(snapshotFile.absolutePath)
            snap.write(originalIme)
            assertEquals(originalIme, snap.read())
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
    fun `ime snapshot refuses symlinks on read write and delete and rejects invalid component format`() {
        val baseDir = Files.createTempDirectory("ime-snapshot-symlink").toFile()
        try {
            val victim = File(baseDir, "victim.txt").apply { writeText(originalIme) }
            val fileLink = File(baseDir, "vd-server.ime").toPath()
            val createdFileLink = runCatching { Files.createSymbolicLink(fileLink, victim.toPath()) }.isSuccess
            if (createdFileLink) {
                val snap = ImeSnapshotFile(fileLink.toString())
                assertNull("符号链接文件不得被 read() 读取", snap.read())
                snap.write("com.example.other/.Ime")
                assertEquals("符号链接目标不得被 write() 覆盖", originalIme, victim.readText())
                snap.delete()
                assertTrue("符号链接目标不得被 delete() 删除", victim.exists())
                assertTrue("符号链接本身在拒绝路径中不得被跟随", Files.isSymbolicLink(fileLink))
            }

            val realDir = File(baseDir, "real-dir").apply { mkdirs() }
            val dirLink = File(baseDir, "link-dir").toPath()
            val createdDirLink = runCatching { Files.createSymbolicLink(dirLink, realDir.toPath()) }.isSuccess
            if (createdDirLink) {
                val snapInLinkDir = ImeSnapshotFile(File(dirLink.toFile(), "vd-server.ime").absolutePath)
                snapInLinkDir.write(originalIme)
                assertFalse("父目录为符号链接时不得写入", File(realDir, "vd-server.ime").exists())
                File(realDir, "vd-server.ime").writeText(originalIme)
                assertNull("父目录为符号链接时不得读取", snapInLinkDir.read())
            }

            val invalidFile = File(baseDir, "invalid.ime").apply { writeText("com.evil/.Ime; id") }
            assertNull("非法组件名格式必须被 read() 拒绝", ImeSnapshotFile(invalidFile.absolutePath).read())
        } finally {
            baseDir.deleteRecursively()
        }
    }
}
