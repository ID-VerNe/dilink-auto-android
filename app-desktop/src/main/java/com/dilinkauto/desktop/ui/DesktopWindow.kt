package com.dilinkauto.desktop.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import com.dilinkauto.desktop.DesktopApp
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.display.Screens
import kotlinx.coroutines.delay
import javax.swing.SwingUtilities

/** 主视图：镜像（手机画面）/ 应用启动器 / 显示设置。 */
enum class DesktopView { SETUP, MIRROR, APPS, DISPLAY }

/** 窗口级 `onPreviewKeyEvent` 路由所需的状态快照。 */
internal data class WindowShortcutState(
    val view: DesktopView,
    val shortcutsOpen: Boolean,
    val isTextInputFocused: Boolean,
)

/** 窗口级 `onPreviewKeyEvent` 快捷键回调集合。 */
internal data class WindowShortcutActions(
    val onToggleFullscreen: () -> Unit,
    val onToggleShortcuts: () -> Unit,
    val onCloseShortcuts: () -> Unit,
    val onGoBack: () -> Unit,
    val onGoHome: () -> Unit,
)

/**
 * 桌面窗口级快捷键路由（用于 `Window(onPreviewKeyEvent = ...)`）：
 * - `F11` / `F1` 在所有视图均生效；
 * - `Esc` 最高优先级关闭已打开的 `ShortcutDrawer`；抽屉关闭且处于镜像页、无文本输入框聚焦时发送返回；
 * - `Alt+Home` 在抽屉关闭、处于镜像页且无文本输入框聚焦时发送主页；
 * - 其余按键（含输入框内的 `Enter`）放行给下游控件处理。
 */
internal fun handleDesktopWindowPreviewKeyEvent(
    key: Key,
    eventType: KeyEventType,
    isAltPressed: Boolean,
    state: WindowShortcutState,
    actions: WindowShortcutActions,
): Boolean {
    if (eventType != KeyEventType.KeyDown) return false
    val mirrorNavigationAllowed =
        state.view == DesktopView.MIRROR && !state.shortcutsOpen && !state.isTextInputFocused
    return when {
        key == Key.F11 -> {
            actions.onToggleFullscreen()
            true
        }

        key == Key.F1 -> {
            actions.onToggleShortcuts()
            true
        }

        key == Key.Escape && state.shortcutsOpen -> {
            actions.onCloseShortcuts()
            true
        }

        key == Key.Escape && mirrorNavigationAllowed -> {
            actions.onGoBack()
            true
        }

        key == Key.MoveHome && isAltPressed && mirrorNavigationAllowed -> {
            actions.onGoHome()
            true
        }

        else -> false
    }
}

/**
 * 桌面窗口外壳：左侧导航栏 + 主视图。
 *
 * 直接把 [DesktopApp] 交给外壳（而不是十几个回调参数）：窗口模式的所有编排都在
 * 那里，UI 只负责"读状态、调方法"。会话代（[DesktopApp.Session]）变化时，
 * 视频组件按 generation 重建。
 *
 * **视频面板只在"镜像"页组合**（audit WIN-01）：AWT 组件恒在 Compose 内容之上，
 * 常驻组合会让「应用」「显示」两页被它盖住。
 *
 * [DesktopApp.Session.sessionEnded] 变为 true 时自动关窗退出（手机断开/会话出错时
 * 不留一个空窗口）。这个信号只由**没有被下一代顶替**的会话发出，所以"应用并重连"
 * 不会误关窗口（audit WIN-04，判据在 [DesktopApp]）；且只由**到过 STREAMING** 的
 * 会话发出 —— 启动失败（手机端未启动、连接被拒）时窗口保留，用户可点
 * 「应用并重连」重试（2026-10-09：否则双击 exe 3 秒即整窗退出，形同闪退）。
 *
 * 导航三键与车机端 `PersistentNavBar` 语义一致，但走输入口发
 * [com.dilinkauto.protocol.ControlMsg]：主页 = GO_HOME、返回 = GO_BACK、最近 = GO_RECENT。
 */
