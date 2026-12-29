package com.dilinkauto.client.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus
import com.dilinkauto.protocol.Ipv4Validator
import kotlinx.coroutines.delay

/** 常规自动推进延迟（毫秒）。 */
internal const val ONBOARDING_AUTO_ADVANCE_DELAY_MS = 300L

/** 开启 TalkBack 等语音无障碍服务时的自动推进延迟（毫秒），确保「已授权」播报完毕（WCAG G199）。 */
internal const val ONBOARDING_SCREEN_READER_AUTO_ADVANCE_DELAY_MS = 1500L

private val STEP_DOT_SIZE = 8.dp
private val STEP_CURRENT_PILL_WIDTH = 20.dp
private val STEP_PILL_RADIUS = 4.dp
private val STEP_UPCOMING_STROKE = 1.5.dp

internal fun onboardingAutoAdvanceDelayMs(isScreenReaderActive: Boolean): Long =
    if (isScreenReaderActive) {
        ONBOARDING_SCREEN_READER_AUTO_ADVANCE_DELAY_MS
    } else {
        ONBOARDING_AUTO_ADVANCE_DELAY_MS
    }

/**
 * 仅在触摸浏览或语音反馈类无障碍服务启用时返回 true，避免被本应用自身的非语音无障碍服务误触发。
 */
private fun isScreenReaderActive(context: Context): Boolean {
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        ?: return false
    if (!am.isEnabled) return false
    return am.isTouchExplorationEnabled ||
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
}

private val OnboardingDividerColor = Color(0xFF30363D)

