package com.dilinkauto.client

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.dilinkauto.client.service.ConnectionService
import com.dilinkauto.client.service.PairingApprovalCoordinator
import com.dilinkauto.client.service.UpdateManager
import com.dilinkauto.client.service.shouldKeepScreenOn
import com.dilinkauto.client.service.shouldShowPhoneScreenMask
import com.dilinkauto.client.ui.BackStack
import com.dilinkauto.client.ui.DiLinkAutoTheme
import com.dilinkauto.client.ui.MainScreen
import com.dilinkauto.client.ui.MaskedUnderlyingLayer
import com.dilinkauto.client.ui.OnboardingScreen
import com.dilinkauto.client.ui.PairingConfirmationDialog
import com.dilinkauto.client.ui.PermissionChecker
import com.dilinkauto.client.ui.PermissionIntents
import com.dilinkauto.client.ui.PhoneScreenMask
import com.dilinkauto.client.ui.SettingsFocusTarget
import com.dilinkauto.client.ui.SettingsScreen
import com.dilinkauto.protocol.AppPrefs

class MainActivity : ComponentActivity() {

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val appPrefs by lazy { getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE) }
    private val shareActionController by lazy { ShareActionController(this) }
    private var samsungWarningDismissed by mutableStateOf(false)
    private var onboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()
        }

    /**
     * Explicit "user stopped the service" flag (audit A-L21).
     *
     * Persisted, not in-memory, on purpose: the resurrection path this guards
     * is PhoneDisplayRestorer launching MainActivity after a teardown — a *fresh* Activity instance, so
     * an in-memory flag would be back to its default (false) by the time
     * onCreate ran. Lives in this Activity's own prefs file: nothing outside
     * the module needs it yet. (The notification's stop action goes straight
     * to ConnectionService, which cannot write an Activity-owned flag; if the
     * two stop entry points ever need to share the state, the key belongs in
     * AppPrefs so the service can clear it too.)
     */
    private var userStopped: Boolean
        get() = prefs.getBoolean(KEY_USER_STOPPED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_USER_STOPPED, value).apply()
        }

    /**
     * Top-level screen routing (audit R3-SRP-09) — replaces the previous
     * onboarding/settings/allowlist boolean trio with a single sealed state.
     */
    internal sealed interface Screen {
        val routeKey: String

        data object Onboarding : Screen {
            override val routeKey: String = "onboarding"
        }

        data object Main : Screen {
            override val routeKey: String = "main"
        }

        data object Settings : Screen {
            override val routeKey: String = "settings"
        }

        data object Allowlist : Screen {
            override val routeKey: String = "allowlist"
        }

        companion object {
            fun fromRouteKey(key: String): Screen? = when (key) {
                Onboarding.routeKey -> Onboarding
                Main.routeKey -> Main
                Settings.routeKey -> Settings
                Allowlist.routeKey -> Allowlist
                else -> null
            }
        }
    }

    private val navigation = BackStack<Screen>(Screen.Main)
    private val screen: Screen get() = navigation.current
    private var lastRevealActivitySignalMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        samsungWarningDismissed = appPrefs.getBoolean(KEY_SAMSUNG_WARNING_DISMISSED, false)
        restoreNavigationStack(
            navigation = navigation,
            onboardingCompleted = onboardingCompleted,
            savedKeys = savedInstanceState?.getStringArrayList(KEY_NAV_STACK),
        )
        handlePhoneScreenIntent(intent)

        // Auto-start the service when the app is opened (e.g. by the car via USB ADB).
        // Only if onboarding is done, the service isn't already running, and the user
        // has not explicitly stopped it — calling startForegroundService on an
        // already-running service is harmless but noisy. The stop flag is what keeps
        // a restore-launched recreate from PhoneDisplayRestorer) from resurrecting a service the user just stopped
        // (audit A-L21).
        if (onboardingCompleted &&
            !userStopped &&
            ConnectionService.serviceState.value == com.dilinkauto.client.service.SessionState.IDLE
        ) {
            startConnectionService()
        }

        setContent {
            DiLinkAutoTheme {
                val installStatus by ConnectionService.installStatusFlow.collectAsState()
                val installStatusKind by ConnectionService.installStatusKindFlow.collectAsState()
                val serviceState by ConnectionService.serviceState.collectAsState()
                val phoneScreenHidden by ConnectionService.phoneScreenHidden.collectAsState()
                val pairingPrompt by ConnectionService.pairingPromptState.collectAsState()
                val isSharingCarApk by shareActionController.isSharingCarApk.collectAsState()
                val isSharingLogs by shareActionController.isSharingLogs.collectAsState()
                // issue #338：遮罩只在 STREAMING 且状态为隐藏时渲染；断连/待机自动消失。
                val masked = shouldShowPhoneScreenMask(serviceState, phoneScreenHidden)
                val keepScreenOn = shouldKeepScreenOn(serviceState)
                var settingsFocusTarget by rememberSaveable { mutableStateOf<SettingsFocusTarget?>(null) }
                val openNotificationRecovery = rememberNotificationRecoveryAction()

                DisposableEffect(keepScreenOn) {
                    val window = this@MainActivity.window
                    if (keepScreenOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                DisposableEffect(masked) {
                    val window = this@MainActivity.window
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    if (masked) {
                        controller.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        controller.hide(WindowInsetsCompat.Type.systemBars())
                        window.attributes = window.attributes.apply { screenBrightness = 0f }
                    } else {
                        controller.show(WindowInsetsCompat.Type.systemBars())
                        window.attributes = window.attributes.apply {
                            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        }
                    }
                    onDispose { }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // 子页吃系统返回；Main 不吃，保留「主界面返回 = 退出 App」的既有语义。
                    BackHandler(enabled = !masked && (screen == Screen.Settings || screen == Screen.Allowlist)) {
                        settingsFocusTarget = null
                        navigation.back()
                    }
                    // 保持当前页面挂载在底层容器内，重新遮罩时不销毁搜索词、滚动位置与弹窗状态；
                    // 遮罩开启时阻断底层指针、键盘焦点与 TalkBack 无障碍遍历，防止隐藏控件被误触达。
                    MaskedUnderlyingLayer(masked = masked) {
                        ActiveScreenContent(
                            screen = screen,
                            navigation = navigation,
                            installStatus = installStatus,
                            installStatusKind = installStatusKind,
                            isSharingCarApk = isSharingCarApk,
                            isSharingLogs = isSharingLogs,
                            settingsFocusTarget = settingsFocusTarget,
                            onSettingsFocusTargetChange = { settingsFocusTarget = it },
                            openNotificationRecovery = openNotificationRecovery,
                        )
                    }
                    if (masked) {
                        // 遮罩期间返回键被消费；双击黑屏、键盘确认键或无障碍点击 = 临时显示手机屏幕（不中断会话）。
                        BackHandler(enabled = true) { }
                        PhoneScreenMask(
                            onReveal = {
                                ConnectionService.setPhoneScreenHidden(this@MainActivity, hidden = false)
                            },
                        )
                    }
                    pairingPrompt?.let { prompt ->
                        PairingConfirmationDialog(
                            state = prompt,
                            onApprove = {
                                PairingApprovalCoordinator.resolve(
                                    prompt.challenge.peerFingerprintSha256,
                                    approved = true,
                                )
                            },
                            onDecline = {
                                PairingApprovalCoordinator.resolve(
                                    prompt.challenge.peerFingerprintSha256,
                                    approved = false,
                                )
                            },
                            onDismissExpired = {
                                PairingApprovalCoordinator.dismissExpired()
                            },
                        )
                    }
                }
            }
        }
    }

    @Suppress("FunctionNaming", "LongParameterList")
    @Composable
    private fun ActiveScreenContent(
        screen: Screen,
        navigation: BackStack<Screen>,
        installStatus: String,
        installStatusKind: com.dilinkauto.client.service.InstallStatus?,
        isSharingCarApk: Boolean,
        isSharingLogs: Boolean,
        settingsFocusTarget: SettingsFocusTarget?,
        onSettingsFocusTargetChange: (SettingsFocusTarget?) -> Unit,
        openNotificationRecovery: () -> Unit,
    ) {
        when (screen) {
            Screen.Onboarding -> OnboardingScreen(
                onComplete = {
                    onboardingCompleted = true
                    navigation.reset(Screen.Main)
                    // 首次完成引导后立刻按偏好做一次自动检查（不阻塞 UI）。
                    UpdateManager.checkForUpdate(force = false)
                },
                onInstallOnCar = { ip -> installOnCar(ip) },
                installStatus = installStatus,
                installStatusKind = installStatusKind,
                onDismissInstallStatus = { ConnectionService.clearInstallStatus() },
                onShareCarApk = { shareActionController.shareCarApk() },
                isSharingCarApk = isSharingCarApk,
            )
            Screen.Allowlist -> AllowlistScreen(onBack = { navigation.back() })
            Screen.Settings -> SettingsScreen(
                onBack = {
                    onSettingsFocusTargetChange(null)
                    navigation.back()
                },
                onOpenBatteryExemption = { PermissionIntents.openBatteryExemption(this@MainActivity) },
                onOpenDeveloperOptions = { PermissionIntents.openDeveloperOptions(this@MainActivity) },
                onOpenAllowlist = { navigation.navigate(Screen.Allowlist) },
                onOpenNotifications = openNotificationRecovery,
                focusTarget = settingsFocusTarget,
            )
            Screen.Main -> MainScreen(
                // issue #306：手动点「开始」用更长的空闲窗口（设置页可配）；
                // onCreate 的自动拉起走默认的短窗口。
                onStartService = { startConnectionService(manual = true) },
                onStopService = { stopConnectionService() },
                onInstallOnCar = { ip -> installOnCar(ip) },
                onOpenSettings = {
                    onSettingsFocusTargetChange(null)
                    navigation.navigate(Screen.Settings)
                },
                onOpenSamsungGuide = {
                    onSettingsFocusTargetChange(SettingsFocusTarget.SAMSUNG_GUIDE)
                    navigation.navigate(Screen.Settings)
                },
                onDismissInstallStatus = { ConnectionService.clearInstallStatus() },
                onShareLogs = { shareActionController.shareLogs() },
                onShareCarApk = { shareActionController.shareCarApk() },
                isSharingLogs = isSharingLogs,
                isSharingCarApk = isSharingCarApk,
                samsungWarningDismissed = samsungWarningDismissed,
                onDismissSamsungWarning = {
                    samsungWarningDismissed = true
                    appPrefs.edit().putBoolean(KEY_SAMSUNG_WARNING_DISMISSED, true).apply()
                },
                onHidePhoneScreen = {
                    ConnectionService.setPhoneScreenHidden(this@MainActivity, hidden = true)
                },
                onKeepPhoneScreenVisible = {
                    ConnectionService.holdPhoneScreenVisible(this@MainActivity)
                },
            )
        }
    }

    @Composable
    private fun rememberNotificationRecoveryAction(): () -> Unit {
        var promptAttempted by rememberSaveable { mutableStateOf(false) }
        var permanentlyDenied by rememberSaveable { mutableStateOf(false) }
        var promptStartedAt by remember { mutableLongStateOf(0L) }
        val launcher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
                if (!shouldShowRationale) {
                    permanentlyDenied = true
                    if (SystemClock.elapsedRealtime() - promptStartedAt < INSTANT_DENIAL_THRESHOLD_MS) {
                        PermissionIntents.openNotificationSettings(this@MainActivity)
                    }
                }
            }
        }
        return {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionChecker.hasNotificationPermission(this@MainActivity)
            ) {
                val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
                if (permanentlyDenied || (promptAttempted && !shouldShowRationale)) {
                    PermissionIntents.openNotificationSettings(this@MainActivity)
                } else {
                    promptAttempted = true
                    promptStartedAt = SystemClock.elapsedRealtime()
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                PermissionIntents.openNotificationSettings(this@MainActivity)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(
            KEY_NAV_STACK,
            ArrayList(navigation.snapshot().map { it.routeKey }),
        )
    }

    override fun onResume() {
        super.onResume()
        // issue #391：启动/回前台自动检查更新（受 auto_check 偏好与 6h 冷却约束，
        // 已处于下载/待安装/安装中/等待权限时由状态机直接忽略）；若刚授完未知来源权限则自动续装。
        if (onboardingCompleted) {
            UpdateManager.onAppResumed()
            UpdateManager.checkForUpdate(force = false)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (ConnectionService.serviceState.value == com.dilinkauto.client.service.SessionState.STREAMING &&
            !ConnectionService.phoneScreenHidden.value
        ) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastRevealActivitySignalMs >= USER_INTERACTION_THROTTLE_MS) {
                lastRevealActivitySignalMs = now
                ConnectionService.notifyPhoneScreenUserActivity(this)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePhoneScreenIntent(intent)
    }

    /** issue #338：通知栏「Show / Hide phone screen」动作通过 PendingIntent 打开本页后落到这里。 */
    private fun handlePhoneScreenIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_SHOW_PHONE_SCREEN -> ConnectionService.setPhoneScreenHidden(this, hidden = false)
            ACTION_HIDE_PHONE_SCREEN -> ConnectionService.setPhoneScreenHidden(this, hidden = true)
            else -> return
        }
        // 动作只消费一次：避免 Activity 因配置变化/重建复用旧 Intent 时再次翻转遮罩。
        intent.action = null
    }

    /**
     * @param manual true = 用户手动点「开始」；false = App 自动拉起（onCreate /
     *   车机 USB ADB 拉起）。两者只在「未连接空闲多久退出」上不同，见 issue #306。
     */
    private fun startConnectionService(manual: Boolean = false) {
        userStopped = false
        val intent = Intent(this, ConnectionService::class.java).apply {
            action = ConnectionService.ACTION_START
            putExtra(ConnectionService.EXTRA_MANUAL_START, manual)
        }
        startForegroundService(intent)
    }

    private fun stopConnectionService() {
        userStopped = true
        val intent = Intent(this, ConnectionService::class.java).apply {
            action = ConnectionService.ACTION_STOP
        }
        startService(intent)
    }

    companion object {
        private const val PREFS_NAME = "dilinkauto_onboarding"
        private const val KEY_ONBOARDING_DONE = "has_completed_onboarding"
        private const val KEY_USER_STOPPED = "user_stopped_service"
        private const val KEY_SAMSUNG_WARNING_DISMISSED = "samsung_warning_dismissed"
        private const val KEY_NAV_STACK = "main_activity_nav_stack"
        private const val INSTANT_DENIAL_THRESHOLD_MS = 250L
        private const val USER_INTERACTION_THROTTLE_MS = 1_000L

        /** issue #338：通知栏「Show phone screen」→ 打开本页并撤掉遮罩。 */
        const val ACTION_SHOW_PHONE_SCREEN = "com.dilinkauto.client.action.SHOW_PHONE_SCREEN"

        /** issue #338：通知栏「Hide phone screen」→ 打开本页并重新盖上遮罩。 */
        const val ACTION_HIDE_PHONE_SCREEN = "com.dilinkauto.client.action.HIDE_PHONE_SCREEN"
    }
}

private fun Context.installOnCar(ip: String? = null) {
    val intent = Intent(this, ConnectionService::class.java).apply {
        action = ConnectionService.ACTION_INSTALL_CAR
        if (!ip.isNullOrBlank()) putExtra("car_ip", ip)
    }
    startService(intent)
}

private fun restoreNavigationStack(
    navigation: BackStack<MainActivity.Screen>,
    onboardingCompleted: Boolean,
    savedKeys: List<String>?,
) {
    if (!onboardingCompleted) {
        navigation.reset(MainActivity.Screen.Onboarding)
        return
    }
    val restored = savedKeys?.mapNotNull { MainActivity.Screen.fromRouteKey(it) }.orEmpty()
    if (!navigation.restore(restored)) {
        navigation.reset(MainActivity.Screen.Main)
    }
}
