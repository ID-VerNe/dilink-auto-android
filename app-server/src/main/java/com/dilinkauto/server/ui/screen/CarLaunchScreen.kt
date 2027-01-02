package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dilinkauto.protocol.SettingsFormat
import com.dilinkauto.protocol.VdAreaTier
import com.dilinkauto.server.R
import com.dilinkauto.server.service.AudioSwitchBlockReason
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.service.ConnectionFeedbackState
import com.dilinkauto.server.service.audioSwitchState
import com.dilinkauto.server.ui.AccessibleModalScrim
import com.dilinkauto.server.ui.AccessibleSurfaceButton
import com.dilinkauto.server.ui.AdaptiveScrollColumn
import com.dilinkauto.server.ui.InfoBar
import com.dilinkauto.server.ui.InfoChipList
import com.dilinkauto.server.ui.LabeledSwitchRow
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.SectionHeading
import com.dilinkauto.server.ui.adaptiveMinSize
import com.dilinkauto.server.ui.theme.CarThemeMode
import com.dilinkauto.server.ui.theme.carColors

/**
 * Full-screen launch / connection screen — no nav bar, connection-focused.
 *
 * Shown when the car app launches before the phone connection is established
 * and app icons are received. Once connected and app icons arrive, the UI
 * transitions to the streaming mode with nav bar, home, and apps.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun CarLaunchScreen(
    service: CarConnectionService,
    infoChips: InfoChipList = InfoChipList.Empty,
    infoContent: (@Composable () -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
) {
    val state by service.state.collectAsState()
    val phoneName by service.phoneName.collectAsState()
    val pairingSasCode by service.pairingSasCode.collectAsState()
    val awaitingPairingConfirmation by service.awaitingPairingConfirmation.collectAsState()
    val statusMessage by service.statusMessage.collectAsState()
    val connectionFeedback by service.connectionFeedback.collectAsState()
    // Observed, not shadowed — CarPrefs owns the persisted values (SRP-06).
    val devMode by service.carPrefs.devModeFlow.collectAsState()
    val startupDpi by service.carPrefs.startupDpiFlow.collectAsState()
    // issue #202 评审第 2 条：DPI 输入框下方要显示"实际生效值 / 视口上限"，
    // 两个数都来自现有握手响应（0 = 还没握手，退化为静态提示）。
    val effectiveVdDpi by service.effectiveVdDpi.collectAsState()
    val effectiveVdSafeMaxDpi by service.effectiveVdSafeMaxDpi.collectAsState()
    val startupFps by service.carPrefs.startupFpsFlow.collectAsState()
    // issue #203：解码器实测入帧帧率（0 = 还没有样本），只用于在设置页展示实际值。
    val measuredFps by service.measuredFps.collectAsState()
    val startupBitrate by service.carPrefs.startupBitrateFlow.collectAsState()
    // VD 合成面积档位（issue #153 PB）：与上面三项同为启动设置，握手构造时读取。
    val vdAreaTier by service.carPrefs.vdAreaTierFlow.collectAsState()
    // 音频镜像（issue #72）：开关值来自 CarPrefs，置灰依据是手机端握手响应回传的
    // 能力位（service.phoneAudioSupported），不是车机自身 SDK。
    val audioEnabled by service.carPrefs.audioEnabledFlow.collectAsState()
    val phoneAudioSupported by service.phoneAudioSupported.collectAsState()
    val themeMode by service.carPrefs.themeModeFlow.collectAsState()
    val dockPosition by service.carPrefs.dockPositionFlow.collectAsState()
    // 用户主动断开在当前行程内抑制自动重连（服务冷启动时清除）；IDLE 态据此换文案，
    // 明确提示点「立即重新连接」可重新连上，避免被误当成故障。
    // 普通读取即可：进入/离开 IDLE 都由上面被观察的 state 触发重组。
    val disconnectedByUser = service.carPrefs.userDisconnected

    var showLocalSettingsDrawer by remember { mutableStateOf(false) }
    val handleOpenSettings: () -> Unit = remember(onOpenSettings) {
        {
            if (onOpenSettings != null) {
                onOpenSettings()
            } else {
                showLocalSettingsDrawer = true
            }
        }
    }

    val audioSummary = stringResource(
        if (audioEnabled && phoneAudioSupported) {
            R.string.launch_settings_summary_audio_on
        } else {
            R.string.launch_settings_summary_audio_off
        },
    )
    val scaleSummary = if (startupDpi > 0) {
        stringResource(R.string.launch_settings_summary_scale_dpi, startupDpi)
    } else {
        stringResource(R.string.launch_settings_summary_scale_auto)
    }
    val settingsSummary = stringResource(
        R.string.launch_settings_summary,
        audioSummary,
        scaleSummary,
        startupFps,
    )
    val dpiNote = dpiHintText(DpiHint.of(startupDpi, effectiveVdDpi, effectiveVdSafeMaxDpi))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 顶部信息条独占独立流式槽位，位于启动内容与设置抽屉之上，不随内容滚动且不与下层重叠。
        if (infoContent != null) {
            infoContent()
        } else {
            InfoBar(infoChips)
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            // issue #173 PA：窄屏内容列可滚动后，长列表必须从顶部起排；继续居中会在
            // 超高竖屏上把开头/结尾裁掉。宽屏 Row 是 fillMaxSize，对齐方式不影响它。
            contentAlignment = Alignment.TopCenter,
        ) {
            val isWide = maxWidth >= 480.dp
            val isCompactHeight = maxHeight < 420.dp
            val outerPadding = if (isWide) 24.dp else 16.dp

            if (isWide) {
                // Two-column layout for wide screens (car display)
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(outerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (maxWidth < 640.dp) 16.dp else 32.dp),
                ) {
                    // Left: branding + instructions（200% 字体或矮横屏下允许独立纵向滚动）
                    AdaptiveScrollColumn(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.Start,
                    ) {
                        BrandingSection(compact = isCompactHeight)

                        if (state != CarConnectionService.State.STREAMING &&
                            state != CarConnectionService.State.CONNECTED
                        ) {
                            Spacer(Modifier.height(if (isCompactHeight) 12.dp else 24.dp))
                            HowToConnect(devMode = devMode, compact = isCompactHeight)
                        }
                    }

                    // Right: status + action + manual IP entry
                    // 保留 verticalScroll 与 imePadding，确保软键盘弹出或极端小屏下仍可滚动操作。
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .imePadding()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val activeSas = pairingSasCode
                        if (activeSas != null && state == CarConnectionService.State.CONNECTING) {
                            PairingSasBanner(
                                sasCode = activeSas,
                                awaitingConfirmation = awaitingPairingConfirmation,
                                onConfirm = { service.confirmPairing() },
                                onDecline = { service.declinePairing() },
                            )
                            Spacer(Modifier.height(if (isCompactHeight) 8.dp else 12.dp))
                        }
                        ConnectionStatusCard(
                            state = state,
                            phoneName = phoneName,
                            statusMessage = statusMessage,
                            connectionFeedback = connectionFeedback,
                            disconnectedByUser = disconnectedByUser,
                            devMode = devMode,
                            settingsSummary = settingsSummary,
                            compact = isCompactHeight,
                            onReconnect = { service.reconnect() },
                            onCancelConnect = { service.cancelConnect() },
                            onOpenSettings = handleOpenSettings,
                        )

                        if (state != CarConnectionService.State.STREAMING &&
                            state != CarConnectionService.State.CONNECTED
                        ) {
                            Spacer(Modifier.height(if (isCompactHeight) 8.dp else 16.dp))
                            ManualConnectBox(
                                onConnect = { host, port -> service.connectManual(host, port) },
                                compact = isCompactHeight,
                            )
                        }
                    }
                }
            } else {
                // Single-column layout for narrow screens
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .padding(outerPadding)
                        .imePadding()
                        .verticalScroll(rememberScrollState()),
                ) {
                    BrandingSection()
                    Spacer(Modifier.height(20.dp))
                    val activeSas = pairingSasCode
                    if (activeSas != null && state == CarConnectionService.State.CONNECTING) {
                        PairingSasBanner(
                            sasCode = activeSas,
                            awaitingConfirmation = awaitingPairingConfirmation,
                            onConfirm = { service.confirmPairing() },
                            onDecline = { service.declinePairing() },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                    ConnectionStatusCard(
                        state = state,
                        phoneName = phoneName,
                        statusMessage = statusMessage,
                        connectionFeedback = connectionFeedback,
                        disconnectedByUser = disconnectedByUser,
                        devMode = devMode,
                        settingsSummary = settingsSummary,
                        compact = false,
                        onReconnect = { service.reconnect() },
                        onCancelConnect = { service.cancelConnect() },
                        onOpenSettings = handleOpenSettings,
                    )

                    if (state != CarConnectionService.State.STREAMING &&
                        state != CarConnectionService.State.CONNECTED
                    ) {
                        Spacer(Modifier.height(16.dp))
                        HowToConnect(devMode = devMode)

                        Spacer(Modifier.height(16.dp))
                        ManualConnectBox(onConnect = { host, port -> service.connectManual(host, port) })
                    }
                }
            }

            if (onOpenSettings == null) {
                LaunchSettingsDrawer(
                    visible = showLocalSettingsDrawer,
                    isWide = isWide,
                    topInsetForInfoBar = infoContent != null || !infoChips.isEmpty,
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
                    onDismiss = { showLocalSettingsDrawer = false },
                )
            }
        }
    }
}

@Composable
internal fun BrandingSection(compact: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 48.dp else 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.carColors.outlineBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.PhoneAndroid,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(if (compact) 28.dp else 32.dp),
            )
        }
        Column {
            ScreenTitle(
                stringResource(R.string.branding_title),
                style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(R.string.branding_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Focused connection status card.
 * Shows connection indicator, status text, optional wireless-mode badge,
 * reconnect action when idle, and a single entry point to the settings drawer.
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
private fun ConnectionStatusCard(
    state: CarConnectionService.State,
    phoneName: String,
    statusMessage: String,
    connectionFeedback: ConnectionFeedbackState = ConnectionFeedbackState.Idle,
    /** 用户主动断开且标志仍在当前行程生效 —— IDLE 文案与按钮要据此改写。 */
    disconnectedByUser: Boolean,
    devMode: Boolean,
    settingsSummary: String,
    compact: Boolean,
    onReconnect: () -> Unit,
    onCancelConnect: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val showFailure = connectionFeedback is ConnectionFeedbackState.RecoverableFailure &&
        !(state == CarConnectionService.State.IDLE && disconnectedByUser)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(if (compact) 10.dp else 20.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showFailure) {
                    Box(
                        modifier = Modifier
                            .size(if (compact) 32.dp else 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.16f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = 0.4f),
                                RoundedCornerShape(10.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                        )
                    }
                } else {
                    // Connection indicator dot
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(
                                when (state) {
                                    CarConnectionService.State.STREAMING -> MaterialTheme.carColors.success
                                    CarConnectionService.State.CONNECTED -> MaterialTheme.carColors.warning
                                    CarConnectionService.State.CONNECTING -> MaterialTheme.carColors.warning
                                    else -> MaterialTheme.colorScheme.primary
                                },
                                RoundedCornerShape(6.dp),
                            ),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        when (state) {
                            // IDLE 有两种含义 —— 从未连接 / 当前行程内用户主动断开。
                            // 后者会暂停自动重连，必须明确告诉用户可点「立即重新连接」。
                            CarConnectionService.State.IDLE ->
                                stringResource(
                                    if (disconnectedByUser) {
                                        R.string.status_disconnected_by_user
                                    } else {
                                        R.string.status_ready_to_connect
                                    },
                                )
                            CarConnectionService.State.CONNECTING -> stringResource(R.string.status_connecting)
                            CarConnectionService.State.CONNECTED -> stringResource(R.string.status_connected)
                            CarConnectionService.State.STREAMING -> stringResource(R.string.status_streaming)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // issue #201：主动断开的 IDLE 态下，statusMessage 还是上一个会话的值
                    // （「正在连接…」「等待视频流…」），与上方文案冲突，直接不显示。
                    // 握手后 phoneName 与 statusMessage 同时展示，避免阶段状态被设备名遮住。
                    if (!(state == CarConnectionService.State.IDLE && disconnectedByUser)) {
                        if (phoneName.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                phoneName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (statusMessage.isNotEmpty()) {
                            Spacer(Modifier.height(if (phoneName.isNotEmpty()) 2.dp else 4.dp))
                            Text(
                                statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (devMode) {
                    Spacer(Modifier.width(8.dp))
                    WirelessModeBadge()
                }
                // issue #183：IDLE 下不再转圈 —— 该状态现在有显式的「重新连接」按钮，
                // 「就绪」却一直转圈会让人误以为仍在连接中。
                if (state == CarConnectionService.State.CONNECTING) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            // issue #183：断开后（IDLE）给一个显式重连入口。此前 userDisconnected 抑制了
            // 自动重连，UI 只剩需要手输 IP 的 ManualConnectBox，用户被迫「杀后台再打开」。
            // 横屏右列与竖屏单列共用本卡片，两套布局一次覆盖。
            if (state == CarConnectionService.State.IDLE) {
                Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
                Button(
                    onClick = onReconnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        stringResource(
                            // issue #201：主动断开时按钮文案与上方状态文案对齐，明确这是唯一入口。
                            if (disconnectedByUser) {
                                R.string.reconnect_button_after_disconnect
                            } else {
                                R.string.reconnect_button
                            },
                        ),
                    )
                }
            }

            if (state == CarConnectionService.State.CONNECTING) {
                Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
                OutlinedButton(
                    onClick = onCancelConnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(stringResource(R.string.cancel_connect_button))
                }
            }

            // Secondary entry to open the on-demand settings drawer when not streaming
            if (state != CarConnectionService.State.STREAMING &&
                state != CarConnectionService.State.CONNECTED
            ) {
                Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.carColors.divider),
                )
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                AccessibleSurfaceButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (compact) 48.dp else 56.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.carColors.cardElevated,
                    border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.launch_settings_button_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                settingsSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WirelessModeBadge() {
    val warningColor = MaterialTheme.carColors.warning
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(warningColor.copy(alpha = 0.16f))
            .border(1.dp, warningColor.copy(alpha = 0.6f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = stringResource(R.string.wireless_mode_badge),
            color = warningColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * On-demand settings container for the six launch/codec settings:
 * - Wide landscape displays: modal right-side drawer overlay.
 * - Narrow displays: Material3 [ModalBottomSheet].
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun LaunchSettingsDrawer(
    visible: Boolean,
    isWide: Boolean,
    topInsetForInfoBar: Boolean,
    themeMode: CarThemeMode,
    onThemeModeChange: (CarThemeMode) -> Unit,
    devMode: Boolean,
    onDevModeChange: (Boolean) -> Unit,
    audioEnabled: Boolean,
    phoneAudioSupported: Boolean,
    onAudioEnabledChange: (Boolean) -> Unit,
    startupDpi: Int,
    onStartupDpiChange: (Int) -> Unit,
    dpiNote: String,
    startupFps: Int,
    onStartupFpsChange: (Int) -> Unit,
    measuredFps: Double,
    startupBitrate: Int,
    onStartupBitrateChange: (Int) -> Unit,
    vdAreaTier: Int,
    onVdAreaTierChange: (Int) -> Unit,
    onDismiss: () -> Unit,
    dockPosition: CarDockPosition = CarDockPosition.LEFT,
    onDockPositionChange: (CarDockPosition) -> Unit = {},
    isConnected: Boolean = false,
    pendingReconnectChangeCount: Int = 0,
    onApplyAndReconnect: () -> Unit = {},
) {
    if (!visible) return

    if (isWide) {
        // 宽屏使用平台级 Dialog 窗口隔离 TalkBack 与方向键焦点，防止焦点穿透到底层启动页（WCAG 2.2 SC 2.4.3）。
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                dismissOnBackPress = true,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                val closeSettingsLabel = stringResource(R.string.launch_settings_close)
                AccessibleModalScrim(
                    contentDescription = closeSettingsLabel,
                    onClick = onDismiss,
                )
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.75f)
                        .widthIn(min = 320.dp, max = 440.dp),
                    shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                ) {
                    LaunchSettingsDrawerBody(
                        topPaddingExtra = if (topInsetForInfoBar) 24.dp else 0.dp,
                        fillMaxHeight = true,
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                        dockPosition = dockPosition,
                        onDockPositionChange = onDockPositionChange,
                        devMode = devMode,
                        onDevModeChange = onDevModeChange,
                        audioEnabled = audioEnabled,
                        phoneAudioSupported = phoneAudioSupported,
                        onAudioEnabledChange = onAudioEnabledChange,
                        startupDpi = startupDpi,
                        onStartupDpiChange = onStartupDpiChange,
                        dpiNote = dpiNote,
                        startupFps = startupFps,
                        onStartupFpsChange = onStartupFpsChange,
                        measuredFps = measuredFps,
                        startupBitrate = startupBitrate,
                        onStartupBitrateChange = onStartupBitrateChange,
                        vdAreaTier = vdAreaTier,
                        onVdAreaTierChange = onVdAreaTierChange,
                        isConnected = isConnected,
                        pendingReconnectChangeCount = pendingReconnectChangeCount,
                        onApplyAndReconnect = onApplyAndReconnect,
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            LaunchSettingsDrawerBody(
                topPaddingExtra = 0.dp,
                fillMaxHeight = false,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                dockPosition = dockPosition,
                onDockPositionChange = onDockPositionChange,
                devMode = devMode,
                onDevModeChange = onDevModeChange,
                audioEnabled = audioEnabled,
                phoneAudioSupported = phoneAudioSupported,
                onAudioEnabledChange = onAudioEnabledChange,
                startupDpi = startupDpi,
                onStartupDpiChange = onStartupDpiChange,
                dpiNote = dpiNote,
                startupFps = startupFps,
                onStartupFpsChange = onStartupFpsChange,
                measuredFps = measuredFps,
                startupBitrate = startupBitrate,
                onStartupBitrateChange = onStartupBitrateChange,
                vdAreaTier = vdAreaTier,
                onVdAreaTierChange = onVdAreaTierChange,
                isConnected = isConnected,
                pendingReconnectChangeCount = pendingReconnectChangeCount,
                onApplyAndReconnect = onApplyAndReconnect,
                onDismiss = onDismiss,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun LaunchSettingsDrawerBody(
    topPaddingExtra: Dp,
    fillMaxHeight: Boolean,
    themeMode: CarThemeMode,
    onThemeModeChange: (CarThemeMode) -> Unit,
    dockPosition: CarDockPosition,
    onDockPositionChange: (CarDockPosition) -> Unit,
    devMode: Boolean,
    onDevModeChange: (Boolean) -> Unit,
    audioEnabled: Boolean,
    phoneAudioSupported: Boolean,
    onAudioEnabledChange: (Boolean) -> Unit,
    startupDpi: Int,
    onStartupDpiChange: (Int) -> Unit,
    dpiNote: String,
    startupFps: Int,
    onStartupFpsChange: (Int) -> Unit,
    measuredFps: Double,
    startupBitrate: Int,
    onStartupBitrateChange: (Int) -> Unit,
    vdAreaTier: Int,
    onVdAreaTierChange: (Int) -> Unit,
    isConnected: Boolean,
    pendingReconnectChangeCount: Int,
    onApplyAndReconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (fillMaxHeight) Modifier.fillMaxHeight() else Modifier)
            .imePadding()
            .padding(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp + topPaddingExtra,
                bottom = 20.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ScreenTitle(
                text = stringResource(R.string.launch_settings_drawer_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.launch_settings_close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.carColors.divider),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = fillMaxHeight)
                .verticalScroll(rememberScrollState())
                .padding(top = 16.dp),
        ) {
            if (isConnected) {
                SectionHeading(
                    text = stringResource(R.string.settings_scope_immediate),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
            }

            ThemeModeSection(
                selectedMode = themeMode,
                onModeChange = onThemeModeChange,
            )

            Spacer(Modifier.height(16.dp))

            DockPositionSection(
                selectedPosition = dockPosition,
                onPositionChange = onDockPositionChange,
            )

            Spacer(Modifier.height(16.dp))

            if (isConnected) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.carColors.divider),
                )
                Spacer(Modifier.height(14.dp))
                SectionHeading(
                    text = stringResource(R.string.settings_scope_reconnect),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
            }

            // 1. Wireless connection mode + inline setup card when enabled
            LabeledSwitchRow(
                checked = devMode,
                onCheckedChange = onDevModeChange,
                title = stringResource(R.string.dev_mode_title),
                description = if (devMode) {
                    stringResource(R.string.dev_mode_desc_on)
                } else {
                    stringResource(R.string.dev_mode_desc_off)
                },
                titleStyle = MaterialTheme.typography.titleSmall,
                titleColor = MaterialTheme.colorScheme.onSurface,
                descriptionColor = if (devMode) {
                    MaterialTheme.carColors.warning
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                switchColors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.carColors.warning,
                ),
            )

            if (devMode) {
                Spacer(Modifier.height(12.dp))
                WifiAdbSetupCard()
            }

            Spacer(Modifier.height(16.dp))

            // 2. 音频镜像开关（issue #72, Refs #13）。置灰与原因文案由纯函数
            // [audioSwitchState] 决定：手机端握手响应没回传音频位时置灰，
            // 文案说明原因；否则显示「镜像期间手机自身静音」的预期行为说明。
            val audioSwitch = audioSwitchState(
                phoneSupported = phoneAudioSupported,
                audioEnabled = audioEnabled,
            )
            LabeledSwitchRow(
                checked = audioSwitch.checked,
                onCheckedChange = onAudioEnabledChange,
                enabled = audioSwitch.clickable,
                title = stringResource(R.string.audio_mirror_title),
                description = when (audioSwitch.blockReason) {
                    AudioSwitchBlockReason.PHONE_UNSUPPORTED ->
                        stringResource(R.string.audio_mirror_unsupported)
                    AudioSwitchBlockReason.NONE ->
                        if (audioSwitch.checked) {
                            stringResource(R.string.audio_mirror_desc_on)
                        } else {
                            stringResource(R.string.audio_mirror_desc_off)
                        }
                },
                titleStyle = MaterialTheme.typography.titleSmall,
                titleColor = MaterialTheme.colorScheme.onSurface,
                descriptionColor = when {
                    audioSwitch.blockReason == AudioSwitchBlockReason.PHONE_UNSUPPORTED ->
                        MaterialTheme.colorScheme.onSurfaceVariant
                    audioSwitch.checked -> MaterialTheme.carColors.success
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                switchColors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.carColors.success,
                ),
            )

            Spacer(Modifier.height(16.dp))
            // 3. DPI Settings & Presets
            SettingSection(
                title = stringResource(R.string.startup_dpi_title),
                subtitle = stringResource(R.string.startup_dpi_desc),
                hint = stringResource(R.string.startup_dpi_hint),
                currentValueText = if (startupDpi > 0) startupDpi.toString() else stringResource(R.string.preset_auto),
                manualSeed = SettingsFormat.manualSeed(startupDpi, SettingsFormat.DPI_PRESETS),
                presets = listOf(
                    stringResource(R.string.preset_auto) to SettingsFormat.DPI_AUTO,
                    "140" to 140,
                    stringResource(R.string.preset_dpi_160) to 160,
                    "180" to 180,
                    "200" to 200,
                ),
                selectedPresetValue = startupDpi,
                onValueChange = onStartupDpiChange,
                coerceManualValue = { text ->
                    SettingsFormat.coerceDpi(text.toIntOrNull() ?: SettingsFormat.DPI_AUTO)
                },
                note = dpiNote,
            )

            Spacer(Modifier.height(16.dp))
            // 4. Bitrate Settings & Presets
            SettingSection(
                title = stringResource(R.string.video_bitrate_title),
                subtitle = stringResource(R.string.video_bitrate_desc),
                hint = stringResource(R.string.video_bitrate_hint),
                currentValueText = SettingsFormat.formatBitrateMbps(startupBitrate),
                manualSeed = SettingsFormat.manualSeed(
                    startupBitrate,
                    SettingsFormat.BITRATE_PRESETS,
                    divisor = 1_000_000,
                ),
                presets = listOf(
                    stringResource(R.string.preset_bitrate_2m) to 2_000_000,
                    stringResource(R.string.preset_bitrate_2_5m) to 2_500_000,
                    stringResource(R.string.preset_bitrate_3m) to 3_000_000,
                    stringResource(R.string.preset_bitrate_4m) to 4_000_000,
                    stringResource(R.string.preset_bitrate_6m) to 6_000_000,
                ),
                selectedPresetValue = startupBitrate,
                onValueChange = onStartupBitrateChange,
                coerceManualValue = { text ->
                    SettingsFormat.coerceBitrate((text.toIntOrNull() ?: 4) * 1_000_000)
                },
                manualSuffix = "Mbps",
            )

            Spacer(Modifier.height(16.dp))
            // FPS Settings & Presets
            //
            // issue #203：不禁用任何档位（30/60 是否可达要由实车回签判定，提前禁用会让
            // 手机端真正生效的刷新率永远失去验证机会）。这里只把解码器**实测**帧率
            // 显示出来，让用户自己看到「设了 30 实际拿到多少」。
            SettingSection(
                title = stringResource(R.string.video_fps_title),
                subtitle = stringResource(R.string.video_fps_desc),
                hint = if (measuredFps > 0.0) {
                    stringResource(
                        R.string.video_fps_hint_measured,
                        String.format(java.util.Locale.US, "%.1f", measuredFps),
                        startupFps,
                    )
                } else {
                    stringResource(R.string.video_fps_hint)
                },
                currentValueText = stringResource(R.string.fps_value, startupFps),
                manualSeed = SettingsFormat.manualSeed(startupFps, SettingsFormat.FPS_PRESETS),
                presets = listOf(
                    stringResource(R.string.preset_fps_20) to 20,
                    stringResource(R.string.preset_fps_24) to 24,
                    stringResource(R.string.preset_fps_30) to 30,
                    stringResource(R.string.preset_fps_60) to 60,
                ),
                selectedPresetValue = startupFps,
                onValueChange = onStartupFpsChange,
                coerceManualValue = { text ->
                    SettingsFormat.coerceFps(text.toIntOrNull() ?: 24)
                },
                manualSuffix = "FPS",
            )

            Spacer(Modifier.height(16.dp))
            // VD 合成面积档位（issue #153 分节 PB）。开 = 键盘兼容档 2560（issue #71 原行为），
            // 关 = 默认档。只在下次握手生效，不 resize 当前 VD。
            val compatTier = vdAreaTier == VdAreaTier.COMPAT_2560
            LabeledSwitchRow(
                checked = compatTier,
                onCheckedChange = { enabled ->
                    onVdAreaTierChange(
                        if (enabled) VdAreaTier.COMPAT_2560 else VdAreaTier.AUTO,
                    )
                },
                title = stringResource(R.string.vd_area_tier_title),
                description = if (compatTier) {
                    stringResource(R.string.vd_area_tier_desc_on)
                } else {
                    stringResource(R.string.vd_area_tier_desc_off)
                },
                titleStyle = MaterialTheme.typography.titleSmall,
                titleColor = MaterialTheme.colorScheme.onSurface,
                descriptionColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (isConnected && pendingReconnectChangeCount > 0) {
            ReconnectApplyFooter(
                pendingCount = pendingReconnectChangeCount,
                onApplyAndReconnect = onApplyAndReconnect,
            )
        }
    }
}

/**
 * 已连接会话下修改了“需重连生效”的设置时固定在抽屉底部的提示与「应用并重连」操作栏。
 */
@Suppress("FunctionNaming")
@Composable
private fun ReconnectApplyFooter(
    pendingCount: Int,
    onApplyAndReconnect: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.carColors.divider),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.carColors.warning,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.settings_reconnect_pending_notice, pendingCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.carColors.warning,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onApplyAndReconnect,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_apply_and_reconnect),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun HowToConnect(
    devMode: Boolean = false,
    compact: Boolean = false,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(if (compact) 14.dp else 20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeading(
                    stringResource(
                        if (devMode) R.string.how_to_connect_wireless_title else R.string.how_to_connect_title,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (devMode) {
                    Spacer(Modifier.width(8.dp))
                    WirelessModeBadge()
                }
            }
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            if (devMode) {
                ConnectStep("1", stringResource(R.string.how_to_wireless_step_1), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("2", stringResource(R.string.how_to_wireless_step_2), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("3", stringResource(R.string.how_to_step_3), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("4", stringResource(R.string.how_to_wireless_step_4), compact)
            } else {
                ConnectStep("1", stringResource(R.string.how_to_step_1), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("2", stringResource(R.string.how_to_step_2), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("3", stringResource(R.string.how_to_step_3), compact)
                Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                ConnectStep("4", stringResource(R.string.how_to_step_4), compact)
            }
        }
    }
}

@Composable
private fun ConnectStep(number: String, text: String, compact: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val badgeMinSize = if (compact) 24.dp else 28.dp
        Box(
            modifier = Modifier
                .adaptiveMinSize(minWidth = badgeMinSize, minHeight = badgeMinSize)
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 4.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
