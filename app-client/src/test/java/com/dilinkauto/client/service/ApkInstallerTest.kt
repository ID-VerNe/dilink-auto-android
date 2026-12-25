package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ApkInstaller 本机可测部分单测（issue #391）。
 */
class ApkInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `stageApkForShizuku copies content directly when target is writable`() {
        val src = tempFolder.newFile("update.apk")
        val payload = "APK_MOCK_PAYLOAD_BYTES_123456789".toByteArray()
        src.writeBytes(payload)
        val dstDir = tempFolder.newFolder("staging")
        val dst = File(dstDir, "update.apk")

        assertTrue(stageApkForShizuku(src, dst.absolutePath))
        assertTrue(dst.exists())
        assertEquals(payload.size.toLong(), dst.length())
        assertEquals(String(payload), dst.readText())
    }

    @Test
    fun `stageApkForShizuku overwrites an existing target`() {
        val src = tempFolder.newFile("update.apk")
        src.writeText("new-payload")
        val dst = tempFolder.newFile("existing.apk")
        dst.writeText("stale-payload")

        assertTrue(stageApkForShizuku(src, dst.absolutePath))
        assertEquals("new-payload", dst.readText())
    }
}
