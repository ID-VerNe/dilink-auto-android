package com.dilinkauto.client.display

import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdLifecycle

/**
 * 19647 生命周期通道上文本中继帧的解析结果（issue #337）。
 */
internal sealed class TextRelayEvent {
    data class Commit(val text: String) : TextRelayEvent()
    data class Delete(val count: Int) : TextRelayEvent()
    data class EditorAction(val action: Int) : TextRelayEvent()
    data class ImeState(val state: Int) : TextRelayEvent()
}

/**
 * 把载荷按消息类型解码成 [TextRelayEvent]；非法载荷返回 null（调用方记 W 丢弃，不打断 relay）。
 *
 * 校验全部委托给 protocol-core 的 [TextInput]，保证 vd-server / app-client 两侧规则同源。
 */
internal fun parseTextRelayPayload(msgType: Byte, payload: ByteArray): TextRelayEvent? =
    try {
        when (msgType) {
            VdLifecycle.MSG_TEXT_COMMIT -> TextRelayEvent.Commit(TextInput.decodeCommit(payload))
            VdLifecycle.MSG_TEXT_DELETE -> TextRelayEvent.Delete(TextInput.decodeDelete(payload))
            VdLifecycle.MSG_TEXT_EDITOR_ACTION -> TextRelayEvent.EditorAction(TextInput.decodeEditorAction(payload))
            VdLifecycle.MSG_TEXT_IME_STATE -> TextRelayEvent.ImeState(TextInput.decodeState(payload))
            else -> null
        }
    } catch (_: IllegalArgumentException) {
        null
    }
