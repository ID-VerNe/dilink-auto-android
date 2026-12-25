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
}
