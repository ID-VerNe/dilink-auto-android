package com.dilinkauto.server.ui.nav

import androidx.compose.runtime.Immutable
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
/**
 * 导航栏按键的稳定身份，与显示顺序无关（issue #152-PA 追加 [Recent]；
 * issue #341 追加 [Input]，入口只在手机文本输入 READY 时出现）。
 *
 * 抽到独立文件并改为 `internal`，是为了让「有哪些键、按什么顺序、什么时候可用」
 * 变成可在 JVM 单测里钉死的纯数据（同 `internal object CarViewport` 的手法）。
 */
@Immutable
data class DockAppShortcut(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val isPinned: Boolean,
)

internal enum class NavAction { Home, Back, Recent, Eject, Input }

/**
 * 导航栏的按键集合与可用性策略（issue #152-PA、issue #341）。
 *
 * 横屏左栏自顶向下 `Home / Back / Recent / [Input] / Eject`；竖屏底栏取严格逆序
 * `Eject / [Input] / Recent / Back / Home`，保证旋转后每个键仍落在同一物理侧，
 * 同时让破坏性的断开键 [NavAction.Eject] 始终孤立在导航栏末端，避免日常操作误触。
 */
@Suppress("TooManyFunctions")
internal object NavBarLayout {

    /** 导航栏最多展示的应用快捷入口槽位数。 */
    const val MAX_SHORTCUT_SLOTS = 3

    /** 导航按钮与应用快捷图标的最小触控尺寸下限（dp），见 `NavBarComponents.kt`。 */
    const val MIN_TOUCH_TARGET_DP = 48

    /** 横屏左栏按键/快捷项之间的纵向间距（dp）。 */
    const val RAIL_ITEM_SPACING_DP = 3

    /** 横屏左栏上下内边距合计（2dp * 2）。 */
    const val RAIL_VERTICAL_PADDING_DP = 4

    /** 单个信息 chip 的保守占位高度（dp）。 */
    const val RAIL_CHIP_HEIGHT_DP = 20

    /** 信息 chip 之间的纵向间距（dp）。 */
    const val RAIL_CHIP_SPACING_DP = 2

    /** 信息 chip 列底部附加留白（dp）。 */
    const val RAIL_CHIP_BOTTOM_PADDING_DP = 2

    /** 竖屏底栏左右内边距合计（12dp * 2）。 */
    const val BOTTOM_BAR_HORIZONTAL_PADDING_DP = 24

    /** 竖屏底栏按钮之间的最小横向间距预算（dp）。 */
    const val BOTTOM_BAR_ITEM_SPACING_DP = 4

    private val RAIL_ORDER = listOf(
        NavAction.Home,
        NavAction.Back,
        NavAction.Recent,
        NavAction.Eject,
    )

