package com.dilinkauto.client.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dilinkauto.client.BuildConfig
import com.dilinkauto.client.ClientApp
import com.dilinkauto.client.FileLog
import com.dilinkauto.client.MainActivity
import com.dilinkauto.client.R
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.client.display.VirtualDisplayClient
import com.dilinkauto.client.ime.TextInputBridge
import com.dilinkauto.protocol.AppPrefs
import com.dilinkauto.protocol.CONNECTION_METHOD_SHIZUKU
import com.dilinkauto.protocol.CONNECTION_METHOD_USB_ADB
import com.dilinkauto.protocol.CarLogClockBridge
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.DeviceInfo
import com.dilinkauto.protocol.Discovery
import com.dilinkauto.protocol.FEATURE_NAVIGATION
import com.dilinkauto.protocol.FEATURE_TEXT_INPUT
import com.dilinkauto.protocol.ForegroundNotifier
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.HandshakePolicy
import com.dilinkauto.protocol.HandshakeRequest
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.ImeRestore
import com.dilinkauto.protocol.PairingChallenge
import com.dilinkauto.protocol.PeerAuthorizationGate
import com.dilinkauto.protocol.PhoneScreenState
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.TlsIdentity
import com.dilinkauto.protocol.VdAreaTier
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VdDeployOutcome
import com.dilinkauto.protocol.VdDimensions
import com.dilinkauto.protocol.VdLifecycle
import com.dilinkauto.protocol.VdSessionAuth
import com.dilinkauto.protocol.VideoConfig
import com.dilinkauto.protocol.requirePackageName
import com.dilinkauto.protocol.requireSupportedProtocolVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

typealias State = SessionState

class ConnectionService : Service() {

    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile private var controlConnection: Connection? = null

    @Volatile private var vdClient: VirtualDisplayClient? = null
    private var handshakeJob: Job? = null

    /**
     * issue #392：最近一次自动推送车机包的尝试时刻（墙钟毫秒；0 = 本进程尚未尝试）。
     * 冷却窗口见 [CarAutoUpdatePolicy.FAILURE_COOLDOWN_MS]，成功/失败都计入，避免重试死循环。
     */
    @Volatile private var carAutoUpdateLastAttemptAtMs = 0L

    /**
     * issue #76：本会话是否收到过 `HANDSHAKE_REQUEST`。
     *
     * 只用于两件事：握手超时时区分「对端一直不发」与「收到了但本端处理慢」，
     * 以及空会话 cleanup 时跳过整条物理屏恢复链路。每次 accept 新会话时重置。
     */
    @Volatile
    private var handshakeReceived = false

    /**
     * issue #276：本会话的 CarLog 跨端时钟基准。
     *
     * 收到 `HANDSHAKE_REQUEST` 时按「车机握手时刻 + 手机收到时刻」重建，会话结束
     * 清空；每次握手（含旋转重握手）都重建，旧基准不会带进新会话。车机是老版本
     * （握手不带时钟尾字段）时为 null，`CAR_LOG` 行原样透传。
     */
    @Volatile private var carLogClock: CarLogClockBridge? = null

    /**
     * issue #338：本次会话期间手机屏显示/隐藏的显式决定（true=隐藏/黑屏遮罩）。
     * null = 尚无显式指令；进入 STREAMING 时默认隐藏。断连/新会话清零。
     */
    @Volatile private var pendingPhoneScreenHidden: Boolean? = null

    /** issue #529：手机侧显露（`phone_action`）30s 后自动重新遮罩的纯策略。 */
    private val phoneScreenRevealPolicy = PhoneScreenRevealPolicy()

    /** issue #529：自动重新遮罩的待触发任务；显式隐藏 / 离开 STREAMING 时取消。 */
    private var phoneScreenRevealJob: Job? = null
    private var targetFps = VideoConfig.TARGET_FPS
    private var targetBitrate = VideoConfig.DEFAULT_BITRATE
    private var serviceRegistration: Discovery.ServiceRegistration? = null
    private var connectionLoopJob: Job? = null
    private var networkMonitor: ClientNetworkMonitor? = null

    /**
     * issue #306：本次服务启动是否来自用户手动点「开始」。
     *
     * 只影响「未连接时的空闲退出窗口」：手动发起给更长的窗口（设置页可配），
     * 自动拉起用短窗口。`START_STICKY` 重启（intent=null）不写该字段，
     * 保持默认 false 的自动语义。
     */
    @Volatile private var manualStart = false

    /** 网络事件 → 是否重建投屏通道的判据（issue #200，见 [NetworkRebuildPolicy]）。 */
    private val networkRebuildPolicy = NetworkRebuildPolicy()
    private lateinit var appListBuilder: AppListBuilder
    private lateinit var displayRestorer: PhoneDisplayRestorer

    // ─── Session generation (audit A-01) ───
    //
    // cleanupSession() used to be guarded by a single AtomicBoolean that the
    // network callbacks reset *before* the cancelled loop's finally block had
    // run, so one generation's late teardown consumed the guard belonging to
    // the *next* generation: the fresh lifecycle ServerSocket was never closed
    // and the stale vdClient kept streaming (the leaked-VD failure mode).
    //
    // Every accept now mints a generation id; a teardown only runs when the id
    // it captured is still the active one, so a stale finally block is a no-op
    // and the new session's teardown always gets its own guard.
    //
    // issue #538-b：代际与「本代际是否已收尾」统一收口到纯逻辑闸门 [SessionCleanupGate]：
    // 收尾取得本代际唯一一次收尾权并同步清零活跃代际（WAITING 即「无会话」），
    // 0 哨兵（监听循环未 accept 就被取消）不进入代际比较、不占护栏，同代际不再二次收尾。
    private val sessionSeq = java.util.concurrent.atomic.AtomicInteger(0)

    private val sessionCleanupGate = SessionCleanupGate()

    /** Serialises the vdClient read-modify-write in handleHandshake (audit A-03). */
    private val vdLock = Any()

    /**
     * Process-lifetime scope for teardown work (audit A-04).
     *
     * `cleanupSession()` runs on Main from several call sites and
     * `VirtualDisplayClient.stopVdServer()` joins a write worker for up to
     * 1s — an ANR-shaped stall. Moving the blocking part here (instead of
     * serviceScope, which onDestroy() cancels before the work runs, and
     * instead of Main) keeps the physical-panel restore alive after the
     * service is stopped. Mirrors PhoneDisplayRestorer's own scope contract.
     */
    private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 内嵌资产（vd-server.jar / app-server.apk）的部署器。
     *
     * **必须是 `by lazy`**：[deployAssets] 在 onCreate 早期就把它交给工作协程
     * （`serviceScope.launch(Dispatchers.IO)`），而 onCreate 的主线程路径还要跑完
     * 设备信息、IME 缓存等 IO 才轮到赋值 —— `lateinit` 版本在真机上被 worker
     * 线程抢先访问，服务崩溃重启（2026-10-09 实测）。与 [notifier] 是同一次
     * DRY 重构留下的同族问题，修法保持一致。
     */
    private val assetDeployer: AssetDeployer by lazy { AssetDeployer(AssetManagerAssetSource(applicationContext.assets)) }

