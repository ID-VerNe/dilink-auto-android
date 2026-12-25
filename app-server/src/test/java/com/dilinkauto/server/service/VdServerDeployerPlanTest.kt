package com.dilinkauto.server.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 车机端安全护栏测试（沿用 [CarDeployAllowlistSourceTest] 的源码钉子范式，不依赖 Android 运行时）：
 *  1. `VdServerDeployer.buildPlan` 必须对缺失/非法 `sessionAuthToken` 执行 fail-closed；
 *  2. `VdServerDeployer.buildPlan` 必须把 `carHost` 钉死到 `sessionCoordinator.localHost`；
 *  3. `CarSessionCoordinator` 必须通过 `Connection.connectAuthenticated` 连接 9638/9639/9640，
 *     并在任何日志中绝不打印原始 `sessionAuthToken`。
 */
class VdServerDeployerPlanTest {

    private val deployerCode: String by lazy {
        deComment(sourceOf("app-server/src/main/java/com/dilinkauto/server/service/VdServerDeployer.kt"))
    }
    private val coordinatorCode: String by lazy {
        deComment(sourceOf("app-server/src/main/java/com/dilinkauto/server/service/CarSessionCoordinator.kt"))
    }

    @Test
    fun `VdServerDeployer pins carHost to localHost and fails closed without valid sessionAuthToken`() {
        assertTrue(
            "VdServerDeployer.buildPlan 必须校验 sessionCoordinator.sessionAuthToken 并在缺失时 fail-closed",
            deployerCode.contains("VdSessionAuth.isValidAuthToken(authToken)"),
        )
        assertTrue(
            "VdServerDeployer.buildPlan 必须将 carHost 钉死到 sessionCoordinator.localHost",
            deployerCode.contains("val carHost = sessionCoordinator.localHost?.takeIf { it.isNotBlank() } ?: VdDeployArgs.CAR_HOST_ANY"),
        )
        assertTrue(
            "VdServerDeployer.buildPlan 必须把 carHost 传给 VdDeploy.buildDeployPlan",
            deployerCode.contains("carHost = carHost"),
        )
        assertTrue(
            "VdServerDeployer.buildPlan 必须把 authToken 传给 VdDeploy.buildDeployPlan",
            deployerCode.contains("authToken = authToken"),
        )
    }

    @Test
    fun `CarSessionCoordinator uses authenticated connections for 9638 9639 9640 and fails closed`() {
        assertTrue(
            "CarSessionCoordinator 必须保存握手下发的 sessionAuthToken",
            coordinatorCode.contains("sessionAuthToken = response.sessionAuthToken"),
        )
        assertTrue(
            "CarSessionCoordinator 必须记录控制通道本端地址 localHost 用于钉死 CAR_HOST",
            coordinatorCode.contains("get() = controlConnection?.localAddress"),
        )
        assertTrue(
            "CarSessionCoordinator 必须用 Connection.connectAuthenticated 连接视频/触控/音频端口",
            coordinatorCode.contains("Connection.connectAuthenticated("),
        )
        assertTrue(
            "CarSessionCoordinator 必须在建连前校验 sessionAuthToken 合法性（fail-closed）",
            coordinatorCode.contains("VdSessionAuth.isValidAuthToken(authToken)"),
        )
    }

    @Test
    fun `app-server never logs raw sessionAuthToken`() {
        val tokenLogPattern = Regex("""\$\{?(?:sessionAuthToken|authToken)\b""")
        assertFalse(
            "VdServerDeployer 不得在日志中打印原始 authToken",
            tokenLogPattern.containsMatchIn(deployerCode),
        )
        assertFalse(
            "CarSessionCoordinator 不得在日志中打印原始 sessionAuthToken/authToken",
            tokenLogPattern.containsMatchIn(coordinatorCode),
        )
    }

    private fun deComment(text: String): String {
        val noBlocks = text.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return noBlocks.lineSequence().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0) line.substring(0, idx) else line
        }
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
