package com.dilinkauto.vdserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级安全护栏测试：校验 `PipelineServer` 与 `CarCommandRouter` 的认证、fail-closed、
 * 白名单与卸载中继约束，防止后续重构把密钥打进日志、绕过认证或恢复 shell 静默 `pm uninstall`。
 */
class PipelineServerAuthTest {

    private val pipelineSrc: String by lazy {
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt")
    }
    private val routerSrc: String by lazy {
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/CarCommandRouter.kt")
    }
    private val pipelineCode: String by lazy { deComment(pipelineSrc) }
    private val routerCode: String by lazy { deComment(routerSrc) }

    @Test
    fun `PipelineServer reads auth token from environment variable and fails closed when missing`() {
        assertTrue(
            "main() 必须从 VdSessionAuth.ENV_AUTH_TOKEN 读取每会话密钥",
            pipelineCode.contains("System.getenv(VdSessionAuth.ENV_AUTH_TOKEN)"),
        )
        assertTrue(
            "bindAndAccept() 必须在未配置合法密钥时 fail-closed 拒绝启动监听",
            pipelineCode.contains("if (!VdSessionAuth.isValidAuthToken(authToken))"),
        )
        assertTrue(
            "acceptCarChannel() 必须把 authToken 传给 PortAcceptor.acceptCarChannel",
            pipelineCode.contains("expectedAuthToken = authToken"),
        )
    }

    @Test
    fun `PipelineServer never logs raw authToken`() {
        val badLogPatterns = listOf(
            Regex("""log\([^)]*\$\{?authToken\b"""),
            Regex("""err\([^)]*\$\{?authToken\b"""),
            Regex("""PipeLog\.[a-zA-Z]+\([^)]*\$\{?authToken\b"""),
            Regex("""println\([^)]*\$\{?authToken\b"""),
        )
        for (pattern in badLogPatterns) {
            assertFalse(
                "不得在任何日志调用中输出原始 authToken（命中 $pattern）",
                pattern.containsMatchIn(pipelineCode),
            )
        }
    }

    @Test
    fun `vd-server never executes pm uninstall directly and relays via lifecycle`() {
        assertFalse(
            "CarCommandRouter 绝不能直接执行 pm uninstall",
            routerCode.contains("pm uninstall"),
        )
        assertFalse(
            "PipelineServer 绝不能直接执行 pm uninstall",
            pipelineCode.contains("pm uninstall"),
        )
        assertTrue(
            "PipelineServer 必须通过 VdLifecycle.MSG_APP_UNINSTALL_REQUEST 将卸载请求转发给手机端",
            pipelineCode.contains("VdLifecycle.MSG_APP_UNINSTALL_REQUEST"),
        )
        assertTrue(
            "PipelineServer 必须用 VdLifecycle.encodeAppUninstallRequest 编码包名",
            pipelineCode.contains("VdLifecycle.encodeAppUninstallRequest("),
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
