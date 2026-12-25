package com.dilinkauto.protocol

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 车机侧输入法直填手机 VD 的文本载荷校验/编解码（issue #337）。
 *
 * 文本不走 9637，也不走触摸；链路：
 * `InputMsg.TEXT_COMMIT/TEXT_DELETE/TEXT_EDITOR_ACTION`（9639，车机→vd-server）
 * → `VdLifecycle.MSG_TEXT_*`（19647 loopback，vd-server→app-client）
 * → `HeadlessImeService` 的 InputConnection。
 *
 * 所有解码函数都用 `require` 抛 [IllegalArgumentException]，调用方必须捕获后丢弃该帧
 * （不能打断 reader 循环）。能力位见 [FEATURE_TEXT_INPUT]。
 */
object TextInput {
    /** 单条提交文本的最大 UTF-8 字节数。 */
    const val MAX_TEXT_BYTES = 8192

    /** 单次删除的最大字符数。 */
    const val MAX_DELETE_COUNT = 64

    /** 允许透传的 EditorInfo.IME_ACTION_* 白名单（IME_ACTION_NONE=1 .. IME_ACTION_PREVIOUS=7）。 */
    const val MIN_EDITOR_ACTION = 1
    const val MAX_EDITOR_ACTION = 7

    /** 文本桥状态（ControlMsg.TEXT_INPUT_STATE / VdLifecycle.MSG_TEXT_IME_STATE 的 1 字节 payload）。 */
    const val STATE_UNSUPPORTED = 0
    const val STATE_READY = 1
    const val STATE_FAILED = 2

    /**
     * 解码并严格校验 UTF-8 提交文本。
     *
     * 拒绝：空 payload、超过 [MAX_TEXT_BYTES]、非法/不可映射 UTF-8（`REPORT`）、空文本。
     */
    fun decodeCommit(payload: ByteArray): String {
        require(payload.isNotEmpty()) { "empty text commit" }
        require(payload.size <= MAX_TEXT_BYTES) { "text commit too large: ${payload.size} > $MAX_TEXT_BYTES" }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            decoder.decode(ByteBuffer.wrap(payload)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("invalid UTF-8 in text commit", e)
        }
        require(text.isNotEmpty()) { "empty text commit" }
        return text
    }

    /** 编码删除请求的 payload（4 字节大端）。 */
    fun encodeDelete(count: Int): ByteArray {
        require(count in 1..MAX_DELETE_COUNT) { "delete count out of range: $count" }
        return ByteBuffer.allocate(4).putInt(count).array()
    }

    /** 解码并校验删除请求的 payload。 */
    fun decodeDelete(payload: ByteArray): Int {
        require(payload.size == 4) { "text delete payload must be 4 bytes, got ${payload.size}" }
        val count = ByteBuffer.wrap(payload).int
        require(count in 1..MAX_DELETE_COUNT) { "delete count out of range: $count" }
        return count
    }

    /** 编码编辑器动作的 payload（4 字节大端）。 */
    fun encodeEditorAction(action: Int): ByteArray {
        require(action in MIN_EDITOR_ACTION..MAX_EDITOR_ACTION) { "editor action out of range: $action" }
        return ByteBuffer.allocate(4).putInt(action).array()
    }

    /** 解码并校验编辑器动作的 payload（仅 1..7 白名单）。 */
    fun decodeEditorAction(payload: ByteArray): Int {
        require(payload.size == 4) { "text editor action payload must be 4 bytes, got ${payload.size}" }
        val action = ByteBuffer.wrap(payload).int
        require(action in MIN_EDITOR_ACTION..MAX_EDITOR_ACTION) { "editor action out of range: $action" }
        return action
    }

    /** 编码文本桥状态（1 字节）。 */
    fun encodeState(state: Int): ByteArray {
        require(state in STATE_UNSUPPORTED..STATE_FAILED) { "text input state out of range: $state" }
        return byteArrayOf(state.toByte())
    }

    /** 解码并校验文本桥状态（1 字节，0/1/2）。 */
    fun decodeState(payload: ByteArray): Int {
        require(payload.size == 1) { "text input state payload must be 1 byte, got ${payload.size}" }
        val state = payload[0].toInt() and 0xFF
        require(state in STATE_UNSUPPORTED..STATE_FAILED) { "text input state out of range: $state" }
        return state
    }
}
