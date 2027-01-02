package com.dilinkauto.client.ui

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color

private const val AMBER_CARD_BG_HEX = 0xFF2A1F12
private const val AMBER_ACCENT_HEX = 0xFFFFA726
private const val AMBER_BORDER_HEX = 0x4DFFA726
private const val AMBER_CONTROL_BORDER_HEX = 0xFF9A681C
private const val AMBER_PROGRESS_FILL_HEX = 0xFFFFD54F
private const val MUTED_SUBTITLE_HEX = 0xFFB0BEC5

internal object ReadinessColors {
    val CardBackground = Color(AMBER_CARD_BG_HEX)
    val AmberAccent = Color(AMBER_ACCENT_HEX)
    val AmberBorder = Color(AMBER_BORDER_HEX)
    val AmberControlBorder = Color(AMBER_CONTROL_BORDER_HEX)
    val AmberProgressFill = Color(AMBER_PROGRESS_FILL_HEX)
    val MutedSubtitle = Color(MUTED_SUBTITLE_HEX)
}

/**
 * Primary active runtime permissions required for reliable streaming and
 * visible foreground controls on [MainScreen].
 */
enum class RequiredPermission {
    BATTERY,
    NOTIFICATIONS,
}

/**
 * Optional focus target passed from [MainScreen] into [SettingsScreen].
 */
enum class SettingsFocusTarget {
    SAMSUNG_GUIDE,
}

/**
 * Snapshot of active permission readiness for [MainScreen].
 */
data class ReadinessSummary(
    val missingPermissions: List<RequiredPermission>,
) {
    val missingCount: Int get() = missingPermissions.size
    val hasMissingPermissions: Boolean get() = missingPermissions.isNotEmpty()
    val isReady: Boolean get() = missingPermissions.isEmpty()

    companion object {
        fun evaluate(
            hasBatteryExemption: Boolean,
            hasNotificationPermission: Boolean,
        ): ReadinessSummary {
            val missing = buildList {
                if (!hasBatteryExemption) add(RequiredPermission.BATTERY)
                if (!hasNotificationPermission) add(RequiredPermission.NOTIFICATIONS)
            }
            return ReadinessSummary(missing)
        }

        fun check(context: Context, pkg: String = context.packageName): ReadinessSummary =
            evaluate(
                hasBatteryExemption = PermissionChecker.hasBatteryExemption(context, pkg),
                hasNotificationPermission = PermissionChecker.hasNotificationPermission(context),
            )
    }
}

internal fun isSamsungDevice(): Boolean =
    Build.MANUFACTURER.equals("samsung", ignoreCase = true)
