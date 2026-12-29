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

    @Test
    fun `ensureCurrent memoizes immutable asset digest and still rewrites if target changes or disappears`() {
        val data = "memoized-vd-server-payload".toByteArray()
        var openCount = 0
        val countingSource = object : AssetSource {
            override fun open(assetName: String): java.io.InputStream {
                openCount++
                return java.io.ByteArrayInputStream(data)
            }
        }
        val d = AssetDeployer(countingSource)
        val target = File(tmp.newFolder(), "vd-server.jar")
        target.writeBytes(data)

        // 连续两次校验未修改目标：APK 资产流只打开一次
        assertEquals(sha256(data), d.ensureCurrent("vd-server.jar", target))
        assertEquals(sha256(data), d.ensureCurrent("vd-server.jar", target))
        assertEquals("重复 ensureCurrent 命中缓存，不应重复打开 APK 资产流", 1, openCount)

        // 目标被篡改后，复用缓存摘要检测到不一致并重新流式写入
        target.writeBytes("tampered-bytes".toByteArray())
        assertEquals(sha256(data), d.ensureCurrent("vd-server.jar", target))
        assertArrayEquals(data, target.readBytes())
        assertEquals("篡改重写时应再打开一次资产流写出文件", 2, openCount)

        // 目标被删除后，仍能用缓存摘要检测并重写恢复
        assertTrue(target.delete())
        assertEquals(sha256(data), d.ensureCurrent("vd-server.jar", target))
        assertArrayEquals(data, target.readBytes())
        assertEquals("删除重建时应打开资产流写出文件", 3, openCount)
    }

    @Test
    fun `extract streams multi-megabyte asset without readBytes in production code`() {
        val totalBytes = 4 * 1024 * 1024 // 4 MiB 合成流，无需在测试端分配 4 MiB ByteArray
        val chunkSize = 64 * 1024
        val pattern = ByteArray(chunkSize) { (it % 251).toByte() }
        val expectedDigest = java.security.MessageDigest.getInstance("SHA-256").apply {
            repeat(totalBytes / chunkSize) { update(pattern) }
        }.digest().joinToString("") { "%02x".format(it) }

        val streamingSource = object : AssetSource {
            override fun open(assetName: String): java.io.InputStream = object : java.io.InputStream() {
                private var remaining = totalBytes
                private var pos = 0

                override fun read(): Int {
                    if (remaining <= 0) return -1
                    val b = pattern[pos].toInt() and 0xFF
                    pos = (pos + 1) % chunkSize
                    remaining--
                    return b
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0) return -1
                    val toCopy = minOf(len, remaining, chunkSize - pos)
                    System.arraycopy(pattern, pos, b, off, toCopy)
                    pos = (pos + toCopy) % chunkSize
                    remaining -= toCopy
                    return toCopy
                }
            }
        }

        val target = File(tmp.newFolder(), "app-server.apk")
        val d = AssetDeployer(streamingSource)
        val first = d.extract("app-server.apk", target)
        assertTrue(first is AssetDeployer.Result.Written)
        first as AssetDeployer.Result.Written
        assertEquals(totalBytes, first.bytes)
        assertEquals(expectedDigest, first.sha256)
        assertEquals(totalBytes.toLong(), target.length())

        val second = d.extract("app-server.apk", target)
        assertTrue(second is AssetDeployer.Result.Current)
        assertEquals(expectedDigest, (second as AssetDeployer.Result.Current).sha256)

        // 源码契约：生产代码 AssetDeployer.kt 不得再调用 readBytes()
        var dir: File? = File(".").absoluteFile
        var deployerFile: File? = null
        while (dir != null) {
            val candidate = File(dir, "app-client/src/main/java/com/dilinkauto/client/service/AssetDeployer.kt")
            if (candidate.isFile) {
                deployerFile = candidate
                break
            }
            dir = dir.parentFile
        }
        assertTrue("应能定位 AssetDeployer.kt", deployerFile != null)
        assertFalse(
            "AssetDeployer.kt 生产代码不得调用 readBytes()",
            deployerFile!!.readText().contains("readBytes("),
        )
    }
}
