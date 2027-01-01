package com.dilinkauto.server.ui.screen

/**
 * 车机壳层硬件返回键 / 系统边缘返回手势的统一路由动作（纯 JVM 可测）。
 */
internal enum class CarBackAction {
    /** 优先收起当前活跃的壳层浮层或弹窗，不透传手机端也不退出车机应用。 */
    DISMISS_OVERLAY,

    /** 镜像页/分屏页且已连接时，透传 `ControlMsg.GO_BACK` 至手机端虚拟屏。 */
    FORWARD_TO_VD,

    /** 串流会话主页（或横竖屏重连过渡中）拦截单次返回，防止行驶中误退出到车机桌面。 */
    STAY_ON_HOME,

    /** 未进入串流会话（连接启动页）且无浮层时，放行系统默认返回行为。 */
    ALLOW_SYSTEM_EXIT,
}

/**
 * 车机壳层当前打开的浮层与确认弹窗状态集合。
 */
internal data class CarBackOverlays(
    val textInputVisible: Boolean = false,
    val homeSearchExpanded: Boolean = false,
    val disconnectConfirmVisible: Boolean = false,
    val acSheetVisible: Boolean = false,
    val appInfoVisible: Boolean = false,
    val uninstallConfirmVisible: Boolean = false,
) {
    val anyActive: Boolean
        get() = textInputVisible ||
            homeSearchExpanded ||
            disconnectConfirmVisible ||
            acSheetVisible ||
            appInfoVisible ||
            uninstallConfirmVisible
}

/**
 * 车机壳层返回路由判定输入快照。
 */
internal data class CarBackState(
    val showStreamingMode: Boolean,
    val isConnected: Boolean,
    val currentScreen: Screen,
    val overlays: CarBackOverlays = CarBackOverlays(),
)

/**
 * 根据壳层状态判定返回键的唯一路由动作：
 * 1. 任意浮层/弹窗开启 → [CarBackAction.DISMISS_OVERLAY]；
 * 2. 未处于串流布局（[CarLaunchScreen]）→ [CarBackAction.ALLOW_SYSTEM_EXIT]；
 * 3. 已连接且位于镜像页（[Screen.APP] / [Screen.DASHBOARD]）→ [CarBackAction.FORWARD_TO_VD]；
 * 4. 其余串流场景（[Screen.HOME] 或重连过渡态）→ [CarBackAction.STAY_ON_HOME]。
 */
internal fun resolveCarBackAction(state: CarBackState): CarBackAction = when {
    state.overlays.anyActive -> CarBackAction.DISMISS_OVERLAY
    !state.showStreamingMode -> CarBackAction.ALLOW_SYSTEM_EXIT
    state.isConnected && (state.currentScreen == Screen.APP || state.currentScreen == Screen.DASHBOARD) ->
        CarBackAction.FORWARD_TO_VD
    else -> CarBackAction.STAY_ON_HOME
}
