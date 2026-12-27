package com.dilinkauto.server.service

import android.content.res.Resources
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VdDeployExecutor
import com.dilinkauto.protocol.VdProbeResult
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.protocol.vdRunDeploySequence
import com.dilinkauto.server.R
import com.dilinkauto.server.adb.RemoteAdbController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Owns deployment of the vd-server ([com.dilinkauto.vdserver.PipelineServer])
 * onto the phone from the car, via whichever ADB transport is currently
 * available (USB or TCP), plus the retry/fallback policy around it.
 *
 * Extracted from [CarConnectionService] so the connection state machine does
 * not own deploy logic, the retry counter, or the kill/launch command
 * assembly. Decoupled from CarConnectionService (SRP/DRY audit R3-SRP-03)
 * via explicit narrow collaborators instead of wide host coupling.
 *
 * The kill → wait-for-exit → launch orchestration itself lives in
 * [vdRunDeploySequence] (protocol-core), shared with the phone's Shizuku path
 * and the desktop adb.exe path. This class only supplies:
 *  - the two entry points ([deploy] / [deployDirect]) and their retry policy;
 *  - a [VdDeployExecutor] implementation per transport;
 *  - the plan assembly (viewport + DPI) and status-message sequencing.
 */
@Suppress("LongParameterList")
internal class VdServerDeployer(
    private val resources: Resources,
    private val scope: CoroutineScope,
    private val carPrefs: CarPrefs,
    private val adbTrackerProvider: () -> CarAdbTracker,
    private val sessionCoordinatorProvider: () -> CarSessionCoordinator,
    private val setStatusMessage: (Int, Array<out Any>) -> Unit,
    private val setFailureFeedback: (Int, ConnectionFailureKind, Array<out Any>) -> Unit = { resId, _, args ->
        setStatusMessage(resId, args)
    },
    private val logSink: (String, String) -> Unit,
) {
    private var deployRetries = 0

    private val adbTracker: CarAdbTracker get() = adbTrackerProvider()
    private val sessionCoordinator: CarSessionCoordinator get() = sessionCoordinatorProvider()

    private fun log(msg: String, level: String = "I") = logSink(msg, level)
    private fun setStatus(resId: Int, vararg args: Any) = setStatusMessage(resId, args)

    /** 校验 / 内嵌暂存 / 再校验的单点编排（issue #470）；内嵌 JAR 默认从 APK assets 读取。 */
    private val jarStaging = VdJarStaging(
        embeddedJarProvider = {
            try {
                resources.assets.open(VdDeploy.JAR_NAME).use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
        },
        executeAdb = { cmd -> adbTracker.executeAdb(cmd, noWait = false) },
        executeAdbWithInput = { cmd, data -> adbTracker.executeAdbWithInput(cmd, data) },
        logSink = { msg, level -> log(msg, level) },
    )

    /**
     * Deploy via whichever ADB transport is currently reported as ready.
     * Retries twice on transient "no ADB" then falls back to TCP-ADB using
     * the phone-host IP if known.
     */
    fun deploy() {
        if (sessionCoordinator.vdServerStarted) return
        if (!adbTracker.isAdbAvailable()) {
            log("deployVdServer: no ADB connection (retry=$deployRetries)")
            if (deployRetries < 2) {
                deployRetries++
                scope.launch(Dispatchers.IO) {
                    delay(500)
                    deploy()
                }
                return
            }
            adbTracker.noAdbCount++
            // Auto-fallback: try TCP ADB if we have the phone IP
            val phoneHost = sessionCoordinator.phoneHost
            if (phoneHost != null && !carPrefs.devMode) {
                log("Auto-fallback: trying TCP ADB to $phoneHost:${Ports.ADB_PORT}")
                setStatus(R.string.status_connecting_tcp_adb, phoneHost)
                scope.launch(Dispatchers.IO) {
                    adbTracker.connectTcpAdb(phoneHost)
                    if (adbTracker.adbController?.isConnected == true) {
                        log("Auto-fallback TCP ADB connected — deploying VD server")
                        deploy()
                    } else {
                        setFailureFeedback(R.string.status_no_adb, ConnectionFailureKind.CONNECTION, emptyArray())
                        log("Auto-fallback TCP ADB failed — connect phone to car USB", "W")
                    }
                }
            } else if (phoneHost == null) {
                setFailureFeedback(
                    R.string.status_no_phone_ip,
                    if (carPrefs.devMode) ConnectionFailureKind.WIRELESS else ConnectionFailureKind.CONNECTION,
                    emptyArray(),
                )
            } else if (carPrefs.devMode) {
                // 无线连接模式下绝不误报 USB 口提示，改为展示无线调试排查引导。
                setFailureFeedback(R.string.status_no_wireless_adb, ConnectionFailureKind.WIRELESS, emptyArray())
                log("Wireless mode: wireless debugging unavailable for $phoneHost", "W")
            } else {
                setFailureFeedback(R.string.status_no_adb, ConnectionFailureKind.CONNECTION, emptyArray())
            }
            return
        }
        sessionCoordinator.vdServerStarted = true // Set early to prevent duplicate deploys
        scope.launch(Dispatchers.IO) {
            runSequence(
                adbExecutor(),
                sessionCoordinator.vdServerJarPath,
                sessionCoordinator.vdServerJarSha256,
            )
        }
    }

    /**
     * Deploy using a known-good [controller] (the dev-mode TCP-ADB path, which
     * already has a fresh controller in hand). Bypasses the availability probe
     * because the controller is connected by construction.
     */
    suspend fun deployDirect(controller: RemoteAdbController) {
        if (sessionCoordinator.vdServerStarted) return
        sessionCoordinator.vdServerStarted = true // Set early to prevent duplicate deploys
        runSequence(
            controllerExecutor(controller),
            VdDeploy.JAR_PATH,
            sessionCoordinator.vdServerJarSha256,
        )
    }

    /**
     * Shared body of both entry points: validate shell-private JAR path & SHA-256,
     * verify SHA-256 inside the privileged ADB shell, run the standardized
     * kill → wait → force-kill-if-needed → launch sequence, and drive the
     * status messages. Failure re-opens [sessionCoordinator.vdServerStarted]
     * so a later state-machine pass may retry.
     */
    @Suppress("ReturnCount")
    internal suspend fun runSequence(
        executor: VdDeployExecutor,
        jarPath: String,
        expectedSha256: String,
    ) {
        val target = try {
            resolveDeployTarget(jarPath, expectedSha256)
        } catch (e: IllegalArgumentException) {
            log("VD server deploy aborted (fail-closed): ${e.message}", "E")
            setFailureFeedback(R.string.status_vd_failed, ConnectionFailureKind.PROJECTION, emptyArray())
            sessionCoordinator.vdServerStarted = false
            return
        }

        // 在特权 ADB shell 内同步核验 JAR 存在且 SHA-256 匹配（fail-closed）；缺失/不符时由车机
        // 内嵌 JAR 经 ADB stdin 原子暂存后再校验（issue #470，无 Shizuku 的正常部署路径）。
        // 启动命令行内部也会在 exec app_process 前再次校验以消除 TOCTOU。
        if (!jarStaging.ensureVerified(target.jarPath, target.sha256)) {
            log(
                "VD server JAR SHA-256 verification failed at ${target.jarPath} — aborting deploy (fail-closed)",
                "E",
            )
            setFailureFeedback(R.string.status_vd_failed, ConnectionFailureKind.PROJECTION, emptyArray())
            sessionCoordinator.vdServerStarted = false
            return
        }

        val plan = try {
            buildPlan(target.jarPath, target.sha256)
        } catch (e: IllegalStateException) {
            log("VD server deploy aborted (fail-closed): ${e.message}", "E")
            setFailureFeedback(R.string.status_vd_failed, ConnectionFailureKind.PROJECTION, emptyArray())
            sessionCoordinator.vdServerStarted = false
            return
        }
        setStatus(R.string.status_preparing_vd)
        val outcome = vdRunDeploySequence(plan, executor)
        setStatus(R.string.status_starting_vd)
        if (!outcome.launched) {
            log("VD server failed to start", "E")
            setFailureFeedback(R.string.status_vd_failed, ConnectionFailureKind.PROJECTION, emptyArray())
            sessionCoordinator.vdServerStarted = false // Allow retry
            // The launch command failed at the transport layer (half-open TCP ADB
            // socket after a phone-side WiFi flap — see RemoteAdbController's class
            // doc). Drop the controller so the next state pass rebuilds it instead
            // of reusing the dead socket (S05 live evidence, 2026-10-17).
            adbTracker.resetAdbController()
            return
        }
        setStatus(R.string.status_waiting_video)
        log("VD server started, waiting for video")
    }

    /** Viewport + DPI resolution, shared by both entry points. */
    internal fun buildPlan(jarPath: String, expectedSha256: String): VdDeploy.DeployPlan {
        val authToken = sessionCoordinator.sessionAuthToken
        check(VdSessionAuth.isValidAuthToken(authToken)) {
            "Session auth token is missing or invalid — refusing to deploy vd-server (fail-closed)"
        }
        val displayMetrics = resources.displayMetrics
        val vp = CarViewport.size(
            displayMetrics.widthPixels,
            displayMetrics.heightPixels,
            displayMetrics.density,
        )
        val vdW = vp.first
        val vdH = vp.second
        // issue #20：握手 DPI 是手机按**手机**视口算出来的，这里实际用**车机视口**建 VD，
        // 必须按最终 VD 尺寸夹紧（maxSafeDpi），否则竖屏应用逻辑宽不足 360dp。
        val resolvedDpi = deployDpi(
            handshakeVdDpi = sessionCoordinator.handshakeVdDpi,
            vdWidth = vdW,
            vdHeight = vdH,
            carReportedDpi = displayMetrics.densityDpi,
        )
        val phoneDpi = resolvedDpi.dpi
        val dpiSource = resolvedDpi.source
        // issue #21：车机持握手响应带来的「允许上车」包名集合；APP_LIST 要等引擎
        // 启动之后才到，部署时拿不到，所以这里只能用它。空集合 = 手机从未配置
        // 白名单 / 老版本手机未下传 → 引擎不做白名单过滤（行为与引入前一致）。
        val allowedPackages = sessionCoordinator.handshakeAllowedPackages
        val carHost = sessionCoordinator.localHost?.takeIf { it.isNotBlank() } ?: VdDeployArgs.CAR_HOST_ANY
        log(
            "VD server: ${vdW}x$vdH@${phoneDpi}dpi (car-native, no downscale), carHost=$carHost, allowlist=" +
                (allowedPackages.size.takeIf { it > 0 }?.toString() ?: "<not handed down>") +
                ", dpiSource=$dpiSource",
        )
        return VdDeploy.buildDeployPlan(
            jarPath = jarPath,
            logPath = VdDeploy.LOG_PATH,
            vdWidth = vdW, vdHeight = vdH, dpi = phoneDpi,
            encodeWidth = vdW, encodeHeight = vdH,
            phoneHost = "127.0.0.1", fps = sessionCoordinator.targetFps,
            bitrate = carPrefs.startupBitrate,
            carHost = carHost,
            allowedPackages = allowedPackages,
            // background=false → exec app_process，shell 流保持附着：
            // 带 & 后台化会让 shell 立即退出、ADB 流立刻关闭，而车机端
            // TcpAdbConnection 没有按流分发的读线程，残留消息会连带
            // 干掉刚启动的引擎（表现为日志 0 字节、进程秒死）。
            background = false,
            dpiSource = dpiSource,
            expectedSha256 = expectedSha256,
            authToken = authToken,
            lifecycleTokenHex = sessionCoordinator.handshakeLifecycleToken.ifEmpty { null },
        )
    }

    // ─── Transports ───

    /** USB / local-ADB executor — commands go through the host's active transport. */
    private fun adbExecutor() = object : VdDeployExecutor {
        override suspend fun shellSync(command: String) {
            adbTracker.executeAdb(command, noWait = false)
        }

        override suspend fun launch(command: String): Boolean =
            adbTracker.executeAdb(command, noWait = true)

        override suspend fun probe(): VdProbeResult = probeViaHost()
    }

    /**
     * Dev-mode TCP-ADB executor — kill/launch go through the freshly established
     * [controller] (known-good by construction).
     */
    private fun controllerExecutor(controller: RemoteAdbController) = object : VdDeployExecutor {
        override suspend fun shellSync(command: String) {
            controller.shell(command)
        }

        override suspend fun launch(command: String): Boolean =
            controller.shellBackground(command) >= 0

        override suspend fun probe(): VdProbeResult = probeViaHost()
    }

    /**
     * Liveness probe via the host's currently-active ADB transport — this is
     * what the previous `waitForVdServerExit()` used on all car paths, so the
     * probe semantics are unchanged by the extraction.
     *
     * A `false` result means "probe exited non-zero" — gone when a transport is
     * up, but [VdProbeResult.UNKNOWN] when the transport itself died (`executeAdb`
     * documents `false` for an unavailable transport), so the sequence accepts
     * the exit instead of stalling the deploy.
     */
    private fun probeViaHost(): VdProbeResult {
        val alive = adbTracker.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false)
        return when {
            alive -> VdProbeResult.ALIVE
            !adbTracker.isAdbAvailable() -> VdProbeResult.UNKNOWN
            else -> VdProbeResult.GONE
        }
    }

    /** Reset retry/state on a fresh connect cycle. */
    fun reset() {
        deployRetries = 0
    }

    internal data class VerifiedDeployTarget(
        val jarPath: String,
        val sha256: String,
    )

    companion object {
        /**
         * 校验并归一化车机 ADB 部署目标（纯逻辑，供单元测试直接覆盖）：
         * 仅允许 [VdDeploy.JAR_DIR_PATH] 下的 `.jar` 文件及合法的 64 位十六进制 SHA-256，
         * 明确拒绝 `/sdcard/` 路径及空/非法摘要（fail-closed）。
         */
        internal fun resolveDeployTarget(rawJarPath: String, rawSha256: String): VerifiedDeployTarget {
            val safeJarPath = VdDeploy.sanitizeJarPath(rawJarPath)
            val normalizedSha256 = VdDeploy.normalizeSha256(rawSha256)
            return VerifiedDeployTarget(jarPath = safeJarPath, sha256 = normalizedSha256)
        }
    }
}
