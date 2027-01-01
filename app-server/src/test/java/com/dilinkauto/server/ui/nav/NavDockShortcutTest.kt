package com.dilinkauto.server.ui.nav

import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 导航栏应用快捷入口与「最近」安全门禁的 JVM 单测。
 *
 * 覆盖：
 * 1. 会话内最近启动记录（置顶/去重/忽略空白）；
 * 2. 快捷入口选择优先级（置顶优先 + 最近启动补齐 + 按当前会话应用列表过滤 + 上限 3 槽）；
 * 3. 横屏左栏与竖屏底栏的自适应槽位计算（含 1280x800@2.4 约 333dp 紧凑屏与 450dp+ 标准屏，
 *    以及含/不含 Input 键），确保所有按键守住 48dp 触控下限且零裁切；
 * 4. 快捷入口连接态可用性与 `Recent` 安全门禁；
 * 5. `CarShell` / `HomeScreen` / `NavBarComponents` 的状态上提与接线契约。
 */
class NavDockShortcutTest {

    private fun app(pkg: String, name: String, category: AppCategory = AppCategory.OTHER) = AppInfo(
        packageName = pkg,
        appName = name,
        category = category,
        iconPng = ByteArray(0),
    )

    private val sampleApps = listOf(
        app("com.nav.maps", "高德地图", AppCategory.NAVIGATION),
        app("com.music.player", "QQ音乐", AppCategory.MUSIC),
        app("com.chat.msg", "微信", AppCategory.COMMUNICATION),
        app("com.podcast.fm", "小宇宙", AppCategory.MUSIC),
        app("com.browser.app", "浏览器", AppCategory.OTHER),
    )

    // ─── 最近启动记录 ───

    @Test
    fun `recordAppLaunch 将新启动应用置顶并去重`() {
        var recent = emptyList<String>()
        recent = NavBarLayout.recordAppLaunch(recent, "com.nav.maps")
        recent = NavBarLayout.recordAppLaunch(recent, "com.music.player")
        recent = NavBarLayout.recordAppLaunch(recent, "com.chat.msg")
        assertEquals(listOf("com.chat.msg", "com.music.player", "com.nav.maps"), recent)

        // 再次启动旧应用时提升到队首且不重复
        recent = NavBarLayout.recordAppLaunch(recent, "com.nav.maps")
        assertEquals(listOf("com.nav.maps", "com.chat.msg", "com.music.player"), recent)
    }

    @Test
    fun `recordAppLaunch 忽略空白包名`() {
        val initial = listOf("com.nav.maps")
        assertEquals(initial, NavBarLayout.recordAppLaunch(initial, ""))
        assertEquals(initial, NavBarLayout.recordAppLaunch(initial, "   "))
    }

    // ─── 快捷入口选择 ───

