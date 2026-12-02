package com.dilinkauto.client.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #306 源码级接线断言。
 *
 * 仓库 app-client 单测没有 Robolectric，Service 生命周期只能在真机验证；
 * 这里锁住三件容易在后续重构中被改坏的事：
 *  1. 空闲超时必须真的包在 `Connection.accept` 上；
 *  2. 超时分支必须撤前台通知并 `stopSelf`；
 *  3. 不能把 2026-10-09 的 `START_STICKY` / null-intent 回归改回去。
 */
class ConnectionServiceIdleExitTest {

    private val service: String by lazy {
        readSource("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")
    }
    private val activity: String by lazy {
        readSource("app-client/src/main/java/com/dilinkauto/client/MainActivity.kt")
    }

    @Test
    fun acceptIsWrappedInIdleTimeout() {
        assertTrue(
            "监听循环必须用 withTimeoutOrNull 包住 Connection.accept（issue #306）",
            Regex(
                """withTimeoutOrNull\(idleTimeoutMs\)\s*\{\s*Connection\.accept""",
                RegexOption.DOT_MATCHES_ALL,
            ).containsMatchIn(service),
        )
    }

    @Test
    fun idleTimeoutStopsForegroundAndSelf() {
        val body = service
            .substringAfter("if (ctrl == null) {")
            .substringBefore("// A brand-new session")
        assertTrue("空闲超时前必须拆会话", body.contains("stopEverything()"))
        assertTrue("空闲超时必须撤掉前台通知", body.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue("空闲超时必须 stopSelf", body.contains("stopSelf()"))
    }

    @Test
    fun manualStartExtraIsWiredOnBothSides() {
        assertTrue("Service 必须读取 EXTRA_MANUAL_START", service.contains("EXTRA_MANUAL_START"))
        assertTrue("MainActivity 必须写入 EXTRA_MANUAL_START", activity.contains("EXTRA_MANUAL_START"))
        assertTrue(
            "手动按钮必须传 manual = true",
            activity.contains("onStartService = { startConnectionService(manual = true) }"),
        )
    }

    @Test
    fun stickyRestartRegressionIsNotReintroduced() {
        // 2026-10-09 真机回归：null intent 不恢复监听会表现为「装完 App 毫无反应」。
        assertTrue("必须保留 START_STICKY", service.contains("return START_STICKY"))
        assertTrue("必须保留 null intent 分支", Regex("""null\s*->""").containsMatchIn(service))
        val nullBranch = service.substringAfter("null ->").substringBefore("return START_STICKY")
        assertTrue(
            "null intent（系统重启）不得被当作手动启动，否则会绕过短空闲窗口",
            !nullBranch.contains("manualStart = true"),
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
