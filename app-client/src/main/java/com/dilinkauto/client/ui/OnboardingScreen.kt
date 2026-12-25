package com.dilinkauto.client.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CarRepair
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus
import kotlinx.coroutines.delay

private data class OnboardingStep(
    val kind: OnboardingStepKind,
    val icon: ImageVector,
    val title: String,
    val description: String,
    val actionLabel: String,
    val isGranted: () -> Boolean,
    val onAction: () -> Unit,
    val prerequisites: List<String> = emptyList()
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Onboarding flow: welcome, all-files access, battery exemption,
 * notifications (Android 13+), accessibility, car setup, done.
 * Re-checks permissions on resume and polls while waiting.
 *
 * Step/polling state lives in [OnboardingState]; the install-status section
 * lives in [CarSetupInstallSection] (audit R3-SRP-05).
 */
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    onInstallOnCar: () -> Unit,
    installStatus: String,
    installStatusKind: InstallStatus? = null,
    state: OnboardingState = rememberSaveable(saver = OnboardingState.Saver) { OnboardingState() }
) {
    val context = LocalContext.current
    val pkg = context.packageName
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val currentStep = state.currentStep
    val refreshKey = state.refreshKey

    // Re-check permissions instantly when returning from settings (handles both
    // full activities like Accessibility and dialogs like Battery Optimization)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.recheckPermissions()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Android 13+ 运行时通知权限申请器；被永久拒绝时自动回落到系统应用通知设置页。
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        state.recheckPermissions()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context.findActivity()
            val permanentlyDenied = activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            if (permanentlyDenied) {
                PermissionIntents.openNotificationSettings(context)
            }
        }
    }

    // Direct reads — no remember(), so they re-evaluate on every recomposition
    val hasAllFiles = PermissionChecker.hasAllFilesAccess()
    val hasBattery = PermissionChecker.hasBatteryExemption(context, pkg)
    val hasNotifications = PermissionChecker.hasNotifications(context)
    val hasAccessibility = PermissionChecker.hasAccessibility(context, pkg)
    val resolvedInstallStatus = installStatusKind ?: InstallStatus.parse(installStatus)

    // Resolve strings outside remember to avoid crossinline restriction
    val welcomeTitle = stringResource(R.string.onboarding_welcome_title)
    val welcomeDesc = stringResource(R.string.onboarding_welcome_desc)
    val welcomeAction = stringResource(R.string.onboarding_continue)
    val filesTitle = stringResource(R.string.onboarding_files_title)
    val filesDesc = stringResource(R.string.onboarding_files_desc)
    val batteryTitle = stringResource(R.string.onboarding_battery_title)
    val batteryDesc = stringResource(R.string.onboarding_battery_desc)
    val notificationsTitle = stringResource(R.string.onboarding_notifications_title)
    val notificationsDesc = stringResource(R.string.onboarding_notifications_desc)
    val accessibilityTitle = stringResource(R.string.onboarding_accessibility_title)
    val accessibilityDesc = stringResource(R.string.onboarding_accessibility_desc)
    val carSetupTitle = stringResource(R.string.onboarding_car_setup_title)
    val carSetupDesc = stringResource(R.string.onboarding_car_setup_desc)
    val carSetupContinue = stringResource(R.string.onboarding_continue)
    val carInstallBtn = stringResource(R.string.onboarding_car_install_btn)
    val carSkipBtn = stringResource(R.string.onboarding_skip_btn)
    val carPrereqWifiAdb = stringResource(R.string.onboarding_car_prereq_wifi_adb)
    val carPrereqHotspot = stringResource(R.string.onboarding_car_prereq_hotspot)
    val carPrereqConnected = stringResource(R.string.onboarding_car_prereq_connected)
    val carPrereqInstalled = stringResource(R.string.onboarding_car_prereq_installed)
    val doneTitle = stringResource(R.string.onboarding_done_title)
    val doneDesc = stringResource(R.string.onboarding_done_desc)
    val doneAction = stringResource(R.string.onboarding_start)
    val grantLabel = stringResource(R.string.onboarding_grant)

    val steps = remember(hasAllFiles, hasBattery, hasNotifications, hasAccessibility, resolvedInstallStatus, refreshKey) {
        buildList {
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.WELCOME,
                    icon = Icons.Default.CarRepair,
                    title = welcomeTitle, description = welcomeDesc,
                    actionLabel = welcomeAction,
                    isGranted = { true }, onAction = {}
                )
            )
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.ALL_FILES,
                    icon = Icons.Default.Folder,
                    title = filesTitle, description = filesDesc,
                    actionLabel = grantLabel,
                    isGranted = { hasAllFiles },
                    onAction = {
                        if (!PermissionChecker.hasAllFilesAccess()) PermissionIntents.openAllFilesAccess(context)
                    }
                )
            )
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.BATTERY,
                    icon = Icons.Default.BatterySaver,
                    title = batteryTitle, description = batteryDesc,
                    actionLabel = grantLabel,
                    isGranted = { hasBattery },
                    onAction = {
                        if (!PermissionChecker.hasBatteryExemption(context, pkg)) PermissionIntents.openBatteryExemption(context)
                    }
                )
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(
                    OnboardingStep(
                        kind = OnboardingStepKind.NOTIFICATIONS,
                        icon = Icons.Default.Notifications,
                        title = notificationsTitle, description = notificationsDesc,
                        actionLabel = grantLabel,
                        isGranted = { hasNotifications },
                        onAction = {
                            if (!PermissionChecker.hasNotifications(context)) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    )
                )
            }
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.ACCESSIBILITY,
                    icon = Icons.Default.TouchApp,
                    title = accessibilityTitle, description = accessibilityDesc,
                    actionLabel = grantLabel,
                    isGranted = { hasAccessibility },
                    onAction = {
                        PermissionIntents.openAccessibilitySettings(context)
                    }
                )
            )
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.CAR_SETUP,
                    icon = Icons.Default.DirectionsCar,
                    title = carSetupTitle, description = carSetupDesc,
                    actionLabel = carSetupContinue,
                    isGranted = { resolvedInstallStatus == InstallStatus.DONE },
                    onAction = {},
                    prerequisites = listOf(carPrereqWifiAdb, carPrereqHotspot, carPrereqConnected, carPrereqInstalled)
                )
            )
            add(
                OnboardingStep(
                    kind = OnboardingStepKind.DONE,
                    icon = Icons.Default.CheckCircle,
                    title = doneTitle, description = doneDesc,
                    actionLabel = doneAction,
                    isGranted = { true }, onAction = {}
                )
            )
        }
    }

    val safeStep = currentStep.coerceIn(0, steps.lastIndex)
    val step = steps[safeStep]
    val isPermissionStep = step.kind == OnboardingStepKind.ALL_FILES ||
        step.kind == OnboardingStepKind.BATTERY ||
        step.kind == OnboardingStepKind.NOTIFICATIONS ||
        step.kind == OnboardingStepKind.ACCESSIBILITY

    // 切换步骤时复位滚动位置到顶部
    LaunchedEffect(safeStep) {
        scrollState.scrollTo(0)
    }

    // 权限步骤已授权时自动前进（跳过欢迎/车机安装/完成页，且刚回退时不自动弹回）
    LaunchedEffect(refreshKey, safeStep) {
        if (!state.navigatedBack && isPermissionStep && step.isGranted()) {
            delay(300)
            state.next()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .verticalScroll(scrollState)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // 顶部返回按钮与步骤进度点
        Box(modifier = Modifier.fillMaxWidth()) {
            if (state.canGoBack) {
                IconButton(
                    onClick = { state.previous() },
                    modifier = Modifier.align(Alignment.CenterStart)
                ) {
                    Icon(
                        Icons.Default.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = Color.White
                    )
                }
            }
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                steps.forEachIndexed { index, _ ->
                    Box(
                        modifier = Modifier
                            .size(if (index == safeStep) 10.dp else 8.dp)
                            .background(
                                if (index <= safeStep) MaterialTheme.colorScheme.primary
                                else Color(0xFF30363D),
                                RoundedCornerShape(50)
                            )
                    )
                }
            }
        }

        Spacer(Modifier.height(48.dp))

        // Icon
        AnimatedContent(targetState = step.icon, label = "icon") { icon ->
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = if (step.isGranted() && step.kind != OnboardingStepKind.WELCOME) InstallStatusVisuals.DoneColor
                       else MaterialTheme.colorScheme.primary
            )
        }

        Spacer(Modifier.height(32.dp))

        // Title
        AnimatedContent(targetState = step.title, label = "title") { title ->
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.height(12.dp))

        // Description
        AnimatedContent(targetState = step.description, label = "desc") { desc ->
            Text(
                desc,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.Gray,
                textAlign = TextAlign.Center,
                lineHeight = 22.sp
            )
        }

        if (isPermissionStep && step.isGranted()) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.onboarding_granted_label), style = MaterialTheme.typography.labelLarge, color = InstallStatusVisuals.DoneColor)
        }

        // Android 13+ 无障碍受限设置提示卡（侧载 APK 需先在应用信息中允许受限设置）
        if (step.kind == OnboardingStepKind.ACCESSIBILITY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Spacer(Modifier.height(20.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2332))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            tint = Color(0xFF8AB4F8),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.onboarding_restricted_settings_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = Color.White
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.onboarding_restricted_settings_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { PermissionIntents.openAppDetailsSettings(context) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(stringResource(R.string.onboarding_open_app_info))
                    }
                }
            }
        }

        // Car setup step: prerequisites + install button + skip
        if (step.kind == OnboardingStepKind.CAR_SETUP) {
            Spacer(Modifier.height(16.dp))

            // Prerequisite items
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                step.prerequisites.forEachIndexed { index, prereq ->
                    val icon = when (index) {
                        0 -> Icons.Default.Build
                        1 -> Icons.Default.Wifi
                        2 -> Icons.Default.Link
                        3 -> Icons.Default.Download
                        else -> Icons.Default.CheckCircle
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = Color(0xFF8AB4F8),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            prereq,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFB0BEC5)
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            CarSetupInstallSection(
                installStatus = installStatus,
                installStatusKind = installStatusKind,
                onInstallOnCar = onInstallOnCar,
                onContinue = { state.next() },
                onSkip = { state.next() },
                carInstallBtn = carInstallBtn,
                carSkipBtn = carSkipBtn
            )

            Spacer(Modifier.height(16.dp))
        }

        // 车机安装步骤由 CarSetupInstallSection 独占底部操作区，避免重复渲染绿色「继续」按钮
        if (step.kind != OnboardingStepKind.CAR_SETUP) {
            Spacer(Modifier.height(48.dp))

            if (step.kind != OnboardingStepKind.DONE) {
                Button(
                    onClick = {
                        if (step.isGranted()) {
                            state.next()
                        } else {
                            step.onAction()
                            state.pollPermission(context, scope, step.kind)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (step.isGranted()) InstallStatusVisuals.DoneColor else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        if (step.isGranted()) Icons.Default.CheckCircle else Icons.Default.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (step.isGranted()) stringResource(R.string.onboarding_continue) else step.actionLabel,
                        style = MaterialTheme.typography.titleSmall
                    )
                }

                // Skip button (not for welcome step)
                if (step.kind != OnboardingStepKind.WELCOME && !step.isGranted()) {
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { state.next() }) {
                        Text(stringResource(R.string.onboarding_skip_btn), color = Color.Gray)
                    }
                }
            } else {
                // Done step
                Button(
                    onClick = onComplete,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = InstallStatusVisuals.DoneColor
                    )
                ) {
                    Text(step.actionLabel, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}
