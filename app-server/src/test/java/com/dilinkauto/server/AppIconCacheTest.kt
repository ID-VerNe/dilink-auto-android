package com.dilinkauto.server

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [AppIconCache] 路径约束单元测试（CWE-22 防护）：
 * 验证 putSource / loadSourceFromDisk / evict 均严格限定在 cacheDir 内，
 * 拒绝路径遍历与非法包名，不读写或删除目录外文件。
 */
class AppIconCacheTest {

    @Test
    fun `putSource writes valid package inside cacheDir and ignores traversal strings`() {
        val baseDir = Files.createTempDirectory("dilink-icon-cache-put").toFile()
        try {
            val cacheDir = File(baseDir, "icons")
            val cache = AppIconCache(cacheDir)
            val validBytes = byteArrayOf(1, 2, 3, 4)

            cache.putSource("com.example.valid", validBytes)
            val validFile = File(cacheDir, "com.example.valid_src.png")
            assertTrue("合法包名应写入 cacheDir 内", validFile.exists())
            assertArrayEquals(validBytes, validFile.readBytes())

            val attacks = listOf("../canary_escape", "../../escape", "sub/dir", "a\\b", "", "com.evil;id")
            for (attack in attacks) {
                cache.putSource(attack, byteArrayOf(9, 9, 9))
            }

            assertFalse("遍历路径不得在 cacheDir 外创建文件", File(baseDir, "canary_escape_src.png").exists())
            assertFalse("二级遍历路径不得在 cacheDir 外创建文件", File(baseDir.parentFile, "escape_src.png").exists())
            val filesInCache = cacheDir.listFiles()?.map { it.name } ?: emptyList()
            assertTrue("cacheDir 内仅应包含合法包名文件", filesInCache == listOf("com.example.valid_src.png"))
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `loadSourceFromDisk reads valid icon and rejects traversal strings`() {
        val baseDir = Files.createTempDirectory("dilink-icon-cache-load").toFile()
        try {
            val cacheDir = File(baseDir, "icons").apply { mkdirs() }
            val validBytes = byteArrayOf(5, 6, 7, 8)
            val outsideBytes = byteArrayOf(42, 43, 44)
            File(cacheDir, "com.example.valid_src.png").writeBytes(validBytes)
            File(baseDir, "canary_escape_src.png").writeBytes(outsideBytes)

            val cache = AppIconCache(cacheDir)
            val loadMethod = AppIconCache::class.java.getDeclaredMethod("loadSourceFromDisk", String::class.java).apply {
                isAccessible = true
            }

            val loadedValid = loadMethod.invoke(cache, "com.example.valid") as ByteArray?
            assertArrayEquals(validBytes, loadedValid)

            assertNull("遍历包名不得读取 cacheDir 外的文件", loadMethod.invoke(cache, "../canary_escape"))
            assertNull("包含斜杠的包名应返回 null", loadMethod.invoke(cache, "sub/dir"))
            assertNull("空包名应返回 null", loadMethod.invoke(cache, ""))
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `evict deletes valid cache file without deleting files outside cacheDir`() {
        val baseDir = Files.createTempDirectory("dilink-icon-cache-evict").toFile()
        try {
            val cacheDir = File(baseDir, "icons")
            val cache = AppIconCache(cacheDir)
            val outsideFile = File(baseDir, "canary_escape_src.png").apply {
                writeBytes(byteArrayOf(7, 7, 7))
            }
            cache.putSource("com.example.valid", byteArrayOf(1, 2, 3))
            val validFile = File(cacheDir, "com.example.valid_src.png")
            assertTrue(validFile.exists())

            cache.evict("../canary_escape")
            assertTrue("遍历包名不得删除 cacheDir 外的文件", outsideFile.exists())
            assertArrayEquals(byteArrayOf(7, 7, 7), outsideFile.readBytes())

            cache.evict("com.example.valid")
            assertFalse("合法包名的缓存文件应被删除", validFile.exists())
        } finally {
            baseDir.deleteRecursively()
        }
    }
}
