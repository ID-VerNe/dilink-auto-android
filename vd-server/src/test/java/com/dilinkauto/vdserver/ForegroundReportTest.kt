package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #527：vd-server 前台应用去重上报与三端接线契约。
 *
 * 上报点嵌在命令路径里，直接驱动需要真实 dumpsys/am 输出；这里用反射钉住
 * [CarCommandRouter] 的去重语义与异常隔离，并用源码契约钉住各调用点与接线。
 */
class ForegroundReportTest {

    private fun newRouter(onForegroundApp: (String?) -> Unit): CarCommandRouter = CarCommandRouter(
        exec = {},
        execOut = { null },
        displayId = { 0 },
        onStackEmpty = {},
        setDisplayPower = {},
        requestSyncFrame = {},
        repairLayerTree = {},
        onForegroundApp = onForegroundApp,
    )

    private fun invokeNotify(router: CarCommandRouter, packageName: String?) {
        val method = CarCommandRouter::class.java.getDeclaredMethod(
            "notifyForegroundApp",
            String::class.java,
        ).apply { isAccessible = true }
        method.invoke(router, packageName)
    }

    @Test
    fun `notifyForegroundApp reports only when foreground changes`() {
        val reported = mutableListOf<String?>()
        val router = newRouter { reported += it }

        invokeNotify(router, "com.music.player")
        invokeNotify(router, "com.music.player")
        invokeNotify(router, null)
        invokeNotify(router, null)
        invokeNotify(router, "com.music.player")
        invokeNotify(router, null)
        invokeNotify(router, null)

        assertEquals(
            listOf("com.music.player", null, "com.music.player", null),
            reported,
        )
    }

    @Test
    fun `notifyForegroundApp swallows callback failure and does not affect command path`() {
        var calls = 0
        val router = newRouter {
            calls++
            error("boom")
        }

        invokeNotify(router, "com.music.player")
        invokeNotify(router, "com.music.player")

        assertEquals("回调失败后已记录去重状态，不重复触发", 1, calls)
    }

    @Test
    fun `foreground reporting is wired at every known top-app transition point`() {
        val routerSrc = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/CarCommandRouter.kt")
        val pipelineSrc = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt")
        val vdClientSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/display/VirtualDisplayClient.kt")
        val connSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")

        // checkStackEmpty：空栈报 null，顶层为 SELF_PACKAGE 报 null，否则报顶层包
        assertTrue(routerSrc.contains("notifyForegroundApp(null)"))
        assertTrue(routerSrc.contains("topPackage == SELF_PACKAGE -> notifyForegroundApp(null)"))
        assertTrue(routerSrc.contains("else -> notifyForegroundApp(topPackage)"))
        // fillLaunchedApp / quickSwitch / ensureDisplayHasContent / fallback
        assertTrue(routerSrc.contains("notifyForegroundApp(pkg)"))
        assertTrue(routerSrc.contains("notifyForegroundApp(target.packageName)"))
        assertTrue(routerSrc.contains("notifyForegroundApp(fallback.packageName)"))
        // vd-server → lifecycle → phone → 车机 control APP_STARTED
        assertTrue(pipelineSrc.contains("VdLifecycle.MSG_APP_FOREGROUND"))
        assertTrue(pipelineSrc.contains("VdLifecycle.encodeForegroundApp(pkg)"))
        assertTrue(vdClientSrc.contains("VdLifecycle.MSG_APP_FOREGROUND -> handleForegroundAppRelay()"))
        assertTrue(connSrc.contains("c.sendControl(ControlMsg.APP_STARTED, VdLifecycle.encodeForegroundApp(pkg))"))
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
