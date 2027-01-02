package com.dilinkauto.server.service

import android.content.Context
import android.os.SystemClock
import android.view.Surface
import com.dilinkauto.protocol.AudioMsg
import com.dilinkauto.protocol.AudioPayload
import com.dilinkauto.protocol.CONNECTION_METHOD_SHIZUKU
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.Discovery
import com.dilinkauto.protocol.DisplayWindowMode
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.LaunchAppMessage
import com.dilinkauto.protocol.LauncherConfigMessage
import com.dilinkauto.protocol.LiveDisplayScalingMessage
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.MediaActionMessage
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.NavigationState
import com.dilinkauto.protocol.PhoneScreenState
import com.dilinkauto.protocol.PhoneStatus
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.ProtocolDecodeException
import com.dilinkauto.protocol.SettingsFormat
import com.dilinkauto.protocol.SyncRequestGate
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VdLifecycle
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.protocol.VideoConfig
import com.dilinkauto.protocol.VideoMsg
import com.dilinkauto.protocol.requirePackageName
import com.dilinkauto.server.CarCrashHandler
import com.dilinkauto.server.R
import com.dilinkauto.server.adb.WifiGatewayProbe
import com.dilinkauto.server.data.ManualConnectState
import com.dilinkauto.server.data.ManualEndpoint
import com.dilinkauto.server.decoder.AudioPlayer
import com.dilinkauto.server.decoder.RenderPipelinePolicy
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import com.dilinkauto.server.decoder.VideoDecoder
import com.dilinkauto.server.probe.BydVehicleProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 可恢复失败的语义类别，便于 UI 区分普通连接故障、无线调试未就绪与投屏启动失败。
 */
enum class ConnectionFailureKind {
    CONNECTION,
    WIRELESS,
    PROJECTION,
}

/**
 * 车机连接与投屏阶段的类型化反馈状态，供 UI 明确区分「进行中」与「可恢复失败」。
 */
sealed interface ConnectionFeedbackState {
    /** 空闲或已进入正常串流，无需展示额外阶段提示。 */
    data object Idle : ConnectionFeedbackState

    /** 正在建立连接或启动投屏。 */
    data class InProgress(val message: String) : ConnectionFeedbackState

    /** 可由驾驶员一键重试或返回主页恢复的失败状态。 */
    data class RecoverableFailure(
        val message: String,
        val kind: ConnectionFailureKind = ConnectionFailureKind.CONNECTION,
    ) : ConnectionFeedbackState
}

/** 黑屏自愈达到自动重建上限后抛给 UI 的可操作恢复告警。 */
data class VideoRecoveryAlert(
    val rebuildCount: Int,
    val maxRebuilds: Int,
)

/**
 * 负责多通道（9636/9638/9639/9640）连接生命周期、握手与视口/黑屏自愈重握手编排、
 * 以及连接状态机转换（从 [CarConnectionService] 剥离以遵循 SRP）。
 */
