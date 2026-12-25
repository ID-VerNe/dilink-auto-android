package com.dilinkauto.server.ui.nav

import androidx.compose.runtime.Immutable
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo

/**
 * 导航栏应用快捷入口的稳定数据载体。
 *
 * 与 `AppTileData` 相同，不携带 `AppInfo.iconPng`（不稳定 `ByteArray`），
 * 图标由渲染层直接从 `ServerApp.iconCache` 按 [packageName] 读取，确保 Compose 可跳过重组。
 */
@Immutable
data class DockAppShortcut(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val isPinned: Boolean,
)

/**
 * 导航栏按键的稳定身份，与显示顺序无关（issue #152-PA 追加 [Recent]；
 * issue #341 追加 [Input]，入口只在手机文本输入 READY 时出现）。
 *
 * 抽到独立文件并改为 `internal`，是为了让「有哪些键、按什么顺序、什么时候可用」
 * 变成可在 JVM 单测里钉死的纯数据（同 `internal object CarViewport` 的手法）。
 */
internal enum class NavAction { Home, Back, Recent, Eject, Input }

/**
 * 导航栏的按键集合、可用性与应用快捷入口自适应策略（issue #152-PA、issue #341）。
 *
 * 横屏左栏自顶向下 `Home / Back / Recent / Eject`；竖屏底栏取严格逆序
 * `Eject / Recent / Back / Home`，保证旋转后每个键仍落在同一物理侧
 * （沿用 issue #152 之前的既有约定，只是多了一个 [NavAction.Recent]）。
 *
 * issue #341：输入键 [NavAction.Input] 只在镜像页文本输入 READY 时追加到 rail 末尾，
 * 竖屏底栏逆序后落在**最左槽位**（物理左侧，与横屏左侧 rail 同侧），不再用右下角悬浮按钮。
 */
internal object NavBarLayout {

    /** 导航栏最多展示的应用快捷入口槽位数。 */
    const val MAX_SHORTCUT_SLOTS = 3

    /** 导航按钮与应用快捷图标的最小触控尺寸下限（dp），见 `NavBarComponents.kt`。 */
    const val MIN_TOUCH_TARGET_DP = 48

    /** 横屏左栏按键/快捷项之间的纵向间距（dp）。 */
    const val RAIL_ITEM_SPACING_DP = 3

    /** 横屏左栏上下内边距合计（2dp * 2）。 */
    const val RAIL_VERTICAL_PADDING_DP = 4

    /**
     * 单个信息 chip 的保守占位高度（dp）。
     * 兼顾 12sp 纯文本 chip 与带描边/内边距的可点空调 chip，防止在 1280x800@2.4（约 333dp）裁切。
     */
    const val RAIL_CHIP_HEIGHT_DP = 20

    /** 信息 chip 之间的纵向间距（dp）。 */
    const val RAIL_CHIP_SPACING_DP = 2

    /** 信息 chip 列底部附加留白（dp）。 */
    const val RAIL_CHIP_BOTTOM_PADDING_DP = 2

    /** 竖屏底栏左右内边距合计（12dp * 2）。 */
    const val BOTTOM_BAR_HORIZONTAL_PADDING_DP = 24

    /** 竖屏底栏按钮之间的最小横向间距预算（dp），保证触控区不紧贴。 */
    const val BOTTOM_BAR_ITEM_SPACING_DP = 4

    private val RAIL_ORDER = listOf(
        NavAction.Home,
        NavAction.Back,
        NavAction.Recent,
        NavAction.Eject
    )

    private val RAIL_ORDER_WITH_INPUT = RAIL_ORDER + NavAction.Input

    /**
     * @param reverse 竖屏底栏传 `true`：返回 rail 顺序的镜像。
     * @param inputAvailable 仅当镜像页可见、手机支持文本输入且状态 READY 时为 true；
     *   为 false 时输入键不渲染（不留死入口）。
     */
    fun actions(reverse: Boolean, inputAvailable: Boolean = false): List<NavAction> {
        val base = if (inputAvailable) RAIL_ORDER_WITH_INPUT else RAIL_ORDER
        return if (reverse) base.reversed() else base
    }

    /**
     * 是否可点击。
     *
     * [NavAction.Recent] 要求真正连上（[connected]，即 `STREAMING`/`CONNECTED`）：
     * 旋转重握手期间 `state == CONNECTING`，此时 `GO_RECENT` 会落到一个正在拆掉的
     * input 连接上，点了只会刷 `dropped` 警告（`CarSessionCoordinator` 的 sendCommandToVd）。
     * `Home`/`Back`/`Eject` 维持原有行为，不引入新的不可用窗口 —— 尤其 `Eject` 必须在
     * 重连过程中也能中止会话。
     *
     * issue #341：[NavAction.Input] 的可用性与入口可见性一致（[inputAvailable]），
     * 未就绪时该键本就不会出现在 [actions] 里，这里再做一次纯策略兜底。
     */
    fun isEnabled(
        action: NavAction,
        connected: Boolean,
        inputAvailable: Boolean = false
    ): Boolean = when (action) {
        NavAction.Recent -> connected
        NavAction.Input -> inputAvailable
        else -> true
    }

    /**
     * 导航栏应用快捷入口的可用性：与 [NavAction.Recent] 保持一致，
     * 仅在已连接/串流态（[connected]）允许点击，避免重握手窗口发送无效 `LAUNCH_APP`。
     */
    fun isShortcutEnabled(connected: Boolean): Boolean = connected

