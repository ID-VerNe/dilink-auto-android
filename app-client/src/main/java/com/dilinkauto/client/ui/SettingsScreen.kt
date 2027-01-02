package com.dilinkauto.client.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dilinkauto.client.R
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.client.service.ClientTlsStore
import com.dilinkauto.client.service.ConnectionService
import com.dilinkauto.client.service.IdleExitPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页权限状态的不可变快照，仅在值变化时触发重组。 */
private data class SettingsPermissionSnapshot(
    val hasBattery: Boolean = false,
    val hasNotifications: Boolean = false,
)

private fun querySettingsPermissions(
    context: android.content.Context,
    pkg: String,
): SettingsPermissionSnapshot = SettingsPermissionSnapshot(
    hasBattery = PermissionChecker.hasBatteryExemption(context, pkg),
    hasNotifications = PermissionChecker.hasNotificationPermission(context),
)

/**
 * Settings screen: permissions, debug, about.
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenBatteryExemption: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAllowlist: () -> Unit,
    onOpenNotifications: () -> Unit = {},
    focusTarget: SettingsFocusTarget? = null,
    showNotificationsRow: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
) {
    val context = LocalContext.current
    val pkg = context.packageName
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var permissions by remember { mutableStateOf(SettingsPermissionSnapshot()) }

    // 返回设置页时触发一次后台刷新，不再常驻轮询。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTrigger++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 首次进入组合与每次 ON_RESUME 在 IO 线程刷新 Shizuku 安装状态与系统权限。
    LaunchedEffect(context, pkg, refreshTrigger) {
        permissions = withContext(Dispatchers.IO) {
            ShizukuManager.refreshInstallStatus(context)
            ClientTlsStore.refresh(context)
            querySettingsPermissions(context, pkg)
        }
    }
    val pairedDevices by ClientTlsStore.pairedDevices.collectAsState()

    val hasBattery = permissions.hasBattery
    val hasNotifications = permissions.hasNotifications
    val isSamsung = remember { isSamsungDevice() }
    var samsungGuideExpanded by rememberSaveable(focusTarget) {
        mutableStateOf(focusTarget == SettingsFocusTarget.SAMSUNG_GUIDE)
    }
    val scrollState = rememberScrollState()
    LaunchedEffect(focusTarget) {
        if (focusTarget == SettingsFocusTarget.SAMSUNG_GUIDE) {
            samsungGuideExpanded = true
            scrollState.animateScrollTo(0)
        }
    }
    // 初值必须反映「真的会不会落盘」，而不是「偏好里存了什么」（issue #72）：
    // release 下用户没设过开关时，旧写法显示「开」，运行时却按 BuildConfig.DEBUG
    // 关掉了日志，整段导航一行都没记。
    var logEnabled by remember {
        mutableStateOf(
            com.dilinkauto.client.FileLog.isEnabledIn(
                context.getSharedPreferences(com.dilinkauto.protocol.AppPrefs.FILE_NAME, android.content.Context.MODE_PRIVATE),
            ),
        )
    }

    // issue #306：手动开始后的空闲退出分钟数（5/10/15）。初值直接读 prefs，
    // 越界/缺失由 IdleExitPolicy 在服务端兜底。
    var idleTimeoutMin by remember {
        mutableIntStateOf(
            context.getSharedPreferences(com.dilinkauto.protocol.AppPrefs.FILE_NAME, android.content.Context.MODE_PRIVATE)
                .getInt(
                    com.dilinkauto.protocol.AppPrefs.MANUAL_IDLE_TIMEOUT_MIN,
                    IdleExitPolicy.DEFAULT_MANUAL_TIMEOUT_MIN,
                ),
        )
    }
    var phoneScreenAutoHide by remember {
        mutableStateOf(
            context.getSharedPreferences(com.dilinkauto.protocol.AppPrefs.FILE_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(com.dilinkauto.protocol.AppPrefs.PHONE_SCREEN_AUTO_HIDE, true),
        )
    }

    var showIdleTimeoutDialog by remember { mutableStateOf(false) }
    val saveIdleTimeout: (Int) -> Unit = { minutes ->
        context.getSharedPreferences(com.dilinkauto.protocol.AppPrefs.FILE_NAME, android.content.Context.MODE_PRIVATE)
            .edit()
            .putInt(com.dilinkauto.protocol.AppPrefs.MANUAL_IDLE_TIMEOUT_MIN, minutes)
            .apply()
        idleTimeoutMin = minutes
    }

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
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = Color.White)
            }
            ScreenTitle(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall, color = Color.White)
        }

        // Scrollable content
        AdaptiveScrollColumn(
            modifier = Modifier.fillMaxWidth(),
            scrollState = scrollState,
            contentPadding = PaddingValues(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(16.dp))

            if (isSamsung) {
                SamsungSetupGuideCard(
                    expanded = samsungGuideExpanded,
                    onToggleExpanded = { samsungGuideExpanded = !samsungGuideExpanded },
                    onOpenSecuritySettings = { PermissionIntents.openSecuritySettings(context) },
                    onOpenBatteryExemption = onOpenBatteryExemption,
                )
                Spacer(Modifier.height(24.dp))
            }

            // Permissions
            SectionHeading(
                stringResource(R.string.settings_permissions),
                modifier = Modifier.padding(bottom = 12.dp),
            )

            SetupItem(
                icon = if (hasBattery) Icons.Default.CheckCircle else Icons.Default.BatterySaver,
                title = stringResource(R.string.perm_battery),
                description = if (hasBattery) stringResource(R.string.perm_granted) else stringResource(R.string.perm_battery_granted),
                stateDescription = if (hasBattery) {
                    stringResource(R.string.perm_granted)
                } else {
                    stringResource(R.string.perm_missing_state)
                },
                needsAttention = !hasBattery,
                onClick = onOpenBatteryExemption,
            )
            Spacer(Modifier.height(8.dp))

            if (showNotificationsRow) {
                SetupItem(
                    icon = if (hasNotifications) Icons.Default.CheckCircle else Icons.Default.Notifications,
                    title = stringResource(R.string.perm_notifications),
                    description = if (hasNotifications) {
                        stringResource(R.string.perm_granted)
                    } else {
                        stringResource(R.string.perm_notifications_desc)
                    },
                    stateDescription = if (hasNotifications) {
                        stringResource(R.string.perm_granted)
                    } else {
                        stringResource(R.string.perm_missing_state)
                    },
                    needsAttention = !hasNotifications,
                    onClick = onOpenNotifications,
                )
                Spacer(Modifier.height(8.dp))
            }

            SetupItem(
                icon = Icons.Default.Usb,
                title = stringResource(R.string.perm_usb_debugging),
                description = stringResource(R.string.perm_usb_desc),
                onClick = onOpenDeveloperOptions,
            )

            Spacer(Modifier.height(8.dp))

            SetupItem(
                icon = Icons.Default.Apps,
                title = stringResource(R.string.allowlist_title),
                description = stringResource(R.string.allowlist_desc),
                onClick = onOpenAllowlist,
            )

            Spacer(Modifier.height(8.dp))

            // Shizuku：直接订阅响应式 StateFlow，Binder 或权限回调变更时自动刷新。
            val shizukuStatus by ShizukuManager.status.collectAsState()
            val shizukuInstalled = shizukuStatus.isInstalled
            val shizukuAvailable = shizukuStatus.isAvailable
            val shizukuIcon = when {
                shizukuAvailable -> Icons.Default.Shield
                shizukuInstalled -> Icons.Default.Security
                else -> Icons.Default.Info
            }
            val shizukuTitle = when {
                shizukuAvailable -> stringResource(R.string.perm_shizuku_available)
                shizukuInstalled -> stringResource(R.string.perm_shizuku_needs_permission)
                else -> stringResource(R.string.perm_shizuku)
            }
            val shizukuDesc = when {
                shizukuAvailable -> stringResource(R.string.perm_shizuku_granted)
                shizukuInstalled -> stringResource(R.string.perm_shizuku_permission_desc)
                else -> stringResource(R.string.perm_shizuku_desc)
            }
            SetupItem(
                icon = shizukuIcon,
                title = shizukuTitle,
                description = shizukuDesc,
                // Every branch must do something: the row is drawn with a chevron
                // and a ripple, so a branch that falls through is a control that
                // lies about being interactive (audit UX-13).
                onClick = {
                    coroutineScope.launch {
                        val statusNow = withContext(Dispatchers.IO) {
                            ShizukuManager.refreshInstallStatus(context)
                            ShizukuManager.status.value
                        }
                        when {
                            statusNow.isAvailable -> ShizukuNav.openShizukuApp(context)
                            statusNow.isInstalled -> {
                                ShizukuManager.requestPermission()
                                ShizukuNav.openShizukuApp(context)
                            }
                            else -> ShizukuNav.openShizukuStorePage(context)
                        }
                    }
                },
            )

            Spacer(Modifier.height(32.dp))

            // Service behavior (issue #306)
            SectionHeading(
                stringResource(R.string.settings_service),
                modifier = Modifier.padding(bottom = 12.dp),
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) { showIdleTimeoutDialog = true }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.idle_timeout_title), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.idle_timeout_desc, idleTimeoutMin),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.Gray)
                }
            }

            Spacer(Modifier.height(8.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                LabeledSwitchRow(
                    checked = phoneScreenAutoHide,
                    onCheckedChange = { enabled ->
                        phoneScreenAutoHide = enabled
                        ConnectionService.setPhoneScreenAutoHide(context, enabled)
                    },
                    title = stringResource(R.string.phone_screen_auto_hide_title),
                    description = stringResource(R.string.phone_screen_auto_hide_desc),
                    contentPadding = PaddingValues(16.dp),
                    titleFontWeight = FontWeight.Medium,
                    descriptionColor = Color.Gray,
                )
            }

            Spacer(Modifier.height(32.dp))

            // Paired receivers (TOFU mTLS)
            var pendingRevokeDevice by remember { mutableStateOf<com.dilinkauto.protocol.PairedDevice?>(null) }
            PairedDevicesSection(
                devices = pairedDevices,
                onRevoke = { device -> pendingRevokeDevice = device },
            )
            pendingRevokeDevice?.let { targetDevice ->
                RevokePairedDeviceDialog(
                    device = targetDevice,
                    isActivelyConnected = ConnectionService.isPeerActivelyConnected(targetDevice.fingerprintSha256),
                    onConfirm = {
                        pendingRevokeDevice = null
                        coroutineScope.launch(Dispatchers.IO) {
                            ConnectionService.revokePairedDevice(context, targetDevice.fingerprintSha256)
                        }
                    },
                    onDismiss = { pendingRevokeDevice = null },
                )
            }

            Spacer(Modifier.height(32.dp))

            // Debug
            SectionHeading(
                stringResource(R.string.settings_debug),
                modifier = Modifier.padding(bottom = 12.dp),
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                LabeledSwitchRow(
                    checked = logEnabled,
                    onCheckedChange = { enabled ->
                        logEnabled = enabled
                        ConnectionService.setLogEnabled(context, enabled)
                    },
                    title = stringResource(R.string.log_enabled),
                    description = stringResource(R.string.log_enabled_desc),
                    contentPadding = PaddingValues(16.dp),
                    titleFontWeight = FontWeight.Medium,
                    descriptionColor = Color.Gray,
                )
            }

            Spacer(Modifier.height(32.dp))

            // About
            SectionHeading(
                stringResource(R.string.about_title),
                modifier = Modifier.padding(bottom = 12.dp),
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    val rawVersionName = remember(context) {
                        com.dilinkauto.client.service.AppVersion.nameOrEmpty(context)
                    }
                    val versionName = rawVersionName.ifEmpty { stringResource(R.string.value_unknown) }
                    Text(stringResource(R.string.about_version, versionName), fontWeight = FontWeight.Medium, color = Color.White)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.about_tagline), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.about_libs_heading), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = Color(0xFFB0BEC5))
                    Text(stringResource(R.string.about_lib_dadb), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Text(stringResource(R.string.about_lib_compose), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Text(stringResource(R.string.about_lib_coroutines), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Text(stringResource(R.string.about_lib_scrcpy), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    AboutUpdateSection()
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (showIdleTimeoutDialog) {
        AlertDialog(
            onDismissRequest = { showIdleTimeoutDialog = false },
            title = { Text(stringResource(R.string.idle_timeout_title)) },
            text = {
                ScrollableDialogBody(modifier = Modifier.selectableGroup()) {
                    listOf(5, 10, 15).forEach { minutes ->
                        LabeledRadioRow(
                            selected = idleTimeoutMin == minutes,
                            onClick = {
                                saveIdleTimeout(minutes)
                                showIdleTimeoutDialog = false
                            },
                            label = stringResource(R.string.idle_timeout_minutes, minutes),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showIdleTimeoutDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun SamsungSetupGuideCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onOpenBatteryExemption: () -> Unit,
) {
    val expandStateDesc = if (expanded) {
        stringResource(R.string.samsung_guide_expanded_state)
    } else {
        stringResource(R.string.samsung_guide_collapsed_state)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ReadinessColors.AmberBorder),
        colors = CardDefaults.cardColors(containerColor = ReadinessColors.CardBackground),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggleExpanded)
                    .semantics { stateDescription = expandStateDesc }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    tint = ReadinessColors.AmberAccent,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.samsung_settings_guide),
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                    Text(
                        stringResource(R.string.samsung_guide_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = ReadinessColors.MutedSubtitle,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = ReadinessColors.AmberAccent,
                )
            }

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    SamsungGuideStep(
                        title = stringResource(R.string.samsung_guide_step_autoblocker_title),
                        description = stringResource(R.string.samsung_guide_step_autoblocker_desc),
                        actionLabel = stringResource(R.string.samsung_guide_open_security),
                        onAction = onOpenSecuritySettings,
                    )
                    Spacer(Modifier.height(12.dp))
                    SamsungGuideStep(
                        title = stringResource(R.string.samsung_guide_step_battery_title),
                        description = stringResource(R.string.samsung_guide_step_battery_desc),
                        actionLabel = stringResource(R.string.samsung_guide_open_battery),
                        onAction = onOpenBatteryExemption,
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SamsungGuideStep(
    title: String,
    description: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title, fontWeight = FontWeight.Medium, color = Color.White)
        Spacer(Modifier.height(4.dp))
        Text(description, style = MaterialTheme.typography.bodySmall, color = ReadinessColors.MutedSubtitle)
        TextButton(
            onClick = onAction,
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
        ) {
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun SetupItem(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
    stateDescription: String? = null,
    needsAttention: Boolean = false,
) {
    val containerColor = if (needsAttention) ReadinessColors.CardBackground else MaterialTheme.colorScheme.surface
    val border = if (needsAttention) BorderStroke(1.dp, ReadinessColors.AmberBorder) else null
    val iconTint = if (needsAttention) ReadinessColors.AmberAccent else MaterialTheme.colorScheme.primary
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = Role.Button
                if (stateDescription != null) {
                    this.stateDescription = stateDescription
                }
            },
        shape = RoundedCornerShape(12.dp),
        border = border,
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint)
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, color = Color.White)
                Text(description, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.Gray)
        }
    }
}
