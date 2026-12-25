package com.dilinkauto.client.service

import com.dilinkauto.protocol.VdDeployExecutor
import com.dilinkauto.protocol.VdProbeResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuVdDeployerTest {

    @Test
    fun `deploy runs sequence with custom executor and succeeds`() = runBlocking {
        val calls = mutableListOf<String>()
        val fakeExecutor = object : VdDeployExecutor {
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

        // Device-side POSIX paths: VdDeploy.commandLine rejects ':' so a Windows
        // TemporaryFolder path would fail this local test on Windows hosts.
        val dirPath = "/data/local/tmp/dilink/shizuku_vd"
        val jarPath = "$dirPath/vd-server.jar"
        val logPath = "$dirPath/vd-server.log"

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
            jarPath = jarPath,
            logPath = logPath,
            dirPath = dirPath,
            executorOverride = fakeExecutor
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.launched)
        assertTrue(calls.any { it.startsWith("launch:") })
    }

    @Test
    fun `deploy injects DILINK_LIFECYCLE_TOKEN env var when lifecycleTokenHex is provided`() = runBlocking {
        var launchCmd: String? = null
        val fakeExecutor = object : VdDeployExecutor {
            override suspend fun shellSync(command: String) {}
            override suspend fun launch(command: String): Boolean {
                launchCmd = command
                return true
            }
            override suspend fun probe(): VdProbeResult = VdProbeResult.GONE
        }

        val dirPath = "/data/local/tmp/dilink/shizuku_vd_token"
        val tokenHex = com.dilinkauto.protocol.VdLifecycle.encodeAuthTokenHex(
            com.dilinkauto.protocol.VdLifecycle.generateAuthToken()
        )
        val outcome = ShizukuVdDeployer.deploy(
            carWidth = 1920,
            carHeight = 1080,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            targetFps = 30,
            targetBitrate = 4000000,
            lifecycleTokenHex = tokenHex,
            jarPath = "$dirPath/vd-server.jar",
            logPath = "$dirPath/vd-server.log",
            dirPath = dirPath,
            executorOverride = fakeExecutor
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.launched)
        assertNotNull(launchCmd)
        assertTrue(
            "启动命令应通过环境变量注入 DILINK_LIFECYCLE_TOKEN",
            launchCmd!!.contains("${com.dilinkauto.protocol.VdLifecycle.ENV_LIFECYCLE_TOKEN}='$tokenHex' setsid app_process ")
        )
    }
}
