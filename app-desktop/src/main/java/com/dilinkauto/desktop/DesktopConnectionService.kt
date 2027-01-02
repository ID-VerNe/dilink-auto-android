package com.dilinkauto.desktop

import com.dilinkauto.desktop.config.DesktopTlsStore
import com.dilinkauto.desktop.input.InputSender
import com.dilinkauto.protocol.AppListMessage
import com.dilinkauto.protocol.AppUninstalledMessage
import com.dilinkauto.protocol.CONNECTION_METHOD_SHIZUKU
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.ControlTlsConfig
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PairingStatus
import com.dilinkauto.protocol.PeerTrustStore
import com.dilinkauto.protocol.ProtocolDecodeException
import com.dilinkauto.protocol.VdSessionAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 会话状态机。与车机端一致：IDLE → CONNECTING → HANDSHAKING → WAITING_VD → STREAMING。 */
enum class SessionState { IDLE, CONNECTING, HANDSHAKING, WAITING_VD, STREAMING, DISCONNECTED }

/**
 * 桌面接收端的会话编排：控制连接 → 握手 → 等 `VD_PORTS_BOUND` → 连视频/输入口。
 *
 * 职责边界（SRP）：
 *  - 本类只管"会话生命周期与连接编排"，不碰解码与渲染；
 *  - 收到的 H.264 帧通过 [onVideoFrame] 原样抛给上层，由呈现层决定怎么解。
 *
 * 与手机侧的分工：手机在收到握手后自行部署 VD；本端只需等待 `VD_PORTS_BOUND`，
 * 再直连 VD server 绑定的视频（9638）/输入（9639）口——与车机当前架构完全一致。
 */
