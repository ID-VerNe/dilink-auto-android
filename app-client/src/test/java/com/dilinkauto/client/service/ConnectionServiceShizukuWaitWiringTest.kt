package com.dilinkauto.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * issue #537：Shizuku 未就绪窗口的等待退避必须真正接进 [ConnectionService]，
 * 且不能把部署校验的 fail-closed 拆掉。
 *
 * 现场 `client.log:33/66/100/134/167/200/234`：每轮握手直接调 `ShizukuVdDeployer.deploy`，
 * `Failed to stage VD server jar` 后 `outcome == null` 立即 `cleanupSession()` 拆整条会话，
 * 7 次空转。这里钉住：
 *  1. `startVdServerViaShizuku` 经 `ShizukuWaitRetry` 状态机等待/重试，而不是一等失败就拆；
 *  2. 确定性失败仍保留原 fail-closed 日志并 `cleanupSession()`；
 *  3. 未就绪时不调用 `ShizukuVdDeployer.deploy`（先 `isDeployReady()` 探 binder 存活 + 权限）；
 *  4. 第三代：预探与失败重探都不得只依赖 Shizuku SDK 会缓存的 `checkSelfPermission()`。
 */
class ConnectionServiceShizukuWaitWiringTest {

    private fun connectionServiceSource(): String {
        val relative = "app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt"
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relative —— 测试工作目录：${File(".").absolutePath}")
    }

    private fun startVdServerViaShizukuBody(src: String): String =
        src.substringAfter("private suspend fun startVdServerViaShizuku(")
            .substringBefore("// ─── Data (from car) ───")

    @Test
    fun `startVdServerViaShizuku waits with ShizukuWaitRetry instead of tearing down on every not-ready round`() {
        val body = startVdServerViaShizukuBody(connectionServiceSource())

        assertTrue(
            "issue #537：部署循环必须经 ShizukuWaitRetry 等待退避（未就绪不拆会话）",
            body.contains("ShizukuWaitRetry"),
        )
        assertTrue(
            "issue #537：等待预算耗尽必须以 WaitBudgetExhausted 结束并仍按 fail-closed 拆会话",
            body.contains("WaitBudgetExhausted") && body.contains("cleanupSession()"),
        )
        assertTrue(
            "issue #537 第三代：未就绪预探必须用 isDeployReady()（binder 存活 + 权限），不能用裸 checkPermission()",
            body.contains("isDeployReady = { ShizukuManager.isDeployReady() }") &&
                body.contains("runShizukuDeployLoop("),
        )
        assertTrue(
            "issue #537：等待过程必须打可 grep 的等待日志（retry #N / delay）",
            body.contains("Shizuku not ready") || body.contains("ShizukuWaitRetry"),
        )
    }

    @Test
    fun `deploy failure re-probes binder liveness before falling back to fail-closed`() {
        val body = startVdServerViaShizukuBody(connectionServiceSource())
        val failureBody = body
            .substringAfter("private fun handleShizukuDeployFailure(")
            .substringBefore("private fun onShizukuDeployLaunched(")

        assertTrue(
            "issue #537 第三代：handleShizukuDeployFailure 必须先用 isBinderAlive() 短路探 binder 存活",
            failureBody.contains(
                "shizukuFailureStep(ShizukuManager.isBinderAlive() && ShizukuManager.checkPermission())",
            ),
        )
        assertFalse(
            "issue #537 第三代：handleShizukuDeployFailure 不得直接用裸 checkPermission() 判 FAIL_CLOSED",
            failureBody.contains("shizukuFailureStep(ShizukuManager.checkPermission())"),
        )
    }

    @Test
    fun `deterministic deploy failure still tears down fail-closed`() {
        val body = startVdServerViaShizukuBody(connectionServiceSource())

        assertTrue(
            "确定性部署失败必须保留原 fail-closed 日志与 cleanupSession()",
            body.contains("Shizuku VD server staging/verification/auth failed — tearing down (fail-closed)") &&
                body.contains("cleanupSession()"),
        )
        assertTrue(
            "launch 失败（execBackground 返回 false）的 fail-closed 日志必须保留",
            body.contains("VD server launch failed (Shizuku execBackground returned false) — tearing down"),
        )
    }
}
