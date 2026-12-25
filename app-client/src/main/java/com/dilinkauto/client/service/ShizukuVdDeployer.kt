package com.dilinkauto.client.service

import com.dilinkauto.client.FileLog
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VdDeployExecutor
import com.dilinkauto.protocol.VdDeployOutcome
import com.dilinkauto.protocol.VdProbeResult
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.protocol.VideoConfig
import com.dilinkauto.protocol.vdRunDeploySequence
import java.io.File

/**
 * 通过 Shizuku 特权通道暂存、校验并部署 VD server。
 *
 * 强制将 `vd-server.jar` 暂存在 shell 私有目录（[VdDeploy.JAR_DIR_PATH]，0700/0600），
 * 在启动 `app_process` 前核验 SHA-256 摘要，任意路径越界、暂存失败或摘要不匹配均 fail-closed。
 */
object ShizukuVdDeployer {

    private const val TAG = "ShizukuVdDeployer"

    /**
     * 使用 Shizuku 权限部署并启动 VD server 进程。
     *
     * @param expectedSha256 期望的 `vd-server.jar` 小写十六进制 SHA-256 摘要；缺失或格式非法直接 fail-closed 返回 null。
     * @param localJarFile 应用私有目录下的可信 `vd-server.jar` 文件；非空时经 Shizuku stdin 原子暂存到 [jarPath]。
     * @return 部署结果 [VdDeployOutcome]，Shizuku 不可用或路径/暂存/SHA-256 校验失败时返回 null。
     */
    suspend fun deploy(
        carWidth: Int,
        carHeight: Int,
        vdWidth: Int,
        vdHeight: Int,
        dpi: Int = VideoConfig.DEFAULT_FALLBACK_DPI,
        targetFps: Int,
        targetBitrate: Int,
        carHost: String = VdDeployArgs.CAR_HOST_ANY,
        allowedPackages: Collection<String> = emptyList(),
        /** issue #202 A：DPI 来源令牌，透传到引擎启动行（`-` = 不上报）。 */
        dpiSource: String = "-",
        /** 每会话认证密钥（通过环境变量传入 vd-server；缺失或非法时 fail-closed 拒绝部署）。 */
        authToken: String = "",
        /** 每次会话 256-bit 生命周期通道鉴权令牌（64 字符十六进制），经环境变量注入引擎进程。 */
        lifecycleTokenHex: String? = null,
        jarPath: String = VdDeploy.JAR_PATH,
        logPath: String = VdDeploy.LOG_PATH,
        expectedSha256: String,
        localJarFile: File? = null,
        executorOverride: VdDeployExecutor? = null,
        jarStagerOverride: (suspend (String, String) -> Boolean)? = null,
        jarVerifierOverride: (suspend (String, String) -> Boolean)? = null,
    ): VdDeployOutcome? {
        if (!VdSessionAuth.isValidAuthToken(authToken)) {
            FileLog.e(TAG, "Missing or invalid session auth token — refusing to start VD server (fail-closed)")
            return null
        }
        if (!ShizukuManager.isAvailable && executorOverride == null) {
            FileLog.w(TAG, "Shizuku not available — cannot start VD server")
            return null
        }

        val safeJarPath = try {
            VdDeploy.requireValidJarPath(jarPath)
        } catch (e: IllegalArgumentException) {
            FileLog.e(TAG, "Rejected untrusted VD server jar path: ${e.message}")
            return null
        }

        val normalizedSha256 = try {
            VdDeploy.normalizeSha256(expectedSha256)
        } catch (e: IllegalArgumentException) {
            FileLog.e(TAG, "Rejected invalid VD server jar SHA-256: ${e.message}")
            return null
        }

        // 将可信 JAR 原子暂存到 shell 私有目录（0700/0600），或核验目标文件 SHA-256
        val stagedOk = when {
            jarStagerOverride != null -> jarStagerOverride(safeJarPath, normalizedSha256)
            localJarFile != null -> ShizukuManager.stageJarFile(localJarFile, normalizedSha256, safeJarPath)
            else -> true
        }
        if (!stagedOk) {
            FileLog.e(TAG, "Failed to stage VD server jar to $safeJarPath — aborting deploy (fail-closed)")
            return null
        }

        val verifiedOk = when {
            jarVerifierOverride != null -> jarVerifierOverride(safeJarPath, normalizedSha256)
            executorOverride != null -> true // 单测仅注入 executorOverride 时由 launchCommand 内的 shell 守卫覆盖
            localJarFile != null -> true     // stageJarFile 已在特权 shell 内完成 sha256sum + 原子 mv
            else -> ShizukuManager.verifyJarSha256(normalizedSha256, safeJarPath)
        }
        if (!verifiedOk) {
            FileLog.e(TAG, "VD server jar SHA-256 verification failed at $safeJarPath — aborting deploy (fail-closed)")
            return null
        }

        val plan = VdDeploy.buildDeployPlan(
            jarPath = safeJarPath,
            logPath = logPath,
            vdWidth = vdWidth,
            vdHeight = vdHeight,
            dpi = dpi,
            encodeWidth = carWidth,
            encodeHeight = carHeight,
            phoneHost = "127.0.0.1",
            fps = targetFps,
            bitrate = targetBitrate,
            background = true,
            carHost = carHost,
            allowedPackages = allowedPackages,
            dpiSource = dpiSource,
            expectedSha256 = normalizedSha256,
            authToken = authToken,
            lifecycleTokenHex = lifecycleTokenHex,
        )

        val executor = executorOverride ?: object : VdDeployExecutor {
            override suspend fun shellSync(command: String) {
                ShizukuManager.execAndWait(command)
            }

            override suspend fun launch(command: String): Boolean {
                return ShizukuManager.execBackground(command)
            }

            override suspend fun probe(): VdProbeResult = ShizukuManager.probeVdServer()
        }

        return vdRunDeploySequence(plan, executor)
    }
}