    /**
     * 前台通知 + wake lock 门面（DRY-6，与车机端共享）。
     *
     * **必须是 `by lazy`，不能是 `lateinit`**：`onCreate` 在初始化其余字段之前就会调
     * [acquireWakeLock]（真机实测，2026-10-09），`lateinit` 版本会让服务一创建即抛
     * `UninitializedPropertyAccessException`，AMS 随后把重启排到 30 分钟后 —— 表现为
     * "装上后毫无反应"。lazy 把构造时机绑定到首次访问，访问顺序不再是隐式契约。
     * 构造块只捕获参数、不做 Android API 调用（见 [ForegroundNotifier]），
     * 首次访问时 Service 必已 attach，`getString` 可用。
     */
    private val notifier: com.dilinkauto.protocol.ForegroundNotifier by lazy {
        // Stop action 是手机侧独有的；车机端没有面向用户的停止入口。
        ForegroundNotifier(
            context = this,
            channelId = ClientApp.CHANNEL_SERVICE,
            notificationId = NOTIFICATION_ID,
            wakeLockTag = "DiLinkAuto::ConnectionService",
            title = getString(R.string.notification_title),
            text = { ctx, res -> ctx.getString(res) },
            extraAction = ForegroundNotifier.stopAction(
                iconRes = android.R.drawable.ic_media_pause,
                label = getString(R.string.notification_action_stop),
                serviceClass = ConnectionService::class.java,
                action = ACTION_STOP,
            ),
            // issue #338：仅在 STREAMING 状态展示「Show / Hide phone screen」动作；
            // WAITING / CONNECTED 阶段省略无效按钮，避免点击无响应。
            extraActions = listOf({ ctx ->
                if (_serviceState.value != State.STREAMING) {
                    null
                } else {
                    val hidden = phoneScreenHidden.value
                    ForegroundNotifier.activityAction(
                        iconRes = android.R.drawable.ic_menu_view,
                        label = ctx.getString(
                            if (hidden) {
                                R.string.notification_action_show_screen
                            } else {
                                R.string.notification_action_hide_screen
                            },
                        ),
                        activityClass = MainActivity::class.java,
                        action = if (hidden) {
                            MainActivity.ACTION_SHOW_PHONE_SCREEN
                        } else {
                            MainActivity.ACTION_HIDE_PHONE_SCREEN
                        },
                    )(ctx)
                }
            }),
            contentIntent = ForegroundNotifier.activityContentIntent(MainActivity::class.java),
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private var packageRemovedReceiver: BroadcastReceiver? = null

    /**
     * 手机电量采集与上行（issue #151）。
     *
     * sticky 广播只在服务存活期间订阅；`isReady` 要求**握手完成**且控制连接可用，
     * 以免把新消息推给尚未完成握手的对端（老车机对它也是静默忽略，这里只是双保险）。
     */
    private var phoneBatteryReporter: PhoneBatteryReporter? = null

    @Volatile private var savedDefaultIme: String? = null

    /**
     * issue #337：本次握手车机是否请求了文本输入桥（`FEATURE_TEXT_INPUT`）。
     * 只有双方都置位，onDisplayReady 才向 vd-server 发 `CMD_ENABLE_TEXT_IME`。
     */
    @Volatile private var peerTextInputRequested: Boolean = false

    /** 本次握手车机是否请求了导航状态同步（`FEATURE_NAVIGATION`）。 */
    @Volatile private var peerNavigationRequested: Boolean = false
    private var navigationForwardJob: Job? = null
    private val navigationThrottle = NavigationStateThrottle()

    /**
     * 本会话 vd-server 的 token（issue #180 第三版）。
     *
     * Shizuku 部署时由 plan 生成并记下来；会话收尾（[cleanupSession] →
     * `PhoneDisplayRestorer`）必须用**它**写停止哨兵。回读设备上的
     * `vd-server.session` 会读到下一代引擎 —— 那正是"旧会话停止命令杀掉新引擎"的成因。
     */
    @Volatile private var vdSessionToken: String? = null

    /**
     * 已通过 [authorizePeerBeforeHandshake] 认证的会话代际 ID；0 表示当前连接尚未完成对端授权。
     * 与 [sessionCleanupGate] 绑定，防止上一代迟到协程误将新会话标记为已授权。
     */
    @Volatile internal var authorizedSessionId: Int = 0

    internal fun onSessionAcceptedForTest(sessionId: Int) {
        sessionCleanupGate.onSessionAccepted(sessionId)
    }

    internal fun isSessionAuthorized(sessionId: Int = sessionCleanupGate.activeSessionId): Boolean =
        sessionId != 0 && authorizedSessionId == sessionId && sessionCleanupGate.isActive(sessionId)

    internal fun isPeerAuthorizedForActiveSession(): Boolean =
        isSessionAuthorized(sessionCleanupGate.activeSessionId)

    internal fun isBatteryTelemetryReady(): Boolean =
        isPeerAuthorizedForActiveSession() && handshakeReceived && controlConnection?.isConnected == true

    override fun onCreate() {
        super.onCreate()
        FileLog.init(this)
        FileLog.loadEnabled(getSharedPreferences(AppPrefs.FILE_NAME, MODE_PRIVATE))
        FileLog.rotate() // Archive previous log, start fresh
        phoneScreenRevealPolicy.setAutoHideEnabled(isPhoneScreenAutoHideEnabled())
        publishPhoneScreenRevealState()
        // Clear stale static state from previous service instance
        activeConnection = null
        _serviceState.value = State.IDLE
        acquireWakeLock()
        setupNetworkMonitor()
        registerPackageRemovedReceiver()
        // issue #151：电量采集跟随服务生命周期；只在握手完成后上行，未连接不发。
        PhoneBatteryReporter(
            scope = serviceScope,
            context = applicationContext,
            // 仅在对端通过 TOFU 授权且已收到握手请求后才允许上报电池遥测，防止未授权局域网对端嗅探状态。
            isReady = { isBatteryTelemetryReady() },
            // issue #245-A：`sendData` 只把入队动作交给派发器就返回 true，队列满/已关闭
            // 的丢弃拿不到结果；这里用同步返回真实入队结果的 `trySendData`，
            // 连接为空（判定后被断开）也按 false 处理，由 reporter 决定是否重试。
            send = { type, payload -> controlConnection?.trySendData(type, payload) == true },
        ).also {
            phoneBatteryReporter = it
            it.start()
        }
        deployAssets()
        logDeviceInfo()
        cacheDefaultIme()
        // Wire the extracted locator's connectivity dependency (avoids passing the Service
        // into CarIpLocator; the locator is a plain object for unit-testability).
        CarIpLocator.connectivityManager =
            applicationContext.getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        // A-M8: publish the subnet snapshot once here instead of enumerating
        // interfaces per scan; findCarAdb is additionally serialized (Mutex).
        refreshSubnetSnapshot()
        appListBuilder = AppListBuilder(applicationContext, serviceScope)
        // No scope passed: the restorer owns a process-lifetime scope so a
        // Service.onDestroy() mid-restore cannot skip `cmd display power-reset`.
        displayRestorer = PhoneDisplayRestorer(applicationContext)
        restoreStaleHeadlessIme()
    }

    /** Snapshot the device's local IPv4 addresses for CarIpLocator's sweep and UI display (audit A-M8). */
    private fun refreshSubnetSnapshot() {
        val localIps = NetUtil.localIpv4Addresses()
        updateLocalIpSnapshot(localIps)
        if (localIps.isNotEmpty()) {
            FileLog.i(TAG, "Local IPv4 snapshot for car scan: ${localIps.joinToString(", ")}")
        }
    }

    internal fun updateLocalIpSnapshot(localIps: List<String>) {
        CarIpLocator.setLocalSubnetSnapshot(localIps)
        _localIpAddresses.value = localIps
    }

    /**
     * issue #337：启动时若系统默认输入法仍停在本端无 UI IME（上个会话被
     * force-stop 等异常终止，vd-server 没来得及恢复），且 prefs 里留有原 IME，
     * 在 Shizuku 可用时立即恢复；无 Shizuku 时 vd-server 下次启动会读快照恢复。
     */
    private fun restoreStaleHeadlessIme() {
        val persisted = savedDefaultIme ?: return
        val current = try {
            android.provider.Settings.Secure.getString(
                contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD,
            )
        } catch (_: Exception) {
            null
        }
        if (!ImeRestore.isHeadlessIme(current)) return
        if (!ShizukuManager.isAvailable) {
            FileLog.i(TAG, "Stale headless IME detected but Shizuku unavailable — deferring to vd-server snapshot recovery")
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val r = try {
                ShizukuManager.execAndWait(ImeRestore.imeRestoreCommandLine(persisted))
            } catch (e: Exception) {
                FileLog.w(TAG, "Startup headless-IME recovery failed: ${e.message}")
                null
            }
            FileLog.i(TAG, "Startup headless-IME recovery -> $persisted (result=${r != null})")
        }
    }

    private fun cacheDefaultIme() {
        try {
            val currentIme = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
            val prefs = getSharedPreferences(AppPrefs.FILE_NAME, MODE_PRIVATE)
            if (com.dilinkauto.protocol.ImeRestore.shouldRestoreIme(currentIme)) {
                savedDefaultIme = currentIme
                prefs.edit().putString(AppPrefs.SAVED_DEFAULT_IME, currentIme).apply()
                FileLog.i(TAG, "Cached default IME: $currentIme")
            } else if (com.dilinkauto.protocol.ImeRestore.isHeadlessIme(currentIme)) {
                // issue #337：当前默认已是本端无 UI IME（上个会话被异常终止未恢复）——
                // 绝不能把 Headless 覆盖进 prefs，改读上次保存的原 IME 供收尾恢复。
                val persisted = prefs.getString(AppPrefs.SAVED_DEFAULT_IME, null)
                if (com.dilinkauto.protocol.ImeRestore.shouldRestoreIme(persisted)) {
                    savedDefaultIme = persisted
                    FileLog.i(TAG, "Recovered cached default IME from prefs: $persisted")
                }
            }
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to cache default IME: ${e.message}")
        }
    }

    /** issue #337：把文本桥状态（0/1/2）经控制通道上报车机。 */
    private fun sendTextInputState(state: Int) {
        val c = controlConnection
        if (isPeerAuthorizedForActiveSession() && c?.isConnected == true) {
            try {
                c.sendControl(ControlMsg.TEXT_INPUT_STATE, TextInput.encodeState(state))
            } catch (e: Exception) {
                FileLog.w(TAG, "Failed to send TEXT_INPUT_STATE($state): ${e.message}")
            }
        }
    }

    /**
     * issue #345：把手机屏实际隐藏/显示状态回传车机，供 Home 开关同步
     * （手机本地双击/通知栏/按钮切换后也能及时纠正车机状态）。失败只记日志，不打断会话。
     */
    private fun sendPhoneScreenState(hidden: Boolean) {
        val c = controlConnection
        if (isPeerAuthorizedForActiveSession() && c?.isConnected == true) {
            try {
                c.sendControl(ControlMsg.PHONE_SCREEN_STATE, PhoneScreenState.encodeHidden(hidden))
            } catch (e: Exception) {
                FileLog.w(TAG, "Failed to send PHONE_SCREEN_STATE(hidden=$hidden): ${e.message}")
            }
        }
    }

    private fun logDeviceInfo() {
        // issue #8: 启动头先打一行可读版本号，不必反编译 dex 即可判断跑的是哪份构建。
        FileLog.i(TAG, "DiLink client ${com.dilinkauto.client.BuildConfig.VERSION_NAME}+g${com.dilinkauto.client.BuildConfig.BUILD_REVISION}")
        FileLog.i(TAG, DeviceInfo.buildDeviceInfoBlock(this))
    }

    private fun registerPackageRemovedReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED) {
                    val pkg = intent.data?.schemeSpecificPart ?: return
                    val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    if (replacing) return // ignore updates (app is reinstalled immediately)
                    FileLog.i(TAG, "Package removed: $pkg — notifying car")
                    val conn = controlConnection
                    if (isPeerAuthorizedForActiveSession() && conn != null && conn.isConnected) {
                        try {
                            conn.sendData(DataMsg.APP_UNINSTALLED, pkg.toByteArray(Charsets.UTF_8))
                        } catch (e: Exception) {
                            FileLog.w(TAG, "Failed to send APP_UNINSTALLED: ${e.message}")
                        }
                        // Resend the full app list so car has accurate state
                        appListBuilder.sendAppList(conn)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        packageRemovedReceiver = receiver
    }

    @Volatile
    private var assetsReady = false

    private fun deployAssets() {
        serviceScope.launch(Dispatchers.IO) {
            // vd-server.jar 与 app-server.apk 均解包到应用私有 filesDir，不再写入
            // 外部共享存储 /sdcard/DiLinkAuto，因此 JAR 提取不再依赖 MANAGE_EXTERNAL_STORAGE。
            assetDeployer.extract(VdDeploy.JAR_NAME, java.io.File(filesDir, VdDeploy.JAR_NAME))
            assetDeployer.extract("app-server.apk", java.io.File(filesDir, "app-server.apk"))
            assetsReady = true
        }
    }

    private suspend fun ensureAssetsReady() {
        if (assetsReady) return
        val apkFile = java.io.File(filesDir, "app-server.apk")
        repeat(50) {
            if (apkFile.exists()) return
            delay(100)
        }
    }

    /**
     * 确保应用私有目录（`filesDir`）中的 `vd-server.jar` 与当前 APK 内嵌资产的
     * SHA-256 一致，并返回其小写十六进制 SHA-256 摘要。
     *
     * 读取或写入失败时 fail-closed 返回 `null`，绝不回退到外部共享存储或未校验的旧文件。
     */
    private fun ensureVdServerJarCurrent(): String? {
        val target = java.io.File(filesDir, VdDeploy.JAR_NAME)
        val sha256 = assetDeployer.ensureCurrent(VdDeploy.JAR_NAME, target)
        if (sha256 == null) {
            FileLog.e(TAG, "VD jar SHA-256 unavailable for ${target.absolutePath} — failing closed")
        }
        return sha256
    }

    private fun setupNetworkMonitor() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        networkMonitor = ClientNetworkMonitor(
            connectivityManager = cm,
            scope = serviceScope,
            listener = object : ClientNetworkMonitor.Listener {
                override fun onNetworkAvailable(network: Network) {
                    refreshSubnetSnapshot()
                    val state = _serviceState.value
                    if (state == State.WAITING) {
                        FileLog.i(TAG, "New network while WAITING — restarting listen loop")
                        cleanupSession()
                        connectionLoopJob?.cancel()
                        startConnectionLoop()
                        return
                    }
                    if (state != State.CONNECTED && state != State.STREAMING) return
                    // issue #200：Wi-Fi 重关联时 onAvailable 可能先于链路真正可用到达（现场
                    // 16:36:09.248 之后视频仍静默了 5.98s），所以不能无条件重建 —— 全量重建
                    // 实测 3.7~4.9s，断链期间连握手都完不成，只会把 6s 冻屏拉长。
                    // 只有「链路已恢复、控制通道却还在静默」（socket 半死）才重建。
                    val silence = controlConnection?.msSinceLastFrameReceived() ?: -1L
                    val action = networkRebuildPolicy.onNetworkAvailable(
                        // 单调时钟（与车机侧一致）：冷却窗口只比差值，墙钟跳变会算错。
                        nowMs = SystemClock.elapsedRealtime(),
                        streaming = true,
                        controlSilenceMs = silence,
                    )
                    if (action == NetworkRebuildPolicy.Action.REBUILD) {
                        FileLog.w(TAG, "Network available while $state, control silent ${silence}ms — proactive rebuild (issue #200)")
                        resetConnectionForNetworkChange()
                    } else {
                        FileLog.i(TAG, "Network available while $state — control silent ${silence}ms, keep session (issue #200)")
                    }
                }

                override fun onNetworkLostConfirmed(network: Network) {
                    refreshSubnetSnapshot()
                    resetConnectionForNetworkChange()
                }

                override fun isConnectionActive(): Boolean {
                    val conn = controlConnection
                    return conn != null && conn.isConnected
                }
            },
        ).apply { start() }
    }

    private fun resetConnectionForNetworkChange() {
        val state = _serviceState.value
        when (state) {
            State.WAITING -> {
                FileLog.i(TAG, "Network changed while WAITING — restarting listen loop")
                cleanupSession()
                connectionLoopJob?.cancel()
                startConnectionLoop()
            }
            State.CONNECTED, State.STREAMING -> {
                // Proactive disconnect — don't wait 10s for heartbeat timeout.
                // The connection is likely dead if the network interface changed.
                FileLog.i(TAG, "Network lost while $state — proactive disconnect")
                cleanupSession()
                // listenAndHandleOneConnection() will restart via its finally block
            }
            else -> {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // issue #306：区分「App 自动拉起」与「用户手动点开始」——前者用短
                // 空闲窗口，后者用设置页可配的长窗口。null intent（START_STICKY
                // 系统重启）不经过这里，保持字段默认的自动语义。
                manualStart = intent.getBooleanExtra(EXTRA_MANUAL_START, false)
                startForeground(NOTIFICATION_ID, buildNotification(R.string.notification_waiting))
                startConnectionLoop()
            }
            ACTION_STOP -> {
                stopEverything()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_INSTALL_CAR -> {
                val explicitIp = intent.getStringExtra("car_ip")
                installCarApp(explicitIp)
            }
            ACTION_ALLOWLIST_UPDATED -> {
                // Allowlist screen changed the selection — debounce bursts before rebuilding & sending.
                if (isPeerAuthorizedForActiveSession()) {
                    appListBuilder.sendAppList(
                        controlConnection,
                        debounceMs = AppListBuilder.ALLOWLIST_DEBOUNCE_MS,
                    )
                }
            }
            ACTION_SET_PHONE_SCREEN -> {
                val hidden = intent.getBooleanExtra(EXTRA_PHONE_SCREEN_HIDDEN, true)
                if (_serviceState.value == State.STREAMING) {
                    pendingPhoneScreenHidden = hidden
                    setPhoneScreenHiddenState(hidden, "phone_action")
                } else {
                    FileLog.i(TAG, "Phone screen mask action ignored: state=${_serviceState.value} hidden=$hidden")
                }
            }
            ACTION_PHONE_SCREEN_USER_ACTIVITY -> {
                reschedulePhoneScreenRevealAutoHide()
            }
            ACTION_HOLD_PHONE_SCREEN_VISIBLE -> {
                holdPhoneScreenVisibleInternal()
            }
            ACTION_PHONE_SCREEN_AUTO_HIDE_CHANGED -> {
                val enabled = intent.getBooleanExtra(
                    EXTRA_PHONE_SCREEN_AUTO_HIDE,
                    isPhoneScreenAutoHideEnabled(),
                )
                onPhoneScreenAutoHidePrefChanged(enabled)
            }
            // START_STICKY 的系统重启以 **intent=null** 重新投递 onStartCommand。
            // 此前没有 null 分支：AMS 重启进程后服务再也不会回到监听态（真机
            // 2026-10-09 实测：08:42:12 进程被重启，日志只有设备信息 + 资产部署，
            // 没有 "Listening for car connection"，9637-9639 全部无监听，直到
            // 用户手动重开 app）。行为与 ACTION_START 等价；isActive 防重入。
            null -> {
                FileLog.i(TAG, "onStartCommand with null intent — system restart, resuming service")
                startForeground(NOTIFICATION_ID, buildNotification(R.string.notification_waiting))
                if (connectionLoopJob?.isActive != true) startConnectionLoop()
            }
        }
        return START_STICKY
    }

    // ─── Connection Loop ───

    private fun startConnectionLoop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = serviceScope.launch {
            // Register mDNS in background — don't block the listen loop.
            // NsdManager may never invoke the callback if there's no active network,
            // which would hang the coroutine indefinitely.
            launch {
                try {
                    if (serviceRegistration == null) {
                        serviceRegistration = withTimeoutOrNull(5000) {
                            Discovery.registerService(
                                this@ConnectionService,
                                port = Ports.DEFAULT_PORT,
                                deviceName = android.os.Build.MODEL,
                            )
                        }
                        if (serviceRegistration == null) {
                            FileLog.w(TAG, "mDNS registration timed out (no network?)")
                        }
                    }
                } catch (e: Exception) {
                    FileLog.e(TAG, "mDNS registration failed", e)
                }
            }

            // Listen loop starts immediately — works on 0.0.0.0 even without WiFi.
            // The car can connect once a network (hotspot/WiFi) comes up.
            while (isActive) {
                listenAndHandleOneConnection()
            }
        }
    }

    /**
     * 本轮监听允许的空闲时长（issue #306）。
     *
     * 每次进入监听循环都重新读取设置页，避免「改完设置必须重启服务才生效」。
     * 配置损坏/缺失时由 [IdleExitPolicy.sanitizeManualTimeoutMin] 回落到默认值。
     */
    private fun resolveIdleTimeoutMs(): Long {
        val prefs = getSharedPreferences(AppPrefs.FILE_NAME, MODE_PRIVATE)
        val manualMin = prefs.getInt(
            AppPrefs.MANUAL_IDLE_TIMEOUT_MIN,
            IdleExitPolicy.DEFAULT_MANUAL_TIMEOUT_MIN,
        )
        return IdleExitPolicy.timeoutMs(manualStart, manualMin)
    }

    private suspend fun listenAndHandleOneConnection() {
        _serviceState.value = State.WAITING
        withContext(Dispatchers.IO) { refreshSubnetSnapshot() }
        updateNotification(R.string.notification_waiting)
        FileLog.i(TAG, "Listening for car connection on port ${Ports.DEFAULT_PORT}...")

        // Declared outside try so the finally can scope its teardown to the
        // generation this iteration accepted (see the session-generation doc).
        var sessionId = 0
        try {
            // ─── Accept control connection (port 9637) ───
            // issue #306：车机一直不来就自动退出，不再天级常驻。Connection.accept
            // 内部是「非阻塞 accept + delay(100)」的挂起函数，超时取消会经其
            // finally 关掉 ServerSocketChannel；这里拿到的 null 就是「本轮空闲超时」。
            val idleTimeoutMs = resolveIdleTimeoutMs()
            val tlsConfig = withContext(Dispatchers.IO) {
                ClientTlsStore.buildServerTlsConfig(this@ConnectionService)
            }
            val ctrl = withTimeoutOrNull(idleTimeoutMs) {
                Connection.acceptTls(Ports.DEFAULT_PORT, tlsConfig, serviceScope)
            }
            if (ctrl == null) {
                FileLog.i(
                    TAG,
                    "No car connected within ${idleTimeoutMs / 1000}s " +
                        "(manualStart=$manualStart) — stopping service (issue #306)",
                )
                // 与 ACTION_STOP 同款退出：拆会话 → 撤前台通知 → 自杀，状态回 IDLE。
                stopEverything()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            // A brand-new session begins: mint its generation and open the
            // teardown gate for it (issue #538-b). Any late teardown from a
            // previous generation is rejected by the gate.
            sessionId = sessionSeq.incrementAndGet()
            sessionCleanupGate.onSessionAccepted(sessionId)
            authorizedSessionId = 0
            activeConnectionAuthorized = false
            handshakeReceived = false
            carLogClock = null
            pendingPhoneScreenHidden = null
            _phoneScreenHidden.value = false
            cancelPhoneScreenRevealAutoHide()
            controlConnection = ctrl
            activeConnection = ctrl
            _serviceState.value = State.CONNECTED
            updateNotification(R.string.notification_connected)
            FileLog.i(TAG, "Car connected (control, session #$sessionId), waiting for handshake")

            ctrl.onFrames(Channel.CONTROL) { frame -> handleControlFrame(frame, ctrl, sessionId) }

            val disconnected = CompletableDeferred<Unit>()
            ctrl.onLog { msg -> FileLog.w(TAG, "ControlConn: $msg") }
            ctrl.onDisconnect {
                FileLog.i(TAG, "Car disconnected (control)")
                disconnected.complete(Unit)
            }

            ctrl.start() // heartbeat enabled (default)
            // issue #76：握手是纯被动的（handshakeJob 只在收到 HANDSHAKE_REQUEST 时才创建），
            // 对端在首帧前关闭或一直不发时，旧实现会无限期挂在 disconnected.await() 上。
            // 注意：超时只能覆盖「等 HANDSHAKE_REQUEST」这一段；收到握手后会话可能持续
            // 几十分钟，若继续套 5s 超时会把正常会话在 5s 后主动掐断（2026-11-13 S01 实测）。
            val handshakeWindowExpired = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) {
                while (!handshakeReceived && !disconnected.isCompleted) {
                    delay(25)
                }
                handshakeReceived
            }
            if (handshakeWindowExpired == null) {
                val reason = if (handshakeReceived) {
                    "Handshake timeout: request received but not completed within ${HANDSHAKE_TIMEOUT_MS}ms"
                } else {
                    "Handshake timeout: no HANDSHAKE_REQUEST within ${HANDSHAKE_TIMEOUT_MS}ms"
                }
                FileLog.w(TAG, "$reason (session #$sessionId)")
                ctrl.disconnect()
            }
            // 未超时：正常会话在这里一直等到对端断开；握手窗口已结束，不再受 5s 限制。
            disconnected.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLog.w(TAG, "Connection error: ${e.message}")
        } finally {
            // Only tears down when this generation is still the active one —
            // a network-change restart that already accepted a new session must
            // not consume that session's cleanup guard.
            // issue #538-b：本轮在 accept 前就被取消（切网重启监听 / stopEverything）时
            // 局部 sessionId 仍是 0 哨兵 —— 不能拿它去调 cleanupSession，否则会对残留的
            // 活跃代际打出 `stale session #0 (active #N) — skipping` 噪声。
            if (sessionId != 0) cleanupSession(sessionId)
            delay(1000)
        }
    }

    // ─── Frame Handlers ───

    private fun handleControlFrame(frame: FrameCodec.Frame, conn: Connection, sessionId: Int) {
        FileLog.d(TAG, "Control frame: type=0x${frame.messageType.toString(16)}")
        PhoneDiagSnapshot.onControlFrame(frame.messageType) // issue #533
        when (frame.messageType) {
            ControlMsg.HANDSHAKE_REQUEST -> {
                // issue #76：先置位再解码；即使 payload 损坏，也能在超时日志里
                // 区分「对端发了但本端没处理完」与「对端一直没发」。
                handshakeReceived = true
                val req = try {
                    HandshakeRequest.decode(frame.payload)
                } catch (e: Exception) {
                    FileLog.e(TAG, "Handshake decode failed (session #$sessionId)", e)
                    teardownFailedHandshake(conn, sessionId)
                    return
                }
                val handshakePhoneMonoMs = SystemClock.elapsedRealtime()
                val handshakePhoneWallMs = System.currentTimeMillis()
                FileLog.i(TAG, "Handshake from car: ${req.deviceName} ${req.screenWidth}x${req.screenHeight}")
                // A-02: handleHandshake does disk I/O (jar CRC), a bind (19647)
                // and package enumeration — all far too heavy for the reader
                // coroutine that dispatches this frame inline. Run it on the
                // handshake job; the previous handshake is cancelled first so a
                // rotation re-handshake cannot interleave with its predecessor.
                val previousHandshake = handshakeJob
                previousHandshake?.cancel()
                handshakeJob = serviceScope.launch(Dispatchers.IO) {
                    try {
                        previousHandshake?.join()
                        if (!authorizePeerBeforeHandshake(conn, req.deviceName)) {
                            if (authorizedSessionId == sessionId) {
                                authorizedSessionId = 0
                                activeConnectionAuthorized = false
                            }
                            FileLog.w(TAG, "Peer not authorized for handshake (session #$sessionId) — closing")
                            teardownFailedHandshake(conn, sessionId)
                            return@launch
                        }
                        if (!sessionCleanupGate.isActive(sessionId) || controlConnection !== conn) {
                            FileLog.d(TAG, "Session #$sessionId superseded before authorization completed")
                            return@launch
                        }
                        authorizedSessionId = sessionId
                        activeConnectionAuthorized = true
                        conn.onFrames(Channel.DATA) { dataFrame -> handleDataFrame(dataFrame, sessionId) }
                        // issue #276：仅在对端通过授权后再建立 CarLog 跨端时钟基准。
                        carLogClock = CarLogClockBridge.fromHandshake(
                            carMonoAtHandshakeMs = req.carMonoAtHandshakeMs,
                            carWallAtHandshakeMs = req.carWallAtHandshakeMs,
                            phoneMonoAtHandshakeMs = handshakePhoneMonoMs,
                            phoneWallAtHandshakeMs = handshakePhoneWallMs,
                        )
                        carLogClock?.let { FileLog.i(TAG, it.describe()) }
                        handleHandshake(req)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Connection's reader also guards its listener, but this
                        // coroutine must not die silently: a failed handshake
                        // has to tear the session down, not just kill the job.
                        FileLog.e(TAG, "Handshake failed (session #$sessionId)", e)
                        teardownFailedHandshake(conn, sessionId)
                    }
                }
            }
            // LAUNCH_APP, GO_BACK, GO_HOME, APP_UNINSTALL, APP_INFO
            // now go directly Car → VD via port 9639 Channel.CONTROL
        }
    }

    /**
     * 握手异常时主动断开当前会话的控制连接，解除 `disconnected.await()` 阻塞并触发
     * `cleanupSession(sessionId)`。用 `sessionId` 与连接引用双守卫，防止迟到失败误断新会话。
     */
    internal fun teardownFailedHandshake(conn: Connection?, sessionId: Int) {
        if (!sessionCleanupGate.isActive(sessionId)) {
            if (sessionCleanupGate.wasCleaned(sessionId)) {
                // issue #538-b：该代际已收尾（控制连接已由收尾流程断开），迟到失败静默跳过。
                FileLog.d(TAG, "teardownFailedHandshake: session #$sessionId already cleaned — skipping")
            } else {
                FileLog.d(
                    TAG,
                    "teardownFailedHandshake: stale session #$sessionId " +
                        "(active #${sessionCleanupGate.activeSessionId}) — skipping",
                )
            }
            return
        }
        if (conn != null && controlConnection === conn) {
            try {
                conn.disconnect()
            } catch (e: Exception) {
                FileLog.w(TAG, "teardownFailedHandshake: disconnect failed: ${e.message}")
            }
        }
    }

    /**
     * TOFU 配对准入校验：已固定指纹直接放行；未知对端弹出含 6 位 SAS 的确认弹窗并限时等待用户决策。
     * 拒绝、超时或连接断开一律返回 false，绝不签发会话令牌或启动 vd-server。
     */
    private suspend fun authorizePeerBeforeHandshake(conn: Connection, deviceName: String): Boolean {
        val gate = PeerAuthorizationGate(ClientTlsStore.peerStore(this))
        val approved = gate.authorize(
            peerFingerprint = conn.peerCertificateFingerprint,
            sasCode = conn.pairingSasCode,
            deviceName = deviceName,
            requestPairingApproval = { challenge -> awaitUserPairingDecision(challenge) },
        )
        if (approved) {
            ClientTlsStore.refresh(this)
        }
        return approved
    }

    private suspend fun awaitUserPairingDecision(challenge: PairingChallenge): Boolean {
        FileLog.i(
            TAG,
            "Awaiting user TOFU pairing confirmation for ${challenge.deviceName} " +
                "(fp=${TlsIdentity.formatShortFingerprint(challenge.peerFingerprintSha256)})",
        )
        postPairingNotification(challenge)
        return try {
            PairingApprovalCoordinator.requestApproval(challenge)
        } finally {
            cancelPairingNotification()
        }
    }

    private fun postPairingNotification(challenge: PairingChallenge) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            FileLog.w(TAG, "POST_NOTIFICATIONS denied — pairing alert will show in-app when foregrounded")
            return
        }
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val formattedSas = challenge.sasCode.chunked(SAS_GROUP_SIZE).joinToString(" ")
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            PAIRING_NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, ClientApp.CHANNEL_PAIRING)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.notification_pairing_title))
            .setContentText(getString(R.string.notification_pairing_text, challenge.deviceName, formattedSas))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setTimeoutAfter(PairingApprovalCoordinator.PAIRING_APPROVAL_TIMEOUT_MS)
            .setContentIntent(pendingIntent)
            .build()
        try {
            manager.notify(PAIRING_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            FileLog.w(TAG, "Failed to post pairing notification: ${e.message}")
        }
    }

    private fun cancelPairingNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(PAIRING_NOTIFICATION_ID)
    }

    /**
     * Real physical pixel size of the default display, bypassing compatibility
     * scaling.
     *
     * **Why not `resources.displayMetrics`:** when the app is subject to
     * screen-compat mode Android scales the reported metrics — the 2026-10-09
     * test phone (real 1368x3192 @560dpi) reports a 2992px long edge there.
     * Sizing the VD from it left the IME, whose width Chinese ROMs hardcode to
     * the *true* physical width (and which ignores VD density entirely), 200px
     * (~6.7%) wider than the VD at every DPI setting — the chopped-keyboard
     * bug. `maximumWindowMetrics` (API 30+) / `getRealMetrics` (API 29) report
     * the untouched physical size.
     */
    private fun realDisplaySize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        @Suppress("DEPRECATION")
        val display = wm?.defaultDisplay
        if (display != null) {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
            return dm.widthPixels to dm.heightPixels
        }
        // No default display: fall back to compat metrics rather than crash
        // the handshake — a slightly narrow VD degrades gracefully (cropped
        // IME), an exception here kills the whole connection.
        return resources.displayMetrics.let { it.widthPixels to it.heightPixels }
    }

    private fun handleHandshake(request: HandshakeRequest) {
        // P-M3: the version field was carried and never validated by any of the
        // three consumers — a peer claiming an incompatible version had its
        // trailing fields read at the wrong offsets. Reject at the boundary.
        requireSupportedProtocolVersion(request.protocolVersion)
        val conn = controlConnection ?: return
        val verifiedPeerFp = conn.peerCertificateFingerprint
        if (verifiedPeerFp == null || !ClientTlsStore.peerStore(this).isTrusted(verifiedPeerFp)) {
            FileLog.w(TAG, "Blocked handleHandshake from unpinned peer (fail-closed)")
            conn.disconnect()
            return
        }
        // issue #392：初始握手阶段若发现车机 App 版本落后，触发自动推送并断开当前会话让车机重连。
        // 返回 true 表示本次握手已被接管（不发握手响应、不建 VD、不部署），必须直接结束。
        if (handleCarAutoUpdate(request, conn)) return
        peerTextInputRequested = (request.supportedFeatures and FEATURE_TEXT_INPUT) != 0
        peerNavigationRequested = (request.supportedFeatures and FEATURE_NAVIGATION) != 0
        FileLog.i(
            TAG,
            "Text input bridge requested by car=$peerTextInputRequested, navigation=$peerNavigationRequested",
        )
        FileLog.i(TAG, "Car display: ${request.screenWidth}x${request.screenHeight} @${request.screenDpi}dpi fps=${request.targetFps} bitrate=${request.bitrate}")
        targetFps = request.targetFps
        targetBitrate = if (request.bitrate > 0) request.bitrate else VideoConfig.DEFAULT_BITRATE

        // issue #538-b：这里原先每次（重）握手都把收尾护栏重置，使同一代际可以被二次收尾；
        // 改为按代际一次性放行的闸门后不再需要 —— 新代际由 accept 处开闸。
        cacheDefaultIme()

        // Mid-stream re-handshake: the car rotated and is reusing the control
        // connection. Detach the old VD client under vdLock and run blocking
        // stopVdServer()/disconnect() I/O outside the lock so main-thread
        // cleanupSession() never stalls on vdLock.
        val oldVdClient: VirtualDisplayClient?
        synchronized(vdLock) {
            oldVdClient = vdClient
            vdClient = null
        }
        if (oldVdClient != null) {
            FileLog.i(TAG, "Re-handshake: tearing down old VD (rotation)")
            oldVdClient.stopVdServer()
            oldVdClient.disconnect()
        }

        // Create VD at car viewport size. The DPI/size computation (anti-crop
        // scale for Chinese-ROM IME hardcoding + DPI override vs. auto) lives
        // in VdDimensions (protocol-core); see it for the rationale. The phone
        // side MUST be the real physical size — see [realDisplaySize].
        val (phoneRealW, phoneRealH) = realDisplaySize()
        // issue #153 PB：档位随握手下发，手机在这一次建屏时取用；不在会话中 resize。
        // 老车机不带该尾字段 → decode 出 0 = VdAreaTier.AUTO（默认档）。
        val areaTier = VdAreaTier.normalize(request.vdAreaTier)
        // issue #202 A：尺寸与 DPI 都由 VdDimensions.resolve 单点决策，这里只取结果与来源。
        // 旧实现把 override 直接交给 coerceDpiOverride（越界夹到边界 480），于是
        // 「手滑输入 560」会被保存成一个看起来合法的 480 并在每次重连复现。
        val vd = VdDimensions.resolve(request, phoneRealW, phoneRealH, areaTier)
        val vdWidth = vd.width
        val vdHeight = vd.height
        val displayDpi = vd.dpi
        FileLog.i(TAG, "VD: ${vdWidth}x$vdHeight @${displayDpi}dpi (car ${request.screenWidth}x${request.screenHeight} @${request.screenDpi}dpi, phone real ${phoneRealW}x$phoneRealH, override=${request.dpiOverride}, areaTier=$areaTier, dpiSource=${vd.token})")
        // 非法/越界 override 已回落到自动标定值：这里必须是 W 级，现场才能解释"为什么不是 480"。
        vd.warning?.let { FileLog.w(TAG, it) }

        // Open lifecycle channel if not already open (survives re-handshakes).
        // A-03: created under vdLock so a concurrent handshake cannot double-bind.
        // 每次会话生成新的 256-bit 生命周期鉴权令牌，绝不写入日志或共享存储。
        val lifecycleTokenHex = synchronized(vdLock) {
            if (controlConnection !== conn) {
                FileLog.i(TAG, "Handshake superseded or session cleaned up before VD bind — aborting")
                return
            }
            val client = vdClient ?: VirtualDisplayClient(
                scope = serviceScope,
                appContext = this@ConnectionService,
                expectedAuthToken = VdLifecycle.generateAuthToken(),
            ).also {
                it.onStackEmpty = {
                    val c = controlConnection
                    if (c?.isConnected == true) {
                        try {
                            c.sendControl(ControlMsg.VD_STACK_EMPTY)
                        } catch (_: Exception) {}
                    }
                }
                it.onDisplayReady = {
                    val c = controlConnection
                    if (c?.isConnected == true) {
                        try {
                            c.sendControl(ControlMsg.VD_PORTS_BOUND)
                            FileLog.i(TAG, "Sent VD_PORTS_BOUND to car — direct video/input streaming")
                        } catch (e: Exception) {
                            FileLog.e(TAG, "Failed to send VD_PORTS_BOUND", e)
                        }
                    }
                    // issue #337：双方都支持文本桥时，请 vd-server 把默认输入法切到无 UI IME
                    if (peerTextInputRequested) {
                        val sent = it.sendEnableTextIme()
                        FileLog.i(TAG, "Requested headless IME switch (sent=$sent)")
                    }
                }
                // issue #337：19647 文本中继 → 主线程 InputConnection
                it.onTextCommit = { text -> TextInputBridge.commit(text) }
                it.onTextDelete = { count -> TextInputBridge.delete(count) }
                it.onTextEditorAction = { action -> TextInputBridge.action(action) }
                it.onTextOperationResult = { ok ->
                    sendTextInputState(if (ok) TextInput.STATE_READY else TextInput.STATE_FAILED)
                }
                it.onTextImeState = { state -> sendTextInputState(state) }
                it.onDisplayPower = { visible ->
                    serviceScope.launch(Dispatchers.Main) {
                        applyServerDisplayPower(visible)
                    }
                }
                it.onAppUninstallRequest = { pkg ->
                    serviceScope.launch(Dispatchers.Main) {
                        launchUserUninstallPrompt(pkg)
                    }
                }
                // issue #527：VD 前台应用变化 → ControlMsg.APP_STARTED（payload 与 lifecycle 同编码）
                // 回传车机，供导航栏快捷入口排除当前正在镜像的前台应用。
                it.onForegroundApp = { pkg ->
                    val c = controlConnection
                    if (c?.isConnected == true) {
                        try {
                            c.sendControl(ControlMsg.APP_STARTED, VdLifecycle.encodeForegroundApp(pkg))
                            FileLog.i(TAG, "Sent foreground app to car: ${pkg ?: "<none>"}")
                        } catch (e: Exception) {
                            FileLog.w(TAG, "Failed to send foreground app: ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }
                }
                it.startListening(VirtualDisplayClient.SERVER_PORT)
                vdClient = it
                FileLog.i(TAG, "VD lifecycle channel open on 127.0.0.1:${VirtualDisplayClient.SERVER_PORT}")
            }
            client.expectedAuthTokenHex
        }

        // 握手响应前校验应用私有目录中的 vd-server.jar SHA-256；失败时 fail-closed 中止部署，
        // 不再向对端通告未校验的 JAR 或继续启动引擎。
        val vdJarSha256 = ensureVdServerJarCurrent()
        if (vdJarSha256 == null) {
            FileLog.e(TAG, "VD jar verification failed — aborting handshake response & deployment (fail-closed)")
            return
        }
        val vdJarPath = VdDeploy.JAR_PATH
        // A-L18: snapshot the Shizuku decision ONCE and thread it through both
        // the response and the deploy path. Reading checkPermission() for the
        // response and isAvailable later for the deploy let a binder death
        // between the two produce "we said SHIZUKU but deployed nothing".
        val useShizuku = ShizukuManager.checkPermission()
        val connMethod = if (useShizuku) CONNECTION_METHOD_SHIZUKU else CONNECTION_METHOD_USB_ADB
        // issue #21：车机端 ADB 部署路径在收到本响应的同一段代码里就启动引擎，
        // 远早于 APP_LIST（后者要等 VD 生命周期连上、引擎已启动才发），所以白名单
        // 必须随握手响应下传，否则车机拼 argv 时只能传空集合 → 引擎日志
        // `Allowlist: not handed down`，建屏恢复会把隐私应用拉到车机屏。
        // 与 Shizuku 部署路径同一份来源（AppListBuilder.allowedPackages）。
        val allowedPackages = appListBuilder.allowedPackages().orEmpty()
        // 安全加固：每次握手生成全新的 256-bit 随机密钥，仅在内存中经控制通道发给对端并注入
        // vd-server 进程环境变量（绝不落盘、绝不打入任何日志）。
        val sessionAuthToken = VdSessionAuth.newAuthToken()
        val resp = HandshakeResponse(
            accepted = true,
            deviceName = android.os.Build.MODEL,
            displayWidth = request.screenWidth,
            displayHeight = request.screenHeight,
            virtualDisplayId = -1,
            adbPort = Ports.ADB_PORT,
            vdServerJarPath = vdJarPath,
            connectionMethod = connMethod,
            vdDpi = displayDpi,
            // 让无 Shizuku 的部署端（桌面 ADB 路径）也能用放大的 VD 尺寸防 IME
            // 裁切——桌面自己的视口是编码尺寸，不是 VD 尺寸（2026-10-09 实锤：
            // 桌面按 1280x720 建 VD，IME 1368px 键盘行被切 88px）。
            vdWidth = vdWidth,
            vdHeight = vdHeight,
            // 采集端能力位（issue #72, Refs #13）。代理判据 = SDK_INT >= 30，理由与
            // 已知误报见 [phoneAudioFeatures] 的 KDoc —— 此处无法拿到真实
            // REMOTE_SUBMIX 结果（响应构造早于 vd-server 部署），不假装精确。
            // issue #337：同时上报文本输入桥位（FEATURE_TEXT_INPUT）。
            supportedFeatures = phoneFeatures(Build.VERSION.SDK_INT),
            allowedPackages = allowedPackages,
            vdServerJarSha256 = vdJarSha256,
            sessionAuthToken = sessionAuthToken,
            lifecycleToken = HandshakePolicy.responseLifecycleToken(connMethod, lifecycleTokenHex),
        )
        handshakeJob?.cancel()
        handshakeJob = serviceScope.launch(Dispatchers.IO) {
            try {
                conn.sendControl(ControlMsg.HANDSHAKE_RESPONSE, resp.encode())
                FileLog.i(
                    TAG,
                    "Handshake response sent (allowlist=" +
                        (allowedPackages.size.takeIf { it > 0 }?.toString() ?: "<not handed down>") + ")",
                )
                // issue #204：握手成功是「链路真的通」的最硬证据。系统回调可能再也不来
                // （现场 16:36:37 lost 之后再无 available，而 16:36:42 会话照常建立），
                // 这里用真实流量把监控状态拉回 available，只改状态与日志，不触发重建。
                networkMonitor?.onTrafficConfirmed()
            } catch (e: Exception) {
                FileLog.e(TAG, "Failed to send handshake response", e)
                return@launch
            }

            // 每次握手（首连与旋转重握手都走这里）都把手机端的诊断开关同步给车机。
            // 车机端 startConnection 会把 logWriter 重置成 BuildConfig.DEBUG，
            // 旧的实现只有用户手动切换设置时才发 LOG_TOGGLE，于是 release 下每次
            // 重连后车机日志都被静默关掉（issue #72）。放在握手响应之后，是因为
            // 车机在发 HANDSHAKE_REQUEST 之前就注册好了 Channel.DATA 处理器。
            syncLogToggle(conn)
            if (peerNavigationRequested) {
                startNavigationForwarding(conn)
            } else {
                stopNavigationForwarding()
            }

            // If Shizuku is available, deploy VD server directly BEFORE waiting for lifecycle connection
            if (useShizuku) {
                startVdServerViaShizuku(
                    request.screenWidth,
                    request.screenHeight,
                    vdWidth,
                    vdHeight,
                    displayDpi,
                    vdJarSha256,
                    vd.token,
                    sessionAuthToken,
                    lifecycleTokenHex,
                )
            }

            // Wait for VD to connect on the lifecycle channel already opened.
            // Runs inside handshakeJob — cancelled properly on reconnect.
            val client = vdClient ?: return@launch
            if (!client.isConnected) {
                if (client.acceptConnection(VirtualDisplayClient.SERVER_PORT)) {
                    FileLog.i(TAG, "VD server lifecycle connected (displayId=${client.displayId})")
                    withContext(Dispatchers.Main) {
                        _serviceState.value = State.STREAMING
                        // issue #338：进入 STREAMING 默认隐藏手机屏；若 vd-server 在
                        // STREAMING 落定前已下发显式指令，以该指令为准（不覆盖用户刚刚的显示）。
                        val hidden = pendingPhoneScreenHidden ?: true
                        pendingPhoneScreenHidden = null
                        setPhoneScreenHiddenState(hidden, "streaming_started")
                    }
                    appListBuilder.sendAppList(conn)
                } else {
                    FileLog.w(TAG, "VD server did not connect within timeout — tearing down")
                    withContext(Dispatchers.Main) { cleanupSession() }
                    return@launch
                }
            }
        }
    }

    /**
     * issue #392：握手阶段比对车机版本，发现车机 App 落后时自动推送内嵌车机包。
     *
     * 判定全部在纯函数 [CarAutoUpdatePolicy.decide]；这里只负责读开关/prefs 与接线：
     * 开关 `car_auto_update`（[AppPrefs.CAR_AUTO_UPDATE]，默认关，登记 `docs/FLAGS.md`）。
     * 仅在初始握手（非 STREAMING）触发；触发后立刻记冷却时间戳、以控制连接对端 IP
     * 调 [CarAppInstallHost.installCarApp]（复用 `CarInstallCoordinator` 的 ADB 推装与版本复查，
     * 受 `installInFlight` 单飞护栏约束），再在 Main 上 `cleanupSession()` 断开当前会话让车机重连。
     *
     * @return true 表示已触发自动推送并安排断开会话，调用方必须直接结束本次握手。
     */
    private fun handleCarAutoUpdate(request: HandshakeRequest, conn: Connection): Boolean {
        val now = System.currentTimeMillis()
        val decision = CarAutoUpdatePolicy.decide(
            enabled = getSharedPreferences(AppPrefs.FILE_NAME, MODE_PRIVATE)
                .getBoolean(AppPrefs.CAR_AUTO_UPDATE, false),
            streaming = _serviceState.value == State.STREAMING,
            phoneVersionName = BuildConfig.VERSION_NAME,
            carVersionName = request.appVersionName,
            embeddedApkExists = java.io.File(filesDir, "app-server.apk").exists(),
            installInFlight = carAppInstallHost.installInFlight.get(),
            nowMs = now,
            lastAttemptAtMs = carAutoUpdateLastAttemptAtMs,
        )
        if (decision != CarAutoUpdateDecision.TRIGGER) {
            if (decision != CarAutoUpdateDecision.DISABLED) {
                FileLog.d(TAG, "Car auto update skipped: $decision (car=${request.appVersionName}, phone=${BuildConfig.VERSION_NAME})")
            }
            return false
        }
        // 先记冷却时间戳再触发：成功/失败都计入，车机重连或安装未生效时不会紧循环重试。
        carAutoUpdateLastAttemptAtMs = now
        val carIp = conn.remoteAddress
        FileLog.i(TAG, "Car app outdated (car=${request.appVersionName}, phone=${BuildConfig.VERSION_NAME}) — auto push to $carIp via ADB")
        carAppInstallHost.installCarApp(carIp)
        // 断开当前控制连接让车机重连（不改协议、不恢复旧车机更新控制帧；安装成功后 CarAppInstaller 会 am start 重启车机 App）。
        serviceScope.launch(Dispatchers.Main) { cleanupSession() }
        return true
    }

    /**
     * 把手机端的诊断日志开关下发给车机（issue #72）。
     *
     * 车机端 CarConnectionService 每次 `startConnection` 都会把
     * `CarLogWriter` 重置为 `BuildConfig.DEBUG`（release 下为关），只有收到
     * `DataMsg.LOG_TOGGLE` 才会重新打开。手机端只在用户手动切换设置时发过这一帧，
     * 所以「手机上开着日志 + 中途断线重连」的组合会让车机端整段会话静默无日志。
     *
     * 失败不影响会话：一帧诊断数据的丢失不能反过来把连接打掉。
     */
    private fun syncLogToggle(conn: Connection) {
        try {
            conn.sendData(DataMsg.LOG_TOGGLE, byteArrayOf(if (FileLog.enabled) 1 else 0))
            FileLog.i(TAG, "Log toggle synced to car: ${FileLog.enabled}")
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to sync log toggle to car: ${e.message}")
        }
    }

    /** 双方协商 `FEATURE_NAVIGATION` 后订阅进程内导航状态并节流上行至车机。 */
    private fun startNavigationForwarding(conn: Connection) {
        navigationForwardJob?.cancel()
        navigationThrottle.reset()
        navigationForwardJob = serviceScope.launch(Dispatchers.IO) {
            NavigationStateBus.state.collect { navState ->
                if (navState == null || !conn.isConnected || controlConnection !== conn) return@collect
                val nowMs = SystemClock.elapsedRealtime()
                if (!navigationThrottle.shouldSend(navState, nowMs)) return@collect
                try {
                    if (conn.trySendData(DataMsg.NAVIGATION_STATE, navState.encode())) {
                        navigationThrottle.markSent(navState, nowMs)
                    }
                } catch (e: Exception) {
                    FileLog.w(TAG, "Failed to send NAVIGATION_STATE: ${e.message}")
                }
            }
        }
    }

    private fun stopNavigationForwarding() {
        navigationForwardJob?.cancel()
        navigationForwardJob = null
        navigationThrottle.reset()
    }

    // ─── VD Server Connection ───

    /**
     * Start the VD server process directly on the phone using Shizuku.
     *
     * Shizuku provides shell-level privileges so the phone can run app_process
     * without waiting for the car's USB ADB connection. The VD server will
     * reverse-connect to localhost:19647 as usual.
     *
     * issue #537：Shizuku 未就绪窗口（binder 未回来 / 抖动）不再每轮 fail-closed 拆整条会话。
     * 未就绪时进入「等待 Shizuku」状态并经 [ShizukuWaitRetry] 指数退避（1/2/4/8s，单次上限 15s，
     * 总预算 60s），binder 恢复后再推进部署；只有确定性失败（部署失败后 Shizuku 仍可用）或
     * 等待预算耗尽才按 fail-closed 拆会话。部署校验（暂存 / SHA-256 / 鉴权）本身不变。
     */
    private suspend fun startVdServerViaShizuku(
        carWidth: Int,
        carHeight: Int,
        vdWidth: Int,
        vdHeight: Int,
        dpi: Int = VideoConfig.DEFAULT_FALLBACK_DPI,
        jarSha256: String,
        dpiSource: String = "-",
        authToken: String = "",
        lifecycleTokenHex: String? = null,
    ) {
        try {
            val allowedPackages = appListBuilder.allowedPackages().orEmpty()
            val localJarFile = java.io.File(filesDir, VdDeploy.JAR_NAME)
            val retry = newShizukuWaitRetry()
            val result = runShizukuDeployLoop(
                retry = retry,
                isDeployReady = { ShizukuManager.isDeployReady() },
                deploy = {
                    ShizukuVdDeployer.deploy(
                        carWidth = carWidth,
                        carHeight = carHeight,
                        vdWidth = vdWidth,
                        vdHeight = vdHeight,
                        dpi = dpi,
                        targetFps = targetFps,
                        targetBitrate = targetBitrate,
                        carHost = controlConnection?.remoteAddress ?: VdDeployArgs.CAR_HOST_ANY,
                        allowedPackages = allowedPackages,
                        dpiSource = dpiSource,
                        expectedSha256 = jarSha256,
                        localJarFile = localJarFile,
                        authToken = authToken,
                        lifecycleTokenHex = lifecycleTokenHex,
                    )
                },
                onDeployFailure = { outcome, attempt -> handleShizukuDeployFailure(outcome, attempt) },
                onLaunched = { outcome ->
                    onShizukuDeployLaunched(outcome, vdWidth, vdHeight, dpi, jarSha256)
                },
            )
            if (result is ShizukuWaitRetry.Result.WaitBudgetExhausted) {
                FileLog.e(
                    TAG,
                    "Shizuku still not ready after ${result.waitedMs}ms (${result.waitCount} waits, " +
                        "${result.attempts} attempts) — tearing down (fail-closed, issue #537)",
                )
                cleanupSession()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLog.e(TAG, "Shizuku VD server start failed", e)
        }
    }

    /** issue #537：等待 Shizuku 退避状态机的接线（1/2/4/8s，单次上限 15s；总预算 60s）。 */
    private fun newShizukuWaitRetry(): ShizukuWaitRetry = ShizukuWaitRetry(
        clockMs = { SystemClock.elapsedRealtime() },
        sleep = { delay(it) },
        onWait = { waitMs, waitNo, waitedMs ->
            FileLog.w(
                TAG,
                "Shizuku not ready — waiting ${waitMs}ms before retry #$waitNo " +
                    "(waited=${waitedMs}ms/${ShizukuWaitRetry.DEFAULT_MAX_TOTAL_WAIT_MS}ms, " +
                    "state=WAIT_SHIZUKU, issue #537)",
            )
        },
    )

    /**
     * issue #537：单次部署失败后的处置。
     *
     * 再探一次 binder：仍可用 → 确定性失败，保留原 fail-closed 日志并拆会话；
     * 已不可用（binder dead / 服务未就绪）→ 不当终态（候选 C），返回 `WAIT_AND_RETRY`
     * 交给 [ShizukuWaitRetry] 退避后重试。
     */
    private fun handleShizukuDeployFailure(outcome: VdDeployOutcome?, attempt: Int): ShizukuWaitRetry.Step {
        // 短路顺序：binder 不可 ping 时不调 checkPermission()，避免把缓存权限重新刷回 isAvailable=true。
        val step = shizukuFailureStep(ShizukuManager.isBinderAlive() && ShizukuManager.checkPermission())
        if (step == ShizukuWaitRetry.Step.FAIL_CLOSED) {
            val message = if (outcome == null) {
                "Shizuku VD server staging/verification/auth failed — tearing down (fail-closed)"
            } else {
                "VD server launch failed (Shizuku execBackground returned false) — tearing down"
            }
            FileLog.e(TAG, message)
            cleanupSession()
        } else {
            FileLog.w(
                TAG,
                "Shizuku deploy attempt #$attempt failed while Shizuku unavailable — will retry (issue #537)",
            )
        }
        return step
    }

    /** issue #537：部署成功后的现场记录（强制 kill 提示、会话 token、jar SHA-256）。 */
    private fun onShizukuDeployLaunched(
        outcome: VdDeployOutcome,
        vdWidth: Int,
        vdHeight: Int,
        dpi: Int,
        jarSha256: String,
    ) {
        if (outcome.forcedKill) {
            FileLog.w(TAG, "Previous VD server did not exit in time — forced kill used")
        }
        // issue #180：记住本次会话的 token，收尾时用它写自己那份哨兵。
        vdSessionToken = outcome.sessionToken
        FileLog.i(TAG, "VD server session token: ${outcome.sessionToken}")
        // 打出 jar SHA-256：测试时可直接从日志确认这次跑的是哪一版引擎，
        // 避免"装了新 APK 却跑旧代码"无从查证。
        FileLog.i(TAG, "VD server started via Shizuku: ${vdWidth}x$vdHeight @${dpi}dpi jarSha256=$jarSha256")
    }

    // ─── Data (from car) ───

    internal fun handleDataFrame(
        frame: FrameCodec.Frame,
        sessionId: Int = sessionCleanupGate.activeSessionId,
    ) {
        if (!isSessionAuthorized(sessionId)) {
            FileLog.w(
                TAG,
                "Dropping unauthorized DATA frame type=0x${frame.messageType.toString(16)} (session #$sessionId)",
            )
            return
        }
        when (frame.messageType) {
            DataMsg.CAR_LOG -> {
                // A-05: the DATA dispatch is asynchronous (the reader does not
                // throttle it) and MAX_PAYLOAD_SIZE used to be 128MB, so a peer
                // could push a single "log line" that allocated up to 256MB as a
                // String and entered the unbounded FileLog queue. Cap the line;
                // truncate rather than drop so the rest of the log stays usable.
                val cap = CAR_LOG_LINE_MAX_BYTES
                val bytes = frame.payload
                if (bytes.size > cap) {
                    FileLog.w(TAG, "CAR_LOG frame ${bytes.size}B exceeds $cap — truncating")
                }
                val safe = if (bytes.size > cap) bytes.copyOf(cap) else bytes
                val line = String(safe, Charsets.UTF_8)
                // issue #276：车机行尾带 [mono=N] 时，把行首时间戳换算成手机墙钟的
                // 「产生时刻」并追加 rx=<延迟>ms；没有基准（老车机 / 未握手）原样落盘。
                val bridge = carLogClock
                FileLog.i("CarLog", bridge?.annotate(line, SystemClock.elapsedRealtime()) ?: line)
                PhoneDiagSnapshot.onCarLogRx(bridge?.lastAnnotatedDelayMs) // issue #533
            }
            DataMsg.MEDIA_ACTION -> {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (audioManager == null) {
                    FileLog.w(TAG, "MEDIA_ACTION dropped: AudioManager unavailable")
                } else {
                    val downTime = SystemClock.uptimeMillis()
                    handleMediaActionPayload(
                        payload = frame.payload,
                        dispatchKeyEvent = { keyAction, keyCode ->
                            audioManager.dispatchMediaKeyEvent(
                                KeyEvent(downTime, downTime, keyAction, keyCode, 0),
                            )
                        },
                        logWarn = { msg -> FileLog.w(TAG, msg) },
                    )
                }
            }
        }
    }

    // ─── Car App Install via ADB ───

    private val carAppInstallHost: CarAppInstallHost by lazy {
        CarAppInstallHost(
            context = this,
            scope = serviceScope,
            connectedCarIp = { controlConnection?.remoteAddress },
            onReinstalled = { appListBuilder.resetIconHashes() },
            ensureAssetsReady = { ensureAssetsReady() },
            onStatus = { kind, msg ->
                _installStatusFlow.value = msg
                _installStatusKindFlow.value = kind
            },
        )
    }

    fun installCarApp(explicitIp: String? = null) {
        carAppInstallHost.installCarApp(explicitIp)
    }

    // ─── Cleanup ───

    /**
     * issue #538-b：向 [SessionCleanupGate] 申请本代际的收尾权，并按判定结果落日志；只有
     * [CleanupDecision.RUN] 返回 true。`NO_SESSION`（0 哨兵/无活跃会话）静默返回且不占护栏；
     * `ALREADY_CLEANED`（同代际第二次进入）与 `STALE`（已被新代际取代的迟到 `finally`）跳过。
     */
    private fun beginCleanup(sessionId: Int): Boolean = when (sessionCleanupGate.tryBeginCleanup(sessionId)) {
        // 没有归属任何会话（WAITING/IDLE，或监听循环未 accept 就被取消）——
        // 空操作且不占用护栏，静默返回（消除 `stale session #0 (active #N)` 噪声）。
        CleanupDecision.NO_SESSION -> false
        CleanupDecision.ALREADY_CLEANED -> {
            FileLog.d(TAG, "cleanupSession: already cleaned up session #$sessionId — skipping")
            false
        }
        CleanupDecision.STALE -> {
            FileLog.d(
                TAG,
                "cleanupSession: stale session #$sessionId " +
                    "(active #${sessionCleanupGate.activeSessionId}) — skipping",
            )
            false
        }
        CleanupDecision.RUN -> true
    }

    /**
     * Tear the current session down.
     *
     * 历史（幂等护栏的由来）：`cleanupSession()` 曾有 7 个调用点（两个网络回调、监听 `finally`、
     * 握手失败、`stopEverything`、`onDestroy`）且无任何护栏，一次断连会把整套收尾（杀 vd-server +
     * 恢复物理屏）跑多遍。`client-20261005-164828.log` 实测 **1** 条 `Car disconnected` 打出
     * **9** 条 `Force-waking physical display`，重复收尾还会和前一次的 `pkill` 竞态导致 VD 泄漏。
     * 随后引入「代际 id + 每代际一个原子布尔」两道护栏（audit A-01）。
     *
     * issue #538-b：两道护栏合并为纯逻辑 [SessionCleanupGate]，并把历史上由调用方重置护栏
     * （`stopEverything` / `handleHandshake`）导致的同代际二次收尾、以及监听循环拿 0 哨兵做代际
     * 比较导致的 `stale session #0` 噪声一并收口。
     *
     * @param sessionId generation this teardown belongs to; default = 当前活跃代际。
     *   幂等判定与日志由 [beginCleanup] 统一处理，只有取得本代际收尾权才会执行下面的收尾体。
     */
    private fun cleanupSession(sessionId: Int = sessionCleanupGate.activeSessionId) {
        if (!beginCleanup(sessionId)) return
        FileLog.i(TAG, "cleanupSession: tearing down session #$sessionId")
        authorizedSessionId = 0
        activeConnectionAuthorized = false
        cancelPairingNotification()
        handshakeJob?.cancel()
        handshakeJob = null
        // issue #276：会话结束丢弃时钟基准，下个会话必须重新握手采样。
        carLogClock = null
        // Snapshot + clear shared state synchronously so a concurrent handshake
        // sees the old client gone (the RMW itself is inside vdLock).
        val client: VirtualDisplayClient?
        synchronized(vdLock) {
            client = vdClient
            vdClient = null
        }
        // issue #76：没有 VD 的空会话（对端在握手前就 EOF / 握手超时）不需要
        // power-reset、IME 恢复、KEYCODE_WAKEUP 和 MainActivity 拉起；这些动作
        // 反而会在用户没有发起投屏时点亮/打扰物理屏。只有真正创建过 VD 才恢复。
        val hadVd = client != null
        val conn = controlConnection
        controlConnection = null
        activeConnection = null
        // issue #151：会话结束清掉上报节流基准，重连后的第一帧立即上屏。
        phoneBatteryReporter?.onSessionEnded()
        appListBuilder.resetIconHashes() // Force resend icons on reconnect
        // issue #338：会话结束立刻撤掉遮罩状态，WAITING/IDLE 下永远不会渲染黑遮罩。
        pendingPhoneScreenHidden = null
        _phoneScreenHidden.value = false
        // issue #529：会话结束取消待触发的自动重新遮罩，不得跨会话残留。
        cancelPhoneScreenRevealAutoHide()
        _serviceState.value = State.WAITING
        peerTextInputRequested = false
        peerNavigationRequested = false
        stopNavigationForwarding()
        val ime = savedDefaultIme
        savedDefaultIme = null
        // issue #180：token 跟会话一起快照——收尾协程可能在下一轮部署之后才跑，
        // 那时字段里已经是新会话的 token。
        val vdToken = vdSessionToken
        vdSessionToken = null

        // Everything that can block runs on the process-lifetime teardownScope,
        // never on the caller's thread: cleanupSession is invoked from Main
        // (loop finally, stopEverything) and from the network callbacks, and
        // stopVdServer() joins a write worker for up to 1s (audit A-04).
        //
        // Order preserved: graceful CMD_STOP → channel close → panel/IME restore.
        // Runs on process-lifetime scope because onDestroy() cancels serviceScope —
        // a restore launched there would die before `cmd display power-reset`.
        teardownScope.launch {
            // Graceful stop: CMD_STOP first so the engine's readLifecycleCommands()
            // sets running=false and its finally block runs cleanup() (releases the
            // VD, restores IME + letterbox + screen settings, re-powers the panel).
            // Only if that does not take effect do we fall through to the shell kill
            // inside PhoneDisplayRestorer.
            try {
                client?.stopVdServer()
            } catch (e: Exception) {
                FileLog.w(TAG, "stopVdServer: ${e.message}")
            }
            try {
                client?.disconnect()
            } catch (e: Exception) {
                FileLog.w(TAG, "vdClient disconnect: ${e.message}")
            }
            try {
                conn?.disconnect()
            } catch (e: Exception) {
                FileLog.w(TAG, "control disconnect: ${e.message}")
            }
            // Runs on PhoneDisplayRestorer's own process-lifetime scope: the two-stage
            // stop + `cmd display power-reset` cannot be cancelled by onDestroy().
            if (hadVd) {
                displayRestorer.restore(ime, vdToken)
            } else {
                FileLog.i(TAG, "cleanupSession: empty session — skip physical display restore")
            }
            // 会话收尾日志在 IO 线程刷盘，避免缓冲区内最后几行遗失
            FileLog.flushBlocking()
        }
    }

    private fun stopEverything() {
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        // Explicit user stop / Service teardown must always run the teardown,
        // even if a network callback already cleaned up this session.
        // issue #538-b：不再重置护栏强行二次收尾 —— 未收尾的代际闸门本就放行（accept 时开闸）；
        // 已收尾的代际（网络回调 / 握手失败 / 监听 finally 先清理）幂等跳过，不再打出第二条
        // `tearing down session #N` 与 `empty session — skip physical display restore`。
        cleanupSession()
        // issue #200：用户主动停止/重开是一条全新的生命周期，不能被上一轮的
        // 重建冷却窗口挡住。
        networkRebuildPolicy.reset()
        appListBuilder.resetIconHashes()
        serviceRegistration?.unregister()
        serviceRegistration = null
        pendingPhoneScreenHidden = null
        _phoneScreenHidden.value = false
        cancelPhoneScreenRevealAutoHide()
        _serviceState.value = State.IDLE
    }

    // ─── System ───

    /**
     * 安全加固：收到 vd-server 转发的卸载请求后，二次校验包名格式与车机白名单，
     * 再调起 Android 系统卸载确认框（由用户确认，而非 shell UID 静默卸载）。
     */
    private fun launchUserUninstallPrompt(packageName: String) {
        val safePkg = try {
            requirePackageName(packageName)
        } catch (e: Exception) {
            FileLog.w(TAG, "Ignoring invalid uninstall request: ${e.message}")
            return
        }
        val allowed = appListBuilder.allowedPackages().orEmpty()
        if (allowed.isNotEmpty() && safePkg !in allowed) {
            FileLog.w(TAG, "Rejected uninstall prompt for non-allowlisted package: $safePkg")
            return
        }
        try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", safePkg, null)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            FileLog.i(TAG, "Launched system uninstall confirmation for $safePkg")
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to launch uninstall confirmation for $safePkg: ${e.message}")
        }
    }

    /**
     * issue #338：vd-server 经 lifecycle 通道下发的手机屏显示/隐藏指令。
     * 在 STREAMING 之外（例如握手中/已收尾）只记 pending，避免迟到帧把遮罩盖回来。
     */
    private fun applyServerDisplayPower(visible: Boolean) {
        val hidden = !visible
        pendingPhoneScreenHidden = hidden
        if (_serviceState.value == State.STREAMING) {
            setPhoneScreenHiddenState(hidden, "vd_server")
        } else {
            FileLog.i(TAG, "Phone screen mask deferred: visible=$visible state=${_serviceState.value}")
        }
    }

    /** 单一遮罩状态写入口：更新 flow + 日志 + 前台通知（状态/动作文案随 hidden 变化）。 */
    private fun setPhoneScreenHiddenState(hidden: Boolean, reason: String) {
        val changed = _phoneScreenHidden.value != hidden
        _phoneScreenHidden.value = hidden
        // issue #529：只有手机侧显露（phone_action）才自动重新遮罩；隐藏、车机接管与
        // 离开 STREAMING 都取消待触发任务并复位策略。
        if (hidden) {
            cancelPhoneScreenRevealAutoHide()
        } else if (reason == "phone_action" && _serviceState.value == State.STREAMING) {
            schedulePhoneScreenRevealAutoHide()
        } else {
            cancelPhoneScreenRevealAutoHide()
        }
        if (changed) {
            FileLog.i(TAG, "Phone screen mask: hidden=$hidden ($reason)")
            // issue #345：手机端本地切换/进入 STREAMING 的初始态都要回传车机，避免开关不一致。
            if (_serviceState.value == State.STREAMING) sendPhoneScreenState(hidden)
        }
        if (_serviceState.value == State.STREAMING) {
            updateNotification(streamingNotificationMessageRes(hidden, _phoneScreenRevealState.value))
        }
    }

    /**
     * issue #529：调度手机侧显露（`phone_action`）的自动重新遮罩 —— 30s 无交互后经同一
     * 单写入口写 `hidden=true (reveal_timeout)`（同步车机「Phone screen」开关与通知）。
     * 若设置页已关闭自动隐藏则跳过定时器；每次新的显露重新计时，旧任务取消。
     */
    private fun schedulePhoneScreenRevealAutoHide() {
        phoneScreenRevealJob?.cancel()
        phoneScreenRevealJob = null
        val autoHideEnabled = isPhoneScreenAutoHideEnabled()
        phoneScreenRevealPolicy.onPhoneReveal(
            nowMs = SystemClock.elapsedRealtime(),
            autoHideEnabled = autoHideEnabled,
        )
        publishPhoneScreenRevealState()
        if (!autoHideEnabled) return
        launchPhoneScreenRevealAutoHideTimer()
    }

    /** 显露期间收到用户触摸/输入/滚动时，重置 30 秒无操作倒计时并刷新 UI 截止时间。 */
    private fun reschedulePhoneScreenRevealAutoHide() {
        if (_serviceState.value != State.STREAMING || _phoneScreenHidden.value) return
        if (!phoneScreenRevealPolicy.onUserInteraction(SystemClock.elapsedRealtime())) return
        phoneScreenRevealJob?.cancel()
        publishPhoneScreenRevealState()
        launchPhoneScreenRevealAutoHideTimer()
    }

    /** 本次显露保持可见：取消当前自动隐藏定时器并置位单次保持标记。 */
    private fun holdPhoneScreenVisibleInternal() {
        if (_serviceState.value != State.STREAMING || _phoneScreenHidden.value) return
        phoneScreenRevealJob?.cancel()
        phoneScreenRevealJob = null
        phoneScreenRevealPolicy.holdVisible()
        publishPhoneScreenRevealState()
        updateNotification(
            streamingNotificationMessageRes(
                phoneScreenHidden = false,
                revealState = _phoneScreenRevealState.value,
            ),
        )
        FileLog.i(TAG, "Phone screen auto-hide paused for current reveal")
    }

    /** 设置页切换自动隐藏偏好时同步策略：关闭立即取消当前定时器，开启且未保持则重新开始计时。 */
    private fun onPhoneScreenAutoHidePrefChanged(enabled: Boolean) {
        phoneScreenRevealPolicy.setAutoHideEnabled(enabled)
        if (!enabled) {
            phoneScreenRevealJob?.cancel()
            phoneScreenRevealJob = null
            publishPhoneScreenRevealState()
        } else if (
            _serviceState.value == State.STREAMING &&
            !_phoneScreenHidden.value &&
            !phoneScreenRevealPolicy.isHeld
        ) {
            schedulePhoneScreenRevealAutoHide()
        } else {
            publishPhoneScreenRevealState()
        }
        if (_serviceState.value == State.STREAMING && !_phoneScreenHidden.value) {
            updateNotification(
                streamingNotificationMessageRes(
                    phoneScreenHidden = false,
                    revealState = _phoneScreenRevealState.value,
                ),
            )
        }
    }

    private fun launchPhoneScreenRevealAutoHideTimer() {
        phoneScreenRevealJob = serviceScope.launch {
            delay(PhoneScreenRevealPolicy.DEFAULT_REVEAL_AUTO_HIDE_MS)
            if (_serviceState.value == State.STREAMING &&
                !_phoneScreenHidden.value &&
                phoneScreenRevealPolicy.shouldAutoHide(SystemClock.elapsedRealtime())
            ) {
                setPhoneScreenHiddenState(hidden = true, reason = "reveal_timeout")
            }
        }
    }

    private fun isPhoneScreenAutoHideEnabled(): Boolean =
        getSharedPreferences(AppPrefs.FILE_NAME, MODE_PRIVATE)
            .getBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, true)

    private fun publishPhoneScreenRevealState() {
        _phoneScreenRevealState.value = phoneScreenRevealPolicy.snapshot()
    }

    /** issue #529：取消自动重新遮罩并复位策略（显式隐藏 / 非 STREAMING / 会话清理）。 */
    private fun cancelPhoneScreenRevealAutoHide() {
        phoneScreenRevealJob?.cancel()
        phoneScreenRevealJob = null
        phoneScreenRevealPolicy.reset()
        publishPhoneScreenRevealState()
    }

    private fun acquireWakeLock() = notifier.acquireWakeLock()

    private fun buildNotification(messageRes: Int): Notification =
        notifier.buildNotification(messageRes)

    private fun updateNotification(messageRes: Int) = notifier.updateNotification(messageRes)

    override fun onDestroy() {
        stopEverything()
        cancelPairingNotification()
        networkMonitor?.stop()
        networkMonitor = null
        phoneBatteryReporter?.stop()
        phoneBatteryReporter = null
        packageRemovedReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {}
        }
        packageRemovedReceiver = null
        notifier.releaseWakeLock()
        serviceScope.cancel()
        FileLog.flushBlocking(ON_DESTROY_FLUSH_TIMEOUT_MS)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ConnectionService"

        /** 服务销毁时等待日志刷盘的上限，避免主线程存储抖动触发 ANR。 */
        private const val ON_DESTROY_FLUSH_TIMEOUT_MS = 500L

        /** Max bytes of a single car→phone CAR_LOG line (audit A-05). */
        private const val CAR_LOG_LINE_MAX_BYTES = 8 * 1024

        /**
         * issue #76：从 accept 到首个控制帧的握手窗口。正常握手是毫秒级；
         * 5s 足够覆盖车机启动/首帧排队，又不会让空连接无限期挂着。
         */
        private const val HANDSHAKE_TIMEOUT_MS = 5_000L

        const val ACTION_START = "com.dilinkauto.client.START"

        /**
         * issue #306：`ACTION_START` 是否来自用户手动点「开始」。
         *
         * 缺省 false = App 自动拉起（MainActivity.onCreate / 车机 USB ADB 拉起），
         * 使用 [IdleExitPolicy.AUTO_START_TIMEOUT_MS]；true = 用户明确发起，
         * 使用设置页可配的分钟数。
         */
        const val EXTRA_MANUAL_START = "com.dilinkauto.client.extra.MANUAL_START"

        const val ACTION_STOP = "com.dilinkauto.client.STOP"
        const val ACTION_INSTALL_CAR = "com.dilinkauto.client.INSTALL_CAR"
        const val ACTION_ALLOWLIST_UPDATED = AllowlistRepository.ACTION_ALLOWLIST_UPDATED

        /** issue #338：手机本地切换黑屏遮罩（来自 MainActivity 双击显示、通知动作、页面按钮）。 */
        const val ACTION_SET_PHONE_SCREEN = "com.dilinkauto.client.SET_PHONE_SCREEN"
        const val EXTRA_PHONE_SCREEN_HIDDEN = "com.dilinkauto.client.extra.PHONE_SCREEN_HIDDEN"
        const val ACTION_PHONE_SCREEN_USER_ACTIVITY = "com.dilinkauto.client.PHONE_SCREEN_USER_ACTIVITY"
        const val ACTION_HOLD_PHONE_SCREEN_VISIBLE = "com.dilinkauto.client.HOLD_PHONE_SCREEN_VISIBLE"
        const val ACTION_PHONE_SCREEN_AUTO_HIDE_CHANGED = "com.dilinkauto.client.PHONE_SCREEN_AUTO_HIDE_CHANGED"
        const val EXTRA_PHONE_SCREEN_AUTO_HIDE = "com.dilinkauto.client.extra.PHONE_SCREEN_AUTO_HIDE"
        const val NOTIFICATION_ID = 1001
        const val PAIRING_NOTIFICATION_ID = 1002
        private const val SAS_GROUP_SIZE = 3

        /** Propagate log toggle to car. Called from settings UI and onCreate. */
        fun setLogEnabled(context: android.content.Context, enabled: Boolean) {
            FileLog.enabled = enabled
            // Persist both the value and the fact that user explicitly set it
            context.getSharedPreferences(AppPrefs.FILE_NAME, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(AppPrefs.LOG_ENABLED, enabled)
                .putBoolean(AppPrefs.LOG_ENABLED_USER_SET, true).apply()
            val conn = activeConnection
            if (activeConnectionAuthorized && conn != null && conn.isConnected) {
                try {
                    conn.sendData(DataMsg.LOG_TOGGLE, byteArrayOf(if (enabled) 1 else 0))
                } catch (_: Exception) {}
            }
        }

        private val _serviceState = MutableStateFlow(State.IDLE)
        val serviceState: StateFlow<State> = _serviceState.asStateFlow()

        /** 本机最新 IPv4 地址快照（由 refreshSubnetSnapshot 随网络事件与 WAITING 进入刷新）。 */
        private val _localIpAddresses = MutableStateFlow<List<String>>(emptyList())
        val localIpAddresses: StateFlow<List<String>> = _localIpAddresses.asStateFlow()

        /** issue #338：STREAMING 期间是否处于全屏黑遮罩（默认隐藏；仅本会话内存态）。 */
        private val _phoneScreenHidden = MutableStateFlow(false)
        val phoneScreenHidden: StateFlow<Boolean> = _phoneScreenHidden.asStateFlow()

        /** 临时显露期间的自动重新隐藏状态（开关、保持标记与倒计时截止时刻）。 */
        private val _phoneScreenRevealState = MutableStateFlow(PhoneScreenRevealState())
        val phoneScreenRevealState: StateFlow<PhoneScreenRevealState> = _phoneScreenRevealState.asStateFlow()

        /** 从手机侧（Activity/通知）请求隐藏或显示手机屏幕；只作用于当前 STREAMING 会话。 */
        fun setPhoneScreenHidden(context: Context, hidden: Boolean) {
            val intent = Intent(context, ConnectionService::class.java).apply {
                action = ACTION_SET_PHONE_SCREEN
                putExtra(EXTRA_PHONE_SCREEN_HIDDEN, hidden)
            }
            context.startService(intent)
        }

        /** 显露期间上报用户交互信号（由 MainActivity 节流调用），重置 30 秒无操作倒计时。 */
        fun notifyPhoneScreenUserActivity(context: Context) {
            if (_serviceState.value != State.STREAMING || _phoneScreenHidden.value) return
            val intent = Intent(context, ConnectionService::class.java).apply {
                action = ACTION_PHONE_SCREEN_USER_ACTIVITY
            }
            context.startService(intent)
        }

        /** 请求在本次显露期间保持手机屏幕可见（暂停 30 秒自动隐藏）。 */
        fun holdPhoneScreenVisible(context: Context) {
            if (_serviceState.value != State.STREAMING || _phoneScreenHidden.value) return
            val intent = Intent(context, ConnectionService::class.java).apply {
                action = ACTION_HOLD_PHONE_SCREEN_VISIBLE
            }
            context.startService(intent)
        }

        /** 更新设置页「自动重新隐藏手机屏幕」偏好，并在服务运行中立刻通知取消/重排定时器。 */
        fun setPhoneScreenAutoHide(context: Context, enabled: Boolean) {
            context.getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, enabled)
                .apply()
            val currentState = _phoneScreenRevealState.value
            _phoneScreenRevealState.value = currentState.copy(
                autoHideEnabled = enabled,
                autoHideDeadlineElapsedMs = if (enabled) currentState.autoHideDeadlineElapsedMs else null,
            )
            if (_serviceState.value != State.IDLE) {
                val intent = Intent(context, ConnectionService::class.java).apply {
                    action = ACTION_PHONE_SCREEN_AUTO_HIDE_CHANGED
                    putExtra(EXTRA_PHONE_SCREEN_AUTO_HIDE, enabled)
                }
                context.startService(intent)
            }
        }

        private val _installStatusFlow = MutableStateFlow("")
        val installStatusFlow: StateFlow<String> = _installStatusFlow.asStateFlow()

        /**
         * 结构化安装状态枚举（C-6，issue #330）。`null` = 尚无结构化信号（旧 producer /
         * 历史串），UI 回落 [InstallStatus.parse] 对文案做兜底分类。
         */
        private val _installStatusKindFlow = MutableStateFlow<InstallStatus?>(null)
        val installStatusKindFlow: StateFlow<InstallStatus?> = _installStatusKindFlow.asStateFlow()

        /** 清除已结束（错误/需授权/完成）的车机安装状态；进行中时不误清。 */
        fun clearInstallStatus() {
            if (_installStatusKindFlow.value?.isInProgress == true) return
            _installStatusFlow.value = ""
            _installStatusKindFlow.value = InstallStatus.IDLE
        }

        var activeConnection: Connection? = null
            private set

        @Volatile
        private var activeConnectionAuthorized: Boolean = false

        val pendingPairingRequest: StateFlow<PairingChallenge?>
            get() = PairingApprovalCoordinator.pendingRequest

        val pairingPromptState: StateFlow<PairingPromptState?>
            get() = PairingApprovalCoordinator.promptState

        /** 指定已配对接收端当前是否正处于活跃控制连接中（供设置页撤销确认弹窗提示中断风险）。 */
        fun isPeerActivelyConnected(fingerprintSha256: String): Boolean {
            val normalized = TlsIdentity.normalizeFingerprint(fingerprintSha256)
            val conn = activeConnection
            return normalized != null &&
                conn != null &&
                conn.isConnected &&
                conn.peerCertificateFingerprint == normalized
        }

        /** 撤销已配对设备：立即从持久化白名单移除，并断开当前正使用该指纹的活跃连接。 */
        fun revokePairedDevice(context: Context, fingerprintSha256: String): Boolean {
            val removed = ClientTlsStore.revoke(context, fingerprintSha256)
            val normalized = TlsIdentity.normalizeFingerprint(fingerprintSha256)
            val conn = activeConnection
            if (normalized != null && conn != null && conn.peerCertificateFingerprint == normalized) {
                FileLog.i(TAG, "Revoked active paired peer — disconnecting control channel immediately")
                conn.disconnect()
            }
            return removed
        }
    }
}
