package com.dilinkauto.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/**
 * [LogArchiver] 的轮转、打包与清理单测：
 * - `rotate` 生成带 `.log` 后缀的归档文件；
 * - `zip` 将轮转归档、当前日志与 `vd-server.log` 打入 `dilinkauto-logs.zip`，且不对同目录的
 *   `vd-server.log` 重复写入；
 * - `prune` 按文件名降序仅保留最新的 `keepArchives` 份 `.log` 归档。
 */
class LogArchiverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `rotate 产出的归档文件带有 log 后缀且保留原内容`() {
        val logDir = tmp.newFolder("logs")
        val current = File(logDir, "client.log").apply { writeText("previous-session-line\n") }
        val archiver = LogArchiver(logDir)

        val archive = archiver.rotate(current)

        assertNotNull("非空日志轮转必须返回归档文件", archive)
        assertTrue("归档文件名必须以 client- 开头：${archive!!.name}", archive.name.startsWith("client-"))
        assertTrue("归档文件名必须以 .log 结尾：${archive.name}", archive.name.endsWith(".log"))
        assertTrue("归档文件必须存在", archive.exists())
        assertFalse("原活动日志文件应已被移走", current.exists())
        assertEquals("previous-session-line\n", archive.readText())
    }

    @Test
    fun `zip 包含轮转归档与当前日志且不重复打包同目录的 vd-server 日志`() {
        val logDir = tmp.newFolder("logs-zip")
        val archiver = LogArchiver(logDir)

        // 先轮转一份历史会话日志
        val firstSession = File(logDir, "client.log").apply { writeText("session-1\n") }
        val rotated = archiver.rotate(firstSession)
        assertNotNull(rotated)

        // 再写入当前会话日志与同目录下的 vd-server.log
        val currentSession = File(logDir, "client.log").apply { writeText("session-2\n") }
        val vdServerLog = File(logDir, "vd-server.log").apply { writeText("vd-engine-output\n") }

        val zipFile = archiver.zip(extraFiles = listOf(vdServerLog))
        assertNotNull("zip 打包必须成功", zipFile)
        assertEquals(LogArchiver.ZIP_NAME, zipFile!!.name)

        ZipFile(zipFile).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertEquals("vd-server.log 只能出现一次，不能重复写入：$names", 1, names.count { it == "vd-server.log" })
            assertTrue("zip 必须包含轮转归档 ${rotated!!.name}：$names", names.contains(rotated.name))
            assertTrue("zip 必须包含当前 client.log：$names", names.contains(currentSession.name))

            val rotatedContent = zf.getInputStream(zf.getEntry(rotated.name)).bufferedReader().readText()
            assertEquals("session-1\n", rotatedContent)
            val currentContent = zf.getInputStream(zf.getEntry("client.log")).bufferedReader().readText()
            assertEquals("session-2\n", currentContent)
            val vdContent = zf.getInputStream(zf.getEntry("vd-server.log")).bufferedReader().readText()
            assertEquals("vd-engine-output\n", vdContent)
        }
    }

    @Test
    fun `prune 将带 log 后缀的归档数量限制在 keepArchives 以内`() {
        val logDir = tmp.newFolder("logs-prune")
        // 预先放入 4 份旧归档（名称递增代表由旧到新）
        val seeds = (1..4).map { i ->
            File(logDir, "client-20260101-00000$i.log").apply { writeText("old-$i") }
        }
        val current = File(logDir, "client.log").apply { writeText("fresh-session") }
        val archiver = LogArchiver(logDir, keepArchives = 3)

        val newest = archiver.rotate(current)
        assertNotNull(newest)

        val remaining = logDir.listFiles { f ->
            f.name.startsWith("client-") && f.name.endsWith(".log")
        }?.map { it.name }?.sorted() ?: emptyList()

        assertEquals("归档总数必须被裁剪到 keepArchives=3：$remaining", 3, remaining.size)
        assertTrue("刚轮转出的最新归档必须保留：$remaining", remaining.contains(newest!!.name))
        assertTrue("较新的历史归档 client-20260101-000004.log 应保留：$remaining", remaining.contains(seeds[3].name))
        assertTrue("较新的历史归档 client-20260101-000003.log 应保留：$remaining", remaining.contains(seeds[2].name))
        assertFalse("最旧的归档 client-20260101-000001.log 应被删除：$remaining", remaining.contains(seeds[0].name))
        assertFalse("次旧的归档 client-20260101-000002.log 应被删除：$remaining", remaining.contains(seeds[1].name))
    }

    @Test
    fun `zip 遇到不可读或缺失的外部 extraFiles 时优雅跳过且保留应用私有日志`() {
        val logDir = tmp.newFolder("private-logs")
        File(logDir, "client.log").writeText("private-client-log\n")

        val unreadableDir = tmp.newFolder("external-dir")
        val missingExternal = File(unreadableDir, "missing-vd-server.log")
        // 用目录冒充 extraFiles 项模拟无权限/无法以文件流读取的场景
        val unreadableAsDirectory = tmp.newFolder("unreadable-vd-server.log")

        val archiver = LogArchiver(logDir)
        val zipFile = archiver.zip(extraFiles = listOf(missingExternal, unreadableAsDirectory))
        assertNotNull("即使外部日志不可读，应用私有日志也必须能成功打包", zipFile)

        ZipFile(zipFile!!).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertEquals(listOf("client.log"), names)
            val content = zf.getInputStream(zf.getEntry("client.log")).bufferedReader().readText()
            assertEquals("private-client-log\n", content)
        }
    }
}
