package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.TextInput

/** 文本输入条切换为双行堆叠布局的容器宽度阈值（dp）：扣除 76dp 左栏后约 457.5dp < 500dp。 */
internal const val COMPACT_INPUT_BAR_WIDTH_DP = 500f

/** 按输入条实际可用容器宽度判定是否启用双行堆叠布局。 */
internal fun isCompactTextInputBar(availableWidthDp: Float): Boolean =
    availableWidthDp < COMPACT_INPUT_BAR_WIDTH_DP

/**
 * 车机文本输入条（issue #337）的纯 UI 状态判定。
 *
 * 不依赖 Compose / Android，JVM 单测可直接调用（见 `TextInputUiStateTest`）。
 */
internal fun textInputEntryVisible(
    visible: Boolean,
    phoneSupported: Boolean,
    textInputState: Int,
): Boolean = visible && phoneSupported && textInputState == TextInput.STATE_READY

internal fun textInputBarVisible(
    visible: Boolean,
    entryVisible: Boolean,
    requested: Boolean,
): Boolean = visible && entryVisible && requested

/**
 * 输入条可见性变化时对系统输入法的显式动作（issue #343 项 4）。
 */
internal enum class KeyboardAction { SHOW, HIDE, NONE }

/**
 * 按输入条可见性转换决定对系统输入法的动作。
 *
 * - 由不可见变可见：[KeyboardAction.SHOW]（展开时显式拉起，不等隐式焦点副作用）；
 * - 由可见变不可见且之前拉过：[KeyboardAction.HIDE]（收起 / 完成 / 断开时显式收起）；
 * - 状态不变：[KeyboardAction.NONE]。用户用手势或系统收起键盘后输入条仍在，
 *   **不自动重新拉起**；再次点击输入框由组件默认聚焦行为重新弹出输入法。
 */
internal fun keyboardActionOnBarVisible(
    barVisible: Boolean,
    wasBarVisible: Boolean,
): KeyboardAction = when {
    barVisible && !wasBarVisible -> KeyboardAction.SHOW
    !barVisible && wasBarVisible -> KeyboardAction.HIDE
    else -> KeyboardAction.NONE
}

/** 草稿只有非空且 UTF-8 不超过 [TextInput.MAX_TEXT_BYTES] 才可发送。 */
internal fun canSendText(draft: String): Boolean {
    val bytes = draft.toByteArray(Charsets.UTF_8)
    return bytes.isNotEmpty() && bytes.size <= TextInput.MAX_TEXT_BYTES
}

/** 发送被服务层接受（已入队）后清空草稿，否则保留草稿供重试。 */
internal fun draftAfterSendAccepted(draft: String, accepted: Boolean): String =
    if (accepted) "" else draft

/**
 * 镜像页（[Screen.APP]）底部浮层槽位仲裁状态。
 *
 * [CarTextInputOverlay] 与 [NowPlayingOverlay] 共享底部居中区域：文本输入条展开时
 * 暂存当前 [MiniPlayerMode] 并压制迷你播放器，避免输入条被高 zIndex 播放器遮挡；
 * 输入条收起后无损恢复此前形态。
 */
internal data class MirrorBottomOverlayState(
    val activeMiniPlayerMode: MiniPlayerMode = MiniPlayerMode.COMPACT,
    val suspendedMiniPlayerMode: MiniPlayerMode? = null,
    val nowPlayingVisible: Boolean = true,
)

/**
 * 按镜像页文本输入条可见性仲裁底部浮层：
 * - 输入条可见时暂存先前的 [MiniPlayerMode]（重复进入保持首次暂存值），并隐藏迷你播放器；
 * - 输入条关闭且此前处于压制态时，恢复暂存的 [MiniPlayerMode] 并重新展示迷你播放器；
 * - 其余情况保持当前模式并允许展示迷你播放器。
 */
internal fun arbitrateMirrorBottomOverlay(
    current: MirrorBottomOverlayState,
    textInputBarVisible: Boolean,
): MirrorBottomOverlayState = when {
    textInputBarVisible -> {
        val savedMode = current.suspendedMiniPlayerMode ?: current.activeMiniPlayerMode
        current.copy(
            suspendedMiniPlayerMode = savedMode,
            nowPlayingVisible = false,
        )
    }
    current.suspendedMiniPlayerMode != null -> {
        MirrorBottomOverlayState(
            activeMiniPlayerMode = current.suspendedMiniPlayerMode,
            suspendedMiniPlayerMode = null,
            nowPlayingVisible = true,
        )
    }
    else -> current.copy(nowPlayingVisible = true)
}

/** 更新用户手动切换的迷你播放器形态；若正处于压制态则同步更新待恢复形态。 */
internal fun updateMirrorMiniPlayerMode(
    current: MirrorBottomOverlayState,
    mode: MiniPlayerMode,
): MirrorBottomOverlayState = if (current.suspendedMiniPlayerMode != null) {
    current.copy(suspendedMiniPlayerMode = mode)
} else {
    current.copy(activeMiniPlayerMode = mode)
}
