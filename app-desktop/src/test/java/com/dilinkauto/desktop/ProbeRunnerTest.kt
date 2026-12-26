package com.dilinkauto.desktop

import com.dilinkauto.desktop.deploy.AdbDeployer
import com.dilinkauto.desktop.deploy.AdbRunner
import com.dilinkauto.desktop.log.DesktopLog
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdSessionAuth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [ProbeRunner.deployVdServer] 单元测试：覆盖 `DILINK_DEV_MODE` 闸门、
 * audit D-01 握手字段白名单校验与探针侧部署失败异常文案。
 */
class ProbeRunnerTest {

    private class FakeAdbRunner(
        private val connectResult: Boolean = true,
    ) : AdbRunner {
        val calls = CopyOnWriteArrayList<List<String>>()

        override fun run(
            args: List<String>,
            waitForExit: Boolean,
            timeoutMs: Long,
            onOutput: (String) -> Unit,
        ): Boolean {
            calls += args
            val command = args.getOrNull(3)
            return when {
                args.firstOrNull() == "connect" -> connectResult
                command == VdDeploy.PROBE_EXIT_CODE_COMMAND -> false
                else -> true
            }
        }

        override fun killAll() = Unit
    }

    private val validSha = "0123456789abcdef".repeat(4)
    private val testAuthToken = VdSessionAuth.newAuthToken()

    private fun config() = DesktopConfig(
        phoneHost = "203.0.113.20",
        viewportWidth = 1280,
        viewportHeight = 720,
    )

    private fun handshakeResponse(
        adbPort: Int = Ports.ADB_PORT,
        vdServerJarPath: String = VdDeploy.JAR_PATH,
        vdServerJarSha256: String = validSha,
    ) = HandshakeResponse(
        accepted = true,
        deviceName = "ProbePhone",
        displayWidth = 1080,
        displayHeight = 2400,
        adbPort = adbPort,
        vdServerJarPath = vdServerJarPath,
        vdServerJarSha256 = vdServerJarSha256,
        sessionAuthToken = testAuthToken,
    )

    private fun newProbeRunner(
        adbRunner: FakeAdbRunner,
        devMode: Boolean,
        logLines: MutableList<String>,
    ): ProbeRunner {
        var nowMs = 0L
        val deployer = AdbDeployer(
            runner = adbRunner,
            now = { nowMs },
            sleep = { nowMs += it },
        )
        val log = DesktopLog(
            file = null,
            fileEnabled = false,
            echoToConsole = true,
            console = { logLines += it },
        )
        return ProbeRunner(
            config = config(),
            log = log,
            deployer = deployer,
            devModeEnabled = { devMode },
        )
    }

    @Test
    fun `未启用 DILINK_DEV_MODE 时记录告警并抛出明确 IOException 且不执行 adb 命令`() = runBlocking {
        val adbRunner = FakeAdbRunner()
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = false, logLines = logs)

        try {
            probe.deployVdServer(handshakeResponse(), localHost = "192.168.1.10")
            fail("未启用 DILINK_DEV_MODE 时应抛出 IOException")
        } catch (e: IOException) {
            assertEquals("未设 DILINK_DEV_MODE=1，无法部署 VD server", e.message)
        }
        assertTrue(
            "应记录缺少 DILINK_DEV_MODE=1 的告警日志: $logs",
            logs.any { it.contains("DILINK_DEV_MODE=1") },
        )
        assertTrue("未开 dev mode 不得执行 adb 命令", adbRunner.calls.isEmpty())
    }

    @Test
    fun `启用 dev mode 时拒绝非法 adbPort 并透传 D-01 异常`() = runBlocking {
        val adbRunner = FakeAdbRunner()
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = true, logLines = logs)

        try {
            probe.deployVdServer(handshakeResponse(adbPort = 4444), localHost = "192.168.1.10")
            fail("非法 adbPort 应抛出 IOException")
        } catch (e: IOException) {
            assertTrue("异常应指出 adb 端口非法: ${e.message}", e.message.orEmpty().contains("adb 端口非法"))
        }
        assertTrue("非法端口时不得执行 adb 命令", adbRunner.calls.isEmpty())
    }

    @Test
    fun `启用 dev mode 时拒绝敌意 vdServerJarPath 并透传 D-01 异常`() = runBlocking {
        val adbRunner = FakeAdbRunner()
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = true, logLines = logs)

        try {
            probe.deployVdServer(
                handshakeResponse(vdServerJarPath = "/data/local/tmp/evil.jar"),
                localHost = "192.168.1.10",
            )
            fail("敌意 jar 路径应抛出 IOException")
        } catch (e: IOException) {
            assertTrue("异常应指出路径不在白名单: ${e.message}", e.message.orEmpty().contains("白名单"))
        }
        assertTrue("敌意路径时不得执行 adb 命令", adbRunner.calls.isEmpty())
    }

    @Test
    fun `启用 dev mode 时拒绝非法 vdServerJarSha256 并透传 D-01 异常`() = runBlocking {
        val adbRunner = FakeAdbRunner()
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = true, logLines = logs)

        try {
            probe.deployVdServer(handshakeResponse(vdServerJarSha256 = ""), localHost = "192.168.1.10")
            fail("缺失 SHA-256 应抛出 IOException")
        } catch (e: IOException) {
            assertTrue("异常应指出 SHA-256 缺失或非法: ${e.message}", e.message.orEmpty().contains("SHA-256"))
        }
        assertTrue("非法摘要时不得执行 adb 命令", adbRunner.calls.isEmpty())
    }

    @Test
    fun `部署失败时抛出探针专用 IOException 文案`() = runBlocking {
        val adbRunner = FakeAdbRunner(connectResult = false)
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = true, logLines = logs)

        try {
            probe.deployVdServer(handshakeResponse(), localHost = "192.168.1.10")
            fail("部署失败应抛出 IOException")
        } catch (e: IOException) {
            assertEquals("ADB 部署 VD server 失败 —— 详见上面的 adb 日志", e.message)
        }
    }

    @Test
    fun `启用 dev mode 且握手合法时顺利完成部署`() = runBlocking {
        val adbRunner = FakeAdbRunner(connectResult = true)
        val logs = mutableListOf<String>()
        val probe = newProbeRunner(adbRunner, devMode = true, logLines = logs)

        probe.deployVdServer(handshakeResponse(), localHost = "192.168.1.10")

        assertTrue("应执行 adb 部署命令", adbRunner.calls.isNotEmpty())
        assertTrue("日志应包含 adb 部署记录: $logs", logs.any { it.contains("[adb]") })
    }
}
