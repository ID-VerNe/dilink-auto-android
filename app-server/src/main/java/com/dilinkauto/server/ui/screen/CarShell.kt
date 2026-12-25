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
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.server.R
import com.dilinkauto.server.service.AcControlState
import com.dilinkauto.server.service.AcChipLabel
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.InfoBar
import com.dilinkauto.server.ui.InfoChip
import com.dilinkauto.server.ui.InfoChipColumn
import com.dilinkauto.server.ui.InfoChipList
import com.dilinkauto.server.ui.nav.PersistentBottomNavBar
import com.dilinkauto.server.ui.nav.PersistentNavBar
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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

    fun toggleRequested() {
        requested = !requested
    }
}

/** 空调弹出设置块显隐状态容器，避免开关弹窗触发 [CarShell] 根部及镜像子树重组。 */
@Stable
private class AcSheetState {
    var visible by mutableStateOf(false)
}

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

    // 根部只收集壳层路由所需的连接态与应用列表非空态，其余高频状态流下沉到叶子组件。
    val state by service.state.collectAsState()
    val hasApps by remember(service) {
        service.appList.map { it.isNotEmpty() }.distinctUntilChanged()
    }.collectAsState(initial = service.appList.value.isNotEmpty())
    val isConnected = state == CarConnectionService.State.STREAMING ||
            state == CarConnectionService.State.CONNECTED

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

    // issue #278-PA：写失败绝不静默（UX 表 S4）——provider 已回滚显示，这里补用户可见反馈。
    val localContext = LocalContext.current
    LaunchedEffect(service) {
        service.acWriteFailed.collect {
            Toast.makeText(
                localContext,
                localContext.getString(R.string.ac_write_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // issue #349：手机屏开关未送达（已回滚显示）——同一失败提示文案补用户可见反馈。
    LaunchedEffect(service) {
        service.phoneScreenToggleFailed.collect {
            Toast.makeText(
                localContext,
                localContext.getString(R.string.ac_write_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // During a mid-stream rotation, onCarViewportChanged sets state to CONNECTING but
    // keeps the app list (a real disconnect clears it in handleDisconnect). Keep the
    // streaming layout visible so CarContentArea's video-wait overlay covers the ~2s
    // VD redeploy gap instead of flashing the full CarLaunchScreen.
    val showStreamingMode = hasApps &&
            (isConnected || state == CarConnectionService.State.CONNECTING)

    // 导航栏断开键二次确认弹窗：若弹窗打开期间手机端自行断开，自动收起弹窗。
    var showDisconnectConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(showStreamingMode) {
        if (!showStreamingMode) showDisconnectConfirm = false
    }

    // When VD stack empties (after back presses), go to home screen
    LaunchedEffect(service) {
        service.vdStackEmpty.collect {
            currentScreen = Screen.HOME
        }
    }

    val launchApp = remember(service) {
        { pkg: String ->
            Log.i(TAG, "launchApp clicked: $pkg -> switch to Screen.APP")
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
    // issue #152-PA：切回上一个显示过的 APP（GO_RECENT，双击 recents 语义）。
    // connected 传 isConnected：重握手（CONNECTING）期间该键禁用，不发无效指令。
    //
    // 为什么必须同时切到 Screen.APP：手机侧已把上一个 APP 拉到 VD 前台，
    // 车机若还停在 Screen.HOME，会继续显示主页磁贴，用户看不到切换结果。
    // 这是无条件副作用，以下是已知边界（评审要求记录，本 PR 不改行为）：
    //  - 已经在 APP 屏时重复置位，多余但无害；
    //  - quickSwitch() 找不到候选（只剩自家包 / launcher / systemui 等被过滤）
    //    时，车机会离开主页、显示 VD 的当前画面，可按「主页」退回；
    //  - videoReady = false 时会落进下面 CarContentArea 的「等待视频」无限
    //    转圈 overlay（VideoWaitOverlay），直到首帧就绪或重连。
    val onRecent = remember(service) {
        {
            service.goRecent()
            currentScreen = Screen.APP
        }
    }
    val onDisconnect = remember { { showDisconnectConfirm = true } }

    // 叶子宿主：应用详情弹窗与空调弹出设置块，各自独立收集所需状态流。
    AppInfoDialogHost(service = service)
    AcControlSheetHost(
        service = service,
        sheetState = acSheetState,
        onDismiss = onDismissAcSheet,
    )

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
        val textInputHolder = remember(service) {
            TextInputUiHolder(
                initialPhoneSupported = service.phoneTextInputSupported.value,
                initialTextInputState = service.textInputState.value,
            )
        }
        TextInputStateSync(
            service = service,
            onAppScreen = currentScreen == Screen.APP,
            holder = textInputHolder,
        )

        val configuration = LocalConfiguration.current
        val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp

        // issue #54：chip 落位只由方向决定，镜像页也常驻；不再用 currentScreen 作闸门。
        val placement = ShellChrome.infoPlacement(isLandscape)

        if (placement == InfoPlacement.LEFT_RAIL) {
            val leftRailInfoContent: @Composable () -> Unit = remember(service, onOpenAcSheet) {
                {
                    InfoChipHost(
                        service = service,
                        placement = InfoPlacement.LEFT_RAIL,
                        onOpenAcSheet = onOpenAcSheet,
                    )
                }
            }
            Row(modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
            ) {
                StreamingLeftNavBar(
                    isConnected = isConnected,
                    onAppScreen = currentScreen == Screen.APP,
                    textInputHolder = textInputHolder,
                    onBack = onBack,
                    onHome = onHome,
                    onRecent = onRecent,
                    onDisconnect = onDisconnect,
                    infoContent = leftRailInfoContent,
                    modifier = Modifier.zIndex(1f),
                )
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    CarContentArea(
                        service = service,
                        currentScreen = currentScreen,
                        launchApp = launchApp,
                        textInputHolder = textInputHolder,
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
                InfoChipHost(
                    service = service,
                    placement = InfoPlacement.TOP_BAR,
                    onOpenAcSheet = onOpenAcSheet,
                )
                CarContentArea(
                    service = service,
                    currentScreen = currentScreen,
                    launchApp = launchApp,
                    textInputHolder = textInputHolder,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                StreamingBottomNavBar(
                    isConnected = isConnected,
                    onAppScreen = currentScreen == Screen.APP,
                    textInputHolder = textInputHolder,
                    onBack = onBack,
                    onHome = onHome,
                    onRecent = onRecent,
                    onDisconnect = onDisconnect,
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
        CarLaunchScreen(service = service, infoContent = launchInfoContent)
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
    LaunchedEffect(service) {
        service.phoneTextInputSupported.collect { holder.phoneSupported = it }
    }
    LaunchedEffect(service) {
        service.textInputState.collect { state ->
            holder.textInputState = state
            // 手机端无 UI IME 激活失败 → 明确提示用户，不静默
            if (state == TextInput.STATE_FAILED) {
                Toast.makeText(context, R.string.ime_input_not_ready, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val entryVisible = holder.entryVisible(onAppScreen)
    LaunchedEffect(entryVisible) {
        if (!entryVisible) holder.requested = false
    }
}

/** 横屏左侧导航栏宿主：隔离文本输入状态读取，并把信息 chip 下沉到独立叶子槽位。 */
@Composable
private fun StreamingLeftNavBar(
    isConnected: Boolean,
    onAppScreen: Boolean,
    textInputHolder: TextInputUiHolder,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    infoContent: @Composable () -> Unit,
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
        // issue #54：chip 常驻左栏，不占内容区高度 —— 顺带消除了切页时
        // 内容区高度变化引起的视口重部署。
        infoContent = infoContent,
        // issue #341：输入入口落左侧导航栏；点击切换输入条展开/收起。
        inputAvailable = inputAvailable,
        inputActive = inputActive,
        onInput = onInput,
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
    )
}

/**
 * 常驻信息 chip 叶子宿主：独立收集时间、天气、手机电量、空调状态流并渲染
 * [InfoChipColumn]（横屏左栏）或 [InfoBar]（竖屏顶部 / 连接页顶部），
 * 周期性刷新只重组本叶子组件，不波及镜像画面、导航按键或主页磁贴。
 */
@Composable
private fun InfoChipHost(
    service: CarConnectionService,
    placement: InfoPlacement,
    onOpenAcSheet: () -> Unit,
) {
    val timeState by service.timeState.collectAsState()
    val weatherState by service.weatherState.collectAsState()
    val phoneStatusState by service.phoneStatusState.collectAsState()
    val acState by service.acState.collectAsState()
    // issue #278-PA：空调 chip 文本本地化（「关」/Off；温度文本与语言无关）。
    val acOffText = stringResource(R.string.ac_chip_off)

    // issue #39 / #40 / #41 / #151：常驻信息 chip：时间 + 天气 + 手机电量。
    // 天气：state 为 null（从未成功）时也加 chip 渲染 `—`，让用户知道此栏存在；
    // issue #50：海拔 chip 已移除 —— 车机 GPS 不给垂直精度（`vAcc=none`），稳态读数
    // 与真实海拔差 22.6m，BYD 厂商接口也没有海拔来源，没有可信数据就不上屏。
    // `AltitudeProvider` 仍保留采集与 `[Altitude]` 诊断日志，将来有可信来源可直接恢复渲染。
    // issue #54：其余三项常驻 —— 横屏进左侧导航栏，竖屏进顶部信息条，不再随 Screen 切换隐藏。
    // issue #151：电量同样常驻，未收到/已断开渲染 `—`；文本由 protocol-core 的
    // BatteryFormat 生成（`86%` / `86%+`），受左栏 76dp 定宽约束，不加图标。
    val infoChips = remember(timeState, weatherState, phoneStatusState, acState, acOffText, onOpenAcSheet) {
        InfoChipList(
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
                    is AcChipLabel.Temp -> add(
                        InfoChip(
                            AcControlState.formatChipTemp(acLabel.value),
                            onClick = onOpenAcSheet
                        )
                    )
                    AcChipLabel.Off -> add(InfoChip(acOffText, onClick = onOpenAcSheet))
                    AcChipLabel.Hidden -> {}
                }
            }
        )
    }

    when (placement) {
        InfoPlacement.LEFT_RAIL -> InfoChipColumn(
            chips = infoChips,
            modifier = Modifier.padding(bottom = 2.dp),
        )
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
 * Shared content area for streaming mode. Renders the mirror surface, the
 * "waiting for video" overlay when the stream isn't ready, and the home
 * screen. Used by both the landscape (Row) and portrait (Column) layouts in
 * [CarShell] so the two branches differ only in nav-bar placement.
 */
@Composable
private fun CarContentArea(
    service: CarConnectionService,
    currentScreen: Screen,
    launchApp: (String) -> Unit,
    textInputHolder: TextInputUiHolder,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        MirrorContent(
            service = service,
            textInputHolder = textInputHolder,
            visible = currentScreen == Screen.APP
        )
        if (currentScreen == Screen.APP) {
            VideoWaitOverlay(service = service)
        } else {
            HomeContent(service = service, onAppClick = launchApp)
        }
    }
}

/** 视频首帧等待遮罩叶子组件：独立收集 `videoReady` 与 `statusMessage`，不重组镜像与主页。 */
@Composable
private fun VideoWaitOverlay(service: CarConnectionService) {
    val videoReady by service.videoReady.collectAsState()
    if (videoReady) return
    val statusMessage by service.statusMessage.collectAsState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(
                statusMessage.ifEmpty { stringResource(R.string.status_starting_vd) },
                color = Color.White,
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}
