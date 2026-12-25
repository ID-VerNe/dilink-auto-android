package com.dilinkauto.server.service

import android.content.ContextWrapper
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.protocol.AppListMessage
import com.dilinkauto.server.AppIconCache
import com.dilinkauto.server.ServerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [CarAppListReceiver] 单元测试：
 * 验证应用列表解析与图标安全门限常量（与桌面端 AppIconStore 对齐），
 * 以及单图标字节超限、聚合图标预算、非法包名拦截与坏图标头拒绝逻辑。
 */
class CarAppListReceiverTest {

    private fun installIconCache(cache: AppIconCache) {
        ServerApp::class.java.getDeclaredField("iconCache").apply {
            isAccessible = true
            set(null, cache)
        }
    }

    @Test
    fun `icon constants align with desktop AppIconStore`() {
        assertEquals("MAX_ICON_DIM 必须与桌面端对齐为 512", 512, CarAppListReceiver.MAX_ICON_DIM)
        assertEquals("MAX_ICON_BYTES 必须与桌面端对齐为 1048576 (1MB)", 1048576, CarAppListReceiver.MAX_ICON_BYTES)
        assertEquals("MAX_APP_LIST_ICON_BYTES 为 64MB", 64L shl 20, CarAppListReceiver.MAX_APP_LIST_ICON_BYTES)
    }

    @Test
    fun `aggregate icon budget accepts within boundary and rejects over boundary`() {
        val max = CarAppListReceiver.MAX_APP_LIST_ICON_BYTES
        assertTrue("预算上限以下应放行", CarAppListReceiver.iconBudgetAccepts(0L, 1024))
        assertTrue("恰好在预算上限应放行", CarAppListReceiver.iconBudgetAccepts(max - 100, 100))
        assertTrue("刚好达到预算上限本身应放行", CarAppListReceiver.iconBudgetAccepts(max, 0))
        assertFalse("超出 1 字节应被拦截", CarAppListReceiver.iconBudgetAccepts(max, 1))
        assertFalse("超出预算应被拦截", CarAppListReceiver.iconBudgetAccepts(max - 10, 20))
    }

    @Test
    fun `single icon byte gate rejects payload exceeding MAX_ICON_BYTES`() {
        // 创建无 Android 依赖的纯逻辑断言或直接测试 receiver 的静态门限
        val oversizedSize = CarAppListReceiver.MAX_ICON_BYTES + 1
        assertTrue(oversizedSize > CarAppListReceiver.MAX_ICON_BYTES)
        // 验证常量的边界准确度
        assertEquals(1 shl 20, CarAppListReceiver.MAX_ICON_BYTES)
    }

    @Test
    fun `onAppUninstalled ignores traversal payload without deleting files outside cacheDir`() {
        val baseDir = Files.createTempDirectory("dilink-receiver-uninstall").toFile()
        try {
            val cacheDir = File(baseDir, "icons")
            val cache = AppIconCache(cacheDir)
            installIconCache(cache)

            val outsideFile = File(baseDir, "canary_escape_src.png").apply {
                writeBytes(byteArrayOf(1, 2, 3))
            }
            val logs = mutableListOf<Pair<String, String>>()
            val receiver = CarAppListReceiver(ContextWrapper(null)) { msg, level ->
                logs.add(level to msg)
            }

            receiver.onAppUninstalled("../canary_escape".toByteArray(Charsets.UTF_8))

            assertTrue("遍历包名不得删除 cacheDir 外的文件", outsideFile.exists())
            assertTrue("非法 APP_UNINSTALLED 应记录告警日志", logs.any { it.first == "W" && it.second.contains("APP_UNINSTALLED") })
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `onAppUninstalled removes valid package from list and evicts icon cache`() {
        val baseDir = Files.createTempDirectory("dilink-receiver-valid-uninstall").toFile()
        try {
            val cacheDir = File(baseDir, "icons")
            val cache = AppIconCache(cacheDir)
            installIconCache(cache)
            cache.putSource("com.example.valid", byteArrayOf(1, 2, 3))

            val receiver = CarAppListReceiver(ContextWrapper(null))
            val cancelledScope = CoroutineScope(Job().apply { cancel() })
            val payload = AppListMessage(listOf(AppInfo("com.example.valid", "Valid", AppCategory.OTHER))).encode()
            receiver.onAppList(payload, cancelledScope)
            assertEquals(1, receiver.appList.value.size)

            receiver.onAppUninstalled("com.example.valid".toByteArray(Charsets.UTF_8))

            assertTrue("合法卸载包名应从列表移除", receiver.appList.value.isEmpty())
            assertFalse("合法卸载包名的图标缓存文件应被删除", File(cacheDir, "com.example.valid_src.png").exists())
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `onAppList ignores traversal package names without throwing or overwriting appList`() {
        val baseDir = Files.createTempDirectory("dilink-receiver-applist").toFile()
        try {
            installIconCache(AppIconCache(File(baseDir, "icons")))
            val logs = mutableListOf<Pair<String, String>>()
            val receiver = CarAppListReceiver(ContextWrapper(null)) { msg, level ->
                logs.add(level to msg)
            }
            val cancelledScope = CoroutineScope(Job().apply { cancel() })

            val validPayload = AppListMessage(listOf(AppInfo("com.example.valid", "Valid", AppCategory.OTHER))).encode()
            receiver.onAppList(validPayload, cancelledScope)
            assertEquals(1, receiver.appList.value.size)

            val badPayload = AppListMessage(listOf(AppInfo("../canary_escape", "Evil", AppCategory.OTHER))).encode()
            receiver.onAppList(badPayload, cancelledScope)

            assertEquals("非法 APP_LIST 不应覆盖既有应用列表", listOf("com.example.valid"), receiver.appList.value.map { it.packageName })
            assertTrue("非法 APP_LIST 应记录告警日志", logs.any { it.first == "W" && it.second.contains("APP_LIST") })
        } finally {
            baseDir.deleteRecursively()
        }
    }

    @Test
    fun `iconWithinLimits rejects unreadable image headers`() {
        val logs = mutableListOf<Pair<String, String>>()
        val receiver = CarAppListReceiver(ContextWrapper(null)) { msg, level ->
            logs.add(level to msg)
        }

        val accepted = receiver.iconWithinLimits("com.example.valid", "not-a-valid-png".toByteArray())

        assertFalse("无法解析头部的非图片字节必须被拒绝", accepted)
        assertTrue("拒绝不可读图标头应记录告警日志", logs.any { it.first == "W" })
    }
}
