package com.dilinkauto.server.ui.screen

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.data.PinnedAppsRepository
import com.dilinkauto.server.service.AcControlState
import com.dilinkauto.server.service.AcChipLabel
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.InfoBar
import com.dilinkauto.server.ui.InfoChip
import com.dilinkauto.server.ui.nav.NavBarLayout
import com.dilinkauto.server.ui.nav.PersistentBottomNavBar
import com.dilinkauto.server.ui.nav.PersistentNavBar

/**
 * Top-level car shell: streaming layout (mirror + nav bar) or launch screen.
 *
 * Extracted from [com.dilinkauto.server.MainActivity] so the Activity holds
 * only its lifecycle concerns (service binding, USB intent forwarding,
 * immersive mode, rotation re-handshake) and this file owns the Compose
 * tree and screen-state routing.
 */
enum class Screen { HOME, APP }

/** UI 层日志 TAG：点击应用等交互记入 logcat（dev 模式下由 CarLogWriter 转发到手机） */
private const val TAG = "CarShell"

@Composable
fun CarShell(service: CarConnectionService) {
    var currentScreen by remember { mutableStateOf(Screen.HOME) }

    // issue #267：HOME/APP 切换是 SurfaceView 可见性与 surface 创建的直接输入。
    // 记下切页时刻，用于回答「surfaceCreated 是否只发生在进入 APP 页之后」。
    LaunchedEffect(currentScreen) {
        if (com.dilinkauto.server.BuildConfig.DEBUG) {
            service.carLogSend(
                "[Trace] t=${android.os.SystemClock.uptimeMillis()} [Screen] now=${currentScreen.name}"
            )
        }
    }

    val state by service.state.collectAsState()
    val appList by service.appList.collectAsState()
    val statusMessage by service.statusMessage.collectAsState()
    val videoReady by service.videoReady.collectAsState()
    val timeState by service.timeState.collectAsState()
    val weatherState by service.weatherState.collectAsState()
    val phoneStatusState by service.phoneStatusState.collectAsState()
    val acState by service.acState.collectAsState()
    val phoneTextInputSupported by service.phoneTextInputSupported.collectAsState()
    val textInputState by service.textInputState.collectAsState()
    val mediaMetadata by service.mediaMetadata.collectAsState()
    val playbackState by service.playbackState.collectAsState()
    val isConnected = state == CarConnectionService.State.STREAMING ||
            state == CarConnectionService.State.CONNECTED

    // issue #341：输入入口状态上提到壳层，供持久导航栏（横屏左侧 rail / 竖屏底栏最左槽位）
    // 渲染；只在镜像页且手机文本输入 READY 时出现，离开镜像页或掉回未就绪自动收起输入条。
    val inputEntryVisible = textInputEntryVisible(
        visible = currentScreen == Screen.APP,
        phoneSupported = phoneTextInputSupported,
        textInputState = textInputState,
    )
    var inputRequested by remember { mutableStateOf(false) }
    LaunchedEffect(inputEntryVisible) {
        if (!inputEntryVisible) inputRequested = false
    }
    val inputActive = inputEntryVisible && inputRequested

    // issue #278-PA：空调弹出设置块的开合。开合由用户点击驱动（本地状态即可，
    // 数据源是 service.acState），数据灌入在打开前先全量读一次（见 acChip 的 onClick）。
    var showAcSheet by remember { mutableStateOf(false) }

    // issue #278-PB 实车反馈：弹窗打开才全量轮询；关闭后只刷 chip 温度，不空转不可见项。
    DisposableEffect(showAcSheet) {
        service.setAcPollMode(showAcSheet)
        onDispose { service.setAcPollMode(false) }
    }

    // issue #278-PA：空调 chip 文本本地化（「关」/Off；温度文本与语言无关）。
    val acOffText = stringResource(R.string.ac_chip_off)
    val acChipOnClick: () -> Unit = {
        Log.i(TAG, "ac chip clicked -> open AcControlSheet")
        service.refreshAcState()
        showAcSheet = true
    }

    // issue #278-PA：写失败绝不静默（UX 表 S4）——provider 已回滚显示，这里补用户可见反馈。
    val localContext = LocalContext.current
    LaunchedEffect(Unit) {
        service.acWriteFailed.collect {
            Toast.makeText(
                localContext,
                localContext.getString(R.string.ac_write_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // issue #349：手机屏开关未送达（已回滚显示）——同一失败提示文案补用户可见反馈。
    LaunchedEffect(Unit) {
        service.phoneScreenToggleFailed.collect {
            Toast.makeText(
                localContext,
                localContext.getString(R.string.ac_write_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // issue #39 / #40 / #41 / #151：常驻信息 chip：时间 + 天气 + 手机电量。
    // 天气：state 为 null（从未成功）时也加 chip 渲染 `—`，让用户知道此栏存在；
    // issue #50：海拔 chip 已移除 —— 车机 GPS 不给垂直精度（`vAcc=none`），稳态读数
    // 与真实海拔差 22.6m，BYD 厂商接口也没有海拔来源，没有可信数据就不上屏。
    // `AltitudeProvider` 仍保留采集与 `[Altitude]` 诊断日志，将来有可信来源可直接恢复渲染。
    // issue #54：其余三项常驻 —— 横屏进左侧导航栏，竖屏进顶部信息条，不再随 Screen 切换隐藏。
    // issue #151：电量同样常驻，未收到/已断开渲染 `—`；文本由 protocol-core 的
    // BatteryFormat 生成（`86%` / `86%+`），受左栏 76dp 定宽约束，不加图标。
    val infoChips = remember(timeState, weatherState, phoneStatusState, acState, acOffText) {
        buildList {
            timeState?.let { add(InfoChip(it.text)) }
            // 天气：把 WeatherUiState 转成 chip 文本；null（从未成功）渲染 `—`。
            val weatherText = weatherState?.let {
                com.dilinkauto.protocol.WeatherFormat.formatWeather(
                    com.dilinkauto.protocol.WeatherData(
                        city = it.city,
                        condition = it.condition,
                        temperature = it.temperature,
                        updatedAtMs = it.updatedAtMs
                    ),
                    isStale = it.isStale
                )
            } ?: com.dilinkauto.protocol.WeatherFormat.formatWeather(null, isStale = false)
            add(InfoChip(weatherText))
            add(
                InfoChip(
                    com.dilinkauto.protocol.BatteryFormat.formatBattery(
                        level = phoneStatusState?.level,
                        charging = phoneStatusState?.charging
                    )
                )
            )
            // issue #278-PA：空调 chip（可点）：常显当前设定温度（`24°`），空调关显「关」；
            // 无有效数据（读链路失败/未初始化）整个不渲染——不留死入口（UX 表 S2）。
            // 点击：先全量读一次灌 state（车况助手 initAutoData 模式），再开弹出块。
            when (val acLabel = AcControlState.chipLabel(acState)) {
                is AcChipLabel.Temp -> {
                    val tempText = AcControlState.formatChipTemp(acLabel.value)
                    add(
                        InfoChip(
                            text = tempText,
                            onClick = acChipOnClick,
                            contentDescription = localContext.getString(R.string.ac_chip_a11y, tempText)
                        )
                    )
                }
                AcChipLabel.Off -> add(
                    InfoChip(
                        text = acOffText,
                        onClick = acChipOnClick,
                        contentDescription = localContext.getString(R.string.ac_chip_a11y, acOffText)
                    )
                )
                AcChipLabel.Hidden -> {}
            }
        }
    }

    // 将置顶与会话内最近启动应用状态上提到 CarShell，使主页网格与常驻导航栏共享同一份数据源。
    val pinnedRepo = remember(localContext) { PinnedAppsRepository(localContext) }
    var pinnedApps by remember { mutableStateOf(pinnedRepo.load()) }
    val togglePin: (String) -> Unit = { pkg ->
        pinnedApps = pinnedRepo.toggle(pkg)
    }
    var recentApps by remember { mutableStateOf<List<String>>(emptyList()) }

    // During a mid-stream rotation, onCarViewportChanged sets state to CONNECTING but
    // keeps the app list (a real disconnect clears it in handleDisconnect). Keep the
    // streaming layout visible so CarContentArea's video-wait overlay covers the ~2s
    // VD redeploy gap instead of flashing the full CarLaunchScreen.
    val showStreamingMode = appList.isNotEmpty() &&
            (isConnected || state == CarConnectionService.State.CONNECTING)

    // 导航栏断开键二次确认弹窗：若弹窗打开期间手机端自行断开，自动收起弹窗。
    var showDisconnectConfirm by remember { mutableStateOf(false) }
    // 真实断连退出串流布局时清空会话内最近启动记录；横竖屏旋转重握手期间 showStreamingMode 保持为 true，记录不丢。
    LaunchedEffect(showStreamingMode) {
        if (!showStreamingMode) {
            showDisconnectConfirm = false
            recentApps = emptyList()
        }
    }

    // When VD stack empties (after back presses), go to home screen
    LaunchedEffect(Unit) {
        service.vdStackEmpty.collect {
            currentScreen = Screen.HOME
        }
    }

    val launchApp: (String) -> Unit = { pkg ->
        Log.i(TAG, "launchApp clicked: $pkg -> switch to Screen.APP")
        recentApps = NavBarLayout.recordAppLaunch(recentApps, pkg)
        service.launchApp(pkg)
        currentScreen = Screen.APP
    }

    val dockShortcuts = remember(appList, pinnedApps, recentApps) {
        NavBarLayout.selectShortcuts(
            apps = appList,
            pinnedPackages = pinnedApps,
            recentPackages = recentApps,
            maxSlots = NavBarLayout.MAX_SHORTCUT_SLOTS
        )
    }

    // 安全门禁：未就绪（videoReady=false）或当前会话尚无先前应用时，停留在主页而不切入等待视频转圈遮罩。
    val onRecent: () -> Unit = {
        if (NavBarLayout.canNavigateToRecent(videoReady = videoReady, hasPriorApp = recentApps.isNotEmpty())) {
            service.goRecent()
            currentScreen = Screen.APP
        } else {
            Log.i(TAG, "onRecent ignored: videoReady=$videoReady, hasPriorApp=${recentApps.isNotEmpty()}")
        }
    }

    // App info dialog (layout in AppInfoDialog, audit R3-SRP-19)
    val appInfoData by service.appInfoData.collectAsState()
    appInfoData?.let { info ->
        AppInfoDialog(info = info, onDismiss = { service.clearAppInfoData() })
    }

    // issue #278-PA：空调就地设置块（盖在镜像画面上层，点块外关闭）。
    if (showAcSheet) {
        AcControlSheet(
            state = acState,
            onStepTemp = { service.adjustAcTemperature(it) },
            onStepWind = { service.adjustAcWindLevel(it) },
            onCycleWindMode = { service.cycleAcWindMode() },
            onToggleCycle = { service.toggleAcCycleMode() },
            onToggleVentilation = { service.toggleAcVentilation() },
            onToggleCompressor = { service.toggleAcCompressor() },
            onTogglePower = { service.toggleAcPower() },
            onDismiss = { showAcSheet = false },
        )
    }

    if (showDisconnectConfirm) {
        AlertDialog(
            onDismissRequest = { showDisconnectConfirm = false },
            title = {
                Text(
                    stringResource(R.string.action_disconnect_confirm_title),
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    stringResource(R.string.action_disconnect_confirm_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge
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
                        contentColor = Color.White
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(R.string.action_disconnect),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDisconnectConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(R.string.action_cancel),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = Color.White,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (showStreamingMode) {
        val configuration = LocalConfiguration.current
        val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp

        // issue #54：chip 落位只由方向决定，镜像页也常驻；不再用 currentScreen 作闸门。
        val placement = ShellChrome.infoPlacement(isLandscape)

        if (placement == InfoPlacement.LEFT_RAIL) {
            Row(modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
            ) {
                PersistentNavBar(
                    onBack = { service.goBack() },
                    onHome = {
                        service.goHome()
                        currentScreen = Screen.HOME
                    },
                    onRecent = onRecent,
                    onDisconnect = { showDisconnectConfirm = true },
                    connected = isConnected,
                    modifier = Modifier.zIndex(1f),
                    // issue #54：chip 常驻左栏，不占内容区高度 —— 顺带消除了切页时
                    // 内容区高度变化引起的视口重部署。
                    chips = infoChips,
                    // issue #341：输入入口落左侧导航栏；点击切换输入条展开/收起。
                    inputAvailable = inputEntryVisible,
                    inputActive = inputActive,
                    onInput = { inputRequested = !inputRequested },
                    appShortcuts = dockShortcuts,
                    onAppShortcutClick = launchApp
                )
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    CarContentArea(
                        service = service,
                        currentScreen = currentScreen,
                        isConnected = isConnected,
                        mediaMetadata = mediaMetadata,
                        playbackState = playbackState,
                        videoReady = videoReady,
                        statusMessage = statusMessage,
                        launchApp = launchApp,
                        pinnedApps = pinnedApps,
                        onTogglePin = togglePin,
                        textInputRequested = inputRequested,
                        onTextInputRequestedChange = { inputRequested = it },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                // issue #54：竖屏没有左栏，顶部信息条改为常驻（仅空 chip 时不渲染）。
                if (ShellChrome.showTopInfoBar(isLandscape, chipsEmpty = infoChips.isEmpty())) {
                    InfoBar(infoChips)
                }
                CarContentArea(
                    service = service,
                    currentScreen = currentScreen,
                    isConnected = isConnected,
                    mediaMetadata = mediaMetadata,
                    playbackState = playbackState,
                    videoReady = videoReady,
                    statusMessage = statusMessage,
                    launchApp = launchApp,
                    pinnedApps = pinnedApps,
                    onTogglePin = togglePin,
                    textInputRequested = inputRequested,
                    onTextInputRequestedChange = { inputRequested = it },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                PersistentBottomNavBar(
                    onBack = { service.goBack() },
                    onHome = {
                        service.goHome()
                        currentScreen = Screen.HOME
                    },
                    onRecent = onRecent,
                    onDisconnect = { showDisconnectConfirm = true },
                    connected = isConnected,
                    // issue #341：竖屏底栏逆序后输入键位于最左槽位（物理左侧）。
                    inputAvailable = inputEntryVisible,
                    inputActive = inputActive,
                    onInput = { inputRequested = !inputRequested },
                    appShortcuts = dockShortcuts,
                    onAppShortcutClick = launchApp
                )
            }
        }
    } else {
        // Full-screen launch / connection screen — no nav bar, connection-focused
        CarLaunchScreen(service = service, infoChips = infoChips)
    }
}

/**
 * Shared content area for streaming mode. Renders the mirror surface, the
 * "waiting for video" overlay when the stream isn't ready, the home screen,
 * and the shell-level media player (docked on [Screen.HOME], collapsible
 * overlay on [Screen.APP]). Used by both the landscape (Row) and portrait
 * (Column) layouts in [CarShell] so the two branches differ only in nav-bar
 * placement.
 */
@Composable
private fun CarContentArea(
    service: CarConnectionService,
    currentScreen: Screen,
    isConnected: Boolean,
    mediaMetadata: MediaMetadata?,
    playbackState: PlaybackState?,
    videoReady: Boolean,
    statusMessage: String,
    launchApp: (String) -> Unit,
    pinnedApps: Set<String>,
    onTogglePin: (String) -> Unit,
    textInputRequested: Boolean,
    onTextInputRequestedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var miniPlayerMode by remember { mutableStateOf(MiniPlayerMode.COMPACT) }
    var homeBarCollapsed by remember { mutableStateOf(false) }
    val showMedia = shouldShowNowPlaying(isConnected, mediaMetadata)

    val onPlayPause = {
        val action = if (playbackState?.state == PlaybackState.PLAYING) {
            MediaAction.PAUSE
        } else {
            MediaAction.PLAY
        }
        service.sendMediaAction(action)
    }
    val onNext = { service.sendMediaAction(MediaAction.NEXT) }
    val onPrevious = { service.sendMediaAction(MediaAction.PREVIOUS) }
    val onSeek: (Long) -> Unit = { positionMs -> service.seekMedia(positionMs) }

    Box(modifier = modifier) {
        MirrorContent(
            service = service,
            visible = currentScreen == Screen.APP,
            textInputRequested = textInputRequested,
            onTextInputRequestedChange = onTextInputRequestedChange
        )
        val showVideoWaitOverlay = !videoReady && currentScreen == Screen.APP
        when {
            showVideoWaitOverlay -> {
                Box(
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            statusMessage.ifEmpty { stringResource(R.string.status_starting_vd) },
                            color = MaterialTheme.colorScheme.onBackground,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
            currentScreen == Screen.HOME -> {
                Column(Modifier.fillMaxSize()) {
                    HomeContent(
                        service = service,
                        onAppClick = launchApp,
                        pinnedApps = pinnedApps,
                        onTogglePin = onTogglePin,
                        modifier = Modifier.weight(1f)
                    )
                    if (showMedia && mediaMetadata != null) {
                        if (!homeBarCollapsed) {
                            NowPlayingBar(
                                metadata = mediaMetadata,
                                playbackState = playbackState,
                                onPlayPause = onPlayPause,
                                onNext = onNext,
                                onPrevious = onPrevious,
                                onSeek = onSeek,
                                onCollapse = { homeBarCollapsed = true },
                                showProgress = false,
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                NowPlayingCollapsedChip(
                                    metadata = mediaMetadata,
                                    onExpand = { homeBarCollapsed = false }
                                )
                            }
                        }
                    }
                }
            }
        }
        if (currentScreen == Screen.APP && showMedia && mediaMetadata != null) {
            NowPlayingOverlay(
                metadata = mediaMetadata,
                playbackState = playbackState,
                mode = miniPlayerMode,
                onModeChange = { miniPlayerMode = it },
                onPlayPause = onPlayPause,
                onNext = onNext,
                onPrevious = onPrevious,
                onSeek = onSeek,
            )
        }
}
}
