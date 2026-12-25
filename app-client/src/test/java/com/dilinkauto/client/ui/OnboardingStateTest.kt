package com.dilinkauto.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OnboardingState] 步进与回退状态机单测。
 */
class OnboardingStateTest {

    @Test
    fun `initial step cannot go back`() {
        val state = OnboardingState()
        assertEquals(0, state.currentStep)
        assertFalse(state.canGoBack)
        assertFalse(state.navigatedBack)

        state.previous()
        assertEquals(0, state.currentStep)
        assertFalse(state.canGoBack)
        assertFalse(state.navigatedBack)
    }

    @Test
    fun `next and previous transition steps and update canGoBack`() {
        val state = OnboardingState()
        state.next()
        state.next()
        assertEquals(2, state.currentStep)
        assertTrue(state.canGoBack)
        assertFalse(state.navigatedBack)

        state.previous()
        assertEquals(1, state.currentStep)
        assertTrue(state.canGoBack)
        assertTrue(state.navigatedBack)

        state.previous()
        assertEquals(0, state.currentStep)
        assertFalse(state.canGoBack)
        assertTrue(state.navigatedBack)
    }

    @Test
    fun `next and recheckPermissions clear navigatedBack flag`() {
        val state = OnboardingState()
        state.next()
        state.previous()
        assertTrue(state.navigatedBack)

        state.recheckPermissions()
        assertFalse(state.navigatedBack)
        assertEquals(1, state.refreshKey)

        state.next()
        state.previous()
        assertTrue(state.navigatedBack)

        state.next()
        assertFalse(state.navigatedBack)
    }
}
