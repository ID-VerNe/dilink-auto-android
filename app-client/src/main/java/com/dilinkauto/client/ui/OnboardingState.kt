package com.dilinkauto.client.ui

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 引导向导步骤标识，避免因 Android 版本差异（如 API 33+ 通知步骤）导致硬编码下标错位。 */
enum class OnboardingStepKind {
    WELCOME,
    ALL_FILES,
    BATTERY,
    NOTIFICATIONS,
    ACCESSIBILITY,
    CAR_SETUP,
    DONE
}

/**
 * Step + permission-polling state for [OnboardingScreen] (audit R3-SRP-05).
 *
 * Owns which step is showing, the permission re-check trigger, and the
 * post-settings polling loop so the screen keeps only string/icon wiring and
 * rendering. Saveable — a rotation keeps the user's place in the flow.
 */
@Stable
class OnboardingState {

    var currentStep by mutableIntStateOf(0)
        private set

    /** Bumped whenever permissions may have changed; drives re-reads + auto-advance. */
    var refreshKey by mutableIntStateOf(0)
        private set

    /** 标记当前是否刚执行过回退，避免回到已授权步骤时被自动跳转立即弹回下一步。 */
    var navigatedBack by mutableStateOf(false)
        private set

    /** 是否可回退到上一步（欢迎页为第 0 步，不拦截系统返回）。 */
    val canGoBack: Boolean
        get() = currentStep > 0

    fun next() {
        navigatedBack = false
        currentStep++
    }

    /** 回退到上一步；处于第 0 步时保持不变。 */
    fun previous() {
        if (currentStep > 0) {
            navigatedBack = true
            currentStep--
        }
    }

    /** Call from the ON_RESUME observer — re-check permissions instantly. */
    fun recheckPermissions() {
        navigatedBack = false
        refreshKey++
    }

    /**
     * After sending the user to a settings screen, poll the step's permission
     * (up to ~9s) and bump [refreshKey] as soon as it is granted. Polls the
     * system API directly so it bypasses any caching.
     */
    fun pollPermission(context: Context, scope: CoroutineScope, stepKind: OnboardingStepKind) {
        scope.launch {
            for (i in 0..30) {
                delay(300)
                val granted = when (stepKind) {
                    OnboardingStepKind.ALL_FILES -> PermissionChecker.hasAllFilesAccess()
                    OnboardingStepKind.BATTERY -> PermissionChecker.hasBatteryExemption(context, context.packageName)
                    OnboardingStepKind.NOTIFICATIONS -> PermissionChecker.hasNotifications(context)
                    OnboardingStepKind.ACCESSIBILITY -> PermissionChecker.hasAccessibility(context, context.packageName)
                    else -> true
                }
                if (granted) {
                    navigatedBack = false
                    refreshKey++
                    break
                }
            }
        }
    }

    companion object {
        val Saver: Saver<OnboardingState, Any> = listSaver(
            save = { listOf(it.currentStep, it.refreshKey) },
            restore = { OnboardingState().apply { currentStep = it[0]; refreshKey = it[1] } }
        )
    }
}