@Composable
fun DesktopWindow(app: DesktopApp, onClose: () -> Unit) {
    val session by app.session.collectAsState()
    val phoneHost by app.phoneHostFlow.collectAsState()
    val devMode by app.devModeFlow.collectAsState()
    val recentHosts by app.recentHostsFlow.collectAsState()
    val startupDpi by app.startupDpiFlow.collectAsState()
    val startupHwaccel by app.startupHwaccelFlow.collectAsState()
    val pairedDevices by app.pairedDevicesFlow.collectAsState()
    val ended by (session?.sessionEnded ?: NoSessionEnded).collectAsState()
    val keepAwake by app.keepAwakeOn.collectAsState()
    val hardwareInUse by (session?.hardwareDecode ?: NoHardwareDecodeState).collectAsState()
    val appList by (session?.apps ?: NoApps).collectAsState()
    val lastError by (session?.lastError ?: NoLastError).collectAsState()
    val pairingSasCode by app.pairingSasCode.collectAsState()
    val sessionState by (session?.state ?: NoState).collectAsState()
    val firstFrameReceived by (session?.firstFrameReceived ?: NoFirstFrameReceived).collectAsState()
    val inputConnected by (session?.inputConnected ?: NoInputConnected).collectAsState()
    val manuallyDisconnected by app.manuallyDisconnected.collectAsState()
    val reachedStreaming by (session?.reachedStreaming ?: NoReachedStreaming).collectAsState()
    val streamingDurationSeconds by (session?.streamingDurationSeconds ?: NoStreamingDuration).collectAsState()
    val selfHealAlert by app.selfHealAlert.collectAsState()
    val hasActiveSession = session != null && sessionState != SessionState.DISCONNECTED
    val decodeStatus = resolveDecodeStatus(
        hasActiveSession = hasActiveSession,
        sessionHwaccel = session?.activeHwaccel ?: startupHwaccel,
        hardwareInUse = hardwareInUse == true,
    )
    val hasPendingQualityReconnect = hasActiveSession &&
        (
            session?.activeDpi != startupDpi || session?.activeHwaccel != startupHwaccel
            )
    val connectionState = deriveDesktopConnectionUiState(
        phoneHost = phoneHost,
        hasSession = session != null,
        sessionState = sessionState,
        firstFrameReceived = firstFrameReceived,
        inputConnected = inputConnected,
    )

    var logNotice by remember(session?.generation, sessionState, selfHealAlert) { mutableStateOf<String?>(null) }
    var navControlHint by remember(session?.generation) { mutableStateOf<String?>(null) }
    var appLaunchHint by remember(session?.generation) { mutableStateOf<String?>(null) }
    LaunchedEffect(navControlHint) {
        if (navControlHint != null) {
            delay(NAV_CONTROL_HINT_DURATION_MS)
            navControlHint = null
        }
    }
    LaunchedEffect(appLaunchHint) {
        if (appLaunchHint != null) {
            delay(NAV_CONTROL_HINT_DURATION_MS)
            appLaunchHint = null
        }
    }

    fun dispatchNavCommand(label: String, action: () -> Boolean?) {
        if (action() == true) {
            navControlHint = null
        } else {
            navControlHint = "「$label」未发送：输入通道已断开"
        }
    }

    fun openLog() {
        logNotice = when (val result = app.openLogFile()) {
            is DesktopApp.LogOpenResult.Opened -> null
            is DesktopApp.LogOpenResult.Unavailable -> "${result.reason}：${result.path}"
        }
    }

    var view by remember {
        mutableStateOf(if (app.phoneHost == null) DesktopView.SETUP else DesktopView.MIRROR)
    }
    // 窗口宽度额外加上导航栏（audit WIN-14）：视频面板占的是"窗口宽 − 导航栏宽"，
    // 只有把导航栏算进去，这块区域才与握手视口同比例，画面不出现上下黑边。
    val windowState = rememberWindowState(
        size = DpSize(app.viewportWidth.dp + RAIL_WIDTH, app.viewportHeight.dp),
    )
    var fullscreen by remember { mutableStateOf(false) }
    var shortcutsOpen by remember { mutableStateOf(false) }
    val textInputFocusTracker = remember { TextInputFocusTracker() }
    // 每次进入"显示"页重新枚举显示器（audit WIN-11）：拔插外接屏后列表要能刷出来；
    // 只在首次组合时枚举一次的话，用户不重启应用就看不到新屏。
    val screens = remember(view) { if (view == DesktopView.DISPLAY) Screens.list() else emptyList() }

    // 手机物理屏的"意图"状态。连上后 vd-server 会拉起全屏黑遮罩（不熄物理面板），所以每一代会话都从
    // "已隐藏"起步 —— 用 generation 当 key，重连后自动归位，不会留下上一代的残影。
    var phoneScreenOn by remember(session?.generation) { mutableStateOf(false) }

    // 命令没进入输入通道时的提示（audit WIN-12）：此时开关不翻转，但要让用户知道原因。
    var phoneScreenHint by remember(session?.generation) { mutableStateOf<String?>(null) }
    var phoneScreenHintIsError by remember(session?.generation) { mutableStateOf(false) }

    LaunchedEffect(ended) {
        if (ended) onClose()
    }

    // 退出全屏的尺寸还原要直接操作 AWT 窗口（见 [applyWindowed]），而 F11 的
    // onKeyEvent 回调不在 FrameWindowScope 里、拿不到 window；由窗口内容在
    // 组合时用 SideEffect 回填。
    val composeWindowRef = remember { java.util.concurrent.atomic.AtomicReference<ComposeWindow?>(null) }

    /**
     * 退出全屏，并把窗口尺寸还原成"视口 + 导航栏"的规范物理尺寸（2026-10-10）。
     *
     * 实机铁证：125% 缩放屏上 1720x900 → 全屏 → 还原为 1376x720。诊断打点
     * （JNA 直读 GetWindowRect + 窗口 user 尺寸，临时，已删）确认的完整机制：
     *
     *  1. 退出全屏最终走 JDK 的 `GraphicsDevice.setFullScreenWindow(null)`
     *     （Window → ComposeWindow → ComposeWindowPanel → ComposeContainer →
     *     ComposeSceneMediator → WindowSkiaLayerComponent → SkiaLayer →
     *     FullscreenAdapter → PlatformOperations，逐层核对字节码）；它在
     *     Compose 里是**异步**执行的（snapshotFlow 收集器下一帧才跑），所以这里
     *     直接调 JDK 把它变成同步动作（这正是那整条链的全部实现，且 Compose 侧的
     *     全屏查询都从 JDK 实时状态推导，不会失联）。
     *  2. JDK 的还原有 bug：把保存的 user 坐标**直接当物理值**应用（native 少乘
     *     一次 125%）。实测还原后 user=1376x720、物理也=1376x720。
     *  3. 此时窗口 internal 的 user 尺寸恰好还是 1376x720（规范 dp 值），而 AWT
     *     对"尺寸未变"的 setSize 整体**短路** —— 直接"设回规范值"是 no-op，native
     *     停在被写错的物理尺寸上。想靠 WindowState.size 补偿也不行：更新器
     *     （`Window$5`）固定**先 size 后 placement**且值相等即跳过，尺寸要么在窗口
     *     仍处全屏时被下发，要么被跳过，最后都被 JDK 的还原覆盖。
     *
     * 修复 = 在 EDT 事件队列尾部"先弹再设回"：+1 打破相等、迫使 native 重算
     * （换算即回到正常 ×1.25 管道，连位置也一并复原），再设回规范值。实测 F11
     * 往返后物理 (60,60,1720x900) 与初始建窗一致，重复往返稳定。窗口状态交给
     * 监听器自然回写（数值域一致，更新器再应用时幂等）。
     */
    fun applyWindowed() {
        fullscreen = false
        windowState.placement = WindowPlacement.Floating
        val win = composeWindowRef.get() ?: return
        win.graphicsConfiguration.device.setFullScreenWindow(null)
        SwingUtilities.invokeLater {
            val width = app.viewportWidth + RAIL_WIDTH_PX
            val height = app.viewportHeight
            win.setSize(width + 1, height + 1)
            win.setSize(width, height)
        }
    }

    fun setFullscreen(on: Boolean) {
        if (on) {
            fullscreen = true
            windowState.placement = WindowPlacement.Fullscreen
        } else {
            applyWindowed()
        }
    }

    Window(
        onCloseRequest = onClose,
        title = "DiLink Desktop — ${phoneHost ?: "未配置"}",
        state = windowState,
        // 窗口级预览快捷键：F11/F1 全视图生效；Esc 优先关闭快捷键面板，其次与 Alt+Home 在镜像页全局路由。
        onPreviewKeyEvent = { event ->
            handleDesktopWindowPreviewKeyEvent(
                key = event.key,
                eventType = event.type,
                isAltPressed = event.isAltPressed,
                state = WindowShortcutState(
                    view = view,
                    shortcutsOpen = shortcutsOpen,
                    isTextInputFocused = textInputFocusTracker.isTextInputFocused,
                ),
                actions = WindowShortcutActions(
                    onToggleFullscreen = { setFullscreen(!fullscreen) },
                    onToggleShortcuts = { shortcutsOpen = !shortcutsOpen },
                    onCloseShortcuts = { shortcutsOpen = false },
                    onGoBack = { dispatchNavCommand("返回") { session?.goBack() } },
                    onGoHome = { dispatchNavCommand("主页") { session?.goHome() } },
                ),
            )
        },
    ) {
        // 回填窗口引用（见 composeWindowRef / applyWindowed 的注释）。
        SideEffect { composeWindowRef.set(window) }
        CompositionLocalProvider(
            LocalIndication provides DesktopFocusIndication,
            LocalTextInputFocusTracker provides textInputFocusTracker,
        ) {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = view,
                    onSelectView = { view = it },
                    onGoHome = { dispatchNavCommand("主页") { session?.goHome() } },
                    onGoBack = { dispatchNavCommand("返回") { session?.goBack() } },
                    onGoRecent = { dispatchNavCommand("最近") { session?.goRecent() } },
                    shortcutsOpen = shortcutsOpen,
                    onToggleShortcuts = { shortcutsOpen = !shortcutsOpen },
                    connectionState = connectionState,
                    onDisconnect = { app.disconnect() },
                    navControlHint = navControlHint,
                )
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val current = session
                    if (view == DesktopView.MIRROR && phoneHost == null) {
                        ConnectionSetupView(
                            initialHost = "",
                            initialDevMode = devMode,
                            recentHosts = recentHosts,
                            onConnect = { host, nextDevMode ->
                                app.connect(host = host, devMode = nextDevMode)
                                view = DesktopView.MIRROR
                            },
                            onOpenDisplaySettings = { view = DesktopView.DISPLAY },
                            onDevModeChange = { app.setDevMode(it) },
                            pairedDevices = pairedDevices,
                            onRevokePairedDevice = { app.revokePairedDevice(it) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (view == DesktopView.MIRROR && current == null && manuallyDisconnected) {
                        DisconnectedIdleCard(
                            phoneHost = phoneHost.orEmpty(),
                            onReconnect = { app.restart(dpiOverride = null, hwaccelEnabled = null) },
                            onOpenConnectionSetup = { view = DesktopView.SETUP },
                            onOpenDisplaySettings = { view = DesktopView.DISPLAY },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (view == DesktopView.MIRROR) {
                        // 只在"镜像"页且处于 LIVE_VIDEO 时挂载 SwingPanel（audit WIN-01）：
                        // AWT 组件恒在 Compose 内容之上，绝不能在已挂载的 SwingPanel 上叠加
                        // Compose 浮层。首帧未到达、断连恢复或自愈上限提示时完全不组合 SwingPanel。
                        when (
                            resolveMirrorSurfaceMode(
                                hasSession = current != null,
                                state = sessionState,
                                firstFrameReceived = firstFrameReceived,
                                selfHealAlert = selfHealAlert,
                            )
                        ) {
                            MirrorSurfaceMode.LIVE_VIDEO -> {
                                // key(generation)：重连后换的是新的 videoView，必须让 SwingPanel 重建。
                                key(current!!.generation) {
                                    SwingPanel(
                                        background = Color.Black,
                                        factory = {
                                            current.videoView.apply {
                                                onToggleFullscreen = { setFullscreen(!fullscreen) }
                                                onToggleShortcuts = { shortcutsOpen = !shortcutsOpen }
                                                onDismissShortcuts = {
                                                    if (shortcutsOpen) {
                                                        shortcutsOpen = false
                                                        true
                                                    } else {
                                                        false
                                                    }
                                                }
                                            }
                                        },
                                        update = { view ->
                                            view.onToggleFullscreen = { setFullscreen(!fullscreen) }
                                            view.onToggleShortcuts = { shortcutsOpen = !shortcutsOpen }
                                            view.onDismissShortcuts = {
                                                if (shortcutsOpen) {
                                                    shortcutsOpen = false
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .semantics { contentDescription = SwingVideoView.ACCESSIBLE_NAME },
                                    )
                                }
                            }

                            MirrorSurfaceMode.LOADING -> {
                                StagedLoadingView(
                                    phoneHost = phoneHost.orEmpty(),
                                    sessionState = if (current == null) SessionState.IDLE else sessionState,
                                    firstFrameReceived = firstFrameReceived,
                                    sessionGeneration = current?.generation,
                                    pairingSasCode = pairingSasCode,
                                    onCancel = { app.disconnect() },
                                    onChangeHost = {
                                        app.disconnect()
                                        view = DesktopView.SETUP
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            MirrorSurfaceMode.RECOVERY -> {
                                DisconnectRecoveryCard(
                                    phoneHost = app.phoneHost.orEmpty(),
                                    reachedStreaming = reachedStreaming,
                                    streamingDurationSeconds = streamingDurationSeconds,
                                    error = lastError,
                                    logNotice = logNotice,
                                    onReconnect = { app.restart(dpiOverride = null, hwaccelEnabled = null) },
                                    onOpenConnectionSetup = { view = DesktopView.SETUP },
                                    onOpenLog = ::openLog,
                                    onOpenDisplaySettings = { view = DesktopView.DISPLAY },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            MirrorSurfaceMode.SELF_HEAL_ALERT -> {
                                SelfHealRecoveryCard(
                                    alert = selfHealAlert!!,
                                    logNotice = logNotice,
                                    onReconnect = { app.restart(dpiOverride = null, hwaccelEnabled = null) },
                                    onOpenLog = ::openLog,
                                    onContinueWatching = { app.dismissSelfHealAlert() },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }

                    when (view) {
                        DesktopView.SETUP -> ConnectionSetupView(
                            initialHost = phoneHost.orEmpty(),
                            initialDevMode = devMode,
                            recentHosts = recentHosts,
                            onConnect = { host, nextDevMode ->
                                app.connect(host = host, devMode = nextDevMode)
                                view = DesktopView.MIRROR
                            },
                            onOpenDisplaySettings = { view = DesktopView.DISPLAY },
                            onDevModeChange = { app.setDevMode(it) },
                            pairedDevices = pairedDevices,
                            onRevokePairedDevice = { app.revokePairedDevice(it) },
                            modifier = Modifier.fillMaxSize(),
                        )

                        DesktopView.APPS -> AppGridView(
                            apps = appList,
                            onLaunch = { pkg ->
                                if (session?.launchApp(pkg) == true) {
                                    appLaunchHint = null
                                    // 点击后自动切回"镜像"页：启动命令走输入通道到手机侧
                                    // vd-server，app 出现在镜像里而不是本页。
                                    view = DesktopView.MIRROR
                                } else {
                                    appLaunchHint = "应用启动未发送：输入通道已断开，请稍后重试"
                                }
                            },
                            connectionState = connectionState,
                            onConfigureHost = { view = DesktopView.SETUP },
                            onInspectProgress = { view = DesktopView.MIRROR },
                            onReconnect = {
                                app.restart(dpiOverride = null, hwaccelEnabled = null)
                                view = DesktopView.MIRROR
                            },
                            launchHint = appLaunchHint,
                            modifier = Modifier.fillMaxSize().background(Palette.Backdrop),
                        )

                        DesktopView.DISPLAY -> DisplaySettingsView(
                            state = DisplayPanelState(
                                phoneHost = phoneHost.orEmpty(),
                                devMode = devMode,
                                screens = screens,
                                fullscreen = fullscreen,
                                dpi = startupDpi,
                                hwaccel = startupHwaccel,
                                hardwareInUse = hardwareInUse == true,
                                keepAwake = keepAwake,
                                keepAwakeSupported = app.keepAwakeSupported,
                                phoneScreenOn = phoneScreenOn,
                                phoneScreenHint = phoneScreenHint,
                                phoneScreenHintIsError = phoneScreenHintIsError,
                                phoneScreenEnabled = connectionState.phoneControlsEnabled,
                                decodeStatus = decodeStatus,
                                hasPendingQualityReconnect = hasPendingQualityReconnect,
                            ),
                            onToggleFullscreen = ::setFullscreen,
                            onMoveToScreen = { screen ->
                                // 全屏状态下位置被忽略，先退回浮动窗口（并还原规范尺寸）。
                                if (fullscreen) applyWindowed()
                                window.setLocation(screen.x, screen.y)
                                // 尺寸语义（2026-10-10 起）：先取规范尺寸（视口 + 导航栏，
                                // audit WIN-14 —— 视频区才与握手视口同比例），目标屏放不下
                                // 时按屏 bounds 收缩（audit D-L7 的原意：从大屏搬到小屏不能
                                // 让窗口大部分留在屏外）。直接 setSize 而不是赋值
                                // `windowState.size`：后者在"值相等"时不会下发，窗口被用户
                                // 手动改过尺寸后就搬不回规范尺寸。
                                val maxWidth = maxOf(MIN_MOVED_WINDOW_PX, screen.width - MOVED_WINDOW_MARGIN_PX)
                                val maxHeight = maxOf(MIN_MOVED_WINDOW_PX, screen.height - MOVED_WINDOW_MARGIN_PX)
                                val width = minOf(app.viewportWidth + RAIL_WIDTH_PX, maxWidth)
                                val height = minOf(app.viewportHeight, maxHeight)
                                window.setSize(width, height)
                                windowState.size = DpSize(width.dp, height.dp)
                            },
                            onToggleKeepAwake = { app.setKeepAwake(it) },
                            onOpenConnectionSetup = { view = DesktopView.SETUP },
                            onTogglePhoneScreen = { on ->
                                // 命令真的进了输入通道才翻转本地开关（audit WIN-12）：
                                // 输入口未连上时 setDisplayPower 返回 false，若照翻，
                                // 显示的"意图"就会与手机的真实状态长期不一致。
                                if (session?.setDisplayPower(on) == true) {
                                    phoneScreenOn = on
                                    phoneScreenHintIsError = false
                                    phoneScreenHint = if (on) {
                                        "已显示手机屏幕（投屏继续）"
                                    } else {
                                        "已隐藏手机屏幕（全屏黑遮罩，投屏继续）"
                                    }
                                } else {
                                    phoneScreenHintIsError = true
                                    phoneScreenHint = "开关未变：输入口尚未连上，请稍后重试"
                                }
                            },
                            onApplyAndReconnect = { dpi, hwaccel ->
                                if (!phoneHost.isNullOrBlank()) {
                                    app.restart(
                                        dpiOverride = dpi,
                                        hwaccelEnabled = hwaccel,
                                    )
                                    view = DesktopView.MIRROR
                                }
                            },
                            onCommitDpi = { app.setStartupDpi(it) },
                            onToggleHwaccel = { app.setStartupHwaccel(it) },
                            modifier = Modifier.fillMaxSize(),
                        )

                        DesktopView.MIRROR -> Unit
                    }
                }
                if (shortcutsOpen) {
                    ShortcutDrawer(
                        onClose = { shortcutsOpen = false },
                        modifier = Modifier
                            .width(SHORTCUT_DRAWER_WIDTH)
                            .fillMaxHeight(),
                    )
                }
            }
        }
    }
}

/** 左侧竖向导航栏：顶部连接状态、主视图切换、手机导航键与底部快捷键/断开操作。 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun NavRail(
    view: DesktopView,
    onSelectView: (DesktopView) -> Unit,
    onGoHome: () -> Unit,
    onGoBack: () -> Unit,
    onGoRecent: () -> Unit,
    shortcutsOpen: Boolean = false,
    onToggleShortcuts: () -> Unit = {},
    connectionState: DesktopConnectionUiState = DesktopConnectionUiState.Unconfigured,
    onDisconnect: () -> Unit = {},
    navControlHint: String? = null,
) {
    Column(
        modifier = Modifier
            .width(RAIL_WIDTH)
            .fillMaxHeight()
            .background(Palette.Rail),
    ) {
        ScrollableNavColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConnectionStatusBadge(phase = connectionState.phase)
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))

            // 主视图切换按钮构成单选标签组，供读屏器识别为 tab 组及当前选中项。
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NAV_TABS.forEach { (label, tab) ->
                    RailButton(label, onClick = { onSelectView(tab) }, selected = view == tab)
                }
            }

            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
            Spacer(Modifier.height(4.dp))

            val controlsEnabled = connectionState.phoneControlsEnabled
            RailButton("主页", onClick = onGoHome, shortcutHint = "Alt+Home", enabled = controlsEnabled)
            RailButton("返回", onClick = onGoBack, shortcutHint = "Esc/右键", enabled = controlsEnabled)
            RailButton("最近", onClick = onGoRecent, enabled = controlsEnabled)

            if (!navControlHint.isNullOrBlank()) {
                NavControlHintBanner(navControlHint)
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RailButton(
                label = "快捷键",
                onClick = onToggleShortcuts,
                shortcutHint = "F1",
                active = shortcutsOpen,
            )
            if (connectionState.canDisconnect) {
                RailButton("断开", onClick = onDisconnect)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun NavControlHintBanner(hint: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Palette.SurfaceLow)
            .border(1.dp, Palette.Warning, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        BasicText(
            text = hint,
            style = TextStyle(
                color = Palette.Warning,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                textAlign = TextAlign.Center,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun ConnectionStatusBadge(phase: ConnectionPhase) {
    val dotColor = when (phase) {
        ConnectionPhase.CONNECTED -> Palette.Success
        ConnectionPhase.CONNECTING -> Palette.Warning
        ConnectionPhase.DISCONNECTED -> Palette.Error
        ConnectionPhase.UNCONFIGURED -> Palette.TextDim
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(Palette.Button)
            .border(1.dp, Palette.Divider, CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = "连接状态：${phase.badgeLabel}"
            },
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        BasicText(
            text = phase.badgeLabel,
            style = TextStyle(
                color = Palette.Text,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun RailButton(
    label: String,
    onClick: () -> Unit,
    selected: Boolean? = null,
    shortcutHint: String? = null,
    active: Boolean? = null,
    enabled: Boolean = true,
) {
    val isHighlighted = selected == true || active == true
    val interactionModifier = when {
        selected != null -> Modifier.selectable(
            selected = selected,
            role = Role.Tab,
            onClick = onClick,
        )
        enabled -> Modifier.clickable(role = Role.Button, onClick = onClick)
        else -> Modifier.semantics(mergeDescendants = true) {
            role = Role.Button
            disabled()
        }
    }
    val semanticsModifier = if (active != null) {
        Modifier.semantics { stateDescription = if (active) "已展开" else "已收起" }
    } else {
        Modifier
    }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .alpha(if (enabled) 1f else DISABLED_RAIL_BUTTON_ALPHA)
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(if (isHighlighted) Palette.ButtonActive else Palette.Button)
            .border(
                width = if (isHighlighted) 1.5.dp else 1.dp,
                color = if (isHighlighted) Palette.Accent else Palette.Border,
                shape = shape,
            )
            .then(semanticsModifier)
            .then(interactionModifier)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (selected == true) {
            // WCAG 2.2 SC 1.4.1：选中标签除背景外增加 3dp 左侧强调条、加粗边框与 SemiBold 字体
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(Palette.Accent),
            )
        }
        RailButtonLabel(
            label = label,
            shortcutHint = shortcutHint,
            highlighted = isHighlighted,
            enabled = enabled,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun RailButtonLabel(
    label: String,
    shortcutHint: String?,
    highlighted: Boolean,
    enabled: Boolean,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.padding(vertical = if (shortcutHint != null) 2.dp else 6.dp),
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = if (enabled) Palette.Text else Palette.TextDim,
                fontSize = 13.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center,
            ),
        )
        if (shortcutHint != null) {
            BasicText(
                shortcutHint,
                style = TextStyle(
                    color = Palette.TextDim,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }
}

private const val DISABLED_RAIL_BUTTON_ALPHA = 0.45f
private const val NAV_CONTROL_HINT_DURATION_MS = 3_000L

private val NAV_TABS = listOf(
    "镜像" to DesktopView.MIRROR,
    "连接" to DesktopView.SETUP,
    "应用" to DesktopView.APPS,
    "显示" to DesktopView.DISPLAY,
)

private val RAIL_WIDTH = 96.dp

/**
 * [RAIL_WIDTH] 的 AWT 用户坐标数值（2026-10-10）。
 *
 * 供直接对窗口 `setSize` 的场合（[DesktopWindow] 的 `applyWindowed` /
 * `onMoveToScreen`）使用。数值语义：Compose 对 `WindowState.size` 的下发是
 * "dp 数值原样当 AWT 用户坐标"（`Windows_desktopKt.setSizeImpl` 字节码：
 * `window.setSize(size.width.roundToInt(), ...)`，无 density 乘法），所以两者
 * 同域 —— 初始建窗 `DpSize(1280+96 dp, 720 dp)` 实测即 1720x900 物理（125%
 * 缩放屏），直接传 dp 数值即可得到同样的物理尺寸。
 */
private val RAIL_WIDTH_PX = RAIL_WIDTH.value.toInt()

/** 搬窗口后允许的最小尺寸（audit D-L7）：再小就没法用了。 */
private const val MIN_MOVED_WINDOW_PX = 480

/** 搬窗口时给目标屏留的余量（任务条 / 屏边，audit D-L7）。 */
private const val MOVED_WINDOW_MARGIN_PX = 80
