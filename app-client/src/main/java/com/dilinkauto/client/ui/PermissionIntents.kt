package com.dilinkauto.client.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.dilinkauto.client.FileLog

/**
 * System-settings intents used by both the onboarding flow and the settings
 * menu (audit R3-DRY-07 / R3-SRP-09): the Intent construction was duplicated
 * between MainActivity and OnboardingScreen.
 *
 * "Is it already granted / is the SDK new enough" guards stay at the call
 * site; these helpers only launch the intent and report whether it launched.
 */
object PermissionIntents {

    /**
     * 打开「所有文件访问权限」（API 30+）：优先跳转本应用专属页，定制 ROM 不支持时回落到通用列表。
     */
    fun openAllFilesAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = android.net.Uri.parse("package:${context.packageName}")
                }
            )
            true
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                true
            } catch (e: Exception) {
                FileLog.w("PermissionIntents", "All-files access request failed: ${e.message}")
                false
            }
        }
    }

    /** 打开本应用的「应用信息」页（如 Android 13+ 侧载包开启受限设置）。 */
    fun openAppDetailsSettings(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:${context.packageName}")
                }
            )
            true
        } catch (e: Exception) {
            FileLog.w("PermissionIntents", "App details settings request failed: ${e.message}")
            false
        }
    }

    /** 打开本应用的通知设置页，失败时回落到应用信息页。 */
    fun openNotificationSettings(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            )
            true
        } catch (_: Exception) {
            openAppDetailsSettings(context)
        }
    }

    /** Open the battery-optimization exemption request for this package. */
    fun openBatteryExemption(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = android.net.Uri.parse("package:${context.packageName}")
                }
            )
            true
        } catch (e: Exception) {
            FileLog.w("PermissionIntents", "Battery exemption request failed: ${e.message}")
            false
        }
    }

    /** Open the accessibility settings list. */
    fun openAccessibilitySettings(context: Context): Boolean {
        return try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            true
        } catch (e: Exception) {
            FileLog.w("PermissionIntents", "Accessibility settings request failed: ${e.message}")
            false
        }
    }

    /** Open developer options, falling back to the raw settings action. */
    fun openDeveloperOptions(context: Context): Boolean {
        return try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            true
        } catch (_: Exception) {
            try {
                context.startActivity(Intent("com.android.settings.APPLICATION_DEVELOPMENT_SETTINGS"))
                true
            } catch (e: Exception) {
                FileLog.w("PermissionIntents", "Developer options request failed: ${e.message}")
                false
            }
        }
    }
}
