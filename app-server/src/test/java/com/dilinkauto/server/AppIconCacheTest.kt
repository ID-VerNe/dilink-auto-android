package com.dilinkauto.server

import androidx.compose.ui.graphics.ImageBitmap
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * [AppIconCache] 单元测试与 100 图标批量基准回归：
 * - 验证 [AppIconCache.putSource]、[AppIconCache.prepareAll]、[AppIconCache.evict]、[AppIconCache.clear] 零磁盘 I/O；
 * - 验证非法包名与路径遍历字符串（CWE-22）在 [AppIconCache.putSource] 与 [AppIconCache.evict] 中均被安全拒绝且不触碰磁盘；
 * - 验证 [AppIconCache.prepareAll] 完成后 [sourceCache] 被完全清空，仅保留网格尺寸的 [prepared] 位图；
 * - 验证旧版遗留 `*_src.png` 文件在后台异步清理且不误删其它文件。
 */
class AppIconCacheTest {

    private fun fakeImageBitmap(): ImageBitmap = Proxy.newProxyInstance(
        ImageBitmap::class.java.classLoader,
        arrayOf(ImageBitmap::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "getWidth", "getHeight" -> 64
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            "toString" -> "FakeImageBitmap@${System.identityHashCode(proxy)}"
            else -> null
        }
    } as ImageBitmap

    private fun samplePngBytes(seed: Int, size: Int = 256): ByteArray =
        ByteArray(size) { i -> ((seed * 31 + i) and 0xFF).toByte() }

    private fun fakeAppInfo(pkg: String, iconPng: ByteArray = ByteArray(0)): AppInfo =
        AppInfo(
            packageName = pkg,
            appName = pkg,
            category = AppCategory.values().first(),
            iconPng = iconPng,
        )

    @Test
    fun `putSource prepareAll evict and clear perform zero disk IO`() = runBlocking {
        val parentDir = Files.createTempDirectory("icon-cache-no-io-").toFile()
        try {
            // 1. 传入不存在的子目录：构造及全生命周期操作均不应创建目录或文件
            val nonExistentDir = File(parentDir, "icons-never-created")
            val cacheWithMissingDir = AppIconCache(nonExistentDir)
            assertFalse("构造 AppIconCache 不应创建磁盘目录", nonExistentDir.exists())

            cacheWithMissingDir.putSource("com.example.a", samplePngBytes(1))
            assertFalse("putSource 不应创建目录或写文件", nonExistentDir.exists())

            cacheWithMissingDir.evict("com.example.a")
            assertFalse("evict 不应触碰磁盘", nonExistentDir.exists())

            cacheWithMissingDir.clear()
            assertFalse("clear 不应触碰磁盘", nonExistentDir.exists())

            // 2. 传入已存在且含哨兵文件的目录：全生命周期操作不应新建或删除任何文件
            val existingDir = File(parentDir, "icons-existing").apply { mkdirs() }
            val sentinelLegacy = File(existingDir, "com.example.a_src.png").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val sentinelOther = File(existingDir, "keep.txt").apply {
                writeText("keep")
            }

            val cache = AppIconCache(existingDir)
            cache.putSource("com.example.a", samplePngBytes(10))
            cache.putSource("com.example.b", samplePngBytes(20))
            assertEquals(
                "putSource 不应写入新的 *_src.png 文件",
                setOf("com.example.a_src.png", "keep.txt"),
                existingDir.listFiles()?.map { it.name }?.toSet(),
            )
            assertEquals("哨兵文件内容不应被覆盖", 4L, sentinelLegacy.length())

            cache.evict("com.example.a")
            assertTrue("evict 不应删除磁盘上的 *_src.png 文件", sentinelLegacy.exists())

            cache.clear()
            assertTrue("clear 不应删除磁盘上的 *_src.png 文件", sentinelLegacy.exists())
            assertTrue("clear 不应删除磁盘上的其它文件", sentinelOther.exists())
        } finally {
            parentDir.deleteRecursively()
        }
    }

