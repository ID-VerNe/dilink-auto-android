package com.dilinkauto.client.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dilinkauto.client.R
import com.dilinkauto.client.service.ConnectionService
import com.dilinkauto.client.service.InstallStatus
import com.dilinkauto.client.service.PhoneScreenRevealPolicy
import com.dilinkauto.client.service.PhoneScreenRevealState
import com.dilinkauto.protocol.Ipv4Validator
import com.dilinkauto.protocol.Ports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Main phone screen: status, start/stop, car-install card, share-logs.
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
fun MainScreen(
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onInstallOnCar: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    onShareLogs: () -> Unit,
    onHidePhoneScreen: () -> Unit = {},
    onKeepPhoneScreenVisible: () -> Unit = {},
    onDismissInstallStatus: () -> Unit = { ConnectionService.clearInstallStatus() },
    onOpenSamsungGuide: () -> Unit = onOpenSettings,
    onShareCarApk: () -> Unit = {},
    isSharingLogs: Boolean = false,
    isSharingCarApk: Boolean = false,
    samsungWarningDismissed: Boolean = false,
    onDismissSamsungWarning: () -> Unit = {},
) {
    val context = LocalContext.current
    val pkg = context.packageName
    val lifecycleOwner = LocalLifecycleOwner.current
    var readinessTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                readinessTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val readiness = remember(readinessTick) { ReadinessSummary.check(context, pkg) }

    val serviceState by ConnectionService.serviceState.collectAsState()
    val installStatus by ConnectionService.installStatusFlow.collectAsState()
    val installStatusKind by ConnectionService.installStatusKindFlow.collectAsState()
    val phoneScreenHidden by ConnectionService.phoneScreenHidden.collectAsState()
    val phoneScreenRevealState by ConnectionService.phoneScreenRevealState.collectAsState()
    val isRunning = serviceState != com.dilinkauto.client.service.SessionState.IDLE
    val isSamsung = remember { isSamsungDevice() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Fixed header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                ScreenTitle(stringResource(R.string.main_title), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.main_subtitle), style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
            }
            val settingsContentDesc = if (readiness.hasMissingPermissions) {
                stringResource(R.string.action_settings_attention)
            } else {
                stringResource(R.string.action_settings)
            }
            IconButton(onClick = onOpenSettings) {
                Box {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = settingsContentDesc,
                        tint = Color.Gray,
                    )
                    if (readiness.hasMissingPermissions) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(10.dp)
                                .background(ReadinessColors.AmberAccent, CircleShape)
                                .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
                        )
                    }
                }
            }
        }

        // Scrollable content
        AdaptiveScrollColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))

            // Samsung device warning
            if (isSamsung && !samsungWarningDismissed) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF332211)),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFFFA726), modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.samsung_warning_title), fontWeight = FontWeight.Medium, color = Color.White)
                                Text(stringResource(R.string.samsung_warning_desc), style = MaterialTheme.typography.bodySmall, color = Color(0xFFB0BEC5))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onOpenSamsungGuide) {
                                Text(stringResource(R.string.samsung_settings_guide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = onDismissSamsungWarning) {
                                Text(
                                    stringResource(R.string.updates_dismiss_btn),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }

            if (readiness.hasMissingPermissions) {
                PermissionsNeededCard(
                    readiness = readiness,
                    onFixInSettings = onOpenSettings,
                )
                Spacer(Modifier.height(24.dp))
            }

            // Service status
            StatusCard(serviceState)

            // 手机端自更新（issue #391）：仅在发现新版本/下载/待安装/安装中时显示。
            MainUpdateBanner()

            // issue #338：投屏中且用户临时显示了手机屏幕时，给出倒计时、保持显示与重新隐藏入口。
            if (serviceState == com.dilinkauto.client.service.SessionState.STREAMING && !phoneScreenHidden) {
                Spacer(Modifier.height(24.dp))
                PhoneScreenVisibleCard(
                    revealState = phoneScreenRevealState,
                    onHidePhoneScreen = onHidePhoneScreen,
                    onKeepPhoneScreenVisible = onKeepPhoneScreenVisible,
                )
            }

            // Card-to-card gap is 24dp: larger than the 16–20dp inside each card,
            // so adjacent cards read as separate groups (audit UX-14).
            Spacer(Modifier.height(24.dp))

            // Start/Stop
            AdaptiveActionButton(
                onClick = { if (isRunning) onStopService() else onStartService() },
                modifier = Modifier.fillMaxWidth(),
                minHeight = 56.dp,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary,
                    // The default content colour is onPrimary — black here, which on
                    // #D32F2F measures 4.22:1. White measures 4.98:1 (audit UX-05).
                    contentColor = if (isRunning) Color.White else MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isRunning) stringResource(R.string.stop_service) else stringResource(R.string.start_service), style = MaterialTheme.typography.titleMedium)
            }

            Spacer(Modifier.height(24.dp))

            // Install on Car (unified: button + status)
            CarInstallCard(
                installStatus = installStatus,
                installStatusKind = installStatusKind,
                onInstallOnCar = onInstallOnCar,
                onDismissInstallStatus = onDismissInstallStatus,
                onShareCarApk = onShareCarApk,
                isSharingCarApk = isSharingCarApk,
            )

            Spacer(Modifier.height(24.dp))

            // Share Logs
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.share_logs_title), fontWeight = FontWeight.Medium, color = Color.White)
                        Text(stringResource(R.string.share_logs_desc), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                    Button(
                        onClick = onShareLogs,
                        enabled = !isSharingLogs,
                        modifier = if (isSharingLogs) {
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        } else {
                            Modifier
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2196F3),
                            // ButtonDefaults keeps onPrimary (black here) as the default
                            // content colour, which measures 6.72:1 on this blue and is
                            // left as-is — stated explicitly so it is not mistaken for
                            // an oversight next time this colour is touched.
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = SHARE_DISABLED_CONTAINER,
                            disabledContentColor = SHARE_DISABLED_CONTENT,
                        ),
                    ) {
                        if (isSharingLogs) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = SHARE_DISABLED_CONTENT,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.share_preparing),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        } else {
                            Text(stringResource(R.string.share_logs_button), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun missingPermissionsDescription(readiness: ReadinessSummary): String {
    val missingNames = readiness.missingPermissions.map { permission ->
        when (permission) {
            RequiredPermission.BATTERY -> stringResource(R.string.perm_battery)
            RequiredPermission.NOTIFICATIONS -> stringResource(R.string.perm_notifications)
        }
    }
    return when (missingNames.size) {
        1 -> stringResource(R.string.readiness_missing_one, missingNames.first())
        2 -> {
            val joined = stringResource(R.string.readiness_list_and, missingNames[0], missingNames[1])
            stringResource(R.string.readiness_missing_multiple, missingNames.size, joined)
        }
        else -> stringResource(
            R.string.readiness_missing_multiple,
            missingNames.size,
            missingNames.joinToString(", "),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PermissionsNeededCard(
    readiness: ReadinessSummary,
    onFixInSettings: () -> Unit,
) {
    val description = missingPermissionsDescription(readiness)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ReadinessColors.AmberBorder),
        colors = CardDefaults.cardColors(containerColor = ReadinessColors.CardBackground),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    tint = ReadinessColors.AmberAccent,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                ) {
                    Text(
                        stringResource(R.string.readiness_permissions_needed_title),
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReadinessColors.MutedSubtitle,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onFixInSettings) {
                    Text(
                        stringResource(R.string.readiness_fix_in_settings),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

private const val COUNTDOWN_TICK_MS = 200L
private const val MS_PER_SECOND = 1_000L

@Composable
private fun rememberRemainingAutoHideMs(
    deadlineMs: Long?,
    countdownActive: Boolean,
    nowElapsedMs: () -> Long,
): Long {
    var remainingMs by remember(deadlineMs, countdownActive) {
        mutableLongStateOf(
            if (countdownActive && deadlineMs != null) {
                (deadlineMs - nowElapsedMs()).coerceAtLeast(0L)
            } else {
                0L
            },
        )
    }
    LaunchedEffect(deadlineMs, countdownActive) {
        if (!countdownActive || deadlineMs == null) return@LaunchedEffect
        while (true) {
            val left = (deadlineMs - nowElapsedMs()).coerceAtLeast(0L)
            remainingMs = left
            if (left <= 0L) break
            delay(COUNTDOWN_TICK_MS)
        }
    }
    return remainingMs
}

/**
 * issue #338：STREAMING 且遮罩已撤下时显示的状态卡：展示自动隐藏倒计时/状态、
 * 「保持显示」次按钮与「隐藏手机屏幕」主按钮（WCAG 2.2 SC 2.2.1 / SC 4.1.3）。
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
internal fun PhoneScreenVisibleCard(
    revealState: PhoneScreenRevealState = PhoneScreenRevealState(),
    onHidePhoneScreen: () -> Unit,
    onKeepPhoneScreenVisible: () -> Unit = {},
    nowElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    val deadlineMs = revealState.autoHideDeadlineElapsedMs
    val countdownActive = revealState.isCountdownActive
    val remainingMs = rememberRemainingAutoHideMs(deadlineMs, countdownActive, nowElapsedMs)

    val statusModeText = when {
        revealState.heldVisible -> stringResource(R.string.phone_screen_auto_hide_paused)
        !revealState.autoHideEnabled -> stringResource(R.string.phone_screen_auto_hide_disabled)
        else -> null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ReadinessColors.AmberBorder),
        colors = CardDefaults.cardColors(containerColor = ReadinessColors.CardBackground),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            // 仅将静态标题、说明与模式切换状态纳入礼貌实时区域，不把每秒跳动的倒计时卷入播报（WCAG 4.1.3）。
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = ReadinessColors.AmberAccent,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.phone_screen_visible_title),
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.phone_screen_visible_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = ReadinessColors.MutedSubtitle,
                )
                if (statusModeText != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        statusModeText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = ReadinessColors.AmberAccent,
                    )
                }
            }

            if (countdownActive) {
                PhoneScreenAutoHideCountdown(remainingMs = remainingMs)
            }

            Spacer(Modifier.height(16.dp))
            AdaptiveActionButton(
                onClick = onHidePhoneScreen,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 56.dp,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    stringResource(R.string.phone_screen_hide),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (countdownActive) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onKeepPhoneScreenVisible,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ReadinessColors.AmberControlBorder),
                ) {
                    Text(
                        stringResource(R.string.phone_screen_keep_visible),
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(
                    if (countdownActive) {
                        R.string.phone_screen_visible_hint
                    } else {
                        R.string.phone_screen_visible_hint_manual
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PhoneScreenAutoHideCountdown(remainingMs: Long) {
    val remainingSec = ((remainingMs + MS_PER_SECOND - 1L) / MS_PER_SECOND).toInt().coerceAtLeast(0)
    val progress = (
        remainingMs.toFloat() / PhoneScreenRevealPolicy.DEFAULT_REVEAL_AUTO_HIDE_MS.toFloat()
        ).coerceIn(0f, 1f)
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.phone_screen_auto_hide_countdown, remainingSec),
        style = MaterialTheme.typography.labelLarge,
        color = ReadinessColors.AmberAccent,
    )
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(
        progress = progress,
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp)),
        color = ReadinessColors.AmberProgressFill,
        trackColor = ReadinessColors.AmberControlBorder,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.phone_screen_auto_hide_reset_hint),
        style = MaterialTheme.typography.bodySmall,
        color = ReadinessColors.MutedSubtitle,
    )
}

@Composable
fun StatusCard(state: com.dilinkauto.client.service.SessionState) {
    // 订阅服务侧随网络变化刷新的 IP 快照，并在状态切换或界面回到前台时于 IO 线程重读本机网卡，
    // 避免用户打开 App 后再开启/关闭个人热点时一直展示陈旧或空白 IP（audit A-L22）。
    val serviceIps by ConnectionService.localIpAddresses.collectAsState()
    var localIps by remember { mutableStateOf<List<String>>(emptyList()) }
    var resumeTick by remember { mutableStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state, resumeTick, serviceIps) {
        localIps = withContext(Dispatchers.IO) { getLocalIpAddresses() }
    }

    val ipAddresses = if (localIps.isNotEmpty()) {
        localIps
    } else {
        serviceIps.map { "$it:${Ports.DEFAULT_PORT}" }
    }

    val (color, title, subtitle) = when (state) {
        com.dilinkauto.client.service.SessionState.IDLE -> Triple(
            Color(0xFF757575),
            stringResource(R.string.status_stopped),
            stringResource(R.string.status_stopped_desc),
        )
        com.dilinkauto.client.service.SessionState.WAITING -> Triple(
            Color(0xFFFFA726),
            stringResource(R.string.status_waiting),
            if (ipAddresses.isNotEmpty()) {
                stringResource(R.string.status_listening, ipAddresses.joinToString(", "))
            } else {
                stringResource(R.string.status_waiting_desc)
            },
        )
        com.dilinkauto.client.service.SessionState.CONNECTED -> Triple(
            Color(0xFF2196F3),
            stringResource(R.string.status_connected),
            stringResource(R.string.status_connected_desc),
        )
        com.dilinkauto.client.service.SessionState.STREAMING -> Triple(
            Color(0xFF4CAF50),
            stringResource(R.string.status_streaming),
            stringResource(R.string.status_streaming_desc),
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(color, RoundedCornerShape(6.dp)),
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                Text(title, fontWeight = FontWeight.Medium, color = Color.White)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
fun CarInstallCard(
    installStatus: String,
    installStatusKind: InstallStatus?,
    onInstallOnCar: (String?) -> Unit,
    onDismissInstallStatus: () -> Unit = { ConnectionService.clearInstallStatus() },
    onShareCarApk: () -> Unit = {},
    isSharingCarApk: Boolean = false,
) {
    val context = LocalContext.current
    // C-6：优先消费协调器产出的结构化枚举；无枚举信号时回落旧串 parse 兜底。
    val status = installStatusKind ?: InstallStatus.parse(installStatus)
    val isDone = status == InstallStatus.DONE
    val isError = status == InstallStatus.ERROR
    val isAuthNeeded = status == InstallStatus.AUTH_NEEDED
    val isInstalling = status.isInProgress

    var manualIp by rememberSaveable { mutableStateOf("") }
    var showManualIp by rememberSaveable { mutableStateOf(false) }
    var ipValidationError by remember { mutableStateOf<String?>(null) }

    // 失败时自动展开手动 IP 输入框，空闲态默认折叠。
    LaunchedEffect(status) {
        if (status == InstallStatus.ERROR) {
            showManualIp = true
        }
    }

    fun submitInstall() {
        val trimmed = if (showManualIp) manualIp.trim().takeIf { it.isNotEmpty() } else null
        if (trimmed != null && !Ipv4Validator.isStrict(trimmed)) {
            ipValidationError = context.getString(R.string.car_install_status_invalid_ip, trimmed)
            return
        }
        ipValidationError = null
        onInstallOnCar(trimmed)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = when {
                        isDone -> InstallStatusVisuals.DoneColor
                        isError -> InstallStatusVisuals.ErrorColor
                        isAuthNeeded -> InstallStatusVisuals.AttentionColor
                        else -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                // 错误与授权阻塞态使用 Assertive 及时打断播报，其余常规进度使用 Polite；按钮留在实时区域外。
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {
                            liveRegion = if (isError || isAuthNeeded) {
                                LiveRegionMode.Assertive
                            } else {
                                LiveRegionMode.Polite
                            }
                        },
                ) {
                    Text(stringResource(R.string.car_app_title), fontWeight = FontWeight.Medium, color = Color.White)
                    Text(
                        if (installStatus.isEmpty()) stringResource(R.string.car_app_desc) else installStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = InstallStatusVisuals.statusColor(status) ?: Color.Gray,
                    )
                }
                if (isInstalling) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = InstallStatusVisuals.AttentionColor,
                    )
                } else if (isDone) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = InstallStatusVisuals.DoneColor, modifier = Modifier.size(24.dp))
                } else {
                    Button(
                        onClick = ::submitInstall,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        // One word for one action: the retry label is the same here
                        // and in the onboarding car-setup step, and the install label
                        // matches the onboarding button (audit UX-15).
                        Text(
                            if (isError || isAuthNeeded) {
                                stringResource(R.string.car_app_retry)
                            } else {
                                stringResource(R.string.install_on_car)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (!isInstalling) {
                if (showManualIp) {
                    Spacer(Modifier.height(12.dp))
                    ManualCarIpField(
                        value = manualIp,
                        onValueChange = {
                            manualIp = it
                            ipValidationError = null
                        },
                        errorText = ipValidationError,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DisclosureTextButton(
                        expanded = showManualIp,
                        onClick = {
                            showManualIp = !showManualIp
                            if (!showManualIp) ipValidationError = null
                        },
                        label = stringResource(R.string.manual_ip),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 4.dp,
                            vertical = 2.dp,
                        ),
                    )
                    if (isError || isAuthNeeded) {
                        TextButton(
                            onClick = {
                                ipValidationError = null
                                onDismissInstallStatus()
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                stringResource(R.string.updates_dismiss_btn),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray,
                            )
                        }
                    }
                }
                // issue #525：ADB 安装不可用时，经系统分享菜单（LocalSend 等）把车机包发到车机。
                ShareCarApkButton(
                    isSharing = isSharingCarApk,
                    onClick = onShareCarApk,
                )
            }
        }
    }
}

@Suppress("MagicNumber")
private val SHARE_DISABLED_CONTAINER = Color(0xFF1D3B56)

@Suppress("MagicNumber")
private val SHARE_DISABLED_CONTENT = Color(0xFFB0BEC5)