    /**
     * 安全门禁：仅当视频流已就绪（[videoReady]）且当前会话存在已启动过的先前应用（[hasPriorApp]）
     * 时，点击「最近」才允许切往镜像页并发送 `GO_RECENT`，避免把驾驶者困在无画面的等待遮罩。
     */
    fun canNavigateToRecent(videoReady: Boolean, hasPriorApp: Boolean): Boolean =
        videoReady && hasPriorApp

    /**
     * 记录会话内一次应用启动：将 [packageName] 置顶并去重，忽略空白包名。
     */
    fun recordAppLaunch(recentPackages: List<String>, packageName: String): List<String> {
        if (packageName.isBlank()) return recentPackages
        return buildList(recentPackages.size + 1) {
            add(packageName)
            for (pkg in recentPackages) {
                if (pkg != packageName) add(pkg)
            }
        }
    }

    /**
     * 生成导航栏应用快捷入口列表（最多 [maxSlots] 个，上限 [MAX_SHORTCUT_SLOTS]）。
     *
     * 规则：
     * 1. 仅保留当前会话 [apps] 中存在的应用；
     * 2. 置顶应用（[pinnedPackages]）优先，按应用名小写升序（同包名兜底）确定稳定顺序；
     * 3. 剩余槽位按 [recentPackages] 从最近到最远补齐，自动去重（已入选的置顶应用不重复出现）。
     */
    fun selectShortcuts(
        apps: List<AppInfo>,
        pinnedPackages: Set<String>,
        recentPackages: List<String>,
        maxSlots: Int = MAX_SHORTCUT_SLOTS,
    ): List<DockAppShortcut> {
        val limit = maxSlots.coerceIn(0, MAX_SHORTCUT_SLOTS)
        if (limit == 0 || apps.isEmpty()) return emptyList()

        val appsByPackage = LinkedHashMap<String, AppInfo>(apps.size)
        for (app in apps) {
            appsByPackage.putIfAbsent(app.packageName, app)
        }

        val result = ArrayList<DockAppShortcut>(limit)
        val selectedPackages = HashSet<String>(limit)

        val pinnedApps = appsByPackage.values
            .filter { it.packageName in pinnedPackages }
            .sortedWith(compareBy<AppInfo> { it.appName.lowercase() }.thenBy { it.packageName })

        for (app in pinnedApps) {
            if (result.size >= limit) break
            result.add(
                DockAppShortcut(
                    packageName = app.packageName,
                    appName = app.appName,
                    category = app.category,
                    isPinned = true,
                )
            )
            selectedPackages.add(app.packageName)
        }

        if (result.size < limit) {
            for (pkg in recentPackages) {
                if (result.size >= limit) break
                if (!selectedPackages.add(pkg)) continue
                val app = appsByPackage[pkg] ?: continue
                result.add(
                    DockAppShortcut(
                        packageName = app.packageName,
                        appName = app.appName,
                        category = app.category,
                        isPinned = false,
                    )
                )
            }
        }

        return result
    }

    /**
     * 计算横屏左侧导航栏在不裁切、且所有按键守住 `48dp` 触控下限的前提下，
     * 最多可渲染的应用快捷入口槽位数（0..[MAX_SHORTCUT_SLOTS]）。
     */
    fun maxRailShortcutSlots(
        availableHeightDp: Int,
        chipCount: Int,
        inputAvailable: Boolean,
    ): Int {
        val systemCount = actions(reverse = false, inputAvailable = inputAvailable).size
        val safeChipCount = chipCount.coerceAtLeast(0)
        val chipsBlockDp = if (safeChipCount > 0) {
            safeChipCount * RAIL_CHIP_HEIGHT_DP +
                (safeChipCount - 1) * RAIL_CHIP_SPACING_DP +
                RAIL_CHIP_BOTTOM_PADDING_DP +
                RAIL_ITEM_SPACING_DP
        } else {
            0
        }
        val systemBlockDp = systemCount * MIN_TOUCH_TARGET_DP +
            (systemCount - 1).coerceAtLeast(0) * RAIL_ITEM_SPACING_DP
        val usedDp = RAIL_VERTICAL_PADDING_DP + chipsBlockDp + systemBlockDp
        val remainingDp = availableHeightDp - usedDp
        if (remainingDp <= 0) return 0
        val slotCostDp = MIN_TOUCH_TARGET_DP + RAIL_ITEM_SPACING_DP
        return (remainingDp / slotCostDp).coerceIn(0, MAX_SHORTCUT_SLOTS)
    }

    /**
     * 计算竖屏底部导航栏在不压缩任何按键到 `48dp` 以下的前提下，
     * 最多可渲染的应用快捷入口槽位数（0..[MAX_SHORTCUT_SLOTS]）。
     */
    fun maxBottomBarShortcutSlots(
        availableWidthDp: Int,
        inputAvailable: Boolean,
    ): Int {
        val systemCount = actions(reverse = true, inputAvailable = inputAvailable).size
        val usableWidthDp = availableWidthDp - BOTTOM_BAR_HORIZONTAL_PADDING_DP
        val systemBlockDp = systemCount * MIN_TOUCH_TARGET_DP +
            (systemCount - 1).coerceAtLeast(0) * BOTTOM_BAR_ITEM_SPACING_DP
        val remainingDp = usableWidthDp - systemBlockDp
        if (remainingDp <= 0) return 0
        val slotCostDp = MIN_TOUCH_TARGET_DP + BOTTOM_BAR_ITEM_SPACING_DP
        return (remainingDp / slotCostDp).coerceIn(0, MAX_SHORTCUT_SLOTS)
    }
}
