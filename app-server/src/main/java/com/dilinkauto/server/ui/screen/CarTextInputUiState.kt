package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.TextInput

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
    wasBarVisible: Boolean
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
