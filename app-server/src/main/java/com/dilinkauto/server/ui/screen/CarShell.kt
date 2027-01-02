@file:Suppress("TooManyFunctions")

package com.dilinkauto.server.ui.screen

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Dehaze
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.ThermalPolicy
import com.dilinkauto.protocol.ThermalState
import com.dilinkauto.protocol.WeatherCondition
import com.dilinkauto.server.R
import com.dilinkauto.server.data.PinnedAppsRepository
import com.dilinkauto.server.service.AcChipLabel
import com.dilinkauto.server.service.AcControlState
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.service.CarPrefs
import com.dilinkauto.server.service.ConnectionFeedbackState
import com.dilinkauto.server.service.PhoneStatusUiState
import com.dilinkauto.server.ui.InfoBar
import com.dilinkauto.server.ui.InfoChip
import com.dilinkauto.server.ui.InfoChipColumn
import com.dilinkauto.server.ui.InfoChipList
import com.dilinkauto.server.ui.InfoChipMetrics
import com.dilinkauto.server.ui.InfoChipTone
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.nav.DockAppShortcut
import com.dilinkauto.server.ui.nav.LocalRailCompact
import com.dilinkauto.server.ui.nav.NavBarLayout
import com.dilinkauto.server.ui.nav.PersistentBottomNavBar
import com.dilinkauto.server.ui.nav.PersistentNavBar
import com.dilinkauto.server.ui.theme.carColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Top-level car shell: streaming layout (mirror + nav bar) or launch screen.
 *
 * Extracted from [com.dilinkauto.server.MainActivity] so the Activity holds
 * only its lifecycle concerns (service binding, USB intent forwarding,
 * immersive mode, rotation re-handshake) and this file owns the Compose
 * tree and screen-state routing.
 */
enum class Screen { HOME, APP, DASHBOARD }

/** UI 层日志 TAG：点击应用等交互记入 logcat（dev 模式下由 CarLogWriter 转发到手机） */
private const val TAG = "CarShell"

/** 共享错误提示 SnackbarHost 的层级权重，确保浮于导航栏与输入条之上。 */
private const val ALERT_HOST_Z_INDEX = 10f

/** 设置抽屉宽屏断点（dp），与 [CarLaunchScreen] 保持一致。 */
private const val WIDE_SCREEN_BREAKPOINT_DP = 480

/** 全屏镜像右上角分屏切换入口的层级权重。 */
private const val DASHBOARD_TOGGLE_Z_INDEX = 2f

/** 顶部温控告警横幅的层级权重与视觉常量（非阻塞、可关闭）。 */
private const val THERMAL_BANNER_Z_INDEX = 4f
private const val THERMAL_BANNER_BG_ALPHA = 0.95f
private const val THERMAL_BANNER_BORDER_ALPHA = 0.70f
private const val THERMAL_BANNER_MAX_WIDTH_DP = 560
private const val THERMAL_BANNER_CORNER_DP = 12
private const val THERMAL_BANNER_ICON_DP = 24
private const val THERMAL_BANNER_CLOSE_ICON_DP = 20
private const val THERMAL_BANNER_CLOSE_TOUCH_DP = 48

/**
 * 需重连才能生效的 6 项设置快照，用于已连接状态下统计设置抽屉内的待生效变更数量。
 */
internal data class ReconnectSettingsSnapshot(
    val devMode: Boolean,
    val audioEnabled: Boolean,
    val startupDpi: Int,
    val startupBitrate: Int,
    val startupFps: Int,
    val vdAreaTier: Int,
) {
    fun diffCount(other: ReconnectSettingsSnapshot): Int {
        var count = 0
        if (devMode != other.devMode) count++
        if (audioEnabled != other.audioEnabled) count++
        if (startupDpi != other.startupDpi) count++
        if (startupBitrate != other.startupBitrate) count++
        if (startupFps != other.startupFps) count++
        if (vdAreaTier != other.vdAreaTier) count++
        return count
    }

    companion object {
        fun capture(prefs: CarPrefs): ReconnectSettingsSnapshot = ReconnectSettingsSnapshot(
            devMode = prefs.devMode,
            audioEnabled = prefs.audioEnabled,
            startupDpi = prefs.startupDpi,
            startupBitrate = prefs.startupBitrate,
            startupFps = prefs.startupFps,
            vdAreaTier = prefs.vdAreaTier,
        )
    }
}

/** 设置抽屉显隐状态与会话级重连设置基线容器，避免开关抽屉触发 [CarShell] 根部重组或丢失待生效变更计数。 */
@Stable
internal class SettingsDrawerState {
    var visible by mutableStateOf(false)
    var sessionBaseline by mutableStateOf<ReconnectSettingsSnapshot?>(null)
        private set

    /**
     * 按连接状态同步会话基线：首次进入已连接态时捕获一次快照并跨抽屉开关保留，
     * 断开或重连离开已连接态时清空，确保下一会话从 0 待生效变更重新计数。
     */
    fun syncSessionBaseline(isConnected: Boolean, capture: () -> ReconnectSettingsSnapshot) {
        if (isConnected) {
            if (sessionBaseline == null) {
                sessionBaseline = capture()
            }
        } else if (sessionBaseline != null) {
            sessionBaseline = null
        }
    }
}

/** 车机壳层共享错误提示回调，由 [CarShell] 注入并路由至界面内 Assertive SnackbarHost。 */
internal val LocalCarAlert: ProvidableCompositionLocal<(String) -> Unit> =
    staticCompositionLocalOf { {} }

/**
 * 文本输入入口与展开态的稳定状态容器，由 [TextInputStateSync] 单点收集
 * `phoneTextInputSupported` 与 `textInputState` 并写入，避免 [CarShell] 根部与
 * [CarTextInputOverlay] 重复收集或在状态变化时触发壳层/镜像子树重组。
 */
@Stable
internal class TextInputUiHolder(
    initialPhoneSupported: Boolean = false,
    initialTextInputState: Int = TextInput.STATE_UNSUPPORTED,
) {
    var phoneSupported by mutableStateOf(initialPhoneSupported)
    var textInputState by mutableStateOf(initialTextInputState)
    var requested by mutableStateOf(false)

    fun entryVisible(onAppScreen: Boolean): Boolean =
        textInputEntryVisible(
            visible = onAppScreen,
            phoneSupported = phoneSupported,
            textInputState = textInputState,
        )

    fun barVisible(onAppScreen: Boolean): Boolean =
        textInputBarVisible(
            visible = onAppScreen,
            entryVisible = entryVisible(onAppScreen),
            requested = requested,
        )

    fun toggleRequested() {
        requested = !requested
    }
}

