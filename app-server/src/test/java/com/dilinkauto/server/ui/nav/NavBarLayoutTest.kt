package com.dilinkauto.server.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导航栏动作集合的回归钉子（issue #152-PA）。
 *
 * UI 层是 Compose，本模块没有 Compose 测试基建；把「有哪些键 / 什么顺序 / 什么时候可用」
 * 收敛到 [NavBarLayout] 后，这几条约束就能像 `ShellChromeTest` 一样在 JVM 上钉死：
 * 谁想把「最近」键删掉、改顺序，或让它绕开连接状态闸门，都必须先改这个 API 并让本测试红。
 */
class NavBarLayoutTest {

    @Test
    fun `横屏左栏顺序为 Home Back Recent Eject`() {
        assertEquals(
            listOf(NavAction.Home, NavAction.Back, NavAction.Recent, NavAction.Eject),
            NavBarLayout.actions(reverse = false),
        )
    }

    @Test
    fun `竖屏底栏顺序是左栏的严格镜像`() {
        val rail = NavBarLayout.actions(reverse = false)
        assertEquals(rail.reversed(), NavBarLayout.actions(reverse = true))
    }

    @Test
    fun `导航栏共四个键且包含且仅包含一个最近键`() {
        val actions = NavBarLayout.actions(reverse = false)
        assertEquals(4, actions.size)
        assertEquals(1, actions.count { it == NavAction.Recent })
        // 四个键互不重复：漏键或多键都会让这里的去重数变化。
        assertEquals(actions.size, actions.toSet().size)
    }

    @Test
    fun `横竖屏动作集合相同只有顺序差异`() {
        assertEquals(
            NavBarLayout.actions(reverse = false).toSet(),
            NavBarLayout.actions(reverse = true).toSet(),
        )
    }

    @Test
    fun `未连接时只有最近键不可用`() {
        assertFalse(NavBarLayout.isEnabled(NavAction.Recent, connected = false))
        // Home / Back 维持 issue #152 之前的行为，Eject 必须能在重连中中止会话。
        assertTrue(NavBarLayout.isEnabled(NavAction.Home, connected = false))
        assertTrue(NavBarLayout.isEnabled(NavAction.Back, connected = false))
        assertTrue(NavBarLayout.isEnabled(NavAction.Eject, connected = false))
    }

    @Test
    fun `已连接时四个键都可用`() {
        for (action in NavBarLayout.actions(reverse = false)) {
            assertTrue("$action 应在已连接时可用", NavBarLayout.isEnabled(action, connected = true))
        }
    }

    // ─── issue #341：输入键并入导航栏，落在物理左侧且只在可用时出现 ───

    @Test
    fun `输入不可用时导航栏保持四个旧键且不含输入键`() {
        assertFalse(NavAction.Input in NavBarLayout.actions(reverse = false))
        assertFalse(NavAction.Input in NavBarLayout.actions(reverse = true))
        assertFalse(NavBarLayout.isEnabled(NavAction.Input, connected = true, inputAvailable = false))
    }

    @Test
    fun `输入可用时横屏左栏把输入键放在断开键之前`() {
        val rail = NavBarLayout.actions(reverse = false, inputAvailable = true)
        assertEquals(
            listOf(NavAction.Home, NavAction.Back, NavAction.Recent, NavAction.Input, NavAction.Eject),
            rail,
        )
        assertEquals(NavAction.Eject, rail.last())
        assertTrue(NavBarLayout.isEnabled(NavAction.Input, connected = true, inputAvailable = true))
    }

    @Test
    fun `未连接但输入可用时输入键仍可用且出现在动作集合里`() {
        // 输入键可用性只看 inputAvailable，不看 connected（issue #343 项 2）
        assertTrue(NavBarLayout.isEnabled(NavAction.Input, connected = false, inputAvailable = true))
        assertTrue(NavAction.Input in NavBarLayout.actions(reverse = false, inputAvailable = true))
        assertTrue(NavAction.Input in NavBarLayout.actions(reverse = true, inputAvailable = true))
    }

    @Test
    fun `输入可用时竖屏底栏最左槽位仍为断开键且紧邻输入键`() {
        val portrait = NavBarLayout.actions(reverse = true, inputAvailable = true)
        assertEquals(
            listOf(NavAction.Eject, NavAction.Input, NavAction.Recent, NavAction.Back, NavAction.Home),
            portrait,
        )
        assertEquals(NavAction.Eject, portrait.first())
    }

    @Test
    fun `输入可用时横竖屏键集合相同且仍为严格镜像`() {
        val rail = NavBarLayout.actions(reverse = false, inputAvailable = true)
        val bar = NavBarLayout.actions(reverse = true, inputAvailable = true)
        assertEquals(rail.reversed(), bar)
        assertEquals(rail.toSet(), bar.toSet())
        assertEquals(rail.size, rail.toSet().size)
    }

    @Test
    fun `333dp 车机横屏同时存在 5 个导航键与 44dp 空调 chip 时启用紧凑态且总高不溢出`() {
        assertTrue(
            NavBarLayout.useCompactRailButtons(
                screenHeightDp = 333,
                inputAvailable = true,
                hasClickableChip = true,
            ),
        )
        assertFalse(
            "4 键场景无需压缩导航键",
            NavBarLayout.useCompactRailButtons(
                screenHeightDp = 333,
                inputAvailable = false,
                hasClickableChip = true,
            ),
        )
        assertFalse(
            "高屏（>=360dp）无需压缩导航键",
            NavBarLayout.useCompactRailButtons(
                screenHeightDp = 400,
                inputAvailable = true,
                hasClickableChip = true,
            ),
        )
        val totalWith5Buttons = NavBarLayout.estimatedRailHeightDp(
            plainChipCount = 3,
            clickableChipCount = 1,
            inputAvailable = true,
            screenHeightDp = 333,
        )
        assertTrue(
            "5 键 + 3 展示 chip + 1 个 44dp 空调 chip 总高（${totalWith5Buttons}dp）不得超过 333dp",
            totalWith5Buttons <= 333,
        )
        val totalWith4Buttons = NavBarLayout.estimatedRailHeightDp(
            plainChipCount = 3,
            clickableChipCount = 1,
            inputAvailable = false,
            screenHeightDp = 333,
        )
        assertTrue(
            "4 键 + 3 展示 chip + 1 个 48dp 空调 chip 总高（${totalWith4Buttons}dp）不得超过 333dp",
            totalWith4Buttons <= 333,
        )
    }

    @Test
    fun `useCompactRailButtons 按 clickableChipCount 精确判断是否启用紧凑态`() {
        assertTrue(
            "clickableChipCount > 0 的重载在 333dp 5 键场景也必须启用紧凑态",
            NavBarLayout.useCompactRailButtons(
                screenHeightDp = 333,
                inputAvailable = true,
                clickableChipCount = 1,
            ),
        )
        assertFalse(
            "无 clickableChip 时即使 333dp 5 键也无需压缩按钮",
            NavBarLayout.useCompactRailButtons(
                screenHeightDp = 333,
                inputAvailable = true,
                clickableChipCount = 0,
            ),
        )
    }
}
