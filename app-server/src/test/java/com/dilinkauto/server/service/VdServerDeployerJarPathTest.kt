package com.dilinkauto.server.service

import com.dilinkauto.protocol.VdDeploy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 锁住车机 ADB 部署路径的 CLASSPATH 固定约束（CWE-427）：
 * 1. `buildCarDeployPlan` 始终输出 `CLASSPATH='/sdcard/DiLinkAuto/vd-server.jar'`；
 * 2. `CarSessionCoordinator` 不再存储或转发对端握手响应中的 `response.vdServerJarPath`；
 * 3. `VdServerDeployer` 始终向 `VdDeploy.buildDeployPlan` 传入 `VdDeploy.JAR_PATH`。
 */
class VdServerDeployerJarPathTest {

    private val deployerPath = "app-server/src/main/java/com/dilinkauto/server/service/VdServerDeployer.kt"
    private val coordinatorPath = "app-server/src/main/java/com/dilinkauto/server/service/CarSessionCoordinator.kt"

    @Test
    fun `buildCarDeployPlan 始终固定使用 VdDeploy JAR_PATH`() {
        val plan = buildCarDeployPlan(
            vdWidth = 1204,
            vdHeight = 660,
            dpi = 146,
            fps = 30,
            bitrate = 4_000_000,
            allowedPackages = setOf("com.example.nav"),
            dpiSource = "handshake",
        )

        assertTrue(
            "车机启动命令必须固定 CLASSPATH='/sdcard/DiLinkAuto/vd-server.jar': ${plan.launchCommand}",
            plan.launchCommand.startsWith("CLASSPATH='${VdDeploy.JAR_PATH}' exec app_process "),
        )
        assertFalse(
            "车机部署必须前台 exec 附着，不能使用 setsid 后台化: ${plan.launchCommand}",
            plan.launchCommand.contains(" setsid "),
        )
    }

    @Test
    fun `CarSessionCoordinator 不再保存或转发对端 vdServerJarPath`() {
        val coordinator = sourceOf(coordinatorPath)

        assertFalse(
            "CarSessionCoordinator 不得再定义 vdServerJarPath 可变字段保存对端输入",
            coordinator.contains("var vdServerJarPath"),
        )
        assertFalse(
            "CarSessionCoordinator 不得把 response.vdServerJarPath 赋给本地状态",
            coordinator.contains("vdServerJarPath = response.vdServerJarPath"),
        )
    }

    @Test
    fun `VdServerDeployer 始终向 VdDeploy buildDeployPlan 传入固定常量 JAR_PATH`() {
        val deployer = sourceOf(deployerPath)

        assertFalse(
            "VdServerDeployer 不得读取 sessionCoordinator.vdServerJarPath",
            deployer.contains("sessionCoordinator.vdServerJarPath"),
        )
        assertTrue(
            "VdServerDeployer 必须固定向 VdDeploy.buildDeployPlan 传入 jarPath = VdDeploy.JAR_PATH",
            deployer.contains("jarPath = VdDeploy.JAR_PATH"),
        )
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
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
