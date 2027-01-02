package com.dilinkauto.client.ui

import com.dilinkauto.client.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 顶层返回栈（issue #68）。
 *
 * 钉住三条路径：设置 -> 车机 APP -> 返回 = 设置；设置 -> 返回 = 主界面；
 * 主界面栈空时 back() 返回 false（交给 Activity 默认 finish）。
 */
class BackStackTest {

    @Test
    fun `settings then allowlist returns to settings`() {
        val nav = BackStack("main")

        nav.navigate("settings")
        nav.navigate("allowlist")

        assertTrue(nav.back())
        assertEquals("settings", nav.current)
    }

    @Test
    fun `settings returns to main`() {
        val nav = BackStack("main")

        nav.navigate("settings")

        assertTrue(nav.back())
        assertEquals("main", nav.current)
    }

    @Test
    fun `main has empty history and back does nothing`() {
        val nav = BackStack("main")

        assertFalse(nav.back())
        assertEquals("main", nav.current)
    }

    @Test
    fun `reset clears history and changes current`() {
        val nav = BackStack("main")

        nav.navigate("settings")
        nav.reset("main")

        assertFalse(nav.back())
        assertEquals("main", nav.current)
    }

    @Test
    fun `navigating to the current screen does not grow history`() {
        val nav = BackStack("main")

        nav.navigate("main")
        assertFalse(nav.back())
    }

    @Test
    fun `snapshot and restore round-trip preserves full history and current`() {
        val original = BackStack("main")
        original.navigate("settings")
        original.navigate("allowlist")

        val snap = original.snapshot()
        assertEquals(listOf("main", "settings", "allowlist"), snap)

        val restored = BackStack("onboarding")
        assertTrue(restored.restore(snap))
        assertEquals("allowlist", restored.current)
        assertTrue(restored.back())
        assertEquals("settings", restored.current)
        assertTrue(restored.back())
        assertEquals("main", restored.current)
        assertFalse(restored.back())
    }

    @Test
    fun `restore with single entry resets history cleanly`() {
        val nav = BackStack("main")
        nav.navigate("settings")

        assertTrue(nav.restore(listOf("onboarding")))
        assertEquals("onboarding", nav.current)
        assertFalse(nav.back())
    }

    @Test
    fun `restore with empty list leaves existing stack unchanged`() {
        val nav = BackStack("main")
        nav.navigate("settings")

        assertFalse(nav.restore(emptyList()))
        assertEquals("settings", nav.current)
        assertTrue(nav.back())
        assertEquals("main", nav.current)
    }

    @Test
    fun `MainActivity Screen route keys round-trip and ignore unknown keys`() {
        val allScreens = listOf(
            MainActivity.Screen.Onboarding,
            MainActivity.Screen.Main,
            MainActivity.Screen.Settings,
            MainActivity.Screen.Allowlist,
        )
        for (screen in allScreens) {
            assertEquals(screen, MainActivity.Screen.fromRouteKey(screen.routeKey))
        }
        assertNull(MainActivity.Screen.fromRouteKey("unknown_route"))
        assertNull(MainActivity.Screen.fromRouteKey(""))
    }
}