class DesktopConnectionService(
    private val scope: CoroutineScope,
    private val config: DesktopConfig,
    private val tlsConfigProvider: () -> ControlTlsConfig = { DesktopTlsStore.buildClientTlsConfig() },
    private val peerTrustStoreProvider: () -> PeerTrustStore = { DesktopTlsStore.peerStore() },
    private val pairingFallbackDelayMs: Long = DEFAULT_PAIRING_FALLBACK_DELAY_MS,
) {
    @Volatile
    var state: SessionState = SessionState.IDLE
        private set

    // 会话回调都标 @Volatile（audit D-L2）：跨线程（lifecycle 线程设、IO 协程调）
    // 只靠 dispatcher 交接保证可见，Kotlin/JMM 上没有这个语义。代价为零（每会话只写一次）。
    @Volatile
    var onStateChanged: ((SessionState) -> Unit)? = null

    @Volatile
    var onHandshakeResponse: ((HandshakeResponse) -> Unit)? = null

    @Volatile
    var onVideoFrame: ((FrameCodec.Frame) -> Unit)? = null

    @Volatile
    var onAppList: ((AppListMessage) -> Unit)? = null

    @Volatile
    var onAppUninstalled: ((String) -> Unit)? = null

    @Volatile
    var onLog: ((String) -> Unit)? = null

    /** 首次 TOFU mTLS 配对等待手机确认时发布的 6 位短验证码（已配对重连或握手完成后清为 null）。 */
    @Volatile
    var onPairingSasCode: ((String?) -> Unit)? = null

    /**
     * 会话异常终止的原因（2026-10-10）：连接被拒、握手被拒、部署失败、等待 VD
     * 超时等最终都汇聚到 [runSession] 的 catch —— 那里调一次本回调。UI（镜像页
     * 失败面板）用它显示具体原因。取消（restart / 关闭窗口）不算错误，不触发。
     */
    @Volatile
    var onSessionError: ((SessionError) -> Unit)? = null

    /**
     * 手机没有 Shizuku 时（`connectionMethod != CONNECTION_METHOD_SHIZUKU`），
     * 部署 VD server 的责任转到本端（Phase 5c，走本地 `adb.exe`）。
     *
     * 这是一个**挂起**回调：调用方在这里把 VD 部署完，本端才继续等 `VD_PORTS_BOUND`。
     * 为空则只能由手机侧自己部署，会话会停在 WAITING_VD。
     */
    @Volatile
    var onVdDeployRequired: (suspend (HandshakeResponse) -> Unit)? = null

    /**
     * 输入发送器：本类负责在连上输入口后注入 [InputSender.transport]、断开时清空，
     * UI 只依赖这个对象发触摸/命令（Phase 2）。
     */
    val inputSender = InputSender()

    private var control: Connection? = null
    private var video: Connection? = null
    private var input: Connection? = null

    /** 本机控制连接的本地 IP，供 ADB 部署钉死 `CAR_HOST`。 */
    val localHost: String?
        get() = control?.localAddress

    /** 当前控制连接对端手机证书 SHA-256 指纹（未建连或非 TLS 时为 null）。 */
    val peerFingerprint: String?
        get() = control?.takeIf { it.isTls }?.peerCertificateFingerprint

    /** 本次会话的 vd-server 认证密钥（来自 `HandshakeResponse`，绝不打日志）。 */
    @Volatile
    private var sessionAuthToken: String = ""

    // 握手响应 / 端口就绪 / 会话结束三个一次性信号。任意连接断开都会 endSession()。
    private val handshakeResponse = CompletableDeferred<HandshakeResponse>()
    private val vdPortsBound = CompletableDeferred<Unit>()
    private val sessionEnded = CompletableDeferred<Unit>()

    /** 记录首次触发 [endSession] 的结构化错误，供推流中断后上报给恢复卡片显示。 */
    private val disconnectError = AtomicReference<SessionError?>(null)

    /** 区分调用方主动 [stop] 与异常/对端断开。 */
    private val stoppedByCaller = AtomicBoolean(false)

    /**
     * teardown 真正跑完的信号（audit D-L3）。
     *
     * [runSession] 的 `finally` 里 complete。没有它，[stop] 只是把三个 await 的
     * 信号收尾，teardown 仍在 IO 协程上异步续跑 —— [DesktopApp.closeSession] 紧接着
     * 停解码器，"先停会话再停解码"这个顺序事实上没有被强制（会话协程可能还在
     * 往已关闭的连接上派发）。
     */
    private val tornDown = CompletableDeferred<Unit>()
    private val runStarted = AtomicBoolean(false)
    private val runJob = AtomicReference<Job?>(null)
    private val pairingFallbackJob = AtomicReference<Job?>(null)
    private val pairingSasEmitted = AtomicBoolean(false)

    /**
     * 跑一次完整会话，挂起直到会话结束（断开 / 取消 / 出错）。
     * 调用方负责在合适时机取消；取消会走 [teardown] 释放所有连接。
     */
    suspend fun runSession() {
        if (!runStarted.compareAndSet(false, true)) return
        runJob.set(currentCoroutineContext()[Job])
        try {
            if (stoppedByCaller.get() || disconnectError.get() != null) return
            val ctrl = openControl()
            control = ctrl

            val response = performHandshake(ctrl)
            if (response.connectionMethod != CONNECTION_METHOD_SHIZUKU) {
                log("method=${response.connectionMethod}（无 Shizuku）—— 由本端部署 VD server")
                onVdDeployRequired?.invoke(response)
            }

            setState(SessionState.WAITING_VD)
            awaitVdPortsBound()
            log("VD ports bound — connecting video(${config.videoPort}) / input(${config.inputPort})")

            setState(SessionState.STREAMING)
            connectVideoAndInput()

            sessionEnded.await()
            val error = disconnectError.get()
            if (error != null && !stoppedByCaller.get()) {
                onSessionError?.invoke(error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionErrorException) {
            reportSessionError(e.error, e.error.technicalDetail ?: e.message)
        } catch (e: Exception) {
            val detail = sanitizeDiagnosticDetail(e.message ?: e.javaClass.simpleName, sessionAuthToken)
            reportSessionError(SessionError.Unexpected(stage = state, technicalDetail = detail), detail)
        } finally {
            teardown()
            // D-L3：teardown 的完成信号。runSession 被取消时 Kotlin 协程依然会跑
            // finally，所以这条路径对"取消"同样有效。
            tornDown.complete(Unit)
        }
    }

    private suspend fun performHandshake(ctrl: Connection): HandshakeResponse {
        setState(SessionState.HANDSHAKING)
        val request = HandshakeFactory.build(config)
        ctrl.sendControl(ControlMsg.HANDSHAKE_REQUEST, request.encode())
        log("handshake sent: ${request.deviceName} ${request.screenWidth}x${request.screenHeight} @${request.screenDpi}dpi fps=${request.targetFps} bitrate=${request.bitrate}")
        schedulePairingSasFallbackIfNeeded(ctrl)

        val response = try {
            handshakeResponse.await()
        } finally {
            cancelPairingSasFallback()
        }
        if (!response.accepted) {
            val target = response.deviceName.ifBlank { config.phoneHost }
            throw SessionErrorException(
                SessionError.HandshakeRejected(
                    deviceName = response.deviceName,
                    technicalDetail = "handshake rejected by phone ($target)",
                ),
            )
        }
        sessionAuthToken = response.sessionAuthToken
        if (!VdSessionAuth.isValidAuthToken(sessionAuthToken)) {
            throw SessionErrorException(
                SessionError.InvalidAuthToken(
                    stage = SessionState.HANDSHAKING,
                    technicalDetail = "handshake response missing valid session auth token (fail-closed)",
                ),
            )
        }
        onPairingSasCode?.invoke(null)
        pinPhoneCertificateIfTls(ctrl, response.deviceName)
        log("handshake accepted: ${response.deviceName} vd=${response.displayWidth}x${response.displayHeight} method=${response.connectionMethod} vdDpi=${response.vdDpi}")
        onHandshakeResponse?.invoke(response)
        return response
    }

    private fun pinPhoneCertificateIfTls(ctrl: Connection, deviceName: String) {
        val peerFp = ctrl.takeIf { it.isTls }?.peerCertificateFingerprint
        if (peerFp != null) {
            peerTrustStoreProvider().trust(
                PairedDevice(
                    fingerprintSha256 = peerFp,
                    deviceName = deviceName.ifBlank { config.phoneHost },
                    pairedAtMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun reportSessionError(error: SessionError, rawDetail: String?) {
        val detail = sanitizeDiagnosticDetail(rawDetail, sessionAuthToken)
        log("session error: ${detail ?: error::class.simpleName}")
        if (!stoppedByCaller.get()) {
            onSessionError?.invoke(error)
        }
    }

    /**
     * 等手机回 `VD_PORTS_BOUND`，**带超时**（audit WIN-06）。
     *
     * 手机侧只在**成功**时回这条（`app-client` 的 `handleHandshake` 在 display ready
     * 时才发），部署失败没有任何回报，而控制口心跳会一直把 TCP 保活 —— 没有超时就会
     * 永久停在 `WAITING_VD`，UI 上只有一句"正在连接 …"，看不出是在重试还是已经死了。
     *
     * 超时必须转成普通 [IOException]：`TimeoutCancellationException` 是
     * `CancellationException` 的子类，会被 [runSession] 原样抛出，上层就再也收不到
     * "会话结束"这个信号了。
     */
    private suspend fun awaitVdPortsBound() {
        try {
            withTimeout(VD_READY_TIMEOUT_MS) { vdPortsBound.await() }
        } catch (e: TimeoutCancellationException) {
            throw SessionErrorException(
                SessionError.VirtualDisplayTimeout(
                    timeoutMs = VD_READY_TIMEOUT_MS,
                    technicalDetail = "timed out waiting for VD_PORTS_BOUND after ${VD_READY_TIMEOUT_MS / 1000}s " +
                        "(device log: ${com.dilinkauto.protocol.VdDeploy.LOG_PATH})",
                ),
                e,
            )
        }
    }

    /**
     * 主动结束会话（触发上层挂起的 [runSession] 返回），并**等 teardown 跑完**。
     *
     * 等待是有界的（audit D-L3）：teardown 里只有 socket close（非阻塞）与状态置位，
     * 正常瞬间完成；上限只在"IO 协程被取消到永远跑不到 finally"这种病态情况下兜底,
     * 防止把调用线程（lifecycle）挂死。
     *
     * 用 `runBlocking + withTimeout` 而不是裸等待：[tornDown] 是挂起型信号，
     * 没有阻塞式的 `get(timeout)`；而且本方法**不能**是挂起函数 —— 它的调用方
     * （[DesktopApp.closeSession]，跑在 lifecycle 执行器线程上）需要同步的
     * "停完会话再停解码"顺序。
     */
    fun stop() {
        stoppedByCaller.set(true)
        endSession(error = null)
        runJob.get()?.cancel()
        if (runStarted.compareAndSet(false, true)) {
            teardown()
            tornDown.complete(Unit)
            return
        }
        runCatching {
            runBlocking {
                withTimeout(TEARDOWN_TIMEOUT_MS) { tornDown.await() }
            }
        }
    }

    private suspend fun openControl(): Connection {
        setState(SessionState.CONNECTING)
        val ctrl = connectWithTimeout(config.controlPort, SessionChannel.CONTROL)
        ctrl.onLog { log("control: $it") }
        ctrl.onFrames(Channel.CONTROL) { frame -> onControlFrame(frame) }
        ctrl.onFrames(Channel.DATA) { frame -> onDataFrame(frame) }
        ctrl.onDisconnect {
            endSession(
                SessionError.ChannelDisconnected(
                    channel = SessionChannel.CONTROL,
                    technicalDetail = "control channel disconnected (${config.phoneHost}:${config.controlPort})",
                ),
            )
        }
        ctrl.start(enableHeartbeat = true)
        emitPairingSasIfUnpinned(ctrl)
        log("control connected to ${config.phoneHost}:${config.controlPort}")
        return ctrl
    }

    private fun emitPairingSasIfUnpinned(ctrl: Connection) {
        val peerFp = ctrl.takeIf { it.isTls }?.peerCertificateFingerprint
        if (peerFp != null && !peerTrustStoreProvider().isTrusted(peerFp)) {
            emitPairingSas(ctrl.pairingSasCode)
        } else {
            pairingSasEmitted.set(false)
            onPairingSasCode?.invoke(null)
        }
    }

    private fun emitPairingSas(sasCode: String?) {
        if (sasCode.isNullOrBlank()) return
        if (pairingSasEmitted.compareAndSet(false, true)) {
            onPairingSasCode?.invoke(sasCode)
        }
    }

    /**
     * 兼容老版本手机 APK（不发送 [ControlMsg.PAIRING_STATUS]）：当桌面端已固定手机指纹但手机侧
     * 已撤销电脑信任时，握手会停在手机确认弹窗；若超过 [pairingFallbackDelayMs] 仍未收到握手响应，
     * 主动展示 6 位 SAS 验证码供用户核对。
     */
    private fun schedulePairingSasFallbackIfNeeded(ctrl: Connection) {
        if (pairingSasEmitted.get()) return
        val sasCode = ctrl.takeIf { it.isTls }?.pairingSasCode ?: return
        val job = scope.launch {
            delay(pairingFallbackDelayMs)
            if (!handshakeResponse.isCompleted && !stoppedByCaller.get()) {
                emitPairingSas(sasCode)
            }
        }
        pairingFallbackJob.getAndSet(job)?.cancel()
    }

    private fun cancelPairingSasFallback() {
        pairingFallbackJob.getAndSet(null)?.cancel()
    }

    private suspend fun connectVideoAndInput() {
        val authToken = sessionAuthToken
        if (!VdSessionAuth.isValidAuthToken(authToken)) {
            throw SessionErrorException(
                SessionError.InvalidAuthToken(
                    stage = SessionState.STREAMING,
                    technicalDetail = "session auth token missing or invalid before video/input connect (fail-closed)",
                ),
            )
        }
        val v = connectAuthenticatedWithTimeout(config.videoPort, SessionChannel.VIDEO, authToken)
        video = v
        v.onFrames(Channel.VIDEO) { frame -> onVideoFrame?.invoke(frame) }
        v.onDisconnect {
            endSession(
                SessionError.ChannelDisconnected(
                    channel = SessionChannel.VIDEO,
                    technicalDetail = "video channel disconnected (${config.phoneHost}:${config.videoPort})",
                ),
            )
        }
        // 视频/输入口无心跳（协议约定），仅靠读端 EOF 感知断开。
        v.start(enableHeartbeat = false)
        log("video connected to ${config.phoneHost}:${config.videoPort}")

        val i = connectAuthenticatedWithTimeout(config.inputPort, SessionChannel.INPUT, authToken)
        input = i
        i.onDisconnect {
            endSession(
                SessionError.ChannelDisconnected(
                    channel = SessionChannel.INPUT,
                    technicalDetail = "input channel disconnected (${config.phoneHost}:${config.inputPort})",
                ),
            )
        }
        i.start(enableHeartbeat = false)
        // 注入输入通道：Channel.INPUT 走触摸，Channel.CONTROL 走 GO_HOME/GO_BACK/LAUNCH_APP
        // （与手机侧 PipelineServer.readTouchAndCommands 的约定一致）。
        inputSender.reset()
        inputSender.transport = { channel, messageType, payload ->
            i.sendFrame(FrameCodec.Frame(channel, messageType, payload))
        }
        log("input connected to ${config.phoneHost}:${config.inputPort}")
    }

    /**
     * 带超时的连接建立。超时给可操作的排查提示——Phase 1a 联调时"静默卡住"
     * 无法区分"在重试"与"已死"，这里把它变成明确失败。
     */
    private suspend fun connectWithTimeout(port: Int, channel: SessionChannel): Connection = try {
        withTimeout(config.connectTimeoutMs) {
            Connection.connectTls(config.phoneHost, port, tlsConfigProvider(), scope)
        }
    } catch (e: TimeoutCancellationException) {
        throw SessionErrorException(
            SessionError.ConnectionTimeout(
                channel = channel,
                host = config.phoneHost,
                port = port,
                timeoutMs = config.connectTimeoutMs,
                technicalDetail = "connect timeout on $channel ${config.phoneHost}:$port " +
                    "(${config.connectTimeoutMs}ms)",
            ),
            e,
        )
    }

    private suspend fun connectAuthenticatedWithTimeout(
        port: Int,
        channel: SessionChannel,
        authToken: String,
    ): Connection = try {
        withTimeout(config.connectTimeoutMs) {
            Connection.connectAuthenticated(config.phoneHost, port, authToken, scope)
        }
    } catch (e: TimeoutCancellationException) {
        throw SessionErrorException(
            SessionError.ConnectionTimeout(
                channel = channel,
                host = config.phoneHost,
                port = port,
                timeoutMs = config.connectTimeoutMs,
                technicalDetail = "authenticated connect timeout on $channel " +
                    "${config.phoneHost}:$port (${config.connectTimeoutMs}ms)",
            ),
            e,
        )
    }

    private fun onControlFrame(frame: FrameCodec.Frame) {
        when (frame.messageType) {
            ControlMsg.HANDSHAKE_RESPONSE -> {
                cancelPairingSasFallback()
                handshakeResponse.complete(HandshakeResponse.decode(frame.payload))
            }
            ControlMsg.VD_PORTS_BOUND -> vdPortsBound.complete(Unit)
            ControlMsg.PAIRING_STATUS -> handlePairingStatus(frame.payload)
            ControlMsg.DISCONNECT -> endSession(
                SessionError.PhoneDisconnected(
                    technicalDetail = "phone sent DISCONNECT on control channel",
                ),
            )
            else -> Unit
        }
    }

    private fun handlePairingStatus(payload: ByteArray) {
        when (PairingStatus.decode(payload)) {
            PairingStatus.PAIRING_REQUIRED -> {
                cancelPairingSasFallback()
                emitPairingSas(control?.pairingSasCode)
            }
            PairingStatus.PAIRING_DECLINED -> {
                cancelPairingSasFallback()
                endSession(
                    SessionError.PairingDeclined(
                        technicalDetail = "phone declined pairing confirmation",
                    ),
                )
            }
            PairingStatus.PAIRING_TIMEOUT -> {
                cancelPairingSasFallback()
                endSession(
                    SessionError.PairingTimeout(
                        technicalDetail = "phone pairing confirmation timed out",
                    ),
                )
            }
            else -> Unit
        }
    }

    /**
     * 数据通道（与控制口同一条 TCP）。app list 只在握手后推一次，
     * 卸载/白名单变更时再推；解析交给上层，本类不做业务。
     */
    private fun onDataFrame(frame: FrameCodec.Frame) {
        when (frame.messageType) {
            DataMsg.APP_LIST -> {
                try {
                    onAppList?.invoke(AppListMessage.decode(frame.payload))
                } catch (e: ProtocolDecodeException) {
                    log("Malformed APP_LIST ignored: ${e.message}")
                }
            }
            DataMsg.APP_UNINSTALLED -> {
                try {
                    onAppUninstalled?.invoke(AppUninstalledMessage.decode(frame.payload).packageName)
                } catch (e: ProtocolDecodeException) {
                    log("Malformed APP_UNINSTALLED ignored: ${e.message}")
                }
            }
            else -> Unit
        }
    }

    /** 结束会话：把三个一次性信号都收尾（已完成的重复调用是安全的 no-op）。 */
    private fun endSession(error: SessionError?) {
        if (error != null) {
            disconnectError.compareAndSet(null, error)
            val detail = error.technicalDetail ?: error::class.simpleName
            log("session ended: $detail")
            val ex = SessionErrorException(error)
            handshakeResponse.completeExceptionally(ex)
            vdPortsBound.completeExceptionally(ex)
        } else {
            log("session ended: stopped by caller")
            val ex = IOException("stopped by caller")
            handshakeResponse.completeExceptionally(ex)
            vdPortsBound.completeExceptionally(ex)
        }
        sessionEnded.complete(Unit)
    }

    private fun teardown() {
        cancelPairingSasFallback()
        // 先摘掉输入通道，避免断开后仍有帧被投进已关闭的连接。
        inputSender.transport = null
        inputSender.reset()
        video?.disconnect()
        input?.disconnect()
        control?.disconnect()
        video = null
        input = null
        control = null
        sessionAuthToken = ""
        pairingSasEmitted.set(false)
        onPairingSasCode?.invoke(null)
        setState(SessionState.DISCONNECTED)
    }

    private fun setState(next: SessionState) {
        if (state == next) return
        state = next
        log("state -> $next")
        onStateChanged?.invoke(next)
    }

    private fun log(message: String) {
        onLog?.invoke(message)
    }

    private companion object {
        /**
         * 等 VD 就绪的上限（audit WIN-06）。
         *
         * 要覆盖"本端 adb 部署（connect + kill/wait + launch 几条命令，各带超时）
         * → 手机起 VD → 编码器就绪"的总耗时，所以取 30s 而不是连接超时那种秒级值；
         * 又要远小于"永久卡住"，让失败尽早变成一条可读的原因。
         */
        const val VD_READY_TIMEOUT_MS = 30_000L

        /**
         * [stop] 等 teardown 的上限（audit D-L3）。
         *
         * teardown 本体只有 socket close + 置状态，正常瞬间完成；这个上限只兜
         * "IO 协程被取消到跑不到 finally"的病态情况。
         */
        const val TEARDOWN_TIMEOUT_MS = 5_000L

        /** 老版本手机 APK 未发送 PAIRING_STATUS 时的桌面端 SAS 兜底展示延时（1.5 秒）。 */
        const val DEFAULT_PAIRING_FALLBACK_DELAY_MS = 1_500L
    }
}
