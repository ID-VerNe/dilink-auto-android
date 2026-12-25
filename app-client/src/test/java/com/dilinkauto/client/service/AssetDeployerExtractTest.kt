package com.dilinkauto.client.service

import com.dilinkauto.protocol.VdDeploy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32

/**
 * AssetDeployer.extract / ensureCurrent 单测（通过 AssetSource seam，无需真 AssetManager）。
 * 覆盖 SHA-256 摘要校验、CRC32 碰撞篡改拦截与失败时 fail-closed（绝不回退未校验旧文件）。
 */
class AssetDeployerExtractTest {

    @get:Rule
    val tmp: TemporaryFolder = TemporaryFolder()

    private class FakeAssetSource(
        private val data: ByteArray,
        private val fail: Boolean = false,
    ) : AssetSource {
        override fun read(assetName: String): ByteArray {
            if (fail) throw java.io.IOException("asset gone")
            return data
        }
    }

    private fun sha256(bytes: ByteArray): String = VdDeploy.sha256Hex(bytes)

    private fun crc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun deployer(data: ByteArray, fail: Boolean = false) =
        AssetDeployer(FakeAssetSource(data, fail))

    @Test
    fun `extract writes when no target exists`() {
        val data = "hello".toByteArray()
        val target = File(tmp.newFolder(), "vd-server.jar")
        val r = deployer(data).extract("vd-server.jar", target)
        assertTrue(r is AssetDeployer.Result.Written)
        r as AssetDeployer.Result.Written
        assertEquals(sha256(data), r.sha256)
        assertEquals(data.size, r.bytes)
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `extract skips the write when the sha256 matches`() {
        val data = "engine-v2".toByteArray()
        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes(data) // 预先落一份完全相同的
        val before = target.lastModified()
        val r = deployer(data).extract("vd-server.jar", target)
        assertTrue(r is AssetDeployer.Result.Current)
        assertEquals(sha256(data), (r as AssetDeployer.Result.Current).sha256)
        assertEquals("命中 SHA-256 不应重写", before, target.lastModified())
    }

    @Test
    fun `extract rewrites when a single byte differs`() {
        val data = ByteArray(64) { it.toByte() }
        val target = File(tmp.newFolder(), "vd-server.jar")
        val stale = data.copyOf().also { it[42] = (it[42].toInt() xor 1).toByte() }
        target.writeBytes(stale)
        val r = deployer(data).extract("vd-server.jar", target)
        assertTrue(r is AssetDeployer.Result.Written)
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `extract rejects and overwrites crc32-colliding tampered bytes`() {
        // "plumless" 与 "buckeroo" 拥有完全相同的 IEEE CRC32（0x4ddb0c25），但 SHA-256 不同。
        val trusted = "plumless".toByteArray()
        val tampered = "buckeroo".toByteArray()
        assertEquals("前置条件：两者 CRC32 必须碰撞", crc32(trusted), crc32(tampered))
        assertNotEquals("前置条件：两者 SHA-256 必须不同", sha256(trusted), sha256(tampered))

        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes(tampered)
        val r = deployer(trusted).extract("vd-server.jar", target)
        assertTrue("CRC32 碰撞篡改不得被当作 Current 跳过", r is AssetDeployer.Result.Written)
        assertEquals(sha256(trusted), (r as AssetDeployer.Result.Written).sha256)
        assertArrayEquals(trusted, target.readBytes())
    }

    @Test
    fun `extract creates missing parent directories`() {
        val data = "payload".toByteArray()
        val dir = File(tmp.newFolder(), "private/staging") // 不存在
        val target = File(dir, "vd-server.jar")
        val r = deployer(data).extract("vd-server.jar", target)
        assertTrue(r is AssetDeployer.Result.Written)
        assertTrue(target.parentFile!!.isDirectory)
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `extract reports a read failure and leaves the target untouched`() {
        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes("old".toByteArray())
        val r = deployer(ByteArray(0), fail = true).extract("vd-server.jar", target)
        assertTrue(r is AssetDeployer.Result.Failed)
        assertTrue((r as AssetDeployer.Result.Failed).reason.startsWith("read:"))
        assertArrayEquals("old".toByteArray(), target.readBytes())
    }

    @Test
    fun `extract reports a write failure when the target is a directory`() {
        val data = "x".toByteArray()
        val asDir = tmp.newFolder("vd-server.jar") // 用一个目录占据目标路径
        val r = deployer(data).extract("vd-server.jar", asDir)
        assertTrue(r is AssetDeployer.Result.Failed)
        assertTrue((r as AssetDeployer.Result.Failed).reason.startsWith("write:"))
    }

    @Test
    fun `ensure current returns the sha256 of a fresh write`() {
        val data = "brand-new".toByteArray()
        val target = File(tmp.newFolder(), "vd-server.jar")
        assertEquals(sha256(data), deployer(data).ensureCurrent("vd-server.jar", target))
    }

    @Test
    fun `ensure current returns sha256 without writing when already current`() {
        val data = "already-here".toByteArray()
        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes(data)
        val before = target.lastModified()
        assertEquals(sha256(data), deployer(data).ensureCurrent("vd-server.jar", target))
        assertEquals(before, target.lastModified())
    }

    @Test
    fun `ensure current fails closed and never falls back to stale on-disk jar when refresh fails`() {
        val stale = "on-disk-unverified".toByteArray()
        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes(stale)
        assertNull(
            "刷新失败必须 fail-closed 返回 null，不得回退到磁盘上的旧文件",
            deployer(ByteArray(0), fail = true).ensureCurrent("vd-server.jar", target),
        )
    }

    @Test
    fun `ensure current returns null when nothing exists and read fails`() {
        val missing = File(tmp.newFolder(), "vd-server.jar")
        assertNull(deployer(ByteArray(0), fail = true).ensureCurrent("vd-server.jar", missing))
    }

    @Test
    fun `ensure current returns null for an empty target when read fails`() {
        val empty = File(tmp.newFolder(), "vd-server.jar")
        empty.writeBytes(ByteArray(0))
        assertNull(deployer(ByteArray(0), fail = true).ensureCurrent("vd-server.jar", empty))
    }

    @Test
    fun `the tmp sibling never survives any extract outcome`() {
        val data = "abcdef".toByteArray()

        // Written
        val t1 = File(tmp.newFolder(), "j.jar")
        deployer(data).extract("j.jar", t1)
        assertFalse(File("${t1.absolutePath}.tmp").exists())

        // Current
        val t2 = File(tmp.newFolder(), "j.jar")
        t2.writeBytes(data)
        deployer(data).extract("j.jar", t2)
        assertFalse(File("${t2.absolutePath}.tmp").exists())

        // Failed(read)
        val t3 = File(tmp.newFolder(), "j.jar")
        deployer(data, fail = true).extract("j.jar", t3)
        assertFalse(File("${t3.absolutePath}.tmp").exists())

        // Failed(write) — target 是目录
        val t4 = tmp.newFolder("j.jar")
        deployer(data).extract("j.jar", t4)
        assertFalse(File("${t4.absolutePath}.tmp").exists())
    }
}
