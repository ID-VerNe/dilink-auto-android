package com.dilinkauto.client.service

import com.dilinkauto.protocol.VdDeploy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.CRC32

/**
 * 校验 [AssetDeployer] 的 SHA-256 完整性策略、原子写入临时文件清理以及 fail-closed 行为。
 */
class AssetCrcPolicyTest {

    private fun sha256Of(bytes: ByteArray): String = VdDeploy.sha256Hex(bytes)

    /** 判断磁盘副本是否与资产 SHA-256 一致。 */
    private fun matches(asset: ByteArray, onDisk: ByteArray): Boolean =
        sha256Of(asset) == sha256Of(onDisk)

    @Test
    fun identicalBytesHaveEqualSha256() {
        val asset = ByteArray(4096) { (it % 251).toByte() }
        val disk = asset.copyOf()
        assertTrue(matches(asset, disk))
        assertEquals(sha256Of(asset), sha256Of(disk))
    }

    @Test
    fun aSingleFlippedByteChangesTheSha256() {
        val asset = ByteArray(4096) { (it % 251).toByte() }
        val disk = asset.copyOf()
        disk[2048] = (disk[2048].toInt() xor 0x01).toByte()
        assertTrue("a one-bit change must force a rewrite", !matches(asset, disk))
    }

    @Test
    fun sha256RejectsCrc32CollidingPayloads() {
        val trusted = "plumless".toByteArray()
        val forged = "buckeroo".toByteArray()
        val crcA = CRC32().apply { update(trusted) }.value
        val crcB = CRC32().apply { update(forged) }.value
        assertEquals("两者 CRC32 碰撞", crcA, crcB)
        assertTrue("SHA-256 必须区分 CRC32 碰撞样本", !matches(trusted, forged))
    }

    @Test
    fun sha256DistinguishesAppendedAndTruncatedContent() {
        val asset = ByteArray(1024) { (it % 97).toByte() }
        val grown = asset + ByteArray(1)
        val shrunk = asset.copyOf(1023)
        assertTrue(!matches(asset, grown))
        assertTrue(!matches(asset, shrunk))
    }

    @Test
    fun sha256IsOrderSensitive() {
        val a = byteArrayOf(1, 2, 3, 4)
        val b = byteArrayOf(4, 3, 2, 1)
        assertTrue("SHA-256 is not order-independent", sha256Of(a) != sha256Of(b))
    }

    @Test
    fun atomicWriteLeavesNoTruncatedFileWhenTheTargetIsReplaced() {
        val dir = createTempDir(prefix = "assetdeploy")
        try {
            val target = File(dir, "vd-server.jar")
            val old = ByteArray(3000) { 1 }
            val fresh = ByteArray(4000) { 2 }

            AssetDeployer.writeViaTempFile(target, old)
            assertEquals(old.size.toLong(), target.length())
            assertTrue(matches(old, target.readBytes()))

            AssetDeployer.writeViaTempFile(target, fresh)
            assertEquals(fresh.size.toLong(), target.length())
            assertTrue(matches(fresh, target.readBytes()))
            assertTrue("no temp file may survive", !File("${target.absolutePath}.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tempFileIsCleanedUpWhenEveryWritePathFails() {
        val dir = createTempDir(prefix = "assetdeploy")
        try {
            val target = File(dir, "vd-server.jar")
            target.mkdirs()
            try {
                AssetDeployer.writeViaTempFile(target, ByteArray(16))
                fail("a total write failure must surface to the caller, not be swallowed")
            } catch (e: java.io.IOException) {
                // expected
            }
            assertTrue(
                "no temp file may survive a total write failure",
                !File("${target.absolutePath}.tmp").exists()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ensureCurrentFailsClosedWhenRefreshFailsEvenIfOnDiskJarExists() {
        val dir = createTempDir(prefix = "assetdeploy")
        try {
            val target = File(dir, "vd-server.jar")
            AssetDeployer.writeViaTempFile(target, ByteArray(2048) { 7 })
            val failingDeployer = AssetDeployer(object : AssetSource {
                override fun read(assetName: String): ByteArray {
                    throw java.io.IOException("simulated asset failure")
                }
            })
            assertNull(
                "刷新失败必须 fail-closed 返回 null，不得回退使用磁盘上的旧文件",
                failingDeployer.ensureCurrent("vd-server.jar", target)
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}