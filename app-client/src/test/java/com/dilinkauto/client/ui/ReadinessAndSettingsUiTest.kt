package com.dilinkauto.client.ui

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.R
import com.dilinkauto.client.ShizukuManager
import com.dilinkauto.protocol.AppPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ReadinessAndSettingsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun res(id: Int): String = context().getString(id)

    @After
    fun tearDown() {
        ShadowBuild.reset()
    }

    @Test
    fun mainScreenShowsPermissionsNeededBannerWhenBatteryMissing() {
        val ctx = context()
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(ctx.packageName, false)

        var settingsOpened = 0
        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = { settingsOpened++ },
                    onShareLogs = {},
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.readiness_permissions_needed_title)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(res(R.string.action_settings_attention)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.readiness_fix_in_settings)).performClick()
        assertEquals(1, settingsOpened)
    }

    @Test
    fun mainScreenHidesPermissionsNeededBannerWhenBatteryGranted() {
        val ctx = context()
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(ctx.packageName, true)

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = {},
                    onShareLogs = {},
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.readiness_permissions_needed_title)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(res(R.string.action_settings)).assertIsDisplayed()
    }

    @Test
    fun mainScreenSamsungGuideButtonInvokesSamsungGuideCallback() {
        ShadowBuild.setManufacturer("samsung")
        var settingsOpened = 0
        var samsungGuideOpened = 0

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = { settingsOpened++ },
                    onOpenSamsungGuide = { samsungGuideOpened++ },
                    onShareLogs = {},
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.samsung_settings_guide)).performClick()
        assertEquals(1, samsungGuideOpened)
        assertEquals(0, settingsOpened)
    }

    @Test
    @Config(qualifiers = "w412dp-h1000dp")
    fun settingsScreenExpandsSamsungSetupGuideWhenFocused() {
        ShadowBuild.setManufacturer("samsung")

        composeRule.setContent {
            DiLinkAutoTheme {
                Box(Modifier.size(width = 412.dp, height = 1000.dp)) {
                    SettingsScreen(
                        onBack = {},
                        onOpenBatteryExemption = {},
                        onOpenDeveloperOptions = {},
                        onOpenAllowlist = {},
                        focusTarget = SettingsFocusTarget.SAMSUNG_GUIDE,
                    )
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.samsung_settings_guide)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.samsung_guide_step_autoblocker_title)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.samsung_guide_step_battery_title)).assertIsDisplayed()
        composeRule.onNodeWithText("All Files Access").assertDoesNotExist()
        composeRule.onNodeWithText("Accessibility Service").assertDoesNotExist()
    }

    @Test
    fun settingsScreenShowsNotificationsRowAndInvokesCallbackWhenEnabled() {
        var notificationsClicked = 0

        composeRule.setContent {
            DiLinkAutoTheme {
                SettingsScreen(
                    onBack = {},
                    onOpenBatteryExemption = {},
                    onOpenDeveloperOptions = {},
                    onOpenAllowlist = {},
                    onOpenNotifications = { notificationsClicked++ },
                    showNotificationsRow = true,
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.perm_notifications)).assertIsDisplayed().performClick()
        assertEquals(1, notificationsClicked)
    }

    @Test
    fun mainScreenSamsungWarningUsesDismissLabelAndHidesWhenDismissed() {
        ShadowBuild.setManufacturer("samsung")
        var dismissClicks = 0

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = {},
                    onShareLogs = {},
                    samsungWarningDismissed = false,
                    onDismissSamsungWarning = { dismissClicks++ },
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.samsung_warning_title)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.updates_dismiss_btn)).assertIsDisplayed().performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun mainScreenHidesSamsungWarningWhenAlreadyDismissed() {
        ShadowBuild.setManufacturer("samsung")

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = {},
                    onShareLogs = {},
                    samsungWarningDismissed = true,
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.samsung_warning_title)).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h1000dp")
    fun shareButtonsDisableAndShowPreparingWhenActive() {
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = {},
                    onShareLogs = {},
                    isSharingLogs = true,
                    isSharingCarApk = true,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(100)

        val preparingNodes = composeRule.onAllNodesWithText(res(R.string.share_preparing))
        assertEquals(2, preparingNodes.fetchSemanticsNodes().size)
        composeRule.onAllNodes(hasText(res(R.string.share_preparing)))[0].assertIsNotEnabled()
        composeRule.onAllNodes(hasText(res(R.string.share_preparing)))[1].assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "w412dp-h1200dp")
    fun settingsScreenTogglesPhoneScreenAutoHidePreference() {
        val prefs = context().getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(AppPrefs.PHONE_SCREEN_AUTO_HIDE).commit()

        composeRule.setContent {
            DiLinkAutoTheme {
                Box(Modifier.size(width = 412.dp, height = 1200.dp)) {
                    SettingsScreen(
                        onBack = {},
                        onOpenBatteryExemption = {},
                        onOpenDeveloperOptions = {},
                        onOpenAllowlist = {},
                    )
                }
            }
        }

        val toggleNode = composeRule.onNodeWithText(res(R.string.phone_screen_auto_hide_title))
        toggleNode.performScrollTo()
        toggleNode.assertIsDisplayed().performClick()
        assertFalse(prefs.getBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, true))

        toggleNode.performClick()
        assertTrue(prefs.getBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, false))
    }

    @Test
    fun settingsScreenDoesNotPollWhileIdleAndRefreshesOnResume() {
        val ctx = context()
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val shadowPm = Shadows.shadowOf(pm)
        shadowPm.setIgnoringBatteryOptimizations(ctx.packageName, false)

        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        composeRule.runOnUiThread {
            fakeOwner.registry.currentState = Lifecycle.State.CREATED
        }

        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides fakeOwner) {
                    SettingsScreen(
                        onBack = {},
                        onOpenBatteryExemption = {},
                        onOpenDeveloperOptions = {},
                        onOpenAllowlist = {},
                    )
                }
            }
        }

        // 首次刷新完成后应显示电池优化未授权文案
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText(res(R.string.perm_battery_granted)))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 空闲期间即使底层权限变化并推进时钟，也不应轮询刷新
        shadowPm.setIgnoringBatteryOptimizations(ctx.packageName, true)
        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.perm_battery_granted)).assertIsDisplayed()

        // 触发 ON_RESUME 后应立即在后台刷新并更新 UI
        composeRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText(res(R.string.perm_battery_granted)))
                .fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun settingsScreenUpdatesShizukuRowReactivelyFromManagerEvents() {
        val ctx = context()
        val shadowPm = Shadows.shadowOf(ctx.packageManager)
        val originalProvider = ShizukuManager.permissionStatusProvider
        try {
            shadowPm.installPackage(PackageInfo().apply { packageName = ShizukuNav.SHIZUKU_PACKAGE })
            ShizukuManager.permissionStatusProvider = { false }

            composeRule.setContent {
                DiLinkAutoTheme {
                    SettingsScreen(
                        onBack = {},
                        onOpenBatteryExemption = {},
                        onOpenDeveloperOptions = {},
                        onOpenAllowlist = {},
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodes(hasText(res(R.string.perm_shizuku_needs_permission)))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // 模拟权限回调授予 -> 无需轮询或 ON_RESUME，UI 直接响应 StateFlow
            ShizukuManager.onRequestPermissionResult(0, PackageManager.PERMISSION_GRANTED)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodes(hasText(res(R.string.perm_shizuku_available)))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // 模拟 Binder 断开 -> UI 直接回退到待授权
            ShizukuManager.onBinderDead()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodes(hasText(res(R.string.perm_shizuku_needs_permission)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            shadowPm.removePackage(ShizukuNav.SHIZUKU_PACKAGE)
            ShizukuManager.permissionStatusProvider = originalProvider
            ShizukuManager.refreshInstallStatus(ctx)
        }
    }
}
