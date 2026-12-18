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

/** 草稿只有非空且 UTF-8 不超过 [TextInput.MAX_TEXT_BYTES] 才可发送。 */
internal fun canSendText(draft: String): Boolean {
    val bytes = draft.toByteArray(Charsets.UTF_8)
    return bytes.isNotEmpty() && bytes.size <= TextInput.MAX_TEXT_BYTES
}

/** 发送被服务层接受（已入队）后清空草稿，否则保留草稿供重试。 */
internal fun draftAfterSendAccepted(draft: String, accepted: Boolean): String =
    if (accepted) "" else draft