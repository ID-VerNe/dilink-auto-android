package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.server.ui.nav.NavBarLayout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 手机端同步启动器顺序在主页网格与导航栏快捷入口的排序与兼容回落单测。
 */
class LauncherOrderSyncTest {

    private val apps = listOf(
        AppInfo("com.alpha.app", "Alpha", AppCategory.OTHER),
        AppInfo("com.beta.music", "Beta Music", AppCategory.MUSIC),
        AppInfo("com.gamma.maps", "Gamma Maps", AppCategory.NAVIGATION),
        AppInfo("com.delta.chat", "Delta Chat", AppCategory.COMMUNICATION),
    )

    @Test
    fun `orderAppsForHome honors phone synced order when non-empty`() {
        val synced = listOf("com.gamma.maps", "com.delta.chat", "com.beta.music")
        val ordered = orderAppsForHome(
            apps = apps,
            pinnedApps = setOf("com.alpha.app"),
            syncedOrder = synced,
        )
        assertEquals(
            listOf("com.gamma.maps", "com.delta.chat", "com.beta.music", "com.alpha.app"),
            ordered.map { it.packageName },
        )
    }

    @Test
    fun `orderAppsForHome falls back to car pinned apps when synced order is empty`() {
        val ordered = orderAppsForHome(
            apps = apps,
            pinnedApps = setOf("com.gamma.maps"),
            syncedOrder = emptyList(),
        )
        assertEquals(
            listOf("com.gamma.maps", "com.alpha.app", "com.beta.music", "com.delta.chat"),
            ordered.map { it.packageName },
        )
    }

    @Test
    fun `selectShortcuts uses phone synced order and excludes foreground app`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = apps,
            pinnedPackages = setOf("com.alpha.app"),
            recentPackages = listOf("com.alpha.app"),
            maxSlots = 3,
            foregroundPackage = "com.gamma.maps",
            syncedOrder = listOf("com.gamma.maps", "com.delta.chat", "com.beta.music"),
        )
        assertEquals(
            listOf("com.delta.chat", "com.beta.music", "com.alpha.app"),
            shortcuts.map { it.packageName },
        )
    }

    @Test
    fun `selectShortcuts falls back to car pinned apps when synced order is empty`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = apps,
            pinnedPackages = setOf("com.gamma.maps"),
            recentPackages = listOf("com.beta.music"),
            maxSlots = 3,
            foregroundPackage = null,
            syncedOrder = emptyList(),
        )
        assertEquals(
            listOf("com.gamma.maps", "com.beta.music"),
            shortcuts.map { it.packageName },
        )
    }
}