    @Test
    fun `selectShortcuts 置顶应用优先且剩余槽位由最近启动补齐`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = setOf("com.nav.maps"),
            recentPackages = listOf("com.chat.msg", "com.music.player", "com.podcast.fm"),
        )
        assertEquals(
            listOf("com.nav.maps", "com.chat.msg", "com.music.player"),
            shortcuts.map { it.packageName },
        )
        assertEquals(listOf(true, false, false), shortcuts.map { it.isPinned })
    }

    @Test
    fun `selectShortcuts 置顶与最近启动重叠时去重且不超过三个槽位`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = setOf("com.music.player", "com.nav.maps"),
            recentPackages = listOf("com.nav.maps", "com.chat.msg", "com.music.player", "com.podcast.fm"),
        )
        assertEquals(3, shortcuts.size)
        assertEquals(shortcuts.size, shortcuts.map { it.packageName }.toSet().size)
        // 两个置顶应用在前，最后一个由未置顶的最近启动应用补齐
        assertTrue(shortcuts[0].isPinned)
        assertTrue(shortcuts[1].isPinned)
        assertFalse(shortcuts[2].isPinned)
        assertEquals("com.chat.msg", shortcuts[2].packageName)
    }

    @Test
    fun `selectShortcuts 过滤不在当前会话应用列表中的包名`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = setOf("com.removed.app", "com.nav.maps"),
            recentPackages = listOf("com.ghost.app", "com.music.player"),
        )
        assertEquals(
            listOf("com.nav.maps", "com.music.player"),
            shortcuts.map { it.packageName },
        )
    }

    @Test
    fun `selectShortcuts 超过三个置顶应用时按名称稳定截断为三个`() {
        val alphaApps = listOf(
            app("pkg.d", "Delta"),
            app("pkg.b", "Beta"),
            app("pkg.a", "Alpha"),
            app("pkg.c", "Charlie"),
        )
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = alphaApps,
            pinnedPackages = setOf("pkg.d", "pkg.b", "pkg.a", "pkg.c"),
            recentPackages = emptyList(),
        )
        assertEquals(listOf("pkg.a", "pkg.b", "pkg.c"), shortcuts.map { it.packageName })
    }

    @Test
    fun `selectShortcuts 槽位上限为 0 或应用列表为空时返回空列表`() {
        assertTrue(
            NavBarLayout.selectShortcuts(
                apps = sampleApps,
                pinnedPackages = setOf("com.nav.maps"),
                recentPackages = listOf("com.music.player"),
                maxSlots = 0,
            ).isEmpty(),
        )
        assertTrue(
            NavBarLayout.selectShortcuts(
                apps = emptyList(),
                pinnedPackages = setOf("com.nav.maps"),
                recentPackages = listOf("com.music.player"),
            ).isEmpty(),
        )
    }

    @Test
    fun `selectShortcuts 前台应用在最近列表被跳过且后续最近补位`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = setOf("com.nav.maps"),
            recentPackages = listOf("com.chat.msg", "com.music.player", "com.podcast.fm"),
            foregroundPackage = "com.chat.msg",
        )
        assertEquals(
            listOf("com.nav.maps", "com.music.player", "com.podcast.fm"),
            shortcuts.map { it.packageName },
        )
    }

    @Test
    fun `selectShortcuts 前台应用同时置顶时也被跳过且其它置顶保留`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = setOf("com.chat.msg", "com.nav.maps", "com.music.player"),
            recentPackages = listOf("com.chat.msg", "com.podcast.fm"),
            foregroundPackage = "com.chat.msg",
        )
        assertEquals(
            listOf("com.music.player", "com.nav.maps", "com.podcast.fm"),
            shortcuts.map { it.packageName },
        )
        assertEquals(listOf(true, true, false), shortcuts.map { it.isPinned })
    }

    @Test
    fun `selectShortcuts 前台应用不消费槽位且无可用候选时不补其他应用`() {
        val shortcuts = NavBarLayout.selectShortcuts(
            apps = sampleApps,
            pinnedPackages = emptySet(),
            recentPackages = listOf("com.chat.msg"),
            maxSlots = 3,
            foregroundPackage = "com.chat.msg",
        )
        assertTrue("唯一的最近应用是当前前台时快捷槽应为空", shortcuts.isEmpty())
    }

    @Test
    fun `selectShortcuts 前台为 null 时行为与未传入一致`() {
        val args = Triple(
            sampleApps,
            setOf("com.nav.maps", "com.chat.msg"),
            listOf("com.chat.msg", "com.music.player", "com.podcast.fm"),
        )
        val baseline = NavBarLayout.selectShortcuts(args.first, args.second, args.third)
        val explicitNull = NavBarLayout.selectShortcuts(
            args.first,
            args.second,
            args.third,
            foregroundPackage = null,
        )
        assertEquals(baseline.map { it.packageName }, explicitNull.map { it.packageName })
        assertEquals(
            listOf("com.chat.msg", "com.nav.maps", "com.music.player"),
            explicitNull.map { it.packageName },
        )
    }

    // ─── 横屏左栏自适应槽位计算 ───

    @Test
    fun `紧凑横屏 333dp 含 3 chip 与 Input 时快捷槽位为 0 防止裁切`() {
        assertEquals(
            0,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                chipCount = 3,
                inputAvailable = true,
            ),
        )
    }

    @Test
    fun `紧凑横屏 333dp 含 3 chip 且无 Input 时可安全容纳 1 个快捷槽位`() {
        assertEquals(
            1,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                chipCount = 3,
                inputAvailable = false,
            ),
        )
    }

    @Test
    fun `紧凑横屏 333dp 含 4 chip（空调 chip 可见）时快捷槽位降为 0 防止裁切`() {
        assertEquals(
            0,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                chipCount = 4,
                inputAvailable = false,
            ),
        )
        assertEquals(
            0,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                chipCount = 4,
                inputAvailable = true,
            ),
        )
    }

    @Test
    fun `maxRailShortcutSlots 四参重载按普通 chip 与 48dp 可点 chip 分别扣减高度`() {
        // 333dp + 3 普通 + 1 可点空调 chip：无论是否含 Input 均不分配快捷槽，避免纵向溢出
        assertEquals(
            0,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                plainChipCount = 3,
                clickableChipCount = 1,
                inputAvailable = false,
            ),
        )
        assertEquals(
            0,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 333,
                plainChipCount = 3,
                clickableChipCount = 1,
                inputAvailable = true,
            ),
        )
        // 450dp + 3 普通 + 1 可点空调 chip：不含 Input 可容纳 2 槽，含 Input 可容纳 1 槽
        assertEquals(
            2,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 450,
                plainChipCount = 3,
                clickableChipCount = 1,
                inputAvailable = false,
            ),
        )
        assertEquals(
            1,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 450,
                plainChipCount = 3,
                clickableChipCount = 1,
                inputAvailable = true,
            ),
        )
    }

    @Test
    fun `标准横屏 450dp 以上可容纳 2 到 3 个快捷槽位`() {
        assertEquals(
            3,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 450,
                chipCount = 3,
                inputAvailable = false,
            ),
        )
        assertEquals(
            2,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 450,
                chipCount = 3,
                inputAvailable = true,
            ),
        )
        assertEquals(
            3,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 480,
                chipCount = 3,
                inputAvailable = true,
            ),
        )
        assertEquals(
            3,
            NavBarLayout.maxRailShortcutSlots(
                availableHeightDp = 540,
                chipCount = 4,
                inputAvailable = true,
            ),
        )
    }

    @Test
    fun `横屏左栏所有渲染槽位均满足 48dp 触控下限且总高不超出视口`() {
        for (height in 300..600 step 15) {
            for (chips in 0..4) {
                for (input in listOf(false, true)) {
                    val slots = NavBarLayout.maxRailShortcutSlots(height, chips, input)
                    assertTrue(slots in 0..NavBarLayout.MAX_SHORTCUT_SLOTS)
                    if (slots > 0) {
                        val systemCount = NavBarLayout.actions(reverse = false, inputAvailable = input).size
                        val chipsBlock = if (chips > 0) {
                            chips * NavBarLayout.RAIL_CHIP_HEIGHT_DP +
                                (chips - 1) * NavBarLayout.RAIL_CHIP_SPACING_DP +
                                NavBarLayout.RAIL_CHIP_BOTTOM_PADDING_DP +
                                NavBarLayout.RAIL_ITEM_SPACING_DP
                        } else {
                            0
                        }
                        val totalButtons = systemCount + slots
                        val buttonsBlock = totalButtons * NavBarLayout.MIN_TOUCH_TARGET_DP +
                            (totalButtons - 1) * NavBarLayout.RAIL_ITEM_SPACING_DP
                        val totalHeight = NavBarLayout.RAIL_VERTICAL_PADDING_DP + chipsBlock + buttonsBlock
                        assertTrue(
                            "height=$height chips=$chips input=$input slots=$slots -> totalHeight=$totalHeight 超出视口",
                            totalHeight <= height,
                        )
                    }
                }
            }
        }
    }

    // ─── 竖屏底栏自适应槽位计算 ───

    @Test
    fun `竖屏底栏在紧凑与标准宽度下按 Input 可见性自适应计算槽位`() {
        // 333dp（1280x800@2.4 竖屏宽）
        assertEquals(2, NavBarLayout.maxBottomBarShortcutSlots(availableWidthDp = 333, inputAvailable = false))
        assertEquals(1, NavBarLayout.maxBottomBarShortcutSlots(availableWidthDp = 333, inputAvailable = true))
        // 450dp 标准宽
        assertEquals(3, NavBarLayout.maxBottomBarShortcutSlots(availableWidthDp = 450, inputAvailable = false))
        assertEquals(3, NavBarLayout.maxBottomBarShortcutSlots(availableWidthDp = 450, inputAvailable = true))
        // 极窄屏
        assertEquals(0, NavBarLayout.maxBottomBarShortcutSlots(availableWidthDp = 260, inputAvailable = true))
    }

    @Test
    fun `竖屏底栏所有渲染槽位均满足 48dp 最小触控宽度`() {
        for (width in 240..600 step 15) {
            for (input in listOf(false, true)) {
                val slots = NavBarLayout.maxBottomBarShortcutSlots(width, input)
                assertTrue(slots in 0..NavBarLayout.MAX_SHORTCUT_SLOTS)
                if (slots > 0) {
                    val systemCount = NavBarLayout.actions(reverse = true, inputAvailable = input).size
                    val totalButtons = systemCount + slots
                    val usableWidth = width - NavBarLayout.BOTTOM_BAR_HORIZONTAL_PADDING_DP
                    val requiredWidth = totalButtons * NavBarLayout.MIN_TOUCH_TARGET_DP +
                        (totalButtons - 1) * NavBarLayout.BOTTOM_BAR_ITEM_SPACING_DP
                    assertTrue(
                        "width=$width input=$input slots=$slots -> requiredWidth=$requiredWidth 超出 usableWidth=$usableWidth",
                        requiredWidth <= usableWidth,
                    )
                }
            }
        }
    }

    // ─── 可用性与 Recent 安全门禁 ───

    @Test
    fun `快捷入口可用性与 Recent 键一致受连接状态闸控`() {
        assertTrue(NavBarLayout.isShortcutEnabled(connected = true))
        assertFalse(NavBarLayout.isShortcutEnabled(connected = false))
        assertEquals(
            NavBarLayout.isEnabled(NavAction.Recent, connected = true),
            NavBarLayout.isShortcutEnabled(connected = true),
        )
        assertEquals(
            NavBarLayout.isEnabled(NavAction.Recent, connected = false),
            NavBarLayout.isShortcutEnabled(connected = false),
        )
    }

    @Test
    fun `canNavigateToRecent 仅在视频就绪且存在先前应用时放行`() {
        assertFalse(NavBarLayout.canNavigateToRecent(videoReady = false, hasPriorApp = false))
        assertFalse(NavBarLayout.canNavigateToRecent(videoReady = false, hasPriorApp = true))
        assertFalse(NavBarLayout.canNavigateToRecent(videoReady = true, hasPriorApp = false))
        assertTrue(NavBarLayout.canNavigateToRecent(videoReady = true, hasPriorApp = true))
    }

    // ─── 源码级状态上提与接线契约 ───

    @Test
    fun `CarShell 上提置顶与最近状态并接入导航栏快捷入口与 Recent 安全门禁`() {
        val shellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
        val homeSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
        val navBarSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/nav/PersistentNavBar.kt")
        val componentsSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/nav/NavBarComponents.kt")

        assertTrue("CarShell 必须持有 PinnedAppsRepository", shellSrc.contains("PinnedAppsRepository("))
        assertFalse("HomeScreen 不得再维护重复的本地 PinnedAppsRepository", homeSrc.contains("PinnedAppsRepository("))
        assertTrue("CarShell 必须在启动应用时记录 recentApps", shellSrc.contains("NavBarLayout.recordAppLaunch("))
        assertTrue("CarShell 必须通过 NavBarLayout.selectShortcuts 生成快捷列表", shellSrc.contains("NavBarLayout.selectShortcuts("))
        assertTrue("CarShell 必须使用 canNavigateToRecent 保护 Recent 动作", shellSrc.contains("NavBarLayout.canNavigateToRecent("))
        assertTrue(
            "CarShell 必须收集 service.foregroundApp（issue #527）",
            shellSrc.contains("service.foregroundApp.collectAsState()"),
        )
        assertTrue(
            "CarShell 必须把镜像页前台应用传给 selectShortcuts（issue #527）",
            shellSrc.contains("foregroundPackage = visibleForeground"),
        )
        assertTrue(
            "CarShell 仅在镜像页隐藏前台应用（主页网格保留回看）",
            shellSrc.contains("if (currentScreen == Screen.APP) foregroundApp else null"),
        )
        assertTrue("PersistentNavBar 必须使用自适应左栏槽位计算", navBarSrc.contains("NavBarLayout.maxRailShortcutSlots("))
        assertTrue("PersistentBottomNavBar 必须使用自适应底栏槽位计算", navBarSrc.contains("NavBarLayout.maxBottomBarShortcutSlots("))
        assertTrue("DockShortcutButton 必须复用 ServerApp.iconCache.getPrepared", componentsSrc.contains("ServerApp.iconCache.getPrepared("))
        assertTrue("DockShortcutButton 必须守住 48dp 最小触控高度", componentsSrc.contains(".heightIn(min = 48.dp)"))
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