/** 空调弹出设置块显隐状态容器，避免开关弹窗触发 [CarShell] 根部及镜像子树重组。 */
@Stable
private class AcSheetState {
    var visible by mutableStateOf(false)
}

/** 左侧导航栏信息 chip 数量统计容器：由 [InfoChipHost] 写入，[StreamingLeftNavBar] 消费，不污染 [CarShell] 根部重组作用域。 */
@Stable
internal class RailChipMetricsHolder(initial: InfoChipMetrics = InfoChipMetrics.Empty) {
    var metrics by mutableStateOf(initial)
}

/** 视频首帧等待超时阈值（ms）：超过 5 秒未出帧时在等待遮罩内暴露手动恢复按钮。 */
private const val VIDEO_WAIT_RECOVERY_TIMEOUT_MS = 5_000L

@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun CarShell(service: CarConnectionService) {
    var currentScreen by remember { mutableStateOf(Screen.HOME) }

    // issue #267：HOME/APP 切换是 SurfaceView 可见性与 surface 创建的直接输入。
    // 记下切页时刻，用于回答「surfaceCreated 是否只发生在进入 APP 页之后」。
    LaunchedEffect(currentScreen) {
        if (com.dilinkauto.server.BuildConfig.DEBUG) {
            service.carLogSend(
                "[Trace] t=${android.os.SystemClock.uptimeMillis()} [Screen] now=${currentScreen.name}",
            )
        }
    }

    // 根部只收集壳层路由所需的连接态与应用列表（应用列表非空决定是否进入串流布局；列表变化很低频）。
    // 时间/天气/电量/空调/视频就绪/状态文案/应用详情与文本输入等流全部下沉到叶子宿主。
    val state by service.state.collectAsState()
    val appList by service.appList.collectAsState()
    // issue #527：VD 当前前台应用（phone 端回报），仅在镜像页用于隐藏同包快捷入口；切换很低频。
    val foregroundApp by service.foregroundApp.collectAsState()
    val phoneName by service.phoneName.collectAsState()
    val dockPosition by service.carPrefs.dockPositionFlow.collectAsState()
    val hasApps = appList.isNotEmpty()
    val isConnected = state == CarConnectionService.State.STREAMING ||
        state == CarConnectionService.State.CONNECTED

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val isWide = configuration.screenWidthDp >= WIDE_SCREEN_BREAKPOINT_DP
    val effectiveScreen = resolveEffectiveScreen(currentScreen, isLandscape)
    val onMirrorScreen = effectiveScreen == Screen.APP || effectiveScreen == Screen.DASHBOARD

    // 壳层统一管理设置抽屉开合，由叶子组件 SettingsDrawerHost 独立收集设置流。
    val settingsDrawerState = remember { SettingsDrawerState() }
    val onOpenSettings = remember(settingsDrawerState) { { settingsDrawerState.visible = true } }
    val onDismissSettings = remember(settingsDrawerState) { { settingsDrawerState.visible = false } }

    // issue #278-PA：空调弹出设置块的开合状态，由叶子组件 AcControlSheetHost 消费。
    val acSheetState = remember { AcSheetState() }
    val onOpenAcSheet = remember(service, acSheetState) {
        {
            Log.i(TAG, "ac chip clicked -> open AcControlSheet")
            service.refreshAcState()
            acSheetState.visible = true
        }
    }
    val onDismissAcSheet = remember(acSheetState) { { acSheetState.visible = false } }

    // 共享错误提示宿主（WCAG 2.2 SC 4.1.3）：替代瞬态 Toast，统一走界面内 Assertive liveRegion 播报且不抢焦点。
    val localContext = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    val showAlert: (String) -> Unit = remember(snackbarHostState, snackbarScope) {
        { message ->
            snackbarScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = message,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    // issue #278-PA：写失败绝不静默（UX 表 S4）——provider 已回滚显示，这里补用户可见反馈。
    LaunchedEffect(service) {
        service.acWriteFailed.collect {
            showAlert(localContext.getString(R.string.ac_write_failed))
        }
    }

    // issue #349：手机屏开关未送达（已回滚显示）——使用专用提示文案反馈给驾驶员。
    LaunchedEffect(service) {
        service.phoneScreenToggleFailed.collect {
            showAlert(localContext.getString(R.string.phone_screen_toggle_failed))
        }
    }

    // 将置顶与会话内最近启动应用状态上提到 CarShell，使主页网格与常驻导航栏共享同一份数据源。
    val pinnedRepo = remember(localContext) { PinnedAppsRepository(localContext) }
    var pinnedApps by remember { mutableStateOf(pinnedRepo.load()) }
    val togglePin: (String) -> Unit = remember(pinnedRepo) {
        { pkg ->
            pinnedApps = pinnedRepo.toggle(pkg)
        }
    }
    var recentApps by remember { mutableStateOf<List<String>>(emptyList()) }
    var lastConnectedPhoneName by remember { mutableStateOf("") }

    // During a mid-stream rotation, onCarViewportChanged sets state to CONNECTING but
    // keeps the app list (a real disconnect clears it in handleDisconnect). Keep the
    // streaming layout visible so CarContentArea's video-wait overlay covers the ~2s
    // VD redeploy gap instead of flashing the full CarLaunchScreen.
    val showStreamingMode = hasApps &&
        (isConnected || state == CarConnectionService.State.CONNECTING)

    // 导航栏断开键二次确认弹窗：若弹窗打开期间手机端自行断开，自动收起弹窗；
    // 非主动断连保留 recentApps 供同设备短时重连延续，仅主动断开或更换手机时清空。
    var showDisconnectConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(showStreamingMode) {
        if (!showStreamingMode) {
            showDisconnectConfirm = false
        }
    }

    LaunchedEffect(service) {
        service.explicitDisconnectEvent.collect {
            recentApps = emptyList()
            lastConnectedPhoneName = ""
            currentScreen = Screen.HOME
        }
    }

    LaunchedEffect(phoneName) {
        if (phoneName.isNotBlank()) {
            if (lastConnectedPhoneName.isNotBlank() && lastConnectedPhoneName != phoneName) {
                recentApps = emptyList()
            }
            lastConnectedPhoneName = phoneName
        }
    }

    // 同设备短时意外断连重连后自动恢复原前台应用并切回镜像页
    LaunchedEffect(service) {
        service.autoResumedApp.collect { pkg ->
            recentApps = NavBarLayout.recordAppLaunch(recentApps, pkg)
            currentScreen = Screen.APP
        }
    }

    // When VD stack empties (after back presses), go to home screen
    LaunchedEffect(service) {
        service.vdStackEmpty.collect {
            currentScreen = Screen.HOME
        }
    }

    val launchApp: (String) -> Unit = remember(service) {
        { pkg ->
            Log.i(TAG, "launchApp clicked: $pkg -> switch to Screen.APP")
            recentApps = NavBarLayout.recordAppLaunch(recentApps, pkg)
            service.launchApp(pkg)
            currentScreen = Screen.APP
        }
    }
    val onBack = remember(service) { { service.goBack() } }
    val onHome = remember(service) {
        {
            service.goHome()
            currentScreen = Screen.HOME
        }
    }
    // 安全门禁：未就绪（videoReady=false）或当前会话尚无先前应用时，停留在主页而不切入等待视频转圈遮罩。
    // 直接读 StateFlow.value（不在此处 collectAsState），避免视频就绪流触发壳层重组。
    val onRecent: () -> Unit = remember(service) {
        {
            val videoReady = service.videoReady.value
            if (NavBarLayout.canNavigateToRecent(videoReady = videoReady, hasPriorApp = recentApps.isNotEmpty())) {
                service.goRecent()
                currentScreen = Screen.APP
            } else {
                Log.i(TAG, "onRecent ignored: videoReady=$videoReady, hasPriorApp=${recentApps.isNotEmpty()}")
            }
        }
    }
    val onDisconnect = remember { { showDisconnectConfirm = true } }
    val onScreenChange: (Screen) -> Unit = remember { { screen -> currentScreen = screen } }

    // issue #527：镜像页/分屏页上排除正在显示的前台应用；主页网格覆盖镜像时不隐藏（保留快捷回看）。
    val visibleForeground = if (effectiveScreen == Screen.DASHBOARD) {
        foregroundApp
    } else {
        if (currentScreen == Screen.APP) foregroundApp else null
    }
    val dockShortcuts = remember(appList, pinnedApps, recentApps, visibleForeground) {
        NavBarLayout.selectShortcuts(
            apps = appList,
            pinnedPackages = pinnedApps,
            recentPackages = recentApps,
            maxSlots = NavBarLayout.MAX_SHORTCUT_SLOTS,
            foregroundPackage = visibleForeground,
        )
    }

    // 壳层基础返回键路由：串流镜像页透传 VD，串流主页拦截单次返回防误退，未连接启动页放行系统退出。
    // 注册在叶子宿主与内容区之前，确保浮层/弹窗/搜索/输入条的 BackHandler 优先级更高。
    val baseBackAction = resolveCarBackAction(
        CarBackState(
            showStreamingMode = showStreamingMode,
            isConnected = isConnected,
            currentScreen = effectiveScreen,
        ),
    )
    BackHandler(enabled = baseBackAction != CarBackAction.ALLOW_SYSTEM_EXIT) {
        if (baseBackAction == CarBackAction.FORWARD_TO_VD) {
            service.goBack()
        }
    }

    // 叶子宿主：应用详情弹窗、空调弹出设置块与壳层设置抽屉，各自独立收集所需状态流。
    AppInfoDialogHost(service = service)
    AcControlSheetHost(
        service = service,
        sheetState = acSheetState,
        onDismiss = onDismissAcSheet,
    )
    SettingsDrawerHost(
        service = service,
        drawerState = settingsDrawerState,
        isConnected = isConnected,
        isWide = isWide,
        topInsetForInfoBar = !showStreamingMode || !isLandscape,
        onDismiss = onDismissSettings,
    )

    if (showDisconnectConfirm) {
        BackHandler(enabled = true) { showDisconnectConfirm = false }
        AlertDialog(
            onDismissRequest = { showDisconnectConfirm = false },
            title = {
                ScreenTitle(
                    text = stringResource(R.string.action_disconnect_confirm_title),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    stringResource(R.string.action_disconnect_confirm_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDisconnectConfirm = false
                        service.disconnectFromPhone()
                        currentScreen = Screen.HOME
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(R.string.action_disconnect),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDisconnectConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(R.string.action_cancel),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    CompositionLocalProvider(LocalCarAlert provides showAlert) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (showStreamingMode) {
                val textInputHolder = remember(service) {
                    TextInputUiHolder(
                        initialPhoneSupported = service.phoneTextInputSupported.value,
                        initialTextInputState = service.textInputState.value,
                    )
                }
                TextInputStateSync(
                    service = service,
                    onAppScreen = onMirrorScreen,
                    holder = textInputHolder,
                )

                // 横屏支持左/右侧导航栏切换，竖屏维持顶部信息条 + 底部导航栏。
                val placement = ShellChrome.infoPlacement(isLandscape, dockPosition)

                if (placement == InfoPlacement.LEFT_RAIL || placement == InfoPlacement.RIGHT_RAIL) {
                    val railChipMetricsHolder = remember { RailChipMetricsHolder() }
                    val railInfoContent: @Composable () -> Unit = remember(
                        service,
                        placement,
                        onOpenAcSheet,
                        railChipMetricsHolder,
                    ) {
                        {
                            InfoChipHost(
                                service = service,
                                placement = placement,
                                onOpenAcSheet = onOpenAcSheet,
                                metricsHolder = railChipMetricsHolder,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        if (placement == InfoPlacement.LEFT_RAIL) {
                            StreamingLeftNavBar(
                                isConnected = isConnected,
                                onAppScreen = onMirrorScreen,
                                textInputHolder = textInputHolder,
                                chipMetricsHolder = railChipMetricsHolder,
                                onBack = onBack,
                                onHome = onHome,
                                onRecent = onRecent,
                                onDisconnect = onDisconnect,
                                infoContent = railInfoContent,
                                appShortcuts = dockShortcuts,
                                onAppShortcutClick = launchApp,
                                modifier = Modifier.zIndex(1f),
                            )
                        }
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            CarContentArea(
                                service = service,
                                currentScreen = effectiveScreen,
                                isConnected = isConnected,
                                launchApp = launchApp,
                                onHome = onHome,
                                pinnedApps = pinnedApps,
                                onTogglePin = togglePin,
                                pinnedRepo = pinnedRepo,
                                textInputHolder = textInputHolder,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                isLandscape = true,
                                appList = appList,
                                recentApps = recentApps,
                                onOpenSettings = onOpenSettings,
                                onScreenChange = onScreenChange,
                            )
                        }
                        if (placement == InfoPlacement.RIGHT_RAIL) {
                            StreamingLeftNavBar(
                                isConnected = isConnected,
                                onAppScreen = onMirrorScreen,
                                textInputHolder = textInputHolder,
                                chipMetricsHolder = railChipMetricsHolder,
                                onBack = onBack,
                                onHome = onHome,
                                onRecent = onRecent,
                                onDisconnect = onDisconnect,
                                infoContent = railInfoContent,
                                appShortcuts = dockShortcuts,
                                onAppShortcutClick = launchApp,
                                modifier = Modifier.zIndex(1f),
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        // issue #54：竖屏没有左栏，顶部信息条改为常驻（仅空 chip 时不渲染）。
                        InfoChipHost(
                            service = service,
                            placement = InfoPlacement.TOP_BAR,
                            onOpenAcSheet = onOpenAcSheet,
                        )
                        CarContentArea(
                            service = service,
                            currentScreen = effectiveScreen,
                            isConnected = isConnected,
                            launchApp = launchApp,
                            onHome = onHome,
                            pinnedApps = pinnedApps,
                            onTogglePin = togglePin,
                            pinnedRepo = pinnedRepo,
                            textInputHolder = textInputHolder,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            isLandscape = false,
                            appList = appList,
                            recentApps = recentApps,
                            onOpenSettings = onOpenSettings,
                            onScreenChange = onScreenChange,
                        )
                        StreamingBottomNavBar(
                            isConnected = isConnected,
                            onAppScreen = onMirrorScreen,
                            textInputHolder = textInputHolder,
                            onBack = onBack,
                            onHome = onHome,
                            onRecent = onRecent,
                            onDisconnect = onDisconnect,
                            appShortcuts = dockShortcuts,
                            onAppShortcutClick = launchApp,
                        )
                    }
                }
            } else {
                // Full-screen launch / connection screen — no nav bar, connection-focused
                val launchInfoContent: @Composable () -> Unit = remember(service, onOpenAcSheet) {
                    {
                        InfoChipHost(
                            service = service,
                            placement = InfoPlacement.TOP_BAR,
                            onOpenAcSheet = onOpenAcSheet,
                        )
                    }
                }
                CarLaunchScreen(
                    service = service,
                    infoContent = launchInfoContent,
                    onOpenSettings = onOpenSettings,
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(ALERT_HOST_Z_INDEX)
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}

/**
 * 单点收集文本输入能力与状态流（issue #341），同步到 [TextInputUiHolder]，
 * 并在离开镜像页或能力掉出 READY 时自动复位 `requested`。
 */
@Composable
private fun TextInputStateSync(
    service: CarConnectionService,
    onAppScreen: Boolean,
    holder: TextInputUiHolder,
) {
    val context = LocalContext.current
    val showAlert = LocalCarAlert.current
    LaunchedEffect(service) {
        service.phoneTextInputSupported.collect { holder.phoneSupported = it }
    }
    LaunchedEffect(service) {
        service.textInputState.collect { state ->
            holder.textInputState = state
            // 手机端无 UI IME 激活失败 → 经共享 SnackbarHost 明确提示用户，不静默
            if (state == TextInput.STATE_FAILED) {
                showAlert(context.getString(R.string.ime_input_not_ready))
            }
        }
    }
    val entryVisible = holder.entryVisible(onAppScreen)
    LaunchedEffect(entryVisible) {
        if (!entryVisible) holder.requested = false
    }
}

/** 横屏左侧导航栏宿主：隔离文本输入状态与 chip 数量元数据读取，并把信息 chip 下沉到独立叶子槽位。 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun StreamingLeftNavBar(
    isConnected: Boolean,
    onAppScreen: Boolean,
    textInputHolder: TextInputUiHolder,
    chipMetricsHolder: RailChipMetricsHolder,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    infoContent: @Composable () -> Unit,
    appShortcuts: List<DockAppShortcut>,
    onAppShortcutClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val inputAvailable = textInputHolder.entryVisible(onAppScreen)
    val inputActive = inputAvailable && textInputHolder.requested
    val onInput = remember(textInputHolder) { { textInputHolder.toggleRequested() } }
    PersistentNavBar(
        onBack = onBack,
        onHome = onHome,
        onRecent = onRecent,
        onDisconnect = onDisconnect,
        connected = isConnected,
        modifier = modifier,
        chipMetrics = chipMetricsHolder.metrics,
        infoContent = infoContent,
        // issue #341：输入入口落左侧导航栏；点击切换输入条展开/收起。
        inputAvailable = inputAvailable,
        inputActive = inputActive,
        onInput = onInput,
        appShortcuts = appShortcuts,
        onAppShortcutClick = onAppShortcutClick,
    )
}

/** 竖屏底栏宿主：隔离文本输入状态读取，不让 [CarShell] 订阅输入状态变化。 */
@Composable
private fun StreamingBottomNavBar(
    isConnected: Boolean,
    onAppScreen: Boolean,
    textInputHolder: TextInputUiHolder,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    appShortcuts: List<DockAppShortcut>,
    onAppShortcutClick: (String) -> Unit,
) {
    val inputAvailable = textInputHolder.entryVisible(onAppScreen)
    val inputActive = inputAvailable && textInputHolder.requested
    val onInput = remember(textInputHolder) { { textInputHolder.toggleRequested() } }
    PersistentBottomNavBar(
        onBack = onBack,
        onHome = onHome,
        onRecent = onRecent,
        onDisconnect = onDisconnect,
        connected = isConnected,
        // issue #341：竖屏底栏逆序后输入键位于最左槽位（物理左侧）。
        inputAvailable = inputAvailable,
        inputActive = inputActive,
        onInput = onInput,
        appShortcuts = appShortcuts,
        onAppShortcutClick = onAppShortcutClick,
    )
}

/**
 * 常驻信息 chip 叶子宿主：独立收集时间、天气、手机电量、空调状态流并渲染
 * [InfoChipColumn]（横屏左栏）或 [InfoBar]（竖屏顶部 / 连接页顶部），
 * 周期性刷新只重组本叶子组件，不波及镜像画面、导航按键或主页磁贴。
 */
/** 将语言无关的 [WeatherCondition] 映射为内置 Material 矢量图标，支持离线缓存展示。 */
internal fun weatherConditionIcon(condition: WeatherCondition): ImageVector = when (condition) {
    WeatherCondition.CLEAR -> Icons.Default.WbSunny
    WeatherCondition.PARTLY_CLOUDY -> Icons.Default.WbCloudy
    WeatherCondition.CLOUDY -> Icons.Default.Cloud
    WeatherCondition.RAIN -> Icons.Default.WaterDrop
    WeatherCondition.THUNDERSTORM -> Icons.Default.Thunderstorm
    WeatherCondition.SNOW -> Icons.Default.AcUnit
    WeatherCondition.FOG -> Icons.Default.Dehaze
    WeatherCondition.HAZE -> Icons.Default.BlurOn
    WeatherCondition.UNKNOWN -> Icons.Default.CloudQueue
}

/** 将 [WeatherCondition] 映射为本地化无障碍播报文案资源 ID。 */
internal fun weatherConditionLabelRes(condition: WeatherCondition): Int = when (condition) {
    WeatherCondition.CLEAR -> R.string.weather_condition_clear
    WeatherCondition.PARTLY_CLOUDY -> R.string.weather_condition_partly_cloudy
    WeatherCondition.CLOUDY -> R.string.weather_condition_cloudy
    WeatherCondition.RAIN -> R.string.weather_condition_rain
    WeatherCondition.THUNDERSTORM -> R.string.weather_condition_thunderstorm
    WeatherCondition.SNOW -> R.string.weather_condition_snow
    WeatherCondition.FOG -> R.string.weather_condition_fog
    WeatherCondition.HAZE -> R.string.weather_condition_haze
    WeatherCondition.UNKNOWN -> R.string.weather_condition_unknown
}

@Suppress("FunctionNaming")
@Composable
private fun InfoChipHost(
    service: CarConnectionService,
    placement: InfoPlacement,
    onOpenAcSheet: () -> Unit,
    metricsHolder: RailChipMetricsHolder? = null,
) {
    val timeState by service.timeState.collectAsState()
    val weatherState by service.weatherState.collectAsState()
    val phoneStatusState by service.phoneStatusState.collectAsState()
    val acState by service.acState.collectAsState()
    // issue #278-PA：空调 chip 文本本地化（「关」/Off；温度文本与语言无关）。
    val localContext = LocalContext.current
    val acOffText = stringResource(R.string.ac_chip_off)

    // issue #39 / #40 / #41 / #151：常驻信息 chip：时间 + 天气 + 手机电量。
    // 天气：state 为 null（从未成功）时也加 chip 渲染 `—`，让用户知道此栏存在；
    // issue #50：海拔 chip 已移除 —— 车机 GPS 不给垂直精度（`vAcc=none`），稳态读数
    // 与真实海拔差 22.6m，BYD 厂商接口也没有海拔来源，没有可信数据就不上屏。
    // `AltitudeProvider` 仍保留采集与 `[Altitude]` 诊断日志，将来有可信来源可直接恢复渲染。
    // issue #54：其余三项常驻 —— 横屏进左侧导航栏，竖屏进顶部信息条，不再随 Screen 切换隐藏。
    // issue #151：电量同样常驻，未收到/已断开渲染 `—`；文本由 protocol-core 的
    // BatteryFormat 生成（`86%` / `86%+`），受左栏 76dp 定宽约束，不加图标。
    val infoChips = remember(
        timeState,
        weatherState,
        phoneStatusState,
        acState,
        acOffText,
        onOpenAcSheet,
        localContext,
    ) {
        InfoChipList(
            buildList {
                timeState?.let { add(InfoChip(it.text)) }
                add(buildWeatherInfoChip(weatherState, localContext))
                add(
                    InfoChip(
                        com.dilinkauto.protocol.BatteryFormat.formatBattery(
                            level = phoneStatusState?.level,
                            charging = phoneStatusState?.charging,
                        ),
                    ),
                )
                buildThermalInfoChip(phoneStatusState, localContext)?.let(::add)
                buildAcInfoChip(acState, acOffText, onOpenAcSheet, localContext)?.let(::add)
            },
        )
    }

    if (metricsHolder != null) {
        val reportedMetrics = remember(infoChips) { InfoChipMetrics.from(infoChips) }
        SideEffect {
            if (metricsHolder.metrics != reportedMetrics) {
                metricsHolder.metrics = reportedMetrics
            }
        }
    }

    when (placement) {
        InfoPlacement.LEFT_RAIL, InfoPlacement.RIGHT_RAIL -> {
            val compact = LocalRailCompact.current
            InfoChipColumn(
                chips = infoChips,
                compact = compact,
                modifier = if (compact) Modifier else Modifier.padding(bottom = 2.dp),
            )
        }
        InfoPlacement.TOP_BAR -> {
            if (ShellChrome.showTopInfoBar(isLandscape = false, chipsEmpty = infoChips.isEmpty)) {
                InfoBar(infoChips)
            }
        }
    }
}

/** 应用详情弹窗叶子宿主（audit R3-SRP-19）：隔离 `appInfoData` 状态流收集。 */
@Composable
private fun AppInfoDialogHost(service: CarConnectionService) {
    val appInfoData by service.appInfoData.collectAsState()
    val onDismiss = remember(service) { { service.clearAppInfoData() } }
    appInfoData?.let { info ->
        BackHandler(enabled = true, onBack = onDismiss)
        AppInfoDialog(info = info, onDismiss = onDismiss)
    }
}

/**
 * 空调就地设置块叶子宿主（issue #278-PA/PB）：
 * 维持 `setAcPollMode` 生命周期副作用；弹窗关闭时不收集 `acState`，
 * 避免后台 5s 轮询触发额外重组。
 */
@Composable
private fun AcControlSheetHost(
    service: CarConnectionService,
    sheetState: AcSheetState,
    onDismiss: () -> Unit,
) {
    val visible = sheetState.visible
    // issue #278-PB 实车反馈：弹窗打开才全量轮询；关闭后只刷 chip 温度，不空转不可见项。
    DisposableEffect(service, visible) {
        service.setAcPollMode(visible)
        onDispose { service.setAcPollMode(false) }
    }
    if (!visible) return

    BackHandler(enabled = true, onBack = onDismiss)
    val acState by service.acState.collectAsState()
    val onStepTemp: (Int) -> Unit = remember(service) {
        { delta ->
            service.adjustAcTemperature(delta)
            Unit
        }
    }
    val onStepWind: (Int) -> Unit = remember(service) {
        { delta ->
            service.adjustAcWindLevel(delta)
            Unit
        }
    }
    val onCycleWindMode: () -> Unit = remember(service) {
        {
            service.cycleAcWindMode()
            Unit
        }
    }
    val onToggleCycle: () -> Unit = remember(service) {
        {
            service.toggleAcCycleMode()
            Unit
        }
    }
    val onToggleVentilation: () -> Unit = remember(service) {
        {
            service.toggleAcVentilation()
            Unit
        }
    }
    val onToggleCompressor: () -> Unit = remember(service) {
        {
            service.toggleAcCompressor()
            Unit
        }
    }
    val onTogglePower: () -> Unit = remember(service) {
        {
            service.toggleAcPower()
            Unit
        }
    }

    AcControlSheet(
        state = acState,
        onStepTemp = onStepTemp,
        onStepWind = onStepWind,
        onCycleWindMode = onCycleWindMode,
        onToggleCycle = onToggleCycle,
        onToggleVentilation = onToggleVentilation,
        onToggleCompressor = onToggleCompressor,
        onTogglePower = onTogglePower,
        onDismiss = onDismiss,
    )
}

/**
 * 壳层设置抽屉叶子宿主：关闭时零收集（不触发壳层/镜像重组）；
 * 已连接会话打开时自动快照 6 项需重连设置，计算待生效变更数并展示「应用并重连」操作栏；
 * 若会话在抽屉打开期间独立断连，自动收起抽屉。
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
private fun SettingsDrawerHost(
    service: CarConnectionService,
    drawerState: SettingsDrawerState,
    isConnected: Boolean,
    isWide: Boolean,
    topInsetForInfoBar: Boolean,
    onDismiss: () -> Unit,
) {
    drawerState.syncSessionBaseline(isConnected) {
        ReconnectSettingsSnapshot.capture(service.carPrefs)
    }
    val visible = drawerState.visible
    if (!visible) return

    BackHandler(enabled = true, onBack = onDismiss)
    val openedWhileConnected = remember(visible) { isConnected }
    val baselineSnapshot = drawerState.sessionBaseline
    LaunchedEffect(isConnected, openedWhileConnected) {
        if (openedWhileConnected && !isConnected) {
            onDismiss()
        }
    }

    val themeMode by service.carPrefs.themeModeFlow.collectAsState()
    val dockPosition by service.carPrefs.dockPositionFlow.collectAsState()
    val devMode by service.carPrefs.devModeFlow.collectAsState()
    val audioEnabled by service.carPrefs.audioEnabledFlow.collectAsState()
    val phoneAudioSupported by service.phoneAudioSupported.collectAsState()
    val startupDpi by service.carPrefs.startupDpiFlow.collectAsState()
    val effectiveVdDpi by service.effectiveVdDpi.collectAsState()
    val effectiveVdSafeMaxDpi by service.effectiveVdSafeMaxDpi.collectAsState()
    val startupFps by service.carPrefs.startupFpsFlow.collectAsState()
    val measuredFps by service.measuredFps.collectAsState()
    val startupBitrate by service.carPrefs.startupBitrateFlow.collectAsState()
    val vdAreaTier by service.carPrefs.vdAreaTierFlow.collectAsState()

    val dpiNote = dpiHintText(DpiHint.of(startupDpi, effectiveVdDpi, effectiveVdSafeMaxDpi))
    val currentSnapshot = ReconnectSettingsSnapshot(
        devMode = devMode,
        audioEnabled = audioEnabled,
        startupDpi = startupDpi,
        startupBitrate = startupBitrate,
        startupFps = startupFps,
        vdAreaTier = vdAreaTier,
    )
    val pendingReconnectChangeCount = if (isConnected && baselineSnapshot != null) {
        baselineSnapshot.diffCount(currentSnapshot)
    } else {
        0
    }
    val onApplyAndReconnect = remember(service, onDismiss) {
        {
            onDismiss()
            service.applySettingsAndReconnect()
        }
    }

    LaunchSettingsDrawer(
        visible = true,
        isWide = isWide,
        topInsetForInfoBar = topInsetForInfoBar,
        themeMode = themeMode,
        onThemeModeChange = { service.carPrefs.themeMode = it },
        dockPosition = dockPosition,
        onDockPositionChange = { service.carPrefs.dockPosition = it },
        devMode = devMode,
        onDevModeChange = { service.carPrefs.devMode = it },
        audioEnabled = audioEnabled,
        phoneAudioSupported = phoneAudioSupported,
        onAudioEnabledChange = { service.carPrefs.audioEnabled = it },
        startupDpi = startupDpi,
        onStartupDpiChange = { service.carPrefs.startupDpi = it },
        dpiNote = dpiNote,
        startupFps = startupFps,
        onStartupFpsChange = { service.setStartupFps(it) },
        measuredFps = measuredFps,
        startupBitrate = startupBitrate,
        onStartupBitrateChange = { service.carPrefs.startupBitrate = it },
        vdAreaTier = vdAreaTier,
        onVdAreaTierChange = { service.carPrefs.vdAreaTier = it },
        isConnected = isConnected,
        pendingReconnectChangeCount = pendingReconnectChangeCount,
        onApplyAndReconnect = onApplyAndReconnect,
        onDismiss = onDismiss,
    )
}

/**
 * Shared content area for streaming mode. Renders the mirror surface, the
 * "waiting for video" overlay when the stream isn't ready, the home screen,
 * and the shell-level media player (docked on [Screen.HOME], collapsible
 * overlay on [Screen.APP]). Used by both the landscape (Row) and portrait
 * (Column) layouts in [CarShell] so the two branches differ only in nav-bar
 * placement.
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun CarContentArea(
    service: CarConnectionService,
    currentScreen: Screen,
    isConnected: Boolean,
    launchApp: (String) -> Unit,
    onHome: () -> Unit,
    pinnedApps: Set<String>,
    onTogglePin: (String) -> Unit,
    pinnedRepo: PinnedAppsRepository,
    textInputHolder: TextInputUiHolder,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = true,
    appList: List<AppInfo> = emptyList(),
    recentApps: List<String> = emptyList(),
    onOpenSettings: () -> Unit = {},
    onScreenChange: (Screen) -> Unit = {},
    mirrorContent: @Composable (CarConnectionService, Boolean) -> Unit = { svc, visible ->
        MirrorContent(
            service = svc,
            textInputHolder = textInputHolder,
            visible = visible,
        )
    },
    homeContent: @Composable (CarConnectionService, Modifier) -> Unit = { svc, homeModifier ->
        HomeContent(
            service = svc,
            onAppClick = launchApp,
            pinnedApps = pinnedApps,
            onTogglePin = onTogglePin,
            pinnedRepo = pinnedRepo,
            modifier = homeModifier,
            onOpenSettings = onOpenSettings,
        )
    },
) {
    val effectiveScreen = resolveEffectiveScreen(currentScreen, isLandscape)
    val isDashboard = effectiveScreen == Screen.DASHBOARD && isLandscape
    val isMirrorVisible = effectiveScreen == Screen.APP || isDashboard

    BoxWithConstraints(modifier = modifier) {
        val companionWidthDp = computeDashboardCompanionWidthDp(maxWidth.value)
        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                mirrorContent(service, isMirrorVisible)
                if (isMirrorVisible) {
                    VideoWaitOverlay(service = service, onHome = onHome)
                }
                if (effectiveScreen == Screen.APP) {
                    if (isLandscape) {
                        DashboardToggleButton(
                            onEnterDashboard = { onScreenChange(Screen.DASHBOARD) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                                .zIndex(DASHBOARD_TOGGLE_Z_INDEX),
                        )
                    }
                    OverlayNowPlayingHost(
                        service = service,
                        isConnected = isConnected,
                        textInputHolder = textInputHolder,
                    )
                }
            }
            if (isDashboard) {
                DashboardCompanionColumn(
                    service = service,
                    isConnected = isConnected,
                    apps = appList,
                    pinnedApps = pinnedApps,
                    recentApps = recentApps,
                    onExitDashboard = { onScreenChange(Screen.APP) },
                    onLaunchApp = launchApp,
                    modifier = Modifier.width(companionWidthDp.dp),
                )
            }
        }
        if (effectiveScreen == Screen.HOME) {
            Column(Modifier.fillMaxSize()) {
                homeContent(service, Modifier.weight(1f))
                DockedNowPlayingHost(service = service, isConnected = isConnected)
            }
        }
        ThermalWarningBannerHost(
            service = service,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                .zIndex(THERMAL_BANNER_Z_INDEX),
        )
    }
}

/** 顶部温控告警横幅叶子宿主：独立收集 `phoneStatusState`，避免触发镜像或主内容区重组。 */
@Suppress("FunctionNaming")
@Composable
private fun ThermalWarningBannerHost(
    service: CarConnectionService,
    modifier: Modifier = Modifier,
) {
    val phoneStatus by service.phoneStatusState.collectAsState()
    val thermalState = phoneStatus?.thermalState ?: ThermalState.NORMAL
    var dismissedState by remember { mutableStateOf<ThermalState?>(null) }

    LaunchedEffect(thermalState) {
        if (thermalState == ThermalState.NORMAL) {
            dismissedState = null
        }
    }

    val temperatureC = phoneStatus?.temperatureC
    if (thermalState == ThermalState.NORMAL || temperatureC == null || dismissedState == thermalState) return

    ThermalWarningBanner(
        thermalState = thermalState,
        temperatureC = temperatureC,
        onDismiss = { dismissedState = thermalState },
        modifier = modifier,
    )
}

/** 非阻塞可关闭的手机温控告警横幅，通过 `LiveRegionMode.Polite` 播报且不抢焦点。 */
@Suppress("FunctionNaming")
@Composable
private fun ThermalWarningBanner(
    thermalState: ThermalState,
    temperatureC: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCritical = thermalState == ThermalState.CRITICAL
    val accentColor = if (isCritical) MaterialTheme.colorScheme.error else MaterialTheme.carColors.warning
    val title = stringResource(
        if (isCritical) R.string.thermal_banner_critical_title else R.string.thermal_banner_warm_title,
        temperatureC,
    )
    val tip = stringResource(
        if (isCritical) R.string.thermal_banner_critical_tip else R.string.thermal_banner_warm_tip,
    )
    val shape = RoundedCornerShape(THERMAL_BANNER_CORNER_DP.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .widthIn(max = THERMAL_BANNER_MAX_WIDTH_DP.dp)
            .clip(shape)
            .background(MaterialTheme.carColors.cardElevated.copy(alpha = THERMAL_BANNER_BG_ALPHA))
            .border(1.dp, accentColor.copy(alpha = THERMAL_BANNER_BORDER_ALPHA), shape)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Thermostat,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(THERMAL_BANNER_ICON_DP.dp),
        )
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = tip,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(THERMAL_BANNER_CLOSE_TOUCH_DP.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.thermal_banner_dismiss_desc),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(THERMAL_BANNER_CLOSE_ICON_DP.dp),
            )
        }
    }
}

/** 媒体播控稳定回调容器，供主页停靠条与镜像页浮层叶子宿主复用。 */
@Stable
private class MediaControlCallbacks(
    val onPlayPause: () -> Unit,
    val onNext: () -> Unit,
    val onPrevious: () -> Unit,
    val onSeek: (Long) -> Unit,
) {
    companion object {
        @Composable
        fun rememberFor(service: CarConnectionService): MediaControlCallbacks =
            remember(service) {
                MediaControlCallbacks(
                    onPlayPause = {
                        val action = if (service.playbackState.value?.state == PlaybackState.PLAYING) {
                            MediaAction.PAUSE
                        } else {
                            MediaAction.PLAY
                        }
                        service.sendMediaAction(action)
                    },
                    onNext = { service.sendMediaAction(MediaAction.NEXT) },
                    onPrevious = { service.sendMediaAction(MediaAction.PREVIOUS) },
                    onSeek = { positionMs -> service.seekMedia(positionMs) },
                )
            }
    }
}

/** 主页底部停靠媒体条叶子宿主：独立收集媒体元数据与播放态，不触发镜像与主页网格重组。 */
@Suppress("FunctionNaming")
@Composable
private fun DockedNowPlayingHost(
    service: CarConnectionService,
    isConnected: Boolean,
) {
    val mediaMetadata by service.mediaMetadata.collectAsState()
    val metadata = mediaMetadata
    if (!shouldShowNowPlaying(isConnected, metadata) || metadata == null) return

    var homeBarCollapsed by remember { mutableStateOf(false) }
    val onCollapse = remember { { homeBarCollapsed = true } }
    val onExpand = remember { { homeBarCollapsed = false } }

    if (!homeBarCollapsed) {
        val playbackState by service.playbackState.collectAsState()
        val callbacks = MediaControlCallbacks.rememberFor(service)
        NowPlayingBar(
            metadata = metadata,
            playbackState = playbackState,
            onPlayPause = callbacks.onPlayPause,
            onNext = callbacks.onNext,
            onPrevious = callbacks.onPrevious,
            onSeek = callbacks.onSeek,
            onCollapse = onCollapse,
            showProgress = false,
        )
    } else {
        Box(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            NowPlayingCollapsedChip(
                metadata = metadata,
                onExpand = onExpand,
            )
        }
    }
}

/** 镜像页迷你播放器浮层叶子宿主：独立收集媒体元数据与播放态，不触发镜像层重组。 */
@Suppress("FunctionNaming")
@Composable
private fun OverlayNowPlayingHost(
    service: CarConnectionService,
    isConnected: Boolean,
    textInputHolder: TextInputUiHolder,
) {
    val mediaMetadata by service.mediaMetadata.collectAsState()
    val metadata = mediaMetadata
    // 浮层与文本输入条共用底部槽位：输入条可见时让位并记住迷你播放器模式，输入条收起后恢复。
    var mirrorOverlayState by remember { mutableStateOf(MirrorBottomOverlayState()) }
    val resolvedOverlayState = arbitrateMirrorBottomOverlay(
        current = mirrorOverlayState,
        textInputBarVisible = textInputHolder.barVisible(onAppScreen = true),
    )
    LaunchedEffect(resolvedOverlayState) {
        if (mirrorOverlayState != resolvedOverlayState) {
            mirrorOverlayState = resolvedOverlayState
        }
    }
    if (!shouldShowNowPlaying(isConnected, metadata) || metadata == null) return
    if (!resolvedOverlayState.nowPlayingVisible) return

    val playbackState by service.playbackState.collectAsState()
    val callbacks = MediaControlCallbacks.rememberFor(service)

    NowPlayingOverlay(
        metadata = metadata,
        playbackState = playbackState,
        mode = resolvedOverlayState.activeMiniPlayerMode,
        onModeChange = { mode ->
            mirrorOverlayState = updateMirrorMiniPlayerMode(mirrorOverlayState, mode)
        },
        onPlayPause = callbacks.onPlayPause,
        onNext = callbacks.onNext,
        onPrevious = callbacks.onPrevious,
        onSeek = callbacks.onSeek,
    )
}

@Composable
internal fun rememberVideoWaitTimedOut(
    videoReady: Boolean,
    connectionFeedback: ConnectionFeedbackState,
    timeoutMs: Long = VIDEO_WAIT_RECOVERY_TIMEOUT_MS,
): Pair<Boolean, () -> Unit> {
    var waitTimedOut by remember { mutableStateOf(false) }
    var resetGeneration by remember { mutableIntStateOf(0) }
    val resetWaitTimedOut: () -> Unit = remember {
        {
            waitTimedOut = false
            resetGeneration += 1
        }
    }
    LaunchedEffect(videoReady, connectionFeedback, resetGeneration, timeoutMs) {
        if (videoReady || connectionFeedback is ConnectionFeedbackState.RecoverableFailure) {
            waitTimedOut = false
        } else {
            delay(timeoutMs)
            waitTimedOut = true
        }
    }
    return waitTimedOut to resetWaitTimedOut
}

/** 视频首帧等待与黑屏手动恢复遮罩叶子组件：独立收集 `videoReady`、`videoRecoveryAlert`、`connectionFeedback` 与 `statusMessage`。 */
@Suppress("FunctionNaming")
@Composable
private fun VideoWaitOverlay(
    service: CarConnectionService,
    onHome: () -> Unit,
) {
    val videoReady by service.videoReady.collectAsState()
    val videoRecoveryAlert by service.videoRecoveryAlert.collectAsState()
    val connectionFeedback by service.connectionFeedback.collectAsState()
    val (waitTimedOut, resetWaitTimedOut) = rememberVideoWaitTimedOut(videoReady, connectionFeedback)

    val showRecoveryCard = videoRecoveryAlert != null ||
        (!videoReady && connectionFeedback !is ConnectionFeedbackState.RecoverableFailure && waitTimedOut)
    if (videoReady && !showRecoveryCard) return

    val statusMessage by service.statusMessage.collectAsState()
    val showAlert = LocalCarAlert.current
    val throttledText = stringResource(R.string.video_recovery_refresh_throttled)
    val onRetry = remember(service) { { service.retryProjection() } }
    val onRefreshFrame = remember(service, showAlert, throttledText) {
        { if (!service.requestManualSyncFrame()) showAlert(throttledText) }
    }
    val onReconnect = remember(service, resetWaitTimedOut) {
        {
            resetWaitTimedOut()
            service.reconnectForBlackScreen()
        }
    }
    val onContinueWatching = remember(service, resetWaitTimedOut) {
        {
            resetWaitTimedOut()
            service.dismissVideoRecoveryAlert()
        }
    }
    val recoveryMessageRes = if (videoRecoveryAlert != null) {
        R.string.video_recovery_message_rebuilds
    } else {
        R.string.video_recovery_message_wait
    }
    val overlayModifier = if (showRecoveryCard) {
        Modifier.fillMaxSize()
    } else {
        Modifier.fillMaxSize().semantics { liveRegion = LiveRegionMode.Polite }
    }

    Box(modifier = overlayModifier) {
        VideoWaitOverlayContent(
            feedback = connectionFeedback,
            statusMessage = statusMessage,
            onRetry = onRetry,
            onHome = onHome,
            showRecoveryCard = showRecoveryCard,
            recoveryMessage = stringResource(recoveryMessageRes),
            onRefreshFrame = onRefreshFrame,
            onReconnect = onReconnect,
            onContinueWatching = onContinueWatching,
        )
    }
}

private fun buildWeatherInfoChip(
    currentWeather: com.dilinkauto.server.service.WeatherUiState?,
    context: android.content.Context,
): InfoChip {
    if (currentWeather == null) {
        return InfoChip(
            text = com.dilinkauto.protocol.WeatherFormat.formatWeather(null, isStale = false),
            contentDescription = context.getString(R.string.weather_chip_unavailable_a11y),
        )
    }
    val weatherText = com.dilinkauto.protocol.WeatherFormat.formatWeather(
        com.dilinkauto.protocol.WeatherData(
            city = currentWeather.city,
            condition = currentWeather.condition,
            temperature = currentWeather.temperature,
            updatedAtMs = currentWeather.updatedAtMs,
            conditionType = currentWeather.conditionType,
        ),
        isStale = currentWeather.isStale,
    )
    val conditionLabel = context.getString(weatherConditionLabelRes(currentWeather.conditionType))
    val a11yRes = if (currentWeather.isStale) R.string.weather_chip_stale_a11y else R.string.weather_chip_a11y
    return InfoChip(
        text = weatherText,
        contentDescription = context.getString(a11yRes, conditionLabel, currentWeather.temperature),
        icon = weatherConditionIcon(currentWeather.conditionType),
    )
}

private fun buildThermalInfoChip(
    phoneStatus: PhoneStatusUiState?,
    context: android.content.Context,
): InfoChip? {
    val activeStatus = phoneStatus?.takeIf { it.thermalState != ThermalState.NORMAL }
    val temperatureC = activeStatus?.temperatureC
    val chipText = ThermalPolicy.formatTemperatureChip(temperatureC)
    return if (activeStatus != null && temperatureC != null && chipText != null) {
        val isCritical = activeStatus.thermalState == ThermalState.CRITICAL
        val a11yRes = if (isCritical) R.string.thermal_chip_critical_a11y else R.string.thermal_chip_warm_a11y
        InfoChip(
            text = chipText,
            contentDescription = context.getString(a11yRes, temperatureC),
            icon = Icons.Default.Thermostat,
            tone = if (isCritical) InfoChipTone.CRITICAL else InfoChipTone.WARNING,
        )
    } else {
        null
    }
}

private fun buildAcInfoChip(
    acState: com.dilinkauto.server.service.AcUiState?,
    acOffText: String,
    onOpenAcSheet: () -> Unit,
    context: android.content.Context,
): InfoChip? = when (val acLabel = AcControlState.chipLabel(acState)) {
    is AcChipLabel.Temp -> {
        val tempText = AcControlState.formatChipTemp(acLabel.value)
        InfoChip(
            text = tempText,
            onClick = onOpenAcSheet,
            contentDescription = context.getString(R.string.ac_chip_a11y, tempText),
        )
    }
    AcChipLabel.Off -> InfoChip(
        text = acOffText,
        onClick = onOpenAcSheet,
        contentDescription = context.getString(R.string.ac_chip_a11y, acOffText),
    )
    AcChipLabel.Hidden -> null
}
