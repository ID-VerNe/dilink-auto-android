package com.dilinkauto.protocol.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 校验 [RepoSourceLoader] 的文件读取、目录定位、仓库根查找及缺失路径报错行为。 */
class RepoSourceLoaderTest {

    @Test
    fun `readText reads existing repository file`() {
        val settingsText = RepoSourceLoader.readText("settings.gradle.kts")
        assertTrue(
            "settings.gradle.kts 应包含 :protocol-core 模块声明",
            settingsText.contains("include(\":protocol-core\")"),
        )
    }

    @Test
    fun `file resolves existing repository file`() {
        val resolved = RepoSourceLoader.file("protocol-core/build.gradle.kts")
        assertTrue("解析结果应为存在的文件", resolved.isFile)
        assertEquals("build.gradle.kts", resolved.name)
    }

    @Test
    fun `dir resolves existing repository directory`() {
        val resolved = RepoSourceLoader.dir("protocol-core/src/main")
        assertTrue("解析结果应为存在的目录", resolved.isDirectory)
        assertEquals("main", resolved.name)
    }

    @Test
    fun `repoRoot resolves root directory with default and custom markers`() {
        val defaultRoot = RepoSourceLoader.repoRoot()
        assertTrue("默认标记 settings.gradle.kts 应位于仓库根", File(defaultRoot, "settings.gradle.kts").isFile)

        val customRoot = RepoSourceLoader.repoRoot("protocol-core/src/main")
        assertEquals(defaultRoot.canonicalFile, customRoot.canonicalFile)
    }

    @Test
    fun `missing file throws IllegalStateException with path and working directory`() {
        val missing = "nonexistent/path/does_not_exist_12345.kt"
        val ex = runCatching { RepoSourceLoader.readText(missing) }.exceptionOrNull()
        assertTrue("缺失文件应抛出 IllegalStateException，实际：$ex", ex is IllegalStateException)
        val message = ex!!.message.orEmpty()
        assertTrue("错误信息应包含缺失路径：$message", message.contains(missing))
        assertTrue("错误信息应包含当前工作目录：$message", message.contains(File(".").absolutePath))
    }

    @Test
    fun `missing directory throws IllegalStateException with path and working directory`() {
        val missingDir = "nonexistent/dir/does_not_exist_12345"
        val ex = runCatching { RepoSourceLoader.dir(missingDir) }.exceptionOrNull()
        assertTrue("缺失目录应抛出 IllegalStateException，实际：$ex", ex is IllegalStateException)
        val message = ex!!.message.orEmpty()
        assertTrue("错误信息应包含缺失目录：$message", message.contains(missingDir))
        assertTrue("错误信息应包含当前工作目录：$message", message.contains(File(".").absolutePath))
    }

    @Test
    fun `missing repoRoot marker throws IllegalStateException with marker and working directory`() {
        val missingMarker = "nonexistent_marker_12345.txt"
        val ex = runCatching { RepoSourceLoader.repoRoot(missingMarker) }.exceptionOrNull()
        assertTrue("缺失标记应抛出 IllegalStateException，实际：$ex", ex is IllegalStateException)
        val message = ex!!.message.orEmpty()
        assertTrue("错误信息应包含缺失标记：$message", message.contains(missingMarker))
        assertTrue("错误信息应包含当前工作目录：$message", message.contains(File(".").absolutePath))
    }
}