private data class OnboardingStep(
    val id: OnboardingStepId,
    val icon: ImageVector,
    val title: String,
    val description: String,
    val actionLabel: String,
    val isGranted: () -> Boolean,
    val onAction: () -> Unit,
    val prerequisites: List<String> = emptyList(),
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 首次启动引导流程：欢迎、所有文件访问、电池优化、无障碍、通知权限（Android 13+）、
 * 车机安装、完成。采用固定顶栏（返回 + 进度点）、可滚动主体与固定底栏的 Scaffold 结构，
 * 避免小屏或大字体下按钮被裁切。
 *
 * 步骤与轮询状态位于 [OnboardingState]；车机安装实时状态展示位于 [CarSetupInstallSection]（audit R3-SRP-05）。
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    onInstallOnCar: (String?) -> Unit,
    installStatus: String,
    installStatusKind: InstallStatus? = null,
    onDismissInstallStatus: () -> Unit = {},
    onShareCarApk: () -> Unit = {},
    isSharingCarApk: Boolean = false,
) {
    val context = LocalContext.current
    val pkg = context.packageName
    val scope = rememberCoroutineScope()
    val state = rememberSaveable(saver = OnboardingState.Saver) { OnboardingState() }
    val refreshKey = state.refreshKey

    // 从系统设置页或权限弹窗返回时立即刷新权限状态
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.recheckPermissions()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var notificationPromptAttempted by rememberSaveable { mutableStateOf(false) }
    var notificationPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var notificationPromptStartedAt by remember { mutableLongStateOf(0L) }

    // 手动车机 IP：失败时自动展开，允许用户覆盖自动探测结果。
    var manualIp by rememberSaveable { mutableStateOf("") }
    var showManualIp by rememberSaveable { mutableStateOf(false) }
    var ipValidationError by remember { mutableStateOf<String?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        state.recheckPermissions()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context.findActivity()
            val shouldShowRationale = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            if (!shouldShowRationale) {
                notificationPermanentlyDenied = true
                // 系统未弹窗即瞬时回调拒绝（先前已被永久拒绝），直接兜底跳通知设置页
                if (SystemClock.elapsedRealtime() - notificationPromptStartedAt < 250L) {
                    PermissionIntents.openNotificationSettings(context)
                    state.pollPermission(context, scope, OnboardingStepId.NOTIFICATIONS)
                }
            }
        }
    }

    // 直接读取权限状态（结合 refreshKey 触发重组，不使用 remember 缓存旧结果）
    @Suppress("UNUSED_EXPRESSION")
    refreshKey
    val hasAllFiles = PermissionChecker.hasAllFilesAccess()
    val hasBattery = PermissionChecker.hasBatteryExemption(context, pkg)
    val hasAccessibility = PermissionChecker.hasAccessibility(context, pkg)
    val hasNotifications = PermissionChecker.hasNotificationPermission(context)

    val resolvedInstallStatus = installStatusKind ?: InstallStatus.parse(installStatus)
    val isCarInstallDone = resolvedInstallStatus == InstallStatus.DONE

    LaunchedEffect(resolvedInstallStatus, showManualIp) {
        if (resolvedInstallStatus == InstallStatus.ERROR) showManualIp = true
        if (!showManualIp) ipValidationError = null
    }

    val welcomeTitle = stringResource(R.string.onboarding_welcome_title)
    val welcomeDesc = stringResource(R.string.onboarding_welcome_desc)
    val welcomeAction = stringResource(R.string.onboarding_continue)
    val filesTitle = stringResource(R.string.onboarding_files_title)
    val filesDesc = stringResource(R.string.onboarding_files_desc)
    val batteryTitle = stringResource(R.string.onboarding_battery_title)
    val batteryDesc = stringResource(R.string.onboarding_battery_desc)
    val accessibilityTitle = stringResource(R.string.onboarding_accessibility_title)
    val accessibilityDesc = stringResource(R.string.onboarding_accessibility_desc)
    val notificationsTitle = stringResource(R.string.onboarding_notifications_title)
    val notificationsDesc = stringResource(R.string.onboarding_notifications_desc)
    val carSetupTitle = stringResource(R.string.onboarding_car_setup_title)
    val carSetupDesc = stringResource(R.string.onboarding_car_setup_desc)
    val carInstallBtn = stringResource(R.string.onboarding_car_install_btn)
    val carInstallingBtn = stringResource(R.string.onboarding_car_installing)
    val carRetryBtn = stringResource(R.string.car_app_retry)
    val carSkipBtn = stringResource(R.string.onboarding_skip_btn)
    val carPrereqWifiAdb = stringResource(R.string.onboarding_car_prereq_wifi_adb)
    val carPrereqHotspot = stringResource(R.string.onboarding_car_prereq_hotspot)
    val carPrereqConnected = stringResource(R.string.onboarding_car_prereq_connected)
    val carPrereqInstalled = stringResource(R.string.onboarding_car_prereq_installed)
    val doneTitle = stringResource(R.string.onboarding_done_title)
    val doneDesc = stringResource(R.string.onboarding_done_desc)
    val doneAction = stringResource(R.string.onboarding_start)
    val grantLabel = stringResource(R.string.onboarding_grant)
    val continueLabel = stringResource(R.string.onboarding_continue)

    fun submitInstall() {
        val trimmed = if (showManualIp) manualIp.trim().takeIf { it.isNotEmpty() } else null
        if (trimmed != null && !Ipv4Validator.isStrict(trimmed)) {
            ipValidationError = context.getString(R.string.car_install_status_invalid_ip, trimmed)
            return
        }
        ipValidationError = null
        onInstallOnCar(trimmed)
    }

    val stepIds = remember { onboardingStepIds() }
    val steps = stepIds.map { stepId ->
        when (stepId) {
            OnboardingStepId.WELCOME -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.CarRepair,
                title = welcomeTitle,
                description = welcomeDesc,
                actionLabel = welcomeAction,
                isGranted = { true },
                onAction = {},
            )
            OnboardingStepId.ALL_FILES -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.Folder,
                title = filesTitle,
                description = filesDesc,
                actionLabel = grantLabel,
                isGranted = { hasAllFiles },
                onAction = {
                    if (!PermissionChecker.hasAllFilesAccess()) {
                        PermissionIntents.openAllFilesAccess(context)
                        state.pollPermission(context, scope, OnboardingStepId.ALL_FILES)
                    } else {
                        state.recheckPermissions()
                    }
                },
            )
            OnboardingStepId.BATTERY -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.BatterySaver,
                title = batteryTitle,
                description = batteryDesc,
                actionLabel = grantLabel,
                isGranted = { hasBattery },
                onAction = {
                    if (!PermissionChecker.hasBatteryExemption(context, pkg)) {
                        PermissionIntents.openBatteryExemption(context)
                        state.pollPermission(context, scope, OnboardingStepId.BATTERY)
                    } else {
                        state.recheckPermissions()
                    }
                },
            )
            OnboardingStepId.ACCESSIBILITY -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.TouchApp,
                title = accessibilityTitle,
                description = accessibilityDesc,
                actionLabel = grantLabel,
                isGranted = { hasAccessibility },
                onAction = {
                    PermissionIntents.openAccessibilitySettings(context)
                    state.pollPermission(context, scope, OnboardingStepId.ACCESSIBILITY)
                },
            )
            OnboardingStepId.NOTIFICATIONS -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.Notifications,
                title = notificationsTitle,
                description = notificationsDesc,
                actionLabel = grantLabel,
                isGranted = { hasNotifications },
                onAction = {
                    state.allowAutoAdvance()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !PermissionChecker.hasNotificationPermission(context)
                    ) {
                        val activity = context.findActivity()
                        val shouldShowRationale = activity != null &&
                            ActivityCompat.shouldShowRequestPermissionRationale(
                                activity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            )
                        if (notificationPermanentlyDenied || (notificationPromptAttempted && !shouldShowRationale)) {
                            PermissionIntents.openNotificationSettings(context)
                            state.pollPermission(context, scope, OnboardingStepId.NOTIFICATIONS)
                        } else {
                            notificationPromptAttempted = true
                            notificationPromptStartedAt = SystemClock.elapsedRealtime()
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } else {
                        state.recheckPermissions()
                    }
                },
            )
            OnboardingStepId.CAR_SETUP -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.DirectionsCar,
                title = carSetupTitle,
                description = carSetupDesc,
                actionLabel = carInstallBtn,
                isGranted = { isCarInstallDone },
                onAction = ::submitInstall,
                prerequisites = listOf(
                    carPrereqWifiAdb,
                    carPrereqHotspot,
                    carPrereqConnected,
                    carPrereqInstalled,
                ),
            )
            OnboardingStepId.DONE -> OnboardingStep(
                id = stepId,
                icon = Icons.Default.CheckCircle,
                title = doneTitle,
                description = doneDesc,
                actionLabel = doneAction,
                isGranted = { true },
                onAction = onComplete,
            )
        }
    }

    val lastStepIndex = steps.lastIndex
    val safeStepIndex = state.currentStep.coerceIn(0, lastStepIndex)
    LaunchedEffect(lastStepIndex) {
        state.clampStep(lastStepIndex)
    }

    // 第 1 步及以后拦截系统返回键回到上一步；第 0 步交回系统退出应用
    BackHandler(enabled = safeStepIndex > 0) {
        state.previous()
    }

    val step = steps[safeStepIndex]
    val stepGranted = step.isGranted()
    val scrollState = rememberScrollState()

    LaunchedEffect(safeStepIndex) {
        scrollState.scrollTo(0)
    }

    // 仅对权限步骤自动前进；用户主动回退到该步时抑制自动跳步
    LaunchedEffect(refreshKey, safeStepIndex, stepGranted, state.suppressAutoAdvance) {
        if (state.shouldAutoAdvance(step.id, stepGranted)) {
            delay(onboardingAutoAdvanceDelayMs(isScreenReaderActive(context)))
            state.next(lastStepIndex)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            OnboardingTopBar(
                stepCount = steps.size,
                currentStep = safeStepIndex,
                showBack = safeStepIndex > 0,
                onBack = { state.previous() },
            )
        },
        bottomBar = {
            OnboardingBottomBar(
                step = step,
                isGranted = stepGranted,
                installStatus = resolvedInstallStatus,
                continueLabel = continueLabel,
                skipLabel = carSkipBtn,
                installBtnLabel = carInstallBtn,
                installingBtnLabel = carInstallingBtn,
                retryBtnLabel = carRetryBtn,
                onNext = { state.next(lastStepIndex) },
                onComplete = onComplete,
                onCarInstall = ::submitInstall,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val heroColor = if (step.id != OnboardingStepId.WELCOME && stepGranted) {
                InstallStatusVisuals.DoneColor
            } else {
                MaterialTheme.colorScheme.primary
            }

            // 居中主图标（圆形柔和底色 + 状态色图标）
            AnimatedContent(targetState = Pair(step.icon, heroColor), label = "icon") { (icon, tint) ->
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .background(tint.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = tint,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // 标题
            AnimatedContent(targetState = step.title, label = "title") { title ->
                ScreenTitle(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(10.dp))

            // 描述文案
            AnimatedContent(targetState = step.description, label = "desc") { desc ->
                Text(
                    desc,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color(0xFFB0BEC5),
                    textAlign = TextAlign.Center,
                    lineHeight = 22.sp,
                )
            }

            // 权限步骤已授权标签
            if (step.id.isPermissionStep && stepGranted) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.onboarding_granted_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = InstallStatusVisuals.DoneColor,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // 车机安装步骤：带边框的前置条件清单卡片 + 实时安装状态反馈
            if (step.id == OnboardingStepId.CAR_SETUP) {
                Spacer(Modifier.height(24.dp))

                CarSetupPrerequisitesCard(prerequisites = step.prerequisites)

                if (resolvedInstallStatus != InstallStatus.IDLE) {
                    Spacer(Modifier.height(16.dp))
                }
                CarSetupInstallSection(
                    installStatus = installStatus,
                    installStatusKind = installStatusKind,
                    manualIp = manualIp,
                    onManualIpChange = {
                        manualIp = it
                        ipValidationError = null
                    },
                    showManualIp = showManualIp,
                    onToggleManualIp = {
                        showManualIp = !showManualIp
                        if (!showManualIp) ipValidationError = null
                    },
                    ipValidationError = ipValidationError,
                    onDismissError = {
                        ipValidationError = null
                        onDismissInstallStatus()
                    },
                    onShareCarApk = onShareCarApk,
                    isSharingCarApk = isSharingCarApk,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun OnboardingTopBar(
    stepCount: Int,
    currentStep: Int,
    showBack: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        } else {
            Spacer(Modifier.size(48.dp))
        }

        OnboardingStepIndicator(
            stepCount = stepCount,
            currentStep = currentStep,
            modifier = Modifier.weight(1f),
        )

        // 右侧等宽占位，保证进度圆点在全宽水平居中
        Spacer(Modifier.size(48.dp))
    }
}

/** 引导页步骤进度指示器：通过形状差异与合并语义向低视力及读屏用户传达当前进度。 */
@Suppress("FunctionNaming")
@Composable
private fun OnboardingStepIndicator(
    stepCount: Int,
    currentStep: Int,
    modifier: Modifier = Modifier,
) {
    val safeTotal = stepCount.coerceAtLeast(1)
    val safeStep = (currentStep + 1).coerceIn(1, safeTotal)
    val stepProgressDesc = stringResource(R.string.onboarding_step_progress, safeStep, safeTotal)

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = stepProgressDesc
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(stepCount) { index ->
            val dotModifier = when {
                index == currentStep ->
                    Modifier
                        .width(STEP_CURRENT_PILL_WIDTH)
                        .height(STEP_DOT_SIZE)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(STEP_PILL_RADIUS),
                        )
                index < currentStep ->
                    Modifier
                        .size(STEP_DOT_SIZE)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape,
                        )
                else ->
                    Modifier
                        .size(STEP_DOT_SIZE)
                        .border(
                            width = STEP_UPCOMING_STROKE,
                            color = MaterialTheme.colorScheme.outline,
                            shape = CircleShape,
                        )
            }
            Box(modifier = dotModifier)
        }
    }
}

@Composable
private fun CarSetupPrerequisitesCard(prerequisites: List<String>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, OnboardingDividerColor),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            prerequisites.forEachIndexed { index, prereq ->
                val icon = when (index) {
                    0 -> Icons.Default.Build
                    1 -> Icons.Default.Wifi
                    2 -> Icons.Default.Link
                    3 -> Icons.Default.Download
                    else -> Icons.Default.CheckCircle
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                RoundedCornerShape(8.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        prereq,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (index < prerequisites.lastIndex) {
                    Divider(color = OnboardingDividerColor.copy(alpha = 0.6f))
                }
            }
        }
    }
}

@Composable
private fun OnboardingBottomBar(
    step: OnboardingStep,
    isGranted: Boolean,
    installStatus: InstallStatus,
    continueLabel: String,
    skipLabel: String,
    installBtnLabel: String,
    installingBtnLabel: String,
    retryBtnLabel: String,
    onNext: () -> Unit,
    onComplete: () -> Unit,
    onCarInstall: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Divider(color = OnboardingDividerColor.copy(alpha = 0.6f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (step.id) {
                    OnboardingStepId.DONE -> {
                        Button(
                            onClick = onComplete,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = InstallStatusVisuals.DoneColor,
                            ),
                        ) {
                            Text(step.actionLabel, style = MaterialTheme.typography.titleSmall)
                        }
                    }

                    OnboardingStepId.CAR_SETUP -> {
                        when {
                            installStatus == InstallStatus.DONE -> {
                                Button(
                                    onClick = onNext,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = InstallStatusVisuals.DoneColor,
                                    ),
                                ) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(continueLabel, style = MaterialTheme.typography.titleSmall)
                                }
                            }

                            installStatus.isInProgress -> {
                                Button(
                                    onClick = {},
                                    enabled = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(installingBtnLabel, style = MaterialTheme.typography.titleSmall)
                                }
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = onNext,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(skipLabel, color = Color(0xFFB0BEC5))
                                }
                            }

                            installStatus == InstallStatus.AUTH_NEEDED || installStatus == InstallStatus.ERROR -> {
                                Button(
                                    onClick = onCarInstall,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                    ),
                                ) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(retryBtnLabel, style = MaterialTheme.typography.titleSmall)
                                }
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = onNext,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(skipLabel, color = Color(0xFFB0BEC5))
                                }
                            }

                            else -> {
                                Button(
                                    onClick = onCarInstall,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                    ),
                                ) {
                                    Icon(
                                        Icons.Default.DirectionsCar,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(installBtnLabel, style = MaterialTheme.typography.titleSmall)
                                }
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = onNext,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(skipLabel, color = Color(0xFFB0BEC5))
                                }
                            }
                        }
                    }

                    OnboardingStepId.WELCOME -> {
                        Button(
                            onClick = onNext,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Icon(
                                Icons.Default.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(step.actionLabel, style = MaterialTheme.typography.titleSmall)
                        }
                    }

                    else -> {
                        Button(
                            onClick = {
                                if (isGranted) onNext() else step.onAction()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isGranted) {
                                    InstallStatusVisuals.DoneColor
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            ),
                        ) {
                            Icon(
                                if (isGranted) Icons.Default.CheckCircle else Icons.Default.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (isGranted) continueLabel else step.actionLabel,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }

                        if (!isGranted) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = onNext,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(skipLabel, color = Color(0xFFB0BEC5))
                            }
                        }
                    }
                }
            }
        }
    }
}
