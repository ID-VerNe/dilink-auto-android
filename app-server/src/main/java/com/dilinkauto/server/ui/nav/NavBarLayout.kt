package com.dilinkauto.server.ui.nav

/**
 * 导航栏按键的稳定身份，与显示顺序无关（issue #152-PA 追加 [Recent]；
 * issue #341 追加 [Input]，入口只在手机文本输入 READY 时出现）。
 *
 * 抽到独立文件并改为 `internal`，是为了让「有哪些键、按什么顺序、什么时候可用」
 * 变成可在 JVM 单测里钉死的纯数据（同 `internal object CarViewport` 的手法）。
 */
internal enum class NavAction { Home, Back, Recent, Eject, Input }

/**
 * 导航栏的按键集合与可用性策略（issue #152-PA、issue #341）。
 *
 * 横屏左栏自顶向下 `Home / Back / Recent / [Input] / Eject`；竖屏底栏取严格逆序
 * `Eject / [Input] / Recent / Back / Home`，保证旋转后每个键仍落在同一物理侧，
 * 同时让破坏性的断开键 [NavAction.Eject] 始终孤立在导航栏末端，避免日常操作误触。
 */
internal object NavBarLayout {

    private val RAIL_ORDER = listOf(
        NavAction.Home,
        NavAction.Back,
        NavAction.Recent,
        NavAction.Eject
    )

    private val RAIL_ORDER_WITH_INPUT = listOf(
        NavAction.Home,
        NavAction.Back,
        NavAction.Recent,
        NavAction.Input,
        NavAction.Eject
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
        inputAvailable: Boolean = false
    ): Boolean = when (action) {
        NavAction.Recent -> connected
        NavAction.Input -> inputAvailable
        else -> true
    }

    /** 左侧常驻栏启用紧凑按钮高度的屏幕高度阈值（dp）：1280×800@2.4 为 333dp < 360dp。 */
    const val COMPACT_RAIL_HEIGHT_THRESHOLD_DP = 360

    /**
     * 当 5 个导航键与 44dp 可点空调 chip 同时出现在 333dp 车机横屏左栏时，
     * 收缩导航键至 44dp（36dp 图标 + 4dp 上下内边距）并收紧间距至 2dp，
     * 防止底部输入键被顶出屏幕外。
     */
    fun useCompactRailButtons(
        screenHeightDp: Int,
        inputAvailable: Boolean,
        hasClickableChip: Boolean,
    ): Boolean = screenHeightDp < COMPACT_RAIL_HEIGHT_THRESHOLD_DP && inputAvailable && hasClickableChip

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
            hasClickableChip = clickableChipCount > 0,
        )
        val buttonCount = actions(reverse = false, inputAvailable = inputAvailable).size
        val buttonHeight = if (compact) 44 else 48
        val railGap = if (compact) 2 else 3
        val totalChips = plainChipCount + clickableChipCount
        val chipsHeight = if (totalChips == 0) {
            0
        } else {
            plainChipCount * 16 + clickableChipCount * 44 + (totalChips - 1) * 2 + if (compact) 0 else 2
        }
        val childCount = (if (totalChips > 0) 1 else 0) + buttonCount
        val outerVerticalPadding = 4
        return outerVerticalPadding + chipsHeight + buttonCount * buttonHeight + (childCount - 1).coerceAtLeast(0) * railGap
    }
}
