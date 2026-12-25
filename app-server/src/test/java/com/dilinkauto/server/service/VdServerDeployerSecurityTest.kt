package com.dilinkauto.server.service

import com.dilinkauto.protocol.VdDeploy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 车机端 [VdServerDeployer] 安全边界单测：
 * 验证仅接受 shell 私有目录 `/data/local/tmp/dilink-auto/` 下的 JAR 路径，
 * 拒绝 `/sdcard/` 共享存储路径，并强制校验 64 位十六进制 SHA-256 摘要（fail-closed）。
 */
class VdServerDeployerSecurityTest {

    private val validSha = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"

    @Test
    fun `resolveDeployTarget accepts shell-private jar path and valid sha256`() {
        val target = VdServerDeployer.resolveDeployTarget("", validSha.uppercase())
        assertEquals(VdDeploy.JAR_PATH, target.jarPath)
        assertEquals(validSha, target.sha256)

        val custom = VdServerDeployer.resolveDeployTarget(
            "${VdDeploy.JAR_DIR_PATH}/vd-server-2.jar",
            validSha,
        )
        assertEquals("${VdDeploy.JAR_DIR_PATH}/vd-server-2.jar", custom.jarPath)
        assertEquals(validSha, custom.sha256)
    }

    @Test
    fun `resolveDeployTarget rejects sdcard and non-private paths`() {
        val badPaths = listOf(
            "/sdcard/DiLinkAuto/vd-server.jar",
            "/sdcard/vd-server.jar",
            "/data/local/tmp/evil.jar",
            "${VdDeploy.JAR_DIR_PATH}/../evil.jar",
        )
        for (path in badPaths) {
            var threw = false
            try {
                VdServerDeployer.resolveDeployTarget(path, validSha)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("车机部署器必须拒绝非 shell 私有路径: $path", threw)
        }
    }

    @Test
    fun `resolveDeployTarget rejects missing or malformed sha256`() {
        val badDigests = listOf("", "   ", "deadbeef", "g".repeat(64))
        for (digest in badDigests) {
            var threw = false
            try {
                VdServerDeployer.resolveDeployTarget(VdDeploy.JAR_PATH, digest)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("车机部署器必须拒绝非法 SHA-256: '$digest'", threw)
        }
    }
}