    private val RAIL_ORDER_WITH_INPUT = listOf(
        NavAction.Home,
        NavAction.Back,
        NavAction.Recent,
        NavAction.Input,
        NavAction.Eject,
    )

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
        inputAvailable: Boolean = false,
    ): Boolean = when (action) {
        NavAction.Recent -> connected
        NavAction.Input -> inputAvailable
        else -> true
    }

    /** 左侧常驻栏启用紧凑按钮高度的屏幕高度阈值（dp）：1280×800@2.4 为 333dp < 360dp。 */
    const val COMPACT_RAIL_HEIGHT_THRESHOLD_DP = 360

    /** 紧凑左栏下的按键与可点 chip 最小高度（dp）。 */
    const val COMPACT_TOUCH_TARGET_DP = 44

    /**
     * 当 5 个导航键与可点空调 chip 同时出现在 333dp 车机横屏左栏时，
     * 收缩导航键与可点 chip 至 44dp 并收紧间距至 2dp，防止底部按键被顶出屏幕外。
     */
    fun useCompactRailButtons(
        screenHeightDp: Int,
        inputAvailable: Boolean,
        hasClickableChip: Boolean,
    ): Boolean = screenHeightDp < COMPACT_RAIL_HEIGHT_THRESHOLD_DP && inputAvailable && hasClickableChip

    /** 基于上报的可点 chip 数量判断是否启用紧凑左栏布局。 */
    fun useCompactRailButtons(
        screenHeightDp: Int,
        inputAvailable: Boolean,
        clickableChipCount: Int,
    ): Boolean = useCompactRailButtons(
        screenHeightDp = screenHeightDp,
        inputAvailable = inputAvailable,
        hasClickableChip = clickableChipCount > 0,
    )

    /** 估算左栏总高度（dp），用于单测钉死 333dp 视口不溢出的几何约束。 */
    fun estimatedRailHeightDp(
        plainChipCount: Int,
        clickableChipCount: Int,
        inputAvailable: Boolean,
        screenHeightDp: Int,
    ): Int {
        val compact = useCompactRailButtons(
            screenHeightDp = screenHeightDp,
            inputAvailable = inputAvailable,
            clickableChipCount = clickableChipCount,
        )
        val buttonCount = actions(reverse = false, inputAvailable = inputAvailable).size
        val buttonHeight = if (compact) COMPACT_TOUCH_TARGET_DP else MIN_TOUCH_TARGET_DP
        val clickableChipHeight = if (compact) COMPACT_TOUCH_TARGET_DP else MIN_TOUCH_TARGET_DP
        val railGap = if (compact) 2 else RAIL_ITEM_SPACING_DP
        val totalChips = plainChipCount + clickableChipCount
        val chipsHeight = if (totalChips == 0) {
            0
        } else {
            plainChipCount * 16 + clickableChipCount * clickableChipHeight +
                (totalChips - 1) * RAIL_CHIP_SPACING_DP + if (compact) 0 else RAIL_CHIP_BOTTOM_PADDING_DP
        }
        val childCount = (if (totalChips > 0) 1 else 0) + buttonCount
        return RAIL_VERTICAL_PADDING_DP + chipsHeight +
            buttonCount * buttonHeight + (childCount - 1).coerceAtLeast(0) * railGap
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
     * 2. 若手机端同步了启动器顺序（[syncedOrder] 非空），优先按同步顺序填槽；否则回落为车机本地
     *    置顶应用（[pinnedPackages]）按应用名小写升序；
     * 3. 剩余槽位按 [recentPackages] 从最近到最远补齐，自动去重；
     * 4. issue #527：当前镜像页正在显示的前台应用（[foregroundPackage]）不得出现在快捷入口里
     *    ——置顶/同步与最近补槽都跳过它，把槽位让给其它可切换应用（`null` 表示无已知前台，行为不变）。
     */
    @Suppress("CyclomaticComplexMethod", "LongParameterList") // 同步顺序/置顶/最近/去重/前台排除同处一函数保证槽位顺序单一来源
    fun selectShortcuts(
        apps: List<AppInfo>,
        pinnedPackages: Set<String>,
        recentPackages: List<String>,
        maxSlots: Int = MAX_SHORTCUT_SLOTS,
        foregroundPackage: String? = null,
        syncedOrder: List<String> = emptyList(),
    ): List<DockAppShortcut> {
        val limit = maxSlots.coerceIn(0, MAX_SHORTCUT_SLOTS)
        if (limit == 0 || apps.isEmpty()) return emptyList()

        val appsByPackage = LinkedHashMap<String, AppInfo>(apps.size)
        for (app in apps) {
            appsByPackage.putIfAbsent(app.packageName, app)
        }

        val result = ArrayList<DockAppShortcut>(limit)
        val selectedPackages = HashSet<String>(limit)

        if (syncedOrder.isNotEmpty()) {
            for (pkg in syncedOrder) {
                if (result.size >= limit) break
                if (pkg == foregroundPackage) continue
                val app = appsByPackage[pkg] ?: continue
                if (!selectedPackages.add(pkg)) continue
                result.add(
                    DockAppShortcut(
                        packageName = app.packageName,
                        appName = app.appName,
                        category = app.category,
                        isPinned = pkg in pinnedPackages,
                    ),
                )
            }
        } else {
            val pinnedApps = appsByPackage.values
                .filter { it.packageName in pinnedPackages && it.packageName != foregroundPackage }
                .sortedWith(compareBy<AppInfo> { it.appName.lowercase() }.thenBy { it.packageName })

            for (app in pinnedApps) {
                if (result.size >= limit) break
                result.add(
                    DockAppShortcut(
                        packageName = app.packageName,
                        appName = app.appName,
                        category = app.category,
                        isPinned = true,
                    ),
                )
                selectedPackages.add(app.packageName)
            }
        }

        for (pkg in recentPackages) {
            if (result.size >= limit) break
            if (pkg == foregroundPackage) continue
            if (!selectedPackages.add(pkg)) continue
            val app = appsByPackage[pkg] ?: continue
            result.add(
                DockAppShortcut(
                    packageName = app.packageName,
                    appName = app.appName,
                    category = app.category,
                    isPinned = false,
                ),
            )
        }

        return result
    }

    /**
     * 计算横屏左侧导航栏在不裁切、且所有按键守住 `48dp` 触控下限的前提下，
     * 最多可渲染的应用快捷入口槽位数（0..[MAX_SHORTCUT_SLOTS]）。
     *
     * 分别按纯文本展示 chip（[RAIL_CHIP_HEIGHT_DP]）与可点 chip（[MIN_TOUCH_TARGET_DP]）预算高度，
     * 避免把 48dp 可点空调 chip 低估为 20dp 导致 333dp 屏溢出。
     */
    fun maxRailShortcutSlots(
        availableHeightDp: Int,
        plainChipCount: Int,
        clickableChipCount: Int,
        inputAvailable: Boolean,
    ): Int {
        val systemCount = actions(reverse = false, inputAvailable = inputAvailable).size
        val safePlain = plainChipCount.coerceAtLeast(0)
        val safeClickable = clickableChipCount.coerceAtLeast(0)
        val totalChips = safePlain + safeClickable
        val chipsBlockDp = if (totalChips > 0) {
            safePlain * RAIL_CHIP_HEIGHT_DP +
                safeClickable * MIN_TOUCH_TARGET_DP +
                (totalChips - 1) * RAIL_CHIP_SPACING_DP +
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

    /** 兼容旧调用点：所有 chip 均按纯文本展示 chip 预算。 */
    fun maxRailShortcutSlots(
        availableHeightDp: Int,
        chipCount: Int,
        inputAvailable: Boolean,
    ): Int = maxRailShortcutSlots(
        availableHeightDp = availableHeightDp,
        plainChipCount = chipCount,
        clickableChipCount = 0,
        inputAvailable = inputAvailable,
    )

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
