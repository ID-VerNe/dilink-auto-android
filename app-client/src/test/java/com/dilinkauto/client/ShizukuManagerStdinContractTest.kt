package com.dilinkauto.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #523 源码级契约：Shizuku 喂 stdin 不得依赖 EOF，必须在等待进程退出前关闭 PFD。
 *
 * 背景：Android `FileOutputStream(FileDescriptor)` 的 `isFdOwner=false`，把
 * `ParcelFileDescriptor.fileDescriptor` 包进去后 `use { }` 的 close 不会关闭管道写端；
 * 旧实现用 `cat > file` 且把 `stdinFd.close()` 推迟到 `finally`，导致子进程 30s 等不到
 * EOF，握手后每次暂存 `vd-server.jar` 都以 `Failed to stage ... (fail-closed)` 失败
 * （client-20261227-103742.log 三次重连均 ~32s 超时）。app-client 单测没有设备/Shizuku，
 * 这里锁住源码级不变量，防止再次改回 `cat`。
 */
class ShizukuManagerStdinContractTest {

    private val source: String by lazy {
        readSource("app-client/src/main/java/com/dilinkauto/client/ShizukuManager.kt")
    }

    @Test
    fun stageJarPassesExactByteCountToHeadStagingCommand() {
        assertTrue(
            "stageJarFile 必须把 source.length() 作为 exactBytes 传给 stageJarFromStdinCommand（issue #523）",
            Regex("""stageJarFromStdinCommand\([^)]*exactBytes\s*=\s*exactBytes\.toInt\(\)""")
                .containsMatchIn(source),
        )
    }

    @Test
    fun stdinWritersDoNotRelyOnCatEof() {
        assertFalse(
            "ShizukuManager 不得再生成 `cat >` 写 stdin（issue #523）",
            source.contains("cat >"),
        )
        assertTrue(
            "copyToFile 必须改用 head -c 字节数命令构造（issue #523）",
            source.contains("VdDeploy.writeFileFromStdinCommand(destinationPath, exactBytes)"),
        )
    }

    @Test
    fun stdinDescriptorIsClosedBeforeWaitingForProcessExit() {
        val stageJarBody = source.substringAfter("fun stageJarFile(")
        assertTrue(
            "stageJarFile 必须在 waitForWithDeadline 之前显式关闭 stdin PFD（issue #523）",
            Regex("""stdinFd\?\.close\(\)\s*\n\s*stdinFd = null\s*\n\s*completed = waitForWithDeadline""")
                .containsMatchIn(stageJarBody),
        )
        val copyToFileBody = source
            .substringAfter("fun copyToFile(")
            .substringBefore("fun stageJarFile(")
        val firstClose = copyToFileBody.indexOf("stdinFd.close()")
        val waitIndex = copyToFileBody.indexOf("waitForWithDeadline(process, 30_000L)")
        assertTrue(
            "copyToFile 必须在 waitForWithDeadline 之前显式关闭 stdin PFD（issue #523），" +
                "firstClose=$firstClose waitIndex=$waitIndex",
            firstClose in 0 until waitIndex,
        )
    }

    private fun readSource(relative: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relative —— 测试工作目录：${File(".").absolutePath}")
    }
}