@Suppress("LongParameterList")
internal class CarSessionCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val carPrefs: CarPrefs,
    private val videoDecoder: VideoDecoder,
    private val audioPlayer: AudioPlayer,
    private val touchSender: CarTouchSender,
    private val logWriter: CarLogWriter,
    private val appListReceiver: CarAppListReceiver,
    private val adbTrackerProvider: () -> CarAdbTracker,
    private val deployVdServer: () -> Unit,
    private val updateNotification: (Int) -> Unit,
    /**
     * 手机电量状态回调（issue #151）：收到合法 `PHONE_STATUS` 帧时传值，会话断开时传
     * `null`。由 [CarConnectionService] 接到 [PhoneStatusProvider] 上，作为该
     * StateFlow 的唯一写入路径。
     */
    private val onPhoneStatus: (PhoneStatus?) -> Unit,
    /**
     * issue #345：手机端回传的实际黑遮罩状态（[ControlMsg.PHONE_SCREEN_STATE]）。
     * `hidden=true` = 手机屏隐藏/黑遮罩生效，由 [CarConnectionService] 写回其
     * `phoneScreenHidden` 供 Home 开关同步；只更新本地显示，不反向发控制命令。
     */
    private val onPhoneScreenHidden: (Boolean) -> Unit,
    /** 诊断日志开关变更回调：供宿主按需启停 AltitudeProvider 等仅用于诊断的采样器。 */
    private val onLogToggle: (Boolean) -> Unit = {},
) {
    private val adbTracker: CarAdbTracker get() = adbTrackerProvider()

    init {
        clearPersistedDisconnectOnColdStart()
    }

    /**
     * 服务冷启动时清除上次进程残留的 `userDisconnected` 标志，避免重新上车后永久锁定自动重连；
     * 本次行程内的主动断开仍由 [disconnectFromPhone] 置位并经 [AutoReconnectPolicy] 拦截自动入口。
     */
    internal fun clearPersistedDisconnectOnColdStart() {
        if (carPrefs.userDisconnected) {
            carPrefs.userDisconnected = false
            logWriter.sendUnconditional(
                "${AutoReconnectPolicy.LOG_MARKER} cleared persisted userDisconnected on cold start",
            )
        }
    }

    @Volatile internal var controlConnection: Connection? = null

    @Volatile internal var videoConnection: Connection? = null

    @Volatile internal var inputConnection: Connection? = null

    @Volatile internal var audioConnection: Connection? = null

    @Volatile var phoneHost: String? = null
        internal set

    /** 本机控制连接的本地 IP，供 [VdServerDeployer] 钉死 `CAR_HOST`。 */
    internal val localHost: String?
        get() = controlConnection?.localAddress

    /**
     * 安全加固：本次会话的 vd-server 认证密钥（来自手机端 `HandshakeResponse.sessionAuthToken`）。
     * 绝不落盘、绝不打日志；会话重置/断开时立即清空。
     */
    @Volatile var sessionAuthToken: String = ""
        internal set

    private var consecutiveFailures = 0

    // ─── Handshake & Viewport parameters ───
    var handshakeVdDpi: Int = VideoConfig.VIRTUAL_DISPLAY_DPI
        internal set

    /**
     * issue #21：握手响应带来的「允许上车」包名集合（车机 App 列表白名单）。
     *
     * 车机端 ADB 部署路径在收到握手响应的同一段代码里就拼引擎 argv，而 APP_LIST
     * 要等引擎启动之后才到 —— 白名单只能从握手响应里拿。空集合 = 手机从未配置
     * 白名单 / 老版本手机未下传 → 引擎不做白名单过滤（行为与引入该字段前一致）。
     */
    @Volatile var handshakeAllowedPackages: Set<String> = emptySet()
        internal set

    /** 每次会话 256-bit 生命周期通道鉴权令牌（64 字符十六进制），仅透传给 ADB 部署环境变量，严禁写入日志。 */
    @Volatile var handshakeLifecycleToken: String = ""
        internal set
    var vdServerJarPath: String = VdDeploy.JAR_PATH
        internal set
    var vdServerJarSha256: String = ""
        internal set
    var vdWidth: Int = 1408
        internal set
    var vdHeight: Int = 792
        internal set
    var targetFps: Int = VideoConfig.TARGET_FPS
        internal set

    fun setStartupFps(value: Int) {
        carPrefs.startupFps = value
        targetFps = value
    }

    // ─── Prerequisites ───
    @Volatile var wifiReady: Boolean = false
        internal set

    @Volatile var vdServerStarted: Boolean = false
        internal set

    @Volatile var shizukuMode: Boolean = false
        internal set

    @Volatile var handshakeDone: Boolean = false
        internal set

    @Volatile var reHandshakeInFlight: Boolean = false
        internal set

    internal data class ConnectTarget(val host: String, val port: Int)

    @Volatile private var connectionScope: Job? = null

    @Volatile private var gatewayPollJob: Job? = null

    @Volatile private var discoveryJob: Job? = null

    @Volatile private var connectJob: Job? = null

    @Volatile private var activeConnectTarget: ConnectTarget? = null

    /**
     * 串行化 WiFi 探测与建连 Job 状态转换的专用锁；单测通过 Unsafe.allocateInstance 构造时
     * 字段初始化器不会执行，此时回落到 `this` 以避免 NPE。
     */
    private val wifiTrackLock: Any? = Any()

    private inline fun <T> withWifiTrackLock(block: () -> T): T =
        synchronized(wifiTrackLock ?: this) { block() }

    /** 单测注入钩子：生产环境均为 null，直接走默认实现，且兼容 Unsafe.allocateInstance。 */
    internal var gatewayIpProvider: (() -> String?)? = null
    internal var discoveryFlowProvider: (() -> Flow<Discovery.DiscoveredService>)? = null
    internal var connectionOpener: (suspend (host: String, port: Int, scope: CoroutineScope) -> Connection)? = null
    internal var gatewayPollInitialDelayMsOverride: Long? = null
    internal var gatewayPollIntervalMsOverride: Long? = null
    internal var monoClockMsProvider: (() -> Long)? = null
    internal var manualEndpointRememberer: ((String) -> Unit)? = null

    /** 待持久化的手动连接端点：仅在 HANDSHAKE_RESPONSE 成功后写入 last_manual_ip。 */
    @Volatile internal var pendingManualEndpoint: String? = null

    private fun nowMonoMs(): Long = monoClockMsProvider?.invoke() ?: SystemClock.elapsedRealtime()

    private fun persistManualEndpoint(endpoint: String) {
        val override = manualEndpointRememberer
        if (override != null) {
            override(endpoint)
        } else {
            ManualConnectState(context).remember(endpoint)
        }
    }

    private fun cancelTrackedJobsLocked(cancelConnectionScope: Boolean = true) {
        if (cancelConnectionScope) {
            connectionScope?.cancel()
            connectionScope = null
        }
        gatewayPollJob?.cancel()
        gatewayPollJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        connectJob?.cancel()
        connectJob = null
        activeConnectTarget = null
    }

    private val teardownGuard = AtomicBoolean(false)
    internal var blackScreenRebuilds = 0

    @Volatile private var blackScreenRecoveryInFlight = false
    private var videoFrameCount = 0L

    /**
     * 「等 Surface / 等首帧」诊断节奏（issue #198）：状态停在 CONNECTED 时每 2s 一行，
     * 实车回签时能直接区分「SurfaceView 不可见、没有 Surface」与「有 Surface 但没出帧」。
     */
    private val surfaceWait = SurfaceWaitLogger()

    /**
     * 壳层镜像页当前是否可见（issue #229 归因插桩）：`MirrorContent` 的 AndroidView
     * update 块在主线程写入，`waiting for surface` / surface 回调日志读取。
     *
     * 首连等 Surface 28.7s 的真相是壳层冷启动停在 HOME 磁贴页（用户没点应用），
     * SurfaceView 保持 INVISIBLE、surface 永不创建；重连 0.2s 则是壳层常已在 APP 页。
     * 不带这个字段，等待日志只有解码器三态，回签者无法从日志直接归因到用户点击。
     *
     * **刻意不随 `startConnection` / `handleDisconnect` 复位**：重连时壳层常仍在 APP 页
     *（重连 0.2s 场景正是如此），复位会把真 true 改成假 false。Activity 被杀后新会话的
     * CarLaunchScreen 阶段可能残留 true，属可接受的诊断边界 —— 它只影响日志标注，
     * 不改变任何行为（`update` 块会在下一次组合时写回真实值）。
     */
    @Volatile private var mirrorScreenVisible = false

    /**
     * IDR 补帧请求闸门状态（issue #75 / #163）：与手机端共用 protocol-core 的 [SyncRequestGate]，
     * 滑动窗口「1s 内最多 2 次」。用 [AtomicReference] 承载不可变状态，靠 CAS 保证并发下不超发。
     */
    val syncRequestGate = AtomicReference(SyncRequestGate())

    val decoderExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "CarDecoderLifecycle").apply { isDaemon = true }
        }

    val audioExecutor: ExecutorService = newAudioExecutor()

    // ─── State Flows ───
    private val _state = MutableStateFlow(CarConnectionService.State.IDLE)
    val state: StateFlow<CarConnectionService.State> = _state.asStateFlow()

    private val _phoneName = MutableStateFlow("")
    val phoneName: StateFlow<String> = _phoneName.asStateFlow()

    /** 首次 TOFU mTLS 配对等待手机确认期间显示的 6 位短验证码（已配对重连或握手完成后为 null）。 */
    private val _pairingSasCode: MutableStateFlow<String?>? = MutableStateFlow(null)
    val pairingSasCode: StateFlow<String?>
        get() = (_pairingSasCode ?: MutableStateFlow(null)).asStateFlow()

    /** 当前活跃虚拟显示分辨率（宽 x 高），供镜像容器等比居中加黑边显示。 */
    private val _vdSize: MutableStateFlow<Pair<Int, Int>>? = MutableStateFlow(vdWidth to vdHeight)
    val vdSize: StateFlow<Pair<Int, Int>>
        get() = (_vdSize ?: MutableStateFlow(vdWidth to vdHeight)).asStateFlow()

    private val _phoneAudioSupported = MutableStateFlow(false)
    val phoneAudioSupported: StateFlow<Boolean> = _phoneAudioSupported.asStateFlow()

    /** issue #337：手机端握手响应是否置了 FEATURE_TEXT_INPUT。 */
    private val _phoneTextInputSupported = MutableStateFlow(false)
    val phoneTextInputSupported: StateFlow<Boolean> = _phoneTextInputSupported.asStateFlow()

    /** 手机端握手响应是否置了 FEATURE_NAVIGATION。 */
    private val _phoneNavigationSupported = MutableStateFlow(false)
    val phoneNavigationSupported: StateFlow<Boolean> = _phoneNavigationSupported.asStateFlow()

    /** 手机端握手响应是否置了 FEATURE_LIVE_DISPLAY_SCALING（支持会话内实时 DPI/比例调整）。 */
    private val _phoneLiveDisplayScalingSupported: MutableStateFlow<Boolean>? = MutableStateFlow(false)
    val phoneLiveDisplayScalingSupported: StateFlow<Boolean>
        get() = (_phoneLiveDisplayScalingSupported ?: MutableStateFlow(false)).asStateFlow()

    /** 当前会话中处于 9:16 竖屏窗口模式的包名集合（按会话重置）。 */
    private val _livePortraitPackages: MutableStateFlow<Set<String>>? = MutableStateFlow(emptySet())
    val livePortraitPackages: StateFlow<Set<String>>
        get() = (_livePortraitPackages ?: MutableStateFlow(emptySet())).asStateFlow()

    /** 手机端同步过来的启动器应用顺序（空列表表示未同步或旧手机，退回本地固定应用排序）。 */
    private val _syncedLauncherOrder: MutableStateFlow<List<String>>? = MutableStateFlow(emptyList())
    val syncedLauncherOrder: StateFlow<List<String>>
        get() = (_syncedLauncherOrder ?: MutableStateFlow(emptyList())).asStateFlow()

    /** 手机端同步的默认启动应用包名（仅当前会话内存有效，断连清零）。 */
    @Volatile internal var syncedDefaultStartupPackage: String? = null

    /** 当前会话是否已消费过默认启动应用的首次自动拉起（断连后重置）。 */
    @Volatile internal var startupAutoLaunchConsumed: Boolean = false

    /**
     * issue #337：文本输入桥状态（[TextInput.STATE_UNSUPPORTED] / [TextInput.STATE_READY] /
     * [TextInput.STATE_FAILED]）。0 = 未协商或手机未报告；1 = 无 UI IME 已就绪；2 = 失败。
     */
    private val _textInputState = MutableStateFlow(TextInput.STATE_UNSUPPORTED)
    val textInputState: StateFlow<Int> = _textInputState.asStateFlow()

    /**
     * issue #527：VD 当前前台应用包名（phone 端经 `ControlMsg.APP_STARTED` 回报）；
     * `null` = 未上报/无前台（VD home、空栈或已断开）。车机仅在镜像页据此隐藏对应的
     * 导航栏快捷入口，避免把正在显示的应用列为「快捷启动」。
     */
    private val _foregroundApp = MutableStateFlow<String?>(null)
    val foregroundApp: StateFlow<String?> = _foregroundApp.asStateFlow()

    private val _vdStackEmpty = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val vdStackEmpty: SharedFlow<Unit> = _vdStackEmpty.asSharedFlow()

    /** 仅内存的断线重连前台应用恢复快照（不持久化，冷启动为空）。 */
    @Volatile internal var pendingReconnectSnapshot: ReconnectAppSnapshot? = null

    /** 同设备重连后自动恢复前台应用事件，通知 CarShell 切回 APP 页。 */
    private val _autoResumedApp = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val autoResumedApp: SharedFlow<String> = _autoResumedApp.asSharedFlow()

    /** 用户显式断开事件，通知 CarShell 清理缓存的最近应用列表。 */
    private val _explicitDisconnectEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val explicitDisconnectEvent: SharedFlow<Unit> = _explicitDisconnectEvent.asSharedFlow()

    private val _videoReady = MutableStateFlow(false)
    val videoReady: StateFlow<Boolean> = _videoReady.asStateFlow()

    /** 黑屏自动重建达到上限后触发的可操作恢复提示（null = 无告警）。 */
    private val _videoRecoveryAlert = MutableStateFlow<VideoRecoveryAlert?>(null)
    val videoRecoveryAlert: StateFlow<VideoRecoveryAlert?> = _videoRecoveryAlert.asStateFlow()

    /**
     * 解码器实测入帧帧率（issue #203），0 = 还没有样本。
     *
     * 由 [VideoDecoder] 每喂满 30 帧回调一次（墙钟口径），只用于设置页展示实际值 ——
     * 既不禁用任何档位，也不参与任何调度判定。
     */
    private val _measuredFps = MutableStateFlow(0.0)
    val measuredFps: StateFlow<Double> = _measuredFps.asStateFlow()

    /**
     * 手机端回传的**实际生效** VD 密度与它对应的视口上限（issue #202 评审第 2 条）。
     *
     * 只读现有握手响应（`HandshakeResponse.vdDpi` + displayWidth/displayHeight），
     * 不新增协议字段。设置页用它提示"填的 480 实际按多少生效"，否则用户会以为
     * 越界回落没生效。0 = 还没握手成功（UI 退化为静态提示）。
     */
    private val _effectiveVdDpi = MutableStateFlow(0)
    val effectiveVdDpi: StateFlow<Int> = _effectiveVdDpi.asStateFlow()
    private val _effectiveVdSafeMaxDpi = MutableStateFlow(0)
    val effectiveVdSafeMaxDpi: StateFlow<Int> = _effectiveVdSafeMaxDpi.asStateFlow()

    /** [VideoDecoder.onMeasuredFps] 的投递口（喂帧线程调用，只写 StateFlow）。 */
    fun onMeasuredFps(fps: Double) {
        _measuredFps.value = fps
    }

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    /**
     * 类型化连接反馈流：使用可空字段配合辅助方法写入，兼容单测通过 `Unsafe.allocateInstance` 构造。
     */
    private val _connectionFeedback: MutableStateFlow<ConnectionFeedbackState>? =
        MutableStateFlow(ConnectionFeedbackState.Idle)
    val connectionFeedback: StateFlow<ConnectionFeedbackState> =
        requireNotNull(_connectionFeedback).asStateFlow()

    private fun updateFeedback(feedback: ConnectionFeedbackState) {
        _connectionFeedback?.value = feedback
    }

    private val _mediaMetadata = MutableStateFlow<MediaMetadata?>(null)
    val mediaMetadata: StateFlow<MediaMetadata?> = _mediaMetadata.asStateFlow()

    private val _playbackState = MutableStateFlow<PlaybackState?>(null)
    val playbackState: StateFlow<PlaybackState?> = _playbackState.asStateFlow()

    private val _navigationState = MutableStateFlow<NavigationState?>(null)
    val navigationState: StateFlow<NavigationState?> = _navigationState.asStateFlow()

    /**
     * 媒体会话代际计数：每次建立新控制连接与每次断连收尾时递增。
     * 与 `@Synchronized` 配合，把「校验代际 + 写媒体状态」与「递增代际 + 清空媒体状态」串行化，
     * 避免关闭中的旧连接迟到帧回写陈旧曲目。
     */
    @Volatile private var mediaSessionGeneration: Long = 0L

    @Synchronized
    internal fun advanceMediaSessionGeneration(): Long {
        mediaSessionGeneration += 1L
        return mediaSessionGeneration
    }

    @Synchronized
    internal fun clearMediaStateOnDisconnect() {
        mediaSessionGeneration += 1L
        _mediaMetadata.value = null
        _playbackState.value = null
        (_navigationState as MutableStateFlow<NavigationState?>?)?.value = null
    }

    @Synchronized
    internal fun applyNavigationStateIfCurrent(generation: Long, state: NavigationState): Boolean {
        if (generation != mediaSessionGeneration) return false
        _navigationState.value = if (state.isActive) state else null
        return true
    }

    @Synchronized
    internal fun applyMediaMetadataIfCurrent(generation: Long, metadata: MediaMetadata): Boolean {
        if (generation != mediaSessionGeneration) return false
        _mediaMetadata.value = metadata
        return true
    }

    @Synchronized
    internal fun applyPlaybackStateIfCurrent(generation: Long, state: PlaybackState): Boolean {
        if (generation != mediaSessionGeneration) return false
        _playbackState.value = state
        return true
    }

    private val viewportGate = ViewportRehandshakeGate(
        debounceMs = VIEWPORT_REHANDSHAKE_DEBOUNCE_MS,
        schedule = { delayMs, action ->
            val job = scope.launch {
                delay(delayMs)
                action()
            }
            ViewportRehandshakeGate.Cancelable { job.cancel() }
        },
        request = { target ->
            val ctrl = controlConnection
            if (ctrl == null || !ctrl.isConnected) {
                carLogSend("Viewport re-handshake skipped: control link gone", "W")
            } else {
                carLogSend("Car viewport changed -> re-handshake ${target.width}x${target.height} (was ${vdWidth}x$vdHeight)")
                scope.launch(Dispatchers.IO) { rehandshakeOnExistingControl(ctrl, target.width, target.height, target.dpi) }
            }
        },
        isInFlight = { reHandshakeInFlight },
    )

    fun setStatusMessage(resId: Int, vararg formatArgs: Any) {
        val text = resolveStatusText(resId, formatArgs)
        _statusMessage.value = text
        updateFeedback(
            if (text.isBlank()) {
                ConnectionFeedbackState.Idle
            } else {
                ConnectionFeedbackState.InProgress(text)
            },
        )
    }

    /** 写入可恢复失败反馈并同步更新展示文案，使 UI 停止转圈并呈现明确恢复动作。 */
    fun setFailureFeedback(
        resId: Int,
        kind: ConnectionFailureKind = ConnectionFailureKind.CONNECTION,
        vararg formatArgs: Any,
    ) {
        setFailureFeedbackArgs(resId, kind, formatArgs)
    }

    fun setFailureFeedbackArgs(
        resId: Int,
        kind: ConnectionFailureKind = ConnectionFailureKind.CONNECTION,
        formatArgs: Array<out Any>,
    ) {
        val text = resolveStatusText(resId, formatArgs)
        _statusMessage.value = text
        updateFeedback(ConnectionFeedbackState.RecoverableFailure(message = text, kind = kind))
    }

    @Suppress("SpreadOperator")
    private fun resolveStatusText(resId: Int, formatArgs: Array<out Any>): String =
        if (formatArgs.isEmpty()) {
            context.resources.getString(resId)
        } else {
            context.resources.getString(resId, *formatArgs)
        }

    private fun carLogSend(msg: String, level: String = "I") = logWriter.send(msg, level)

    // ─── Connection Orchestration ───

    /**
     * 用户最近一次主动断开的时刻（`elapsedRealtime`，0 = 本进程内没有断开记录）。
     *
     * 只用于冷却期兜底（见 [AutoReconnectPolicy.USER_DISCONNECT_COOLDOWN_MS]）：真正的
     * 抑制依据是 [CarPrefs.userDisconnected]，在当前行程内有效，服务冷启动时自动清除。
     */
    @Volatile private var lastUserDisconnectAtMs = 0L

    private fun inUserDisconnectCooldown(): Boolean {
        val at = lastUserDisconnectAtMs
        if (at <= 0L) return false
        return SystemClock.elapsedRealtime() - at < AutoReconnectPolicy.USER_DISCONNECT_COOLDOWN_MS
    }

    /**
     * 发起连接的**唯一**闸门（issue #201）：所有入口（服务 START / ADB 就绪 / 重试回环 /
     * 网络恢复 / WiFi 探测 / 用户点重连）都必须先过这里。
     *
     * 命中抑制时用 [CarLogWriter.sendUnconditional] 打一行 —— 此刻控制链路已断，普通
     * `send()` 会被 `enabled` 与离线缓冲两道门丢掉，正是线上「谁把会话拉起来」查不清的原因。
     */
    fun allowReconnect(trigger: ConnectTrigger): Boolean {
        val decision = AutoReconnectPolicy.decide(
            trigger = trigger,
            userDisconnected = carPrefs.userDisconnected,
            inCooldown = inUserDisconnectCooldown(),
        )
        val suppressed = decision.suppressed
        if (!decision.allowed && suppressed != null) {
            logWriter.sendUnconditional(
                "${AutoReconnectPolicy.LOG_MARKER} auto-reconnect suppressed " +
                    "(${suppressed.logText}, trigger=${trigger.label})",
            )
            return false
        }
        if (decision.clearUserDisconnected) {
            carPrefs.userDisconnected = false
            lastUserDisconnectAtMs = 0L
        }
        return true
    }

    fun startConnection(trigger: ConnectTrigger) {
        if (_state.value == CarConnectionService.State.STREAMING || _state.value == CarConnectionService.State.CONNECTED) return
        // issue #201：用户断开后，任何自动入口都必须在这里早退（标志不清除、状态不动）。
        if (!allowReconnect(trigger)) return

        withWifiTrackLock {
            cancelTrackedJobsLocked()
            disconnectAllConnections()
        }

        teardownGuard.set(false)
        pendingManualEndpoint = null
        blackScreenRebuilds = 0
        clearVideoRecoveryAlert()
        viewportGate.reset()

        wifiReady = false
        vdServerStarted = false
        shizukuMode = false
        handshakeDone = false
        // issue #21：上一台手机的白名单不得跨会话残留。
        handshakeAllowedPackages = emptySet()
        _phoneLiveDisplayScalingSupported?.value = false
        _livePortraitPackages?.value = emptySet()
        _syncedLauncherOrder?.value = emptyList()
        syncedDefaultStartupPackage = null
        startupAutoLaunchConsumed = false
        sessionAuthToken = ""
        handshakeLifecycleToken = ""
        _videoReady.value = false
        surfaceWait.reset()
        adbTracker.resetAdbReadiness()

        logWriter.setEnabled(com.dilinkauto.server.BuildConfig.DEBUG)
        // `[Connect]` 行跨会话保留（issue #201）：抑制发生在断线瞬间，只进得到离线缓冲，
        // 下个会话的 beginSession 若清掉它，手机侧就永远看不到「谁被挡下来了」。
        // `codec generation=` 同理（issue #205）：断线瞬间的 `Stopping decoder` / `released`
        // 若被清掉，现场就只剩「建 5 次停 4 次」这种无法配对的假象。
        logWriter.beginSession(
            BydVehicleProbe.TAG,
            AutoReconnectPolicy.LOG_MARKER,
            VideoDecoder.LIFECYCLE_LOG_MARKER,
            CarCrashHandler.LOG_MARKER,
        )
        // 放在 beginSession 之后：这行要随新会话一起送到手机，用来回答「谁发起的重连」。
        logWriter.sendUnconditional("${AutoReconnectPolicy.LOG_MARKER} start (trigger=${trigger.label})")
        _state.value = CarConnectionService.State.CONNECTING
        setStatusMessage(R.string.status_connecting)
        updateNotification(R.string.notification_searching)

        val parent = Job()
        withWifiTrackLock {
            connectionScope = parent
        }
        scope.launch(parent) {
            startWifiTrack()
            adbTracker.startUsbTrack(trackScope())
        }

        // issue #188 探针（临时诊断代码，见 armBydVehicleProbe 的注释）
        armBydVehicleProbe(parent)
    }

    /**
     * issue #188：连接建立后在车机侧读一次 BYDAuto 车辆数据，结果经 `CAR_LOG` 回传手机。
     *
     * 临时诊断代码 —— `BydVehicleProbe.ENABLED = false` 即整体失效，结论落定后连同
     * `probe/BydVehicleProbe.kt` 与测试一起删除（清理条件写在 issue #188 里）。
     *
     * 几个必须守住的点：
     * - **握手之后才开始**，并且走 [CarLogWriter.sendUnconditional] 而不是去动全局开关：
     *   手机端在握手后会下发 `LOG_TOGGLE`（release 手机默认关），临时 `setEnabled(true)`
     *   会与它抢同一个开关，跑完再还原还会把用户刚打开的日志关掉（#72 回归）；
     * - **IO 线程**：`scope` 是 `Dispatchers.Main`，探针内部有阻塞 sleep；
     * - **可中止**：探针没有挂起点，取消协程不会自动打断阻塞循环，必须把自己的 `isActive`
     *   传进去，否则断线后旧探针会跑完并往下一个会话继续回传；
     * - 会话在 `CONNECTED` 之前就结束时补一行 skipped，避免把「没跑」误读成「读不到」。
     */
    private fun armBydVehicleProbe(parent: Job) {
        if (!BydVehicleProbe.ENABLED) return
        scope.launch(parent + Dispatchers.IO) {
            try {
                _state.first {
                    it == CarConnectionService.State.CONNECTED || it == CarConnectionService.State.STREAMING
                }
            } catch (e: CancellationException) {
                probeLog("[BydProbe] skipped: session ended before CONNECTED", "W")
                throw e
            }
            val self = coroutineContext[Job]
            runCatching {
                BydVehicleProbe(
                    context = context,
                    sink = { probeLog(it) },
                    shouldAbort = { self?.isActive != true },
                ).run()
            }.onFailure {
                probeLog("[BydProbe] crashed: ${it.javaClass.simpleName}: ${it.message}", "E")
            }
        }
    }

    /** 探针专用上报：不受 `LOG_TOGGLE` 影响，否则手机上关着诊断日志时探针等于没跑。 */
    private fun probeLog(msg: String, level: String = "I") = logWriter.sendUnconditional(msg, level)

    /**
     * 握手完成后再在 IO 线程消费并无条件回传待发崩溃报告：
     * - 延迟到握手成功可避免无手机连接时在 onCreate 提前归档导致报告丢失；
     * - 走 [CarLogWriter.sendUnconditional] 绕过 release 构建默认关闭的日志开关；
     * - 每行附带 [CarCrashHandler.LOG_MARKER]，若回传途中控制链路断开重连，可跨
     *   [CarLogWriter.beginSession] 保留在离线缓冲中。
     */
    private fun flushPendingCrashReport() {
        scope.launch(Dispatchers.IO) {
            val crash = CarCrashHandler.consumePendingCrash() ?: return@launch
            val marker = CarCrashHandler.LOG_MARKER
            logWriter.sendUnconditional("$marker ──── PREVIOUS CRASH REPORT ────", "E")
            crash.lines().forEach { logWriter.sendUnconditional("$marker $it", "E") }
            logWriter.sendUnconditional("$marker ──── END CRASH REPORT ────", "E")
        }
    }

    fun beginConnect(
        host: String,
        port: Int,
        trigger: ConnectTrigger,
        manualAttempt: Boolean = trigger == ConnectTrigger.USER_MANUAL_IP ||
            trigger == ConnectTrigger.USER_EXPLICIT_CONNECT,
    ) {
        if (!allowReconnect(trigger)) return
        if (!manualAttempt) {
            pendingManualEndpoint = null
        }
        val parent = Job()
        withWifiTrackLock {
            connectionScope?.cancel()
            gatewayPollJob?.cancel()
            gatewayPollJob = null
            discoveryJob?.cancel()
            discoveryJob = null
            connectionScope = parent
        }
        scope.launch(parent) {
            adbTracker.startUsbTrack(trackScope())
        }
        armBydVehicleProbe(parent)
        logWriter.sendUnconditional("${AutoReconnectPolicy.LOG_MARKER} start (trigger=${trigger.label}, host=$host)")
        connectToPhone(host, port, force = !trigger.auto, manualAttempt = manualAttempt)
    }

    fun connectManual(host: String, port: Int = Ports.DEFAULT_PORT) {
        // issue #201 评审意见：先过闸门再推进状态，避免出现「状态已 CONNECTING、
        // 却没有连接 Job」的中间态（用户触发一定放行，这里只是不让时序倒置）。
        if (!allowReconnect(ConnectTrigger.USER_MANUAL_IP)) return
        pendingManualEndpoint = ManualEndpoint(host, port).toStorageString()
        _state.value = CarConnectionService.State.CONNECTING
        beginConnect(host, port, ConnectTrigger.USER_MANUAL_IP, manualAttempt = true)
    }

    /**
     * 用户在 CONNECTING 阶段主动取消本次连接：停止所有探测与建连任务并回到 IDLE，
     * 但不写入 `userDisconnected`，不影响后续自动发现或重新连接。
     */
    fun cancelConnect() {
        if (_state.value != CarConnectionService.State.CONNECTING) return
        carLogSend("User cancelled connect")
        pendingManualEndpoint = null
        withWifiTrackLock {
            cancelTrackedJobsLocked()
        }
        reHandshakeInFlight = false
        viewportGate.reset()
        disconnectAllConnections(clearListeners = true)

        wifiReady = false
        vdServerStarted = false
        shizukuMode = false
        handshakeDone = false
        handshakeAllowedPackages = emptySet()
        _phoneLiveDisplayScalingSupported?.value = false
        _livePortraitPackages?.value = emptySet()
        _syncedLauncherOrder?.value = emptyList()
        syncedDefaultStartupPackage = null
        startupAutoLaunchConsumed = false
        sessionAuthToken = ""
        handshakeLifecycleToken = ""
        _phoneName.value = ""
        _foregroundApp.value = null
        _videoReady.value = false
        surfaceWait.reset()
        setStatusMessage(R.string.status_connect_cancelled)
        updateFeedback(ConnectionFeedbackState.Idle)
        _state.value = CarConnectionService.State.IDLE
        scope.launch { updateNotification(R.string.notification_searching) }
    }

    fun trackScope(): CoroutineScope =
        connectionScope?.let { CoroutineScope(it + Dispatchers.Main.immediate) } ?: scope

    @Synchronized
    fun checkAndAdvance() {
        val currentState = _state.value
        val usbReady = adbTracker.usbReady
        carLogSend("checkAndAdvance: state=$currentState wifi=$wifiReady usb=$usbReady vd=$vdServerStarted video=${_videoReady.value}")

        when (currentState) {
            CarConnectionService.State.IDLE -> { /* waiting for user action */ }

            CarConnectionService.State.CONNECTING -> {
                if (wifiReady && (usbReady || shizukuMode)) {
                    carLogSend("All connections ready — connected")
                    _state.value = CarConnectionService.State.CONNECTED
                    setStatusMessage(R.string.status_waiting_video)
                    val available = currentAvailablePackages()
                    val resumed = tryConsumeReconnectResume(available)
                    if (resumed != null) {
                        startupAutoLaunchConsumed = true
                    } else {
                        tryConsumeStartupAutoLaunch(available)
                    }
                } else if (wifiReady && !usbReady && !shizukuMode) {
                    setStatusMessage(R.string.status_waiting_usb)
                } else if (!wifiReady && usbReady) {
                    setStatusMessage(R.string.status_waiting_wifi)
                } else if (!wifiReady && !usbReady) {
                    setStatusMessage(R.string.status_connecting)
                }
            }

            CarConnectionService.State.CONNECTED -> {
                if (_videoReady.value) {
                    carLogSend("Video ready — streaming")
                    _state.value = CarConnectionService.State.STREAMING
                    consecutiveFailures = 0
                    val available = currentAvailablePackages()
                    val resumed = tryConsumeReconnectResume(available)
                    if (resumed != null) {
                        startupAutoLaunchConsumed = true
                    } else {
                        tryConsumeStartupAutoLaunch(available)
                    }
                }
            }

            CarConnectionService.State.STREAMING -> { /* running */ }
        }
    }

    fun startWifiTrack() {
        // issue #201：网络恢复回调也走自动闸门，用户断开后不再重开探测循环。
        // TODO(#204)：available 不恢复是另一条独立缺陷，这里只加抑制，不改恢复语义。
        if (!allowReconnect(ConnectTrigger.AUTO_DISCOVERY)) return
        withWifiTrackLock {
            val trackCoroutineScope = trackScope()
            gatewayPollJob?.cancel()
            val newPollJob = trackCoroutineScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                delay(gatewayPollInitialDelayMsOverride ?: GATEWAY_POLL_INITIAL_DELAY_MS)
                while (isActive && !wifiReady && !handshakeDone && _state.value == CarConnectionService.State.CONNECTING) {
                    val gatewayIp = resolveWifiGatewayIp()
                    if (gatewayIp != null) {
                        carLogSend("WiFi track: trying gateway $gatewayIp")
                        connectToPhone(gatewayIp, Ports.DEFAULT_PORT, force = false)
                    }
                    delay(gatewayPollIntervalMsOverride ?: GATEWAY_POLL_INTERVAL_MS)
                }
            }
            newPollJob.invokeOnCompletion {
                withWifiTrackLock {
                    if (gatewayPollJob === newPollJob) {
                        gatewayPollJob = null
                    }
                }
            }
            gatewayPollJob = newPollJob
            newPollJob.start()

            discoveryJob?.cancel()
            val newDiscoveryJob = trackCoroutineScope.launch(start = CoroutineStart.LAZY) {
                discoverServicesFlow().collect { service ->
                    if (!wifiReady && !handshakeDone && _state.value == CarConnectionService.State.CONNECTING) {
                        carLogSend("WiFi track: mDNS found ${service.host}")
                        connectToPhone(service.host, service.port, force = false)
                    }
                }
            }
            newDiscoveryJob.invokeOnCompletion {
                withWifiTrackLock {
                    if (discoveryJob === newDiscoveryJob) {
                        discoveryJob = null
                    }
                }
            }
            discoveryJob = newDiscoveryJob
            newDiscoveryJob.start()
        }
    }

    private fun resolveWifiGatewayIp(): String? =
        gatewayIpProvider?.invoke() ?: getWifiGatewayIp()

    private fun discoverServicesFlow(): Flow<Discovery.DiscoveredService> =
        discoveryFlowProvider?.invoke() ?: Discovery.discoverServices(context)

    private suspend fun openConnection(host: String, port: Int, connectionScope: CoroutineScope): Connection =
        connectionOpener?.invoke(host, port, connectionScope)
            ?: Connection.connectTls(host, port, CarTlsStore.buildClientTlsConfig(context), connectionScope)

    private fun getWifiGatewayIp(): String? {
        if (carPrefs.devMode) {
            val devIp = carPrefs.devPhoneIp
            if (!devIp.isNullOrBlank()) return devIp
        }
        return WifiGatewayProbe.gatewayIp(context)
    }

    fun connectToPhone(host: String, port: Int, force: Boolean = false, manualAttempt: Boolean = false) {
        val target = ConnectTarget(host, port)
        withWifiTrackLock {
            if (handshakeDone && controlConnection?.isConnected == true) {
                carLogSend("connectToPhone: session active, skipping ($host:$port)")
                return
            }
            if (reHandshakeInFlight) {
                carLogSend("connectToPhone: re-handshake in flight, skipping ($host:$port)")
                return
            }

            // 自动探测（网关轮询 / mDNS）命中当前正在建连的同一目标时直接跳过，避免 3s 轮询
            // 提前打断 10s TCP 握手；显式用户触发（force=true）或切换到新目标则立即抢占。
            val currentJob = connectJob
            if (!force && currentJob?.isActive == true && activeConnectTarget == target) {
                carLogSend("connectToPhone: already connecting to $host:$port, skipping duplicate attempt")
                return
            }

            currentJob?.cancel()
            connectJob = null
            activeConnectTarget = null
            disconnectAllConnections()

            lateinit var newJob: Job
            newJob = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                try {
                    val ctrl = openConnection(host, port, scope)
                    if (!isActive) {
                        ctrl.disconnect()
                        throw CancellationException("connectJob cancelled after TCP connect")
                    }
                    completeControlConnect(ctrl, host, port, manualAttempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    handleControlConnectFailure(host, port, e, manualAttempt)
                }
            }
            newJob.invokeOnCompletion {
                withWifiTrackLock {
                    if (connectJob === newJob) {
                        connectJob = null
                        activeConnectTarget = null
                    }
                }
            }
            connectJob = newJob
            activeConnectTarget = target
            newJob.start()
        }
    }

    /**
     * 完成已建立的控制通道握手与激活：先同步入队 HANDSHAKE_REQUEST，再对外暴露
     * [controlConnection]、启动读写并输出连接日志；若握手入队返回 false，则走建连失败路径。
     */
    internal suspend fun completeControlConnect(
        ctrl: Connection,
        host: String,
        port: Int,
        manualAttempt: Boolean = false,
    ) {
        var pendingCtrl: Connection? = ctrl
        try {
            phoneHost = host

            ctrl.onDisconnect { scope.launch { handleDisconnect() } }
            ctrl.onFrames(Channel.CONTROL) { handleControlFrame(it) }
            val sessionGen = advanceMediaSessionGeneration()
            ctrl.onFrames(Channel.DATA) { handleDataFrame(it, sessionGen) }

            val displayMetrics = context.resources.displayMetrics
            val vp = CarViewport.size(displayMetrics.widthPixels, displayMetrics.heightPixels, displayMetrics.density)
            val viewportWidth = vp.first
            val viewportHeight = vp.second
            // 先将 HANDSHAKE_REQUEST 同步入队，再暴露 controlConnection、启动读写并打连接日志，
            // 避免离线 CarLog 回放抢占写队列槽位；入队失败走建连失败路径，绝不置 handshakeDone=true。
            if (!sendHandshake(ctrl, viewportWidth, viewportHeight, displayMetrics.densityDpi)) {
                throw IOException("HANDSHAKE_REQUEST enqueue failed")
            }

            controlConnection = ctrl
            pendingCtrl = null
            handshakeDone = true
            updatePairingSasIfUnpinned(ctrl)

            ctrl.onLog { msg -> carLogSend("ControlConn: $msg") }
            ctrl.start()
            carLogSend("Control connected to $host:$port — handshake sent")

            withContext(Dispatchers.Main) { updateNotification(R.string.notification_connected) }
        } catch (e: CancellationException) {
            pendingCtrl?.clearDisconnectListener()
            pendingCtrl?.disconnect()
            throw e
        } catch (e: Exception) {
            pendingCtrl?.clearDisconnectListener()
            pendingCtrl?.disconnect()
            handleControlConnectFailure(host, port, e, manualAttempt)
        }
    }

    private fun handleControlConnectFailure(
        host: String,
        port: Int,
        e: Exception,
        manualAttempt: Boolean = false,
    ) {
        carLogSend("WiFi connect failed ($host:$port): ${e.message}")
        if (handshakeDone) {
            handleDisconnect()
        } else {
            withWifiTrackLock {
                disconnectAllConnections(clearListeners = true)
                connectJob = null
                activeConnectTarget = null
                if (manualAttempt) {
                    // 手动 IP 连接不启 Wi-Fi 轮询，握手前失败必须取消父作用域并回到 IDLE
                    // 给出失败提示；自动发现（manualAttempt=false）保持 CONNECTING，让
                    // 3s 探测循环继续重试。
                    connectionScope?.cancel()
                    connectionScope = null
                }
            }
            if (manualAttempt) {
                pendingManualEndpoint = null
                setFailureFeedback(R.string.status_manual_connect_failed, ConnectionFailureKind.CONNECTION, host)
                _state.value = CarConnectionService.State.IDLE
                scope.launch { updateNotification(R.string.notification_searching) }
            }
        }
    }

    private fun updatePairingSasIfUnpinned(ctrl: Connection) {
        if (!ctrl.isTls) {
            _pairingSasCode?.value = null
            return
        }
        val peerFp = ctrl.peerCertificateFingerprint
        if (peerFp != null && !CarTlsStore.isTrustedPhone(context, peerFp)) {
            _pairingSasCode?.value = ctrl.pairingSasCode
        } else {
            _pairingSasCode?.value = null
        }
    }

    private fun pinPhoneCertificateIfTls(deviceName: String) {
        val peerFp = controlConnection?.takeIf { it.isTls }?.peerCertificateFingerprint
        if (peerFp != null) {
            CarTlsStore.pinPhone(context, peerFp, deviceName)
        }
    }

    private fun sendHandshake(ctrl: Connection, widthPx: Int, heightPx: Int, dpi: Int): Boolean {
        // issue #202 A：行车端只负责把「用户设置」原样下发；越界/非法值在这里就拒绝，
        // 不要交给 coerceDpiOverride 夹到边界 —— 那正是 issue #202 现场 `@480dpi` 的来源
        // （手滑输入 560 → UI 夹成 480 → 每次重连都按 480 建屏）。
        val storedDpi = carPrefs.startupDpi
        val dpiOverride = storedDpi.takeIf {
            it == SettingsFormat.DPI_AUTO ||
                it in VdDeployArgs.DPI_OVERRIDE_MIN..VdDeployArgs.DPI_OVERRIDE_MAX
        } ?: SettingsFormat.DPI_AUTO
        if (dpiOverride != storedDpi) {
            carLogSend(
                "W: startupDpi=$storedDpi 非法（只接受 0 或 " +
                    "${VdDeployArgs.DPI_OVERRIDE_MIN}..${VdDeployArgs.DPI_OVERRIDE_MAX}），本次按 Auto 下发",
            )
        }
        val handshake = buildHandshakeRequest(
            context = context,
            screenWidth = widthPx,
            screenHeight = heightPx,
            screenDpi = dpi,
            targetFps = targetFps,
            dpiOverride = dpiOverride,
            bitrate = carPrefs.startupBitrate,
            audioEnabled = carPrefs.audioEnabled,
            // issue #337：文本输入桥开关随握手下发，改动在下次连接/重握手生效。
            textInputEnabled = carPrefs.textInputEnabled,
            // issue #153 PB：与 startupDpi 同范式，握手构造时读取，切档在下一次
            // 连接 / 旋转重握手生效，绝不触发会话内 VD resize。
            vdAreaTier = carPrefs.vdAreaTier,
        )
        return ctrl.sendControl(ControlMsg.HANDSHAKE_REQUEST, handshake.encode())
    }

    private fun connectVideoAndInput(host: String) {
        val authToken = sessionAuthToken
        if (!VdSessionAuth.isValidAuthToken(authToken)) {
            carLogSend("Session auth token missing or invalid — refusing to connect video/input (fail-closed)", "E")
            handleDisconnect()
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                carLogSend("Connecting video (${Ports.VIDEO_PORT}) and input (${Ports.INPUT_PORT}) with session auth...")

                val videoDef = async { Connection.connectAuthenticated(host, Ports.VIDEO_PORT, authToken, scope) }
                val inputDef = async { Connection.connectAuthenticated(host, Ports.INPUT_PORT, authToken, scope) }

                val video = videoDef.await()
                videoConnection = video
                video.onLog { msg -> carLogSend("VideoConn: $msg") }
                video.onDisconnect { scope.launch { handleDisconnect() } }
                video.onFrames(Channel.VIDEO) { handleVideoFrame(it) }
                video.start(enableHeartbeat = false)
                carLogSend("Video connection established")

                val input = inputDef.await()
                inputConnection = input
                input.onLog { msg -> carLogSend("InputConn: $msg") }
                input.onDisconnect { scope.launch { handleDisconnect() } }
                input.start(enableHeartbeat = false)
                carLogSend("Input connection established — all 3 connections ready")

                wifiReady = true
                checkAndAdvance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                carLogSend("Failed to connect video/input: ${e.message}")
                handleDisconnect()
            }
        }
    }

    private fun connectAudioIfEnabled(host: String) {
        if (!carShouldConnectAudio(carPrefs.audioEnabled, _phoneAudioSupported.value)) {
            carLogSend(
                "Audio: not connecting — enabled=${carPrefs.audioEnabled} " +
                    "phoneSupported=${_phoneAudioSupported.value}",
            )
            return
        }
        val authToken = sessionAuthToken
        if (!VdSessionAuth.isValidAuthToken(authToken)) {
            carLogSend("Audio: session auth token missing or invalid — not connecting (fail-closed)", "W")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                carLogSend("Audio: connecting to ${Ports.AUDIO_PORT} with session auth...")
                val audio = Connection.connectAuthenticated(host, Ports.AUDIO_PORT, authToken, scope)
                audioConnection = audio
                audio.onLog { msg -> carLogSend("AudioConn: $msg") }
                audio.onDisconnect {
                    carLogSend("Audio: connection lost — stopping playback (video unaffected)", "W")
                    if (audioConnection === audio) {
                        submitAudioLifecycle(audioExecutor) { audioPlayer.stop() }
                    }
                }
                audio.onFrames(Channel.AUDIO) { handleAudioFrame(it) }
                audio.start(enableHeartbeat = false)
                submitAudioLifecycle(audioExecutor) {
                    if (audio.isConnected) {
                        audioPlayer.start()
                        carLogSend("Audio: connection established — playback started")
                    } else {
                        carLogSend("Audio: 9640 dropped before playback started — not starting", "W")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                carLogSend("Audio: connect failed (video unaffected): ${e.message}", "W")
                submitAudioLifecycle(audioExecutor) { audioPlayer.stop() }
                audioConnection = null
            }
        }
    }

    private fun handleAudioFrame(frame: FrameCodec.Frame) {
        try {
            when (frame.messageType) {
                AudioMsg.CONFIG -> audioPlayer.configure(AudioPayload.decodeConfig(frame.payload))
                AudioMsg.FRAME -> audioPlayer.onFrame(AudioPayload.decodeFrame(frame.payload))
                else -> carLogSend("Audio: unknown messageType=0x${Integer.toHexString(frame.messageType.toInt() and 0xFF)}", "W")
            }
        } catch (e: Exception) {
            carLogSend("Audio: frame decode failed: ${e.message}", "W")
        }
    }

    private fun handleVideoFrame(frame: FrameCodec.Frame) {
        val isConfig = frame.messageType == VideoMsg.CONFIG
        videoFrameCount++
        if (isConfig || videoFrameCount % 60 == 0L) {
            carLogSend("Video ${if (isConfig) "CONFIG" else "FRAME"} size=${frame.payload.size} total=$videoFrameCount")
        }

        // issue #198：收到帧只证明手机在发流，不证明车机有可见输出。此前这里「收到非 CONFIG
        // 帧即 ready」，于是 SurfaceView 不可见（用户在主页）、解码器从未启动的会话也会报
        // `Video ready — streaming`，整段零画面。现在必须解码器在跑 + Surface 有效 +
        // 当前 Surface 上真的渲染过帧，才允许推进到 STREAMING。
        if (!_videoReady.value && !isConfig) {
            if (!tryMarkVideoReady()) {
                surfaceWait.onNotReady(SystemClock.elapsedRealtime())?.let { waitedSec ->
                    // mirrorVisible（issue #229）：首连等 Surface 时的真正归因 —— 壳层停在
                    // HOME 页（false）意味着 surfaceCreated 只能等用户点应用磁贴触发。
                    carLogSend(
                        "[Video] waiting for surface ${waitedSec}s " +
                            "(decoderRunning=${videoDecoder.isRunning} " +
                            "surfaceValid=${videoDecoder.outputSurfaceValid} " +
                            "renderedOnSurface=${videoDecoder.framesRenderedOnSurface} " +
                            "mirrorVisible=$mirrorScreenVisible)",
                        "W",
                    )
                }
            }
        }
        videoDecoder.onFrameReceived(isConfig, frame.payload)
    }

    /**
     * 就绪判定的唯一入口（issue #198 / #200）。
     *
     * 两个触发源共用它：
     *  - 收帧路径（[handleVideoFrame]）—— 码流正常时的常规采样；
     *  - 解码器「首帧真正上屏」回调（[onFirstFrameRenderedOnSurface]）—— 首帧渲染后码流
     *    停住（#200 的 6 秒停滞）时，收帧路径再也采样不到，必须由这条事件把 `videoReady`
     *    翻过来，否则 UI 会被「等待视频」遮罩一直盖住。
     *
     * 判定本身是一次性的（`_videoReady` 已 true 时直接返回），不会形成轮询。
     *
     * @return true 表示已就绪（含本次翻转）。
     */
    private fun tryMarkVideoReady(): Boolean {
        if (_videoReady.value) return true
        if (!RenderPipelinePolicy.canEnterStreaming(
                decoderRunning = videoDecoder.isRunning,
                outputSurfaceValid = videoDecoder.outputSurfaceValid,
                framesRenderedOnSurface = videoDecoder.framesRenderedOnSurface,
            )
        ) {
            return false
        }
        _videoReady.value = true
        clearVideoRecoveryAlert()
        updateFeedback(ConnectionFeedbackState.Idle)
        surfaceWait.reset()
        carLogSend("Video pipeline live — decoded output is visible on the bound surface")
        checkAndAdvance()
        return true
    }

    /**
     * 解码器首帧真正上屏（issue #200）。
     *
     * 由 [VideoDecoder.onFirstFrameOnSurface] 在喂帧线程、持有 codecLock 时回调，
     * 这里只做一次轻量投递，把日志与状态机工作挪回 service scope。
     */
    fun onFirstFrameRenderedOnSurface() {
        if (_videoReady.value) return
        scope.launch { tryMarkVideoReady() }
    }

    private fun handleControlFrame(frame: FrameCodec.Frame) {
        when (frame.messageType) {
            ControlMsg.HANDSHAKE_RESPONSE -> {
                val response = HandshakeResponse.decode(frame.payload)
                _pairingSasCode?.value = null
                pinPhoneCertificateIfTls(response.deviceName)
                carLogSend("Handshake OK: ${response.deviceName} jarPath=${response.vdServerJarPath} connMethod=${response.connectionMethod} vdDpi=${response.vdDpi}")
                _phoneName.value = response.deviceName
                _phoneAudioSupported.value = phoneSupportsAudio(response.supportedFeatures)
                _phoneTextInputSupported.value = phoneSupportsTextInput(response.supportedFeatures)
                _phoneNavigationSupported.value = phoneSupportsNavigation(response.supportedFeatures)
                _phoneLiveDisplayScalingSupported?.value = phoneSupportsLiveDisplayScaling(response.supportedFeatures)
                _livePortraitPackages?.value = emptySet()
                _navigationState.value = null
                _textInputState.value = TextInput.STATE_UNSUPPORTED
                _foregroundApp.value = null
                carLogSend(
                    "Peer features=0x${response.supportedFeatures.toString(16)} " +
                        "audioSupported=${_phoneAudioSupported.value} " +
                        "textInputSupported=${_phoneTextInputSupported.value}",
                )

                vdWidth = sanitizePeerDimension(response.displayWidth, vdWidth)
                vdHeight = sanitizePeerDimension(response.displayHeight, vdHeight)
                _vdSize?.value = vdWidth to vdHeight
                val manualEndpointToRemember = pendingManualEndpoint
                if (manualEndpointToRemember != null) {
                    pendingManualEndpoint = null
                    persistManualEndpoint(manualEndpointToRemember)
                }
                handshakeVdDpi = response.vdDpi
                // issue #21：建屏恢复的白名单随握手响应到达，供随后的 ADB 部署拼进 argv。
                handshakeAllowedPackages = response.allowedPackages
                sessionAuthToken = response.sessionAuthToken
                handshakeLifecycleToken = response.lifecycleToken
                carLogSend(
                    "Handshake allowlist: " + if (response.allowedPackages.isEmpty()) {
                        "not handed down (recents restore unfiltered)"
                    } else {
                        "${response.allowedPackages.size} apps (recents restore bounded)"
                    } + ", sessionAuth=${if (VdSessionAuth.isValidAuthToken(sessionAuthToken)) "configured" else "MISSING"}",
                )
                // issue #202 评审第 2 条：设置页要显示"实际生效值 / 视口上限"，
                // 两者都从这次握手响应里取（不新增协议）。
                _effectiveVdDpi.value = response.vdDpi
                _effectiveVdSafeMaxDpi.value = VideoConfig.maxSafeDpi(vdWidth, vdHeight)
                vdServerJarSha256 = response.vdServerJarSha256
                if (response.vdServerJarPath.isNotEmpty()) {
                    try {
                        vdServerJarPath = VdDeploy.sanitizeJarPath(response.vdServerJarPath)
                    } catch (e: IllegalArgumentException) {
                        carLogSend("ERROR: Rejected untrusted vdServerJarPath from peer: ${e.message}", "E")
                        vdServerJarPath = response.vdServerJarPath // 保留非法值让 VdServerDeployer fail-closed 拒绝启动
                    }
                }

                handshakeDone = true
                flushPendingCrashReport()
                if (response.connectionMethod == CONNECTION_METHOD_SHIZUKU) {
                    shizukuMode = true
                    carLogSend("Shizuku mode — phone will deploy VD server, waiting for VD_PORTS_BOUND")
                } else {
                    if (adbTracker.isAdbAvailable() && !vdServerStarted) {
                        carLogSend("ADB available at handshake — deploying VD server")
                        deployVdServer()
                    } else if (!vdServerStarted) {
                        carLogSend("Handshake OK — attempting deploy/fallback to phone")
                        deployVdServer()
                    }
                }
            }
            ControlMsg.VD_PORTS_BOUND -> {
                carLogSend("VD ports bound — connecting video and input directly to VD server")
                val host = phoneHost
                if (host != null) {
                    connectVideoAndInput(host)
                    connectAudioIfEnabled(host)
                } else {
                    carLogSend("ERROR: phoneHost is null when VD_PORTS_BOUND received")
                }
            }
            ControlMsg.APP_STARTED -> {
                // issue #527：VD 前台应用（payload 同 VdLifecycle.MSG_APP_FOREGROUND）；坏帧只丢并留痕。
                val state = VdLifecycle.decodeForegroundApp(frame.payload)
                if (state == null) {
                    carLogSend("Malformed APP_STARTED ignored (len=${frame.payload.size})", "W")
                } else {
                    _foregroundApp.value = state.packageName
                    carLogSend("Foreground app=${state.packageName ?: "<none>"}")
                }
            }
            ControlMsg.VD_STACK_EMPTY -> {
                carLogSend("VD stack empty — switching to home")
                pendingReconnectSnapshot = null
                _foregroundApp.value = null
                _vdStackEmpty.tryEmit(Unit)
            }
            ControlMsg.TEXT_INPUT_STATE -> {
                // issue #337：手机端文本桥状态（1 字节 0/1/2）；非法帧只丢并留痕
                try {
                    val state = TextInput.decodeState(frame.payload)
                    _textInputState.value = state
                    carLogSend("Text input state=$state")
                } catch (e: IllegalArgumentException) {
                    carLogSend("Malformed TEXT_INPUT_STATE ignored: ${e.message}", "W")
                }
            }
            ControlMsg.PHONE_SCREEN_STATE -> {
                // issue #345：手机端黑遮罩实际状态（1 字节 0=隐藏 1=显示）；坏帧只丢并留痕。
                try {
                    val hidden = PhoneScreenState.decodeHidden(frame.payload)
                    onPhoneScreenHidden(hidden)
                    carLogSend("Phone screen state=${if (hidden) "hidden" else "visible"}")
                } catch (e: IllegalArgumentException) {
                    carLogSend("Malformed PHONE_SCREEN_STATE ignored: ${e.message}", "W")
                }
            }
        }
    }

    internal fun handleDataFrame(frame: FrameCodec.Frame, sessionGen: Long = mediaSessionGeneration) {
        when (frame.messageType) {
            DataMsg.APP_LIST -> appListReceiver.onAppList(frame.payload, scope)
            DataMsg.MEDIA_METADATA -> {
                try {
                    val metadata = MediaMetadata.decode(frame.payload)
                    if (!applyMediaMetadataIfCurrent(sessionGen, metadata)) {
                        carLogSend("Stale MEDIA_METADATA ignored (gen=$sessionGen)", "W")
                    }
                } catch (e: ProtocolDecodeException) {
                    carLogSend("Malformed MEDIA_METADATA ignored: ${e.message}", "W")
                }
            }
            DataMsg.MEDIA_PLAYBACK_STATE -> {
                try {
                    val state = PlaybackState.decode(frame.payload)
                    if (!applyPlaybackStateIfCurrent(sessionGen, state)) {
                        carLogSend("Stale MEDIA_PLAYBACK_STATE ignored (gen=$sessionGen)", "W")
                    }
                } catch (e: ProtocolDecodeException) {
                    carLogSend("Malformed MEDIA_PLAYBACK_STATE ignored: ${e.message}", "W")
                }
            }
            DataMsg.NAVIGATION_STATE -> {
                try {
                    val nav = NavigationState.decode(frame.payload)
                    if (!applyNavigationStateIfCurrent(sessionGen, nav)) {
                        carLogSend("Stale NAVIGATION_STATE ignored (gen=$sessionGen)", "W")
                    }
                } catch (e: ProtocolDecodeException) {
                    carLogSend("Malformed NAVIGATION_STATE ignored: ${e.message}", "W")
                }
            }
            DataMsg.APP_UNINSTALLED -> appListReceiver.onAppUninstalled(frame.payload)
            DataMsg.APP_INFO_DATA -> appListReceiver.onAppInfoData(frame.payload)
            DataMsg.PHONE_STATUS -> {
                // issue #151：手机电量。坏帧只丢这一条并留痕，绝不能把 data reader 打断
                // （与 docs/protocol.md 的「Decoding contract」一致）。
                try {
                    val status = PhoneStatus.decode(frame.payload)
                    carLogSend("phone status level=${status.level} charging=${status.charging} temp=${status.temperatureC}")
                    onPhoneStatus(status)
                } catch (e: ProtocolDecodeException) {
                    carLogSend("Malformed PHONE_STATUS ignored: ${e.message}", "W")
                }
            }
            DataMsg.LOG_TOGGLE -> {
                val enabled = frame.payload.isNotEmpty() && frame.payload[0].toInt() == 1
                logWriter.setEnabled(enabled)
                videoDecoder.debugFrameStats = enabled
                onLogToggle(enabled)
                carLogSend("Logging ${if (enabled) "enabled" else "disabled"} by phone")
            }
            DataMsg.LAUNCHER_CONFIG -> handleLauncherConfigFrame(frame.payload)
        }
    }

    private fun handleLauncherConfigFrame(payload: ByteArray) {
        try {
            val config = LauncherConfigMessage.decode(payload)
            _syncedLauncherOrder?.value = config.orderedPackages
            syncedDefaultStartupPackage = config.defaultStartupPackage
            carLogSend(
                "Synced launcher config: order=${config.orderedPackages.size} " +
                    "defaultStartup=${config.defaultStartupPackage ?: "<none>"}",
            )
            tryConsumeStartupAutoLaunch(currentAvailablePackages())
        } catch (e: ProtocolDecodeException) {
            carLogSend("Malformed LAUNCHER_CONFIG ignored: ${e.message}", "W")
        }
    }

    fun onCarViewportChanged(widthPx: Int, heightPx: Int, dpi: Int) {
        val dm = context.resources.displayMetrics
        val vp = CarViewport.size(widthPx, heightPx, dm.density)
        val st = _state.value
        val sessionReady = st == CarConnectionService.State.STREAMING ||
            st == CarConnectionService.State.CONNECTED ||
            (st == CarConnectionService.State.CONNECTING && reHandshakeInFlight)
        viewportGate.onViewportChanged(
            candidate = ViewportRehandshakeGate.Target(vp.first, vp.second, dpi),
            appliedWidth = vdWidth,
            appliedHeight = vdHeight,
            sessionReady = sessionReady,
        )
    }

    suspend fun rehandshakeForBlackScreen() {
        val ctrl = controlConnection
        if (ctrl == null || !ctrl.isConnected) {
            carLogSend("[BLACK] control link gone, cannot re-handshake", "W")
            return
        }
        if (_state.value != CarConnectionService.State.STREAMING && _state.value != CarConnectionService.State.CONNECTED) return
        carLogSend("[BLACK] re-handshake at current viewport ${vdWidth}x$vdHeight")
        rehandshakeOnExistingControl(ctrl, vdWidth, vdHeight, carPrefs.startupDpi)
    }

    fun handleSustainedBlackScreen() {
        val sessionAlive = (_state.value == CarConnectionService.State.STREAMING || _state.value == CarConnectionService.State.CONNECTED) &&
            handshakeDone
        if (!sessionAlive || reHandshakeInFlight || blackScreenRecoveryInFlight) return
        if (blackScreenRebuilds < CarConnectionService.MAX_BLACK_SCREEN_REBUILDS) {
            blackScreenRebuilds++
            blackScreenRecoveryInFlight = true
            carLogSend("[BLACK] requesting VD rebuild via re-handshake (rebuild $blackScreenRebuilds/${CarConnectionService.MAX_BLACK_SCREEN_REBUILDS} this session)", "W")
            scope.launch(Dispatchers.IO) {
                try {
                    rehandshakeForBlackScreen()
                } catch (e: Exception) {
                    carLogSend("[BLACK] rebuild failed: ${e.message}", "E")
                } finally {
                    blackScreenRecoveryInFlight = false
                }
            }
        } else {
            carLogSend(
                "[BLACK] rebuild limit reached ($blackScreenRebuilds/" +
                    "${CarConnectionService.MAX_BLACK_SCREEN_REBUILDS}) — surfacing manual recovery",
                "W",
            )
            _videoRecoveryAlert.value = VideoRecoveryAlert(
                rebuildCount = blackScreenRebuilds,
                maxRebuilds = CarConnectionService.MAX_BLACK_SCREEN_REBUILDS,
            )
        }
    }

    /** 驾驶员点击「继续观看」：仅关闭黑屏恢复卡片，不断开当前会话。 */
    fun dismissVideoRecoveryAlert() {
        clearVideoRecoveryAlert()
    }

    /** 兼容纯 JVM 反射构造的单测实例（未跑字段初始化器时 `_videoRecoveryAlert` 可能为 null）。 */
    private fun clearVideoRecoveryAlert() {
        val alertFlow: MutableStateFlow<VideoRecoveryAlert?>? = _videoRecoveryAlert
        alertFlow?.value = null
    }

    /**
     * 驾驶员在黑屏恢复卡片点击「重新连接」：清除告警并归零自动重建计数，
     * 控制通道存活时发起重握手重建，否则走完整用户重连流程。
     */
    fun reconnectForBlackScreen() {
        clearVideoRecoveryAlert()
        blackScreenRebuilds = 0
        val ctrlAlive = controlConnection?.isConnected == true
        val sessionAlive = _state.value == CarConnectionService.State.STREAMING ||
            _state.value == CarConnectionService.State.CONNECTED
        val canRehandshake = ctrlAlive && sessionAlive
        val recoveryIdle = !reHandshakeInFlight && !blackScreenRecoveryInFlight
        if (canRehandshake && recoveryIdle) {
            blackScreenRecoveryInFlight = true
            carLogSend("[BLACK] user requested reconnect via re-handshake (rebuilds reset to 0)")
            scope.launch(Dispatchers.IO) {
                try {
                    rehandshakeForBlackScreen()
                } catch (e: Exception) {
                    carLogSend("[BLACK] manual reconnect re-handshake failed: ${e.message}", "E")
                } finally {
                    blackScreenRecoveryInFlight = false
                }
            }
        } else {
            carLogSend("[BLACK] user requested reconnect via full connection (rebuilds reset to 0)")
            startConnection(ConnectTrigger.USER_RECONNECT)
        }
    }

    private suspend fun rehandshakeOnExistingControl(
        ctrl: Connection,
        newVpW: Int,
        newVpH: Int,
        dpi: Int,
    ) {
        reHandshakeInFlight = true
        try {
            rehandshakeOnExistingControlLocked(ctrl, newVpW, newVpH, dpi)
        } finally {
            reHandshakeInFlight = false
            viewportGate.onRehandshakeFinished()
        }
    }

    internal suspend fun rehandshakeOnExistingControlLocked(
        ctrl: Connection,
        newVpW: Int,
        newVpH: Int,
        dpi: Int,
    ) {
        withWifiTrackLock {
            cancelTrackedJobsLocked()
        }

        videoConnection?.clearDisconnectListener()
        inputConnection?.clearDisconnectListener()
        audioConnection?.clearDisconnectListener()
        videoConnection?.disconnect()
        videoConnection = null
        inputConnection?.disconnect()
        inputConnection = null

        val audio = audioConnection
        audioConnection = null
        submitAudioTeardown(audioExecutor, stop = { audioPlayer.stop() }, disconnect = { audio?.disconnect() })

        videoDecoder.resetBlackScreenState()

        _videoReady.value = false
        surfaceWait.reset()
        wifiReady = false
        vdServerStarted = false
        handshakeDone = false
        // issue #21：新一次建 VD 前先清空，等本次握手响应重新给集合（重握手同样适用）。
        handshakeAllowedPackages = emptySet()
        sessionAuthToken = ""
        handshakeLifecycleToken = ""
        vdWidth = newVpW
        vdHeight = newVpH
        _vdSize?.value = vdWidth to vdHeight
        _state.value = CarConnectionService.State.CONNECTING
        setStatusMessage(R.string.status_starting_vd)

        // issue #22：旧引擎的 exec app_process 长期占用这条 TCP ADB 流，kill 后 socket
        // 半死但 isConnected 仍可能为 true；直接复用会让部署快速失败并等 60s 生命周期
        // 超时（实车黑屏 79s）。这里先丢弃半死控制器，再让既有跟踪逻辑重建并触发部署。
        // 注意用服务级 scope：上面的 connectionScope 已在本函数开头 cancel，挂在它上面
        // 的协程不会启动，重建也就不会发生。
        if (shouldRebuildAdbOnRehandshake(adbTracker.adbController != null)) {
            adbTracker.resetAdbController()
            adbTracker.startUsbTrack(scope)
        }

        try {
            if (!sendHandshake(ctrl, newVpW, newVpH, dpi)) {
                carLogSend("Re-handshake send failed: HANDSHAKE_REQUEST enqueue rejected", "W")
                handleDisconnect()
            }
        } catch (e: Exception) {
            carLogSend("Re-handshake send failed: ${e.message}")
            handleDisconnect()
        }
    }

    // ─── 文本输入桥发送（issue #337）───

    fun sendTextCommit(text: String): Boolean = touchSender.sendTextCommit(text)

    fun sendTextDelete(count: Int): Boolean = touchSender.sendTextDelete(count)

    fun sendTextEditorAction(action: Int): Boolean = touchSender.sendTextEditorAction(action)

    fun disconnectAllConnections(clearListeners: Boolean = false) {
        if (clearListeners) {
            videoConnection?.clearDisconnectListener()
            inputConnection?.clearDisconnectListener()
            controlConnection?.clearDisconnectListener()
            audioConnection?.clearDisconnectListener()
        }
        videoConnection?.disconnect()
        videoConnection = null
        inputConnection?.disconnect()
        inputConnection = null
        controlConnection?.disconnect()
        controlConnection = null
        _pairingSasCode?.value = null

        val audio = audioConnection
        audioConnection = null
        submitAudioTeardown(audioExecutor, stop = { audioPlayer.stop() }, disconnect = { audio?.disconnect() })
    }

    @Suppress("LongMethod", "ReturnCount")
    fun handleDisconnect(scheduleAutoRetry: Boolean = true) {
        if (!teardownGuard.compareAndSet(false, true)) {
            carLogSend("handleDisconnect: already tearing down this generation — ignoring re-entry", "W")
            return
        }
        carLogSend("handleDisconnect — state=${_state.value} usb=${adbTracker.usbReady} wifi=$wifiReady")
        captureReconnectSnapshotBeforeClear()
        withWifiTrackLock {
            cancelTrackedJobsLocked()
        }
        reHandshakeInFlight = false
        viewportGate.reset()

        stopDecoderAsync()
        appListReceiver.reset()

        if (adbTracker.adbController?.isConnected != true) {
            adbTracker.adbController?.disconnect()
            adbTracker.adbController = null
        }
        disconnectAllConnections(clearListeners = true)

        _phoneName.value = ""
        _phoneTextInputSupported.value = false
        (_phoneNavigationSupported as MutableStateFlow<Boolean>?)?.value = false
        _phoneLiveDisplayScalingSupported?.value = false
        _livePortraitPackages?.value = emptySet()
        _syncedLauncherOrder?.value = emptyList()
        syncedDefaultStartupPackage = null
        startupAutoLaunchConsumed = false
        _textInputState.value = TextInput.STATE_UNSUPPORTED
        _foregroundApp.value = null
        _videoReady.value = false
        clearVideoRecoveryAlert()
        surfaceWait.reset()
        videoFrameCount = 0
        touchSender.resetCounters()
        wifiReady = false
        vdServerStarted = false
        handshakeDone = false
        // issue #21：白名单属于会话态，断开后清掉，避免下一台手机沿用旧集合。
        handshakeAllowedPackages = emptySet()
        sessionAuthToken = ""
        handshakeLifecycleToken = ""
        // issue #151：电量属于会话态，断开后必须回到 `—`，否则会显示上一台手机的旧值。
        // issue #245-B：DATA 帧由 reader 线程直接回调 handleDataFrame（:470），与这里的
        // Main 收尾存在理论先后竞争 —— 旧会话最后一帧 PHONE_STATUS 可能在本次 null 之后
        // 才落盘，表现为启动页短暂显示上一台手机电量。窗口只在「断开瞬间恰好有电量帧」时
        // 成立，且下一次上报 / 新会话首帧会覆盖。彻底修需要把整条 DATA 派发串行化
        // （session generation），与 media 状态「断开未清」同源，留到统一的「断开态清理」
        // 重构一起做；本单不引入局部守卫（无单测可钉住时序）。
        onPhoneStatus(null)
        pendingManualEndpoint = null
        // 断连立即清空媒体元数据与播放状态，并递增会话代际，防止旧连接迟到帧回写陈旧曲目。
        clearMediaStateOnDisconnect()
        adbTracker.resetAdbReadiness()
        if (adbTracker.adbController?.isConnected == true) adbTracker.usbReady = true

        if (carPrefs.userDisconnected) {
            _state.value = CarConnectionService.State.IDLE
            updateFeedback(ConnectionFeedbackState.Idle)
            adbTracker.usbReady = false
            carLogSend("User disconnect — idle (persisted)")
            scope.launch { updateNotification(R.string.notification_searching) }
            return
        }

        _state.value = CarConnectionService.State.IDLE

        if (adbTracker.noAdbCount >= 3) {
            if (carPrefs.devMode) {
                setFailureFeedback(R.string.status_no_wireless_adb, ConnectionFailureKind.WIRELESS)
                carLogSend(
                    "Wireless debugging unavailable after ${adbTracker.noAdbCount} attempts — stopping reconnect.",
                )
                scope.launch { updateNotification(R.string.notification_searching) }
            } else {
                setFailureFeedback(R.string.status_no_adb, ConnectionFailureKind.CONNECTION)
                carLogSend(
                    "No ADB after ${adbTracker.noAdbCount} attempts — stopping reconnect. Plug phone into car USB.",
                )
                scope.launch { updateNotification(R.string.plug_phone_usb) }
            }
            return
        }

        carLogSend("Connection lost — will reconnect")
        if (!scheduleAutoRetry) return

        scope.launch {
            consecutiveFailures++
            val backoffMs = CarConnectionService.reconnectBackoffMs(consecutiveFailures)
            carLogSend("Reconnect backoff: ${backoffMs}ms (failures=$consecutiveFailures)")
            delay(backoffMs)
            // 抑制判定收敛到 startConnection 的单一闸门（issue #201），这里不再重复读标志。
            if (_state.value == CarConnectionService.State.IDLE) {
                startConnection(ConnectTrigger.AUTO_RETRY)
            }
        }
    }

    fun disconnectFromPhone() {
        carLogSend("User disconnect — will not auto-reconnect")
        pendingReconnectSnapshot = null
        (_explicitDisconnectEvent as MutableSharedFlow<Unit>?)?.tryEmit(Unit)
        carPrefs.userDisconnected = true
        // issue #201：记下断开时刻，作为自动重连的冷却起点（用户点重连时清零）。
        lastUserDisconnectAtMs = SystemClock.elapsedRealtime()
        scope.launch(Dispatchers.IO) {
            try {
                controlConnection?.sendControl(ControlMsg.DISCONNECT)
            } catch (_: Exception) {}
            // issue #183：显式走统一拆除路径，不再依赖 Connection.performTeardown 的
            // disconnectListener 副作用 —— 该连接此前若已 disconnect 过（connected 的
            // CAS 失败），listener 就不会再回调，`_state` 会停在 STREAMING、三处 Job
            // 仍 active，而 userDisconnected 又抑制了自动重连，表现为「必须杀后台」。
            // handleDisconnect() 自带 teardownGuard 防重入，并发路径同样会推到 IDLE。
            //
            // 拆除必须回到 service scope（Main）执行：handleDisconnect 内读写的
            // connectionScope/connectJob/discoveryJob/blackScreenRebuilds 都不是
            // volatile，既有口径是 Main（listener 也是 scope.launch{}），
            // 直接在 IO 上调会把它们变成跨线程竞争。
            scope.launch { handleDisconnect() }
        }
    }

    /**
     * 用户点「重新连接」（issue #183）：复用 [startConnection] 的完整启动流程 ——
     * 它会取消旧 Job、重置 teardownGuard、清除 userDisconnected 与冷却并置
     * CONNECTING。仅在 IDLE 等非会话态可用（STREAMING/CONNECTED 时 [startConnection]
     * 自身会直接返回）。
     *
     * issue #201：`USER_RECONNECT` 是**唯一**被允许清除 `userDisconnected` 的自动态之外
     * 的入口之一（另两个是手填 IP 与显式 CONNECT intent），因此这里绝不能把 trigger
     * 误写成 AUTO_*，否则按钮会看起来「按了没反应」。
     */
    fun reconnect() {
        carLogSend("User requested reconnect")
        startConnection(ConnectTrigger.USER_RECONNECT)
    }

    /**
     * 在已连接态应用需重连生效的设置项：不置 `userDisconnected`，主动拆掉当前会话后立即按
     * [ConnectTrigger.USER_RECONNECT] 重新发起连接。
     */
    fun applySettingsAndReconnect() {
        carLogSend("Applying reconnect-scoped settings — tearing down and reconnecting")
        val prevState = _state.value
        if (prevState == CarConnectionService.State.STREAMING ||
            prevState == CarConnectionService.State.CONNECTED ||
            prevState == CarConnectionService.State.CONNECTING
        ) {
            scope.launch(Dispatchers.IO) {
                try {
                    controlConnection?.sendControl(ControlMsg.DISCONNECT)
                } catch (_: Exception) {}
                scope.launch {
                    handleDisconnect(scheduleAutoRetry = false)
                    startConnection(ConnectTrigger.USER_RECONNECT)
                }
            }
        } else {
            startConnection(ConnectTrigger.USER_RECONNECT)
        }
    }

    /** 应用列表更新时检查断线重连恢复快照与首次连接的默认启动应用自动拉起。 */
    internal fun onAppListUpdated(availablePackages: Set<String>) {
        if (availablePackages.isEmpty()) return
        val resumed = tryConsumeReconnectResume(availablePackages)
        if (resumed != null) {
            startupAutoLaunchConsumed = true
        } else {
            tryConsumeStartupAutoLaunch(availablePackages)
        }
    }

    private fun currentAvailablePackages(): Set<String> =
        (appListReceiver as CarAppListReceiver?)?.appList?.value?.mapTo(HashSet()) { it.packageName } ?: emptySet()

    private fun captureReconnectSnapshotBeforeClear() {
        val prefs = carPrefs as CarPrefs?
        if (prefs == null || prefs.userDisconnected) {
            pendingReconnectSnapshot = null
            return
        }
        val fg = (_foregroundApp as MutableStateFlow<String?>?)?.value
        val phone = (_phoneName as MutableStateFlow<String>?)?.value
        if (!fg.isNullOrBlank() && !phone.isNullOrBlank()) {
            pendingReconnectSnapshot = ReconnectAppSnapshot(
                packageName = fg,
                phoneName = phone,
                capturedAtMonoMs = nowMonoMs(),
            )
            carLogSend("Captured reconnect continuity snapshot: $fg on $phone")
        }
    }

    /**
     * 在 CONNECTED/STREAMING 且应用列表到达后，校验并一次性消费断线前的前台应用快照。
     * 校验失败（超时、换机、包名已卸载或不在白名单）时清空快照并留在主页。
     */
    @Suppress("ReturnCount")
    internal fun tryConsumeReconnectResume(availablePackages: Set<String>): String? {
        val snapshot = pendingReconnectSnapshot ?: return null
        val st = _state.value
        if (st != CarConnectionService.State.CONNECTED && st != CarConnectionService.State.STREAMING) {
            return null
        }
        if (availablePackages.isEmpty()) return null
        val currentPhone = _phoneName.value
        val shouldRestore = ReconnectContinuityPolicy.shouldRestoreApp(
            snapshot = snapshot,
            currentPhoneName = currentPhone,
            nowMonoMs = nowMonoMs(),
            availablePackages = availablePackages,
            allowedPackages = handshakeAllowedPackages,
        )
        // 无论校验通过还是失效，一次性消费快照，避免后续会话误触发。
        pendingReconnectSnapshot = null
        if (!shouldRestore) {
            carLogSend("Skipped reconnect app resume for ${snapshot.packageName} (phone=$currentPhone)")
            return null
        }
        carLogSend("Auto-resumed foreground app after reconnect: ${snapshot.packageName}")
        sendCommandToVd(ControlMsg.LAUNCH_APP, LaunchAppMessage(snapshot.packageName).encode())
        _autoResumedApp.tryEmit(snapshot.packageName)
        return snapshot.packageName
    }

    /**
     * 首次连接就绪且无待恢复断线快照时，按手机同步的默认启动应用自动拉起一次。
     * 每会话至多触发一次，断连后重置；包名须通过合法性、可用列表及白名单三重校验。
     */
    @Suppress("ReturnCount")
    internal fun tryConsumeStartupAutoLaunch(availablePackages: Set<String>): String? {
        if (startupAutoLaunchConsumed) return null
        val st = _state.value
        if (st != CarConnectionService.State.CONNECTED && st != CarConnectionService.State.STREAMING) {
            return null
        }
        if (availablePackages.isEmpty()) return null
        // 若存在断线重连恢复快照，优先交给重连恢复策略判定。
        if (pendingReconnectSnapshot != null) return null
        val pkg = syncedDefaultStartupPackage ?: return null
        val validPkg = runCatching { requirePackageName(pkg) }.getOrNull()
        if (validPkg == null) {
            startupAutoLaunchConsumed = true
            carLogSend("Ignored invalid default startup package: $pkg", "W")
            return null
        }
        val allowed = handshakeAllowedPackages
        if (validPkg !in availablePackages || (allowed.isNotEmpty() && validPkg !in allowed)) {
            startupAutoLaunchConsumed = true
            carLogSend("Skipped default startup app (not available/allowed): $validPkg")
            return null
        }
        startupAutoLaunchConsumed = true
        carLogSend("Auto-launching default startup app: $validPkg")
        sendCommandToVd(ControlMsg.LAUNCH_APP, LaunchAppMessage(validPkg).encode())
        _autoResumedApp.tryEmit(validPkg)
        return validPkg
    }

    /**
     * 驾驶员在投屏等待失败页点击「重试投屏」时调用：清除失败反馈、恢复加载中状态，
     * 并重新触发虚拟显示器部署流程。
     */
    fun retryProjection() {
        if (_videoReady.value) return
        carLogSend("User requested projection retry")
        vdServerStarted = false
        setStatusMessage(R.string.status_starting_vd)
        deployVdServer()
    }

    /**
     * 向手机索要一个 IDR（issue #75 / #163 的共享滑动窗口闸门）。
     *
     * 两个触发源共用这一个入口，绝不允许绕过闸门：
     *  - 解码器参考链断裂（[VideoDecoder.onNeedsSyncFrame]）；
     *  - Surface 重绑失败后的解码器重建（issue #198 / #207）：`stop()` 会清掉缓存的
     *    参考 IDR，不补一拍 IDR 就要等下一个自然 GOP，用户看到的是「重建后仍然
     *    黑几秒」。该请求由 `VideoDecoder.recreateDecoder()` 内的**唯一**调用点
     *    `requestSyncAfterRebuild()` 经 `onNeedsSyncFrame` 发出，调用方不要再额外请求一次。
     */
    fun requestSyncFrame(reason: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        var granted = false
        while (true) {
            val current = syncRequestGate.get()
            val next = current.tryAcquire(now) ?: break
            if (syncRequestGate.compareAndSet(current, next)) {
                granted = true
                break
            }
        }
        return if (granted) {
            carLogSend("Requesting IDR from phone ($reason)")
            sendCommandToVd(ControlMsg.REQUEST_SYNC_FRAME)
            true
        } else {
            val lastGrant = syncRequestGate.get().grantsMs.lastOrNull()
            carLogSend(
                "IDR request throttled ($reason; window ${VideoConfig.SYNC_FRAME_REQUEST_WINDOW_MS}ms, " +
                    "max ${VideoConfig.SYNC_FRAME_REQUEST_MAX_PER_WINDOW} grants, " +
                    "last grant ${lastGrant?.let { now - it } ?: -1L}ms ago)",
            )
            false
        }
    }

    /**
     * issue #349：同步把控制命令交给输入连接，返回是否已入队送达。
     * null 连接 / `sendControl` 抛异常 / 入队返回 false 均记日志并返回 false；
     * 调用方可据此回退本地 UI。帧上行顺序仍由 [Connection] 内部单线程派发器保证。
     */
    fun sendCommandToVd(msgType: Byte, payload: ByteArray = ByteArray(0)): Boolean {
        val tag = "sendCommandToVd 0x${Integer.toHexString(msgType.toInt() and 0xFF)}"
        val conn = inputConnection
        if (conn == null) {
            carLogSend("$tag dropped: inputConnection is null (VD server not connected?)", "W")
            return false
        }
        return try {
            val sent = conn.sendControl(msgType, payload)
            if (sent) {
                carLogSend("$tag sent (${payload.size}B)")
                true
            } else {
                carLogSend("$tag dropped: sendControl returned false (queue full / closed)", "W")
                false
            }
        } catch (e: Exception) {
            carLogSend("$tag failed: ${e.message}", "E")
            false
        }
    }

    fun launchApp(packageName: String) {
        pendingReconnectSnapshot = null
        sendCommandToVd(ControlMsg.LAUNCH_APP, LaunchAppMessage(packageName).encode())
    }

    fun goRecent() {
        sendCommandToVd(ControlMsg.GO_RECENT)
    }

    fun goHome() {
        pendingReconnectSnapshot = null
        sendCommandToVd(ControlMsg.GO_HOME)
    }

    fun goBack() {
        sendCommandToVd(ControlMsg.GO_BACK)
    }

    /**
     * 向 vd-server 发送实时显示缩放/比例指令（无需断开重连）。
     * 送达后同步乐观更新当前会话的有效 DPI 与竖屏窗口包集合。
     */
    fun applyLiveDisplayScaling(
        dpi: Int = LiveDisplayScalingMessage.DPI_UNCHANGED,
        windowMode: DisplayWindowMode = DisplayWindowMode.UNCHANGED,
        packageName: String? = null,
    ): Boolean {
        val msg = LiveDisplayScalingMessage(
            dpi = dpi,
            windowMode = windowMode,
            packageName = packageName.orEmpty(),
        )
        val delivered = sendCommandToVd(ControlMsg.SET_LIVE_DISPLAY_SCALING, msg.encode())
        if (delivered) {
            if (dpi == LiveDisplayScalingMessage.DPI_AUTO) {
                _effectiveVdDpi.value = handshakeVdDpi
            } else if (dpi > 0) {
                _effectiveVdDpi.value = dpi
            }
            val targetPkg = packageName ?: (_foregroundApp as MutableStateFlow<String?>?)?.value
            if (!targetPkg.isNullOrBlank()) {
                val current = _livePortraitPackages?.value ?: emptySet()
                when (windowMode) {
                    DisplayWindowMode.ADAPTIVE_PORTRAIT -> _livePortraitPackages?.value = current + targetPkg
                    DisplayWindowMode.FULLSCREEN -> _livePortraitPackages?.value = current - targetPkg
                    DisplayWindowMode.UNCHANGED -> Unit
                }
            }
        }
        carLogSend("Live display scaling: dpi=$dpi mode=$windowMode pkg=${packageName ?: "<fg>"} delivered=$delivered")
        return delivered
    }

    /** 方向盘语音键转发至手机触发语音助手（无 HFP / 无麦克风上行）。 */
    fun triggerVoiceAssist(): Boolean = sendCommandToVd(ControlMsg.TRIGGER_VOICE_ASSIST)

    /**
     * issue #338/#349：控制端切换手机屏幕黑遮罩。`hidden=true` 发 0（隐藏），
     * `false` 发 1（显示）。返回命令是否已送达；未送达时调用方不得翻本地开关。
     */
    fun setPhoneScreenHidden(hidden: Boolean): Boolean {
        val delivered = sendCommandToVd(ControlMsg.SET_DISPLAY_POWER, byteArrayOf(if (hidden) 0 else 1))
        carLogSend("Requested phone screen hidden=$hidden delivered=$delivered")
        return delivered
    }

    fun requestUninstall(packageName: String) {
        sendCommandToVd(ControlMsg.APP_UNINSTALL, packageName.toByteArray(Charsets.UTF_8))
        carLogSend("Requested uninstall: $packageName")
    }

    fun requestAppInfo(packageName: String) {
        sendCommandToVd(ControlMsg.APP_INFO, packageName.toByteArray(Charsets.UTF_8))
        carLogSend("Requested app info: $packageName")
    }

    fun sendMediaAction(action: MediaAction) {
        if (action == MediaAction.SEEK) {
            carLogSend("sendMediaAction(SEEK) ignored: use seekMedia(positionMs)", "W")
            return
        }
        val payload = MediaActionMessage(action).encode()
        scope.launch(Dispatchers.IO) {
            try {
                controlConnection?.sendData(DataMsg.MEDIA_ACTION, payload)
            } catch (e: Exception) {
                carLogSend("mediaAction failed: ${e.message}", "E")
            }
        }
    }

    fun seekMedia(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        val payload = MediaActionMessage(MediaAction.SEEK, clamped).encode()
        scope.launch(Dispatchers.IO) {
            try {
                controlConnection?.sendData(DataMsg.MEDIA_ACTION, payload)
            } catch (e: Exception) {
                carLogSend("seekMedia failed: ${e.message}", "E")
            }
        }
    }

    /** 壳层镜像页可见性上报（issue #229）：只记状态，不驱动任何行为 —— 纯归因插桩。 */
    fun onMirrorScreenVisibilityChanged(visible: Boolean) {
        mirrorScreenVisible = visible
    }

    fun onMirrorSurfaceCreated(surface: Surface) {
        decoderExecutor.execute {
            carLogSend("[MirrorScreen] SurfaceView surface created, decoder.isRunning=${videoDecoder.isRunning} mirrorVisible=$mirrorScreenVisible")
            // issue #198：分派判据抽到 RenderPipelinePolicy，Surface 已失效时不做无用重绑。
            when (
                RenderPipelinePolicy.onSurfaceCreated(
                    decoderRunning = videoDecoder.isRunning,
                    surfaceValid = surface.isValid,
                )
            ) {
                RenderPipelinePolicy.SurfaceAction.IGNORE ->
                    carLogSend("[MirrorScreen] surface already invalid — waiting for the next callback", "W")

                RenderPipelinePolicy.SurfaceAction.START_DECODER -> {
                    videoDecoder.start(surface, vdWidth, vdHeight, targetFps)
                    carLogSend("[MirrorScreen] Decoder started on SurfaceView surface")
                }

                RenderPipelinePolicy.SurfaceAction.SWITCH_SURFACE -> {
                    // 重绑结果必须看返回值（issue #198）：旧实现无论成败都打成功日志，
                    // setOutputSurface 抛异常时渲染闸门永久关闭 → 整段黑屏却看不出问题。
                    if (videoDecoder.switchSurface(surface)) {
                        carLogSend("[MirrorScreen] Decoder surface switched to SurfaceView (no restart)")
                    } else {
                        // 回退重建：cached CONFIG 仍在，但 stop() 会清掉缓存的参考 IDR，
                        // 不补一拍 IDR 就要等下一个自然 GOP（issue #198）。
                        // issue #205：重建统一走 recreateDecoder()，旧 codec 一定先释放、
                        // generation 递增，日志里 created/released 才能配对。
                        // issue #207：IDR 补偿收进 recreateDecoder（单个请求点），这里不再
                        // 额外调用 requestSyncFrame —— 否则一次重建会占掉闸门里两个名额。
                        carLogSend("[MirrorScreen] surface rebind failed — rebuilding decoder on the new surface", "W")
                        videoDecoder.recreateDecoder(surface, vdWidth, vdHeight, targetFps, "surface rebind failed")
                        carLogSend("[MirrorScreen] Decoder rebuilt on SurfaceView surface")
                    }
                }
            }
        }
    }

    fun onMirrorSurfaceDestroyed() {
        videoDecoder.invalidateSurface()
        carLogSend("[MirrorScreen] SurfaceView surface destroyed — decoder stays running, render gated off mirrorVisible=$mirrorScreenVisible")
    }

    fun stopDecoderAsync() {
        if (!videoDecoder.isRunning) return
        try {
            decoderExecutor.execute { videoDecoder.stop() }
        } catch (_: Exception) {
            videoDecoder.stop()
        }
    }

    fun shutdown() {
        withWifiTrackLock {
            cancelTrackedJobsLocked()
        }
        stopDecoderAsync()
        disconnectAllConnections(clearListeners = true)
        phoneHost = null
        _state.value = CarConnectionService.State.IDLE
        // issue #205：把生命周期对账排在解码器执行器末尾 —— 在 stop() 之后、执行器结束之前，
        // 既能看到真实残留，也不会把「stop 还在排队」误报成泄漏。
        try {
            decoderExecutor.execute { videoDecoder.logUnreleasedCodecs() }
        } catch (_: Exception) {
            videoDecoder.logUnreleasedCodecs()
        }
        decoderExecutor.shutdown()
        audioExecutor.shutdown()
    }

    fun sanitizePeerDimension(value: Int, fallback: Int): Int =
        Companion.sanitizePeerDimension(value, fallback)

    companion object {
        const val VIEWPORT_REHANDSHAKE_DEBOUNCE_MS = 700L
        internal const val GATEWAY_POLL_INITIAL_DELAY_MS = 500L
        internal const val GATEWAY_POLL_INTERVAL_MS = 3000L

        fun sanitizePeerDimension(value: Int, fallback: Int): Int =
            value.takeIf { it in CarConnectionService.MIN_PEER_DIMENSION..CarConnectionService.MAX_PEER_DIMENSION } ?: fallback
    }
}
