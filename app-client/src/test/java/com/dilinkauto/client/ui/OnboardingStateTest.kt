package com.dilinkauto.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引导页步骤顺序、回退导航、下标钳制与防自动跳步状态机单测。
 */
class OnboardingStateTest {

    @Test
    fun `api 33 and above includes notifications step before car setup`() {
        val steps33 = onboardingStepIds(sdkInt = 33)
        val steps34 = onboardingStepIds(sdkInt = 34)

        val expected = listOf(
            OnboardingStepId.WELCOME,
            OnboardingStepId.ALL_FILES,
            OnboardingStepId.BATTERY,
            OnboardingStepId.ACCESSIBILITY,
            OnboardingStepId.NOTIFICATIONS,
            OnboardingStepId.CAR_SETUP,
            OnboardingStepId.DONE,
        )
        assertEquals(expected, steps33)
        assertEquals(expected, steps34)
        assertEquals(7, steps33.size)
        assertEquals(5, steps33.indexOf(OnboardingStepId.CAR_SETUP))
    }

    @Test
    fun `api 29 to 32 omits notifications step`() {
        val steps29 = onboardingStepIds(sdkInt = 29)
        val steps32 = onboardingStepIds(sdkInt = 32)

        val expected = listOf(
            OnboardingStepId.WELCOME,
            OnboardingStepId.ALL_FILES,
            OnboardingStepId.BATTERY,
            OnboardingStepId.ACCESSIBILITY,
            OnboardingStepId.CAR_SETUP,
            OnboardingStepId.DONE,
        )
        assertEquals(expected, steps29)
        assertEquals(expected, steps32)
        assertFalse(steps32.contains(OnboardingStepId.NOTIFICATIONS))
        assertEquals(6, steps32.size)
        assertEquals(4, steps32.indexOf(OnboardingStepId.CAR_SETUP))
    }

    @Test
    fun `previous decrements step down to zero and stops at lower bound`() {
        val state = OnboardingState(initialStep = 2)

        assertTrue(state.previous())
        assertEquals(1, state.currentStep)
        assertTrue(state.suppressAutoAdvance)

        assertTrue(state.previous())
        assertEquals(0, state.currentStep)
        assertTrue(state.suppressAutoAdvance)

        assertFalse(state.previous())
        assertEquals(0, state.currentStep)
    }

    @Test
    fun `next advances up to lastStepIndex and clears suppressAutoAdvance`() {
        val state = OnboardingState(initialStep = 2, initialSuppressAutoAdvance = true)

        state.next(lastStepIndex = 3)
        assertEquals(3, state.currentStep)
        assertFalse(state.suppressAutoAdvance)

        state.next(lastStepIndex = 3)
        assertEquals(3, state.currentStep)
    }

    @Test
    fun `clampStep keeps restored step within valid bounds`() {
        val tooHigh = OnboardingState(initialStep = 6)
        tooHigh.clampStep(lastStepIndex = 5)
        assertEquals(5, tooHigh.currentStep)

        val negativeInit = OnboardingState(initialStep = -3)
        assertEquals(0, negativeInit.currentStep)
        negativeInit.clampStep(lastStepIndex = 5)
        assertEquals(0, negativeInit.currentStep)
    }

    @Test
    fun `shouldAutoAdvance only fires for granted permission steps when not suppressed`() {
        val state = OnboardingState(initialStep = 2)

        assertTrue(state.shouldAutoAdvance(OnboardingStepId.ALL_FILES, isGranted = true))
        assertTrue(state.shouldAutoAdvance(OnboardingStepId.BATTERY, isGranted = true))
        assertTrue(state.shouldAutoAdvance(OnboardingStepId.ACCESSIBILITY, isGranted = true))
        assertTrue(state.shouldAutoAdvance(OnboardingStepId.NOTIFICATIONS, isGranted = true))

        assertFalse(state.shouldAutoAdvance(OnboardingStepId.BATTERY, isGranted = false))
        assertFalse(state.shouldAutoAdvance(OnboardingStepId.WELCOME, isGranted = true))
        assertFalse(state.shouldAutoAdvance(OnboardingStepId.CAR_SETUP, isGranted = true))
        assertFalse(state.shouldAutoAdvance(OnboardingStepId.DONE, isGranted = true))

        // 回退后抑制自动前进，避免用户退回已授权步骤后又被立刻跳走
        assertTrue(state.previous())
        assertFalse(state.shouldAutoAdvance(OnboardingStepId.ALL_FILES, isGranted = true))

        // 用户主动点击授权后重新允许自动前进
        state.allowAutoAdvance()
        assertTrue(state.shouldAutoAdvance(OnboardingStepId.ALL_FILES, isGranted = true))
    }
}