    @Test
    fun `putSource and evict reject traversal and malformed package names without disk IO`() {
        val baseDir = Files.createTempDirectory("dilink-icon-cache-security").toFile()
        try {
            val cacheDir = File(baseDir, "icons")
            val cache = AppIconCache(cacheDir)
            val outsideFile = File(baseDir, "canary_escape_src.png").apply {
                writeBytes(byteArrayOf(7, 7, 7))
            }

            val attacks = listOf("../canary_escape", "../../escape", "sub/dir", "a\\b", "", "com.evil;id")
            for (attack in attacks) {
                cache.putSource(attack, byteArrayOf(9, 9, 9))
            }

            assertEquals("非法或路径遍历包名不得写入内存缓存", 0, cache.sourceCount())
            assertFalse("遍历路径不得在 cacheDir 外创建新文件", File(baseDir.parentFile, "escape_src.png").exists())
            assertFalse("不应创建磁盘缓存目录", cacheDir.exists())

            cache.putSource("com.example.valid", byteArrayOf(1, 2, 3, 4))
            assertEquals("合法包名应暂存于内存缓存", 1, cache.sourceCount())

            cache.evict("../canary_escape")
            assertTrue("遍历包名不得删除 cacheDir 外的文件", outsideFile.exists())
            assertArrayEquals(byteArrayOf(7, 7, 7), outsideFile.readBytes())
            assertEquals("非法包名 evict 不应影响已有合法缓存", 1, cache.sourceCount())

            cache.evict("com.example.valid")
            assertEquals("合法包名 evict 应从内存移除", 0, cache.sourceCount())
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `prepareAll populates prepared map increments version and empties sourceCache`() = runBlocking {
        val decodedMap = mutableMapOf<String, ImageBitmap>()
        val cache = AppIconCache { pngBytes, sizePx ->
            assertEquals(128, sizePx)
            assertTrue(pngBytes.isNotEmpty())
            fakeImageBitmap()
        }

        val apps = (0 until 50).map { i ->
            val pkg = "com.example.app$i"
            val bytes = samplePngBytes(i)
            cache.putSource(pkg, bytes)
            fakeAppInfo(pkg, bytes)
        }
        // 额外塞入一条不在 apps 列表里的残留源数据，验证 prepareAll 结束后也会一并释放
        cache.putSource("com.example.orphan", samplePngBytes(999))
        assertEquals(51, cache.sourceCount())

        val versionBefore = cache.preparedVersion
        val preparedCount = cache.prepareAll(apps, sizePx = 128)

        assertEquals("应成功准备全部 50 个图标", 50, preparedCount)
        assertEquals("preparedCount 应为 50", 50, cache.preparedCount())
        assertEquals("prepareAll 完成后 sourceCache 必须清空以释放原始 PNG 内存", 0, cache.sourceCount())
        assertEquals("preparedVersion 应递增 1", versionBefore + 1, cache.preparedVersion)

        apps.forEach { app ->
            val bmp = cache.getPrepared(app.packageName)
            assertNotNull("每个应用都应能 O(1) 查到已解码图标: ${app.packageName}", bmp)
            decodedMap[app.packageName] = bmp!!
        }

        // 模拟同一会话内再次收到增量 APP_LIST（旧应用不再重复下发 PNG，仅新应用带 PNG）
        val newPkg = "com.example.newly_installed"
        cache.putSource(newPkg, samplePngBytes(51))
        val updatedApps = apps + fakeAppInfo(newPkg, samplePngBytes(51))
        val secondPrepared = cache.prepareAll(updatedApps, sizePx = 128)

        assertEquals(51, secondPrepared)
        assertEquals(51, cache.preparedCount())
        assertEquals("增量 prepareAll 后 sourceCache 仍应为空", 0, cache.sourceCount())
        assertSame(
            "已准备好的旧图标应直接复用原实例",
            decodedMap["com.example.app0"],
            cache.getPrepared("com.example.app0"),
        )
        assertNotNull(cache.getPrepared(newPkg))
    }

    @Test
    fun `evict and clear only mutate in-memory state`() = runBlocking {
        val cache = AppIconCache { _, _ -> fakeImageBitmap() }
        cache.putSource("com.example.one", samplePngBytes(1))
        cache.putSource("com.example.two", samplePngBytes(2))
        cache.prepareAll(
            listOf(fakeAppInfo("com.example.one"), fakeAppInfo("com.example.two")),
            sizePx = 64,
        )
        assertEquals(2, cache.preparedCount())
        assertEquals(0, cache.sourceCount())

        cache.evict("com.example.one")
        assertNull(cache.getPrepared("com.example.one"))
        assertNotNull(cache.getPrepared("com.example.two"))
        assertEquals(1, cache.preparedCount())

        // 对尚未解码的 sourceCache 也能正常 evict
        cache.putSource("com.example.pending", samplePngBytes(3))
        assertEquals(1, cache.sourceCount())
        cache.evict("com.example.pending")
        assertEquals(0, cache.sourceCount())

        val versionBeforeClear = cache.preparedVersion
        cache.clear()
        assertEquals(0, cache.preparedCount())
        assertEquals(0, cache.sourceCount())
        assertNull(cache.getPrepared("com.example.two"))
        assertEquals("clear 后 preparedVersion 应递增以通知 UI 刷新", versionBeforeClear + 1, cache.preparedVersion)
    }

    @Test
    fun `cleanupLegacyDiskCacheAsync removes legacy src png files on IO thread and keeps other files`() = runBlocking {
        val legacyDir = Files.createTempDirectory("legacy-icons-").toFile()
        try {
            val legacy1 = File(legacyDir, "com.example.a_src.png").apply { writeBytes(samplePngBytes(1)) }
            val legacy2 = File(legacyDir, "com.example.b_src.png").apply { writeBytes(samplePngBytes(2)) }
            val unrelatedFile = File(legacyDir, "metadata.json").apply { writeText("{}") }
            val subDir = File(legacyDir, "nested_src.png").apply { mkdirs() }

            val job = AppIconCache.cleanupLegacyDiskCacheAsync(legacyDir)
            job.join()

            assertFalse("旧版 *_src.png 文件应被删除", legacy1.exists())
            assertFalse("旧版 *_src.png 文件应被删除", legacy2.exists())
            assertTrue("非 *_src.png 文件不应被误删", unrelatedFile.exists())
            assertTrue("同名子目录不应被误删", subDir.exists() && subDir.isDirectory)

            // 目录不存在时应安全返回 0 且不创建目录
            val missingDir = File(legacyDir, "does-not-exist")
            assertEquals(0, AppIconCache.cleanupLegacyDiskCache(missingDir))
            assertFalse(missingDir.exists())
        } finally {
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun `benchmark 100 icons ingestion prepareAll and clear with zero disk IO`() = runBlocking {
        val tempDir = Files.createTempDirectory("icon-cache-bench-").toFile()
        try {
            val decodeCount = AtomicInteger(0)
            val cache = AppIconCache { _, _ ->
                decodeCount.incrementAndGet()
                fakeImageBitmap()
            }
            val dataset = (0 until 100).map { i ->
                val pkg = "com.example.app$i"
                val bytes = samplePngBytes(i, size = 8 * 1024)
                fakeAppInfo(pkg, bytes)
            }

            // 预热
            dataset.forEach { cache.putSource(it.packageName, it.iconPng) }
            cache.prepareAll(dataset, sizePx = 64)
            cache.clear()
            decodeCount.set(0)

            val rounds = 5
            var totalPutNs = 0L
            var totalPrepareNs = 0L
            var totalClearNs = 0L

            repeat(rounds) {
                val t0 = System.nanoTime()
                dataset.forEach { cache.putSource(it.packageName, it.iconPng) }
                val t1 = System.nanoTime()
                val prepared = cache.prepareAll(dataset, sizePx = 64)
                val t2 = System.nanoTime()
                assertEquals(100, prepared)
                assertEquals("prepareAll 完成后 sourceCache 必须为空", 0, cache.sourceCount())
                assertEquals(100, cache.preparedCount())
                cache.clear()
                val t3 = System.nanoTime()

                totalPutNs += (t1 - t0)
                totalPrepareNs += (t2 - t1)
                totalClearNs += (t3 - t2)
            }

            assertEquals("100 图标批量执行期间不应产生任何磁盘文件", 0, tempDir.listFiles()?.size ?: 0)
            assertEquals(100 * rounds, decodeCount.get())

            val avgPutMs = totalPutNs / rounds / 1_000_000.0
            val avgPrepareMs = totalPrepareNs / rounds / 1_000_000.0
            val avgClearMs = totalClearNs / rounds / 1_000_000.0
            println(
                "APP_ICON_CACHE_BENCHMARK: icons=100 rounds=$rounds " +
                    "avgPutMs=${"%.3f".format(avgPutMs)} " +
                    "avgPrepareMs=${"%.3f".format(avgPrepareMs)} " +
                    "avgClearMs=${"%.3f".format(avgClearMs)}"
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
