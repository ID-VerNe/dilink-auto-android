package com.dilinkauto.client.ui

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 引导页稳定步骤标识，避免按硬编码下标判断车机安装步或权限步。
 */
internal enum class OnboardingStepId {
    WELCOME,
    ALL_FILES,
    BATTERY,
    ACCESSIBILITY,
    NOTIFICATIONS,
    CAR_SETUP,
    DONE,
    ;

    /** 是否为可自动前进的运行时/系统权限步骤。 */
    val isPermissionStep: Boolean
        get() = this == ALL_FILES || this == BATTERY || this == ACCESSIBILITY || this == NOTIFICATIONS
}

/**
 * 根据系统 API 级别生成引导步骤序列：
 * Android 13+（API 33+）包含通知权限步（共 7 步），Android 10-12 跳过该步（共 6 步）。
 */
internal fun onboardingStepIds(sdkInt: Int = Build.VERSION.SDK_INT): List<OnboardingStepId> =
    buildList {
        add(OnboardingStepId.WELCOME)
        add(OnboardingStepId.ALL_FILES)
        add(OnboardingStepId.BATTERY)
        add(OnboardingStepId.ACCESSIBILITY)
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(OnboardingStepId.NOTIFICATIONS)
        }
        add(OnboardingStepId.CAR_SETUP)
        add(OnboardingStepId.DONE)
    }

/**
 * 引导页步骤与权限轮询状态（audit R3-SRP-05）。
 *
 * 负责当前步骤、前进/后退、状态恢复越界钳制、防回退后自动跳步以及设置页返回后的轮询。
 */
@Stable
internal class OnboardingState(
    initialStep: Int = 0,
    initialRefreshKey: Int = 0,
    initialSuppressAutoAdvance: Boolean = false,
) {

    var currentStep by mutableIntStateOf(initialStep.coerceAtLeast(0))
        private set

    /** 权限状态可能变化时递增，驱动界面重新读取权限并触发自动前进检查。 */
    var refreshKey by mutableIntStateOf(initialRefreshKey)
        private set

    /**
     * 用户主动回退后置为 true，防止已授权的权限步骤立刻再次自动向前跳走；
     * 用户主动前进或点击当前步骤的授权按钮后清除。
     */
    var suppressAutoAdvance by mutableStateOf(initialSuppressAutoAdvance)
        private set

    private var pollJob: Job? = null

    /** 前进一步，并按 [lastStepIndex] 钳制上界。 */
    fun next(lastStepIndex: Int) {
        pollJob?.cancel()
        pollJob = null
        suppressAutoAdvance = false
        currentStep = (currentStep + 1).coerceAtMost(lastStepIndex.coerceAtLeast(0))
    }

    /** 回退一步；已在第 0 步时返回 false，由系统返回处理退出应用。 */
    fun previous(): Boolean {
        if (currentStep <= 0) return false
        pollJob?.cancel()
        pollJob = null
        currentStep--
        suppressAutoAdvance = true
        return true
    }

    /** 在配置变更或步骤数变化后安全钳制当前步骤下标。 */
    fun clampStep(lastStepIndex: Int) {
        val clamped = currentStep.coerceIn(0, lastStepIndex.coerceAtLeast(0))
        if (clamped != currentStep) {
            currentStep = clamped
        }
    }

    /** 用户在当前权限步骤主动发起授权时调用，允许授权完成后自动前进。 */
    fun allowAutoAdvance() {
        suppressAutoAdvance = false
    }

    /** 判断当前步骤是否应自动前进：仅限已授权权限步，且未被回退抑制。 */
    fun shouldAutoAdvance(stepId: OnboardingStepId, isGranted: Boolean): Boolean =
        stepId.isPermissionStep && isGranted && !suppressAutoAdvance

    /** 在 ON_RESUME 回调中调用，立即刷新权限状态。 */
    fun recheckPermissions() {
        refreshKey++
    }

    /**
     * 跳转系统设置页后轮询权限（最长约 9s），授权生效后立即递增 [refreshKey]。
     */
    fun pollPermission(context: Context, scope: CoroutineScope, stepId: OnboardingStepId) {
        suppressAutoAdvance = false
        pollJob?.cancel()
        pollJob = scope.launch {
            var attempt = 0
            while (attempt <= 30) {
                attempt++
                delay(300)
                val granted = when (stepId) {
                    OnboardingStepId.ALL_FILES -> PermissionChecker.hasAllFilesAccess()
                    OnboardingStepId.BATTERY -> PermissionChecker.hasBatteryExemption(context, context.packageName)
                    OnboardingStepId.ACCESSIBILITY -> PermissionChecker.hasAccessibility(context, context.packageName)
                    OnboardingStepId.NOTIFICATIONS -> PermissionChecker.hasNotificationPermission(context)
                    else -> true
                }
                if (granted) {
                    refreshKey++
                    break
                }
            }
        }
    }

    companion object {
        val Saver: Saver<OnboardingState, Any> = listSaver(
            save = { listOf(it.currentStep, it.refreshKey, it.suppressAutoAdvance) },
            restore = {
                val restoredStep = (it.getOrNull(0) as? Int ?: 0).coerceAtLeast(0)
                val restoredRefresh = it.getOrNull(1) as? Int ?: 0
                val restoredSuppress = it.getOrNull(2) as? Boolean ?: false
                OnboardingState(
                    initialStep = restoredStep,
                    initialRefreshKey = restoredRefresh,
                    initialSuppressAutoAdvance = restoredSuppress,
                )
            },
        )
    }
}
