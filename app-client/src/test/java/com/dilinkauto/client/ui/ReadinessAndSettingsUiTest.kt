package com.dilinkauto.client.ui

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.R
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
        composeRule.mainClock.autoAdvance = false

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
        composeRule.mainClock.advanceTimeBy(100)

        composeRule.onNodeWithText(res(R.string.samsung_settings_guide)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.samsung_guide_step_autoblocker_title)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.samsung_guide_step_battery_title)).assertIsDisplayed()
        composeRule.onNodeWithText("All Files Access").assertDoesNotExist()
        composeRule.onNodeWithText("Accessibility Service").assertDoesNotExist()
    }

    @Test
    fun settingsScreenShowsNotificationsRowAndInvokesCallbackWhenEnabled() {
        composeRule.mainClock.autoAdvance = false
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
        composeRule.mainClock.advanceTimeBy(100)

        composeRule.onNodeWithText(res(R.string.perm_notifications)).assertIsDisplayed().performClick()
        assertEquals(1, notificationsClicked)
    }

    @Test
    @Config(qualifiers = "w412dp-h1200dp")
    fun settingsScreenTogglesPhoneScreenAutoHidePreference() {
        val prefs = context().getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(AppPrefs.PHONE_SCREEN_AUTO_HIDE).commit()
        composeRule.mainClock.autoAdvance = false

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
        composeRule.mainClock.advanceTimeBy(100)

        val toggleNode = composeRule.onNodeWithText(res(R.string.phone_screen_auto_hide_title))
        toggleNode.performScrollTo()
        composeRule.mainClock.advanceTimeBy(100)
        toggleNode.assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(100)
        assertFalse(prefs.getBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, true))

        toggleNode.performClick()
        composeRule.mainClock.advanceTimeBy(100)
        assertTrue(prefs.getBoolean(AppPrefs.PHONE_SCREEN_AUTO_HIDE, false))
    }
}
