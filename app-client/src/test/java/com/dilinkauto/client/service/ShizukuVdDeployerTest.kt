package com.dilinkauto.client.service

import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployExecutor
import com.dilinkauto.protocol.VdLifecycle
import com.dilinkauto.protocol.VdProbeResult
import com.dilinkauto.protocol.VdSessionAuth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShizukuVdDeployerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val validSha256 = "0123456789abcdef".repeat(4)

    private fun fakeExecutor(calls: MutableList<String>) = object : VdDeployExecutor {
        override suspend fun shellSync(command: String) {
            calls.add("shellSync:$command")
        }

        override suspend fun launch(command: String): Boolean {
            calls.add("launch:$command")
            return true
        }

        override suspend fun probe(): VdProbeResult {
            calls.add("probe")
            return VdProbeResult.GONE
        }
    }

    @Test
    fun `deploy stages into shell-private path, verifies sha256, and succeeds`() = runBlocking {
        val calls = mutableListOf<String>()
        var stagedPath: String? = null
        var stagedSha: String? = null
        val testDir = tmp.newFolder("shizuku_vd")
        val logPath = "${testDir.absolutePath}/vd-server.log"
        val authToken = VdSessionAuth.newAuthToken()

        var verifyCalls = 0
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            carHost = "192.168.1.100",
            allowedPackages = listOf("com.example.app"),
            authToken = authToken,
            jarPath = VdDeploy.JAR_PATH,
            logPath = logPath,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
            jarStagerOverride = { path, sha ->
                stagedPath = path
                stagedSha = sha
                true
            },
            jarVerifierOverride = { _, _ -> verifyCalls++ > 0 },
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.launched)
        assertTrue(stagedPath == VdDeploy.JAR_PATH)
        assertTrue(stagedSha == validSha256)
        val launchCmd = calls.firstOrNull { it.startsWith("launch:") }
        assertNotNull(launchCmd)
        assertTrue("启动命令必须包含 shell 内 SHA-256 守卫: $launchCmd", launchCmd!!.contains("sha256sum '${VdDeploy.JAR_PATH}'"))
        assertTrue("启动命令必须校验期望摘要: $launchCmd", launchCmd.contains("'$validSha256'"))
        assertTrue("启动命令必须注入会话认证密钥: $launchCmd", launchCmd.contains("${VdSessionAuth.ENV_AUTH_TOKEN}='$authToken'"))
    }

    @Test
    fun `deploy rejects sdcard jar path and fails closed without launching`() = runBlocking {
        val calls = mutableListOf<String>()
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            jarPath = "/sdcard/DiLinkAuto/vd-server.jar",
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
            jarStagerOverride = { _, _ -> true },
            jarVerifierOverride = { _, _ -> true },
        )

        assertNull("必须拒绝 /sdcard/ 路径", outcome)
        assertTrue("拒绝路径时不得执行任何 shell 或 launch 命令", calls.isEmpty())
    }

    @Test
    fun `deploy fails closed when staging or sha256 verification fails`() = runBlocking {
        val calls1 = mutableListOf<String>()
        val stageFailed = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls1),
            jarStagerOverride = { _, _ -> false },
            jarVerifierOverride = { _, _ -> false },
        )
        assertNull("暂存失败必须 fail-closed 返回 null", stageFailed)
        assertTrue(calls1.isEmpty())

        val calls2 = mutableListOf<String>()
        val verifyFailed = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls2),
            jarStagerOverride = { _, _ -> true },
            jarVerifierOverride = { _, _ -> false },
        )
        assertNull("SHA-256 校验失败必须 fail-closed 返回 null", verifyFailed)
        assertFalse("校验失败不得调用 launch", calls2.any { it.startsWith("launch:") })
    }

    @Test
    fun `deploy fails closed when authToken is missing or invalid`() = runBlocking {
        val calls = mutableListOf<String>()
        val missing = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = "",
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
        )
        assertNull("缺失认证密钥必须 fail-closed 返回 null", missing)
        val invalid = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = "short",
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
        )
        assertNull("非法认证密钥必须 fail-closed 返回 null", invalid)
        assertTrue("认证失败时不得执行任何 shell 或 launch 命令", calls.isEmpty())
    }

    @Test
    fun `deploy injects DILINK_LIFECYCLE_TOKEN env var when lifecycleTokenHex is provided`() = runBlocking {
        val calls = mutableListOf<String>()
        val tokenHex = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken())
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            lifecycleTokenHex = tokenHex,
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
            jarStagerOverride = { _, _ -> true },
            jarVerifierOverride = { _, _ -> true },
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.launched)
        val launchCmd = calls.firstOrNull { it.startsWith("launch:") }
        assertNotNull(launchCmd)
        assertTrue(
            "启动命令应通过环境变量注入 DILINK_LIFECYCLE_TOKEN: $launchCmd",
            launchCmd!!.contains("${VdLifecycle.ENV_LIFECYCLE_TOKEN}='$tokenHex'"),
        )
    }

    @Test
    fun `deploy skips staging when remote jar already matches sha256 and preserves launch guard`() = runBlocking {
        val calls = mutableListOf<String>()
        var stagerInvoked = false
        var verifierInvoked = 0
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
            jarStagerOverride = { _, _ ->
                stagerInvoked = true
                true
            },
            jarVerifierOverride = { _, _ ->
                verifierInvoked++
                true
            },
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.launched)
        assertFalse("远端 JAR 摘要已匹配时不得调用 jarStagerOverride", stagerInvoked)
        assertTrue("应先调用一次远端摘要校验", verifierInvoked == 1)
        val launchCmd = calls.firstOrNull { it.startsWith("launch:") }
        assertNotNull(launchCmd)
        assertTrue("跳过暂存后启动命令仍必须保留 sha256sum 守卫: $launchCmd", launchCmd!!.contains("sha256sum '${VdDeploy.JAR_PATH}'"))
    }

    @Test
    fun `deploy falls back to staging when pre-verify returns false and fails closed if staging fails`() = runBlocking {
        val calls = mutableListOf<String>()
        var stagerInvoked = false
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            authToken = VdSessionAuth.newAuthToken(),
            jarPath = VdDeploy.JAR_PATH,
            expectedSha256 = validSha256,
            executorOverride = fakeExecutor(calls),
            jarStagerOverride = { _, _ ->
                stagerInvoked = true
                false
            },
            jarVerifierOverride = { _, _ -> false },
        )

        assertTrue("远端校验未通过时必须回退调用暂存器", stagerInvoked)
        assertNull("回退暂存失败必须 fail-closed 返回 null", outcome)
        assertTrue("暂存失败不得执行任何 launch 命令", calls.isEmpty())
    }
}
