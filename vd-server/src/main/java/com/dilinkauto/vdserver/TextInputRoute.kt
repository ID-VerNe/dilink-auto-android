package com.dilinkauto.vdserver

import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.InputMsg
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdLifecycle

/**
 * 9639 INPUT 通道帧路由（issue #337）。
 *
 * - 文本帧（TEXT_COMMIT / TEXT_DELETE / TEXT_EDITOR_ACTION）：用 [TextInput] 严格校验，
 *   合法则原样入队到 19647 生命周期通道（`VdLifecycle.MSG_TEXT_*`），非法丢弃并告警；
 * - 其余帧（触摸/按键/未知）：交给 [onOther]（生产为 `TouchInjector.handleTouchFrame`），
 *   行为与引入文本帧之前完全一致。
 *
 * 抽成纯函数是为了让 JVM 单测直接覆盖"非法帧不入队、不崩、触摸帧不误吞"。
 */
internal object TextInputRoute {

    fun route(
        frame: FrameCodec.Frame,
        enqueue: (Byte, ByteArray) -> Unit,
        warn: (String) -> Unit,
        onOther: (FrameCodec.Frame) -> Unit,
    ) {
        when (frame.messageType) {
            InputMsg.TEXT_COMMIT -> try {
                TextInput.decodeCommit(frame.payload)
                enqueue(VdLifecycle.MSG_TEXT_COMMIT, frame.payload)
                PipeLog.log("TextCommit enqueued len=${frame.payload.size}")
            } catch (e: IllegalArgumentException) {
                warn("TextCommit rejected: ${e.message}")
            }
            InputMsg.TEXT_DELETE -> try {
                val count = TextInput.decodeDelete(frame.payload)
                enqueue(VdLifecycle.MSG_TEXT_DELETE, frame.payload)
                PipeLog.log("TextDelete enqueued count=$count")
            } catch (e: IllegalArgumentException) {
                warn("TextDelete rejected: ${e.message}")
            }
            InputMsg.TEXT_EDITOR_ACTION -> try {
                val action = TextInput.decodeEditorAction(frame.payload)
                enqueue(VdLifecycle.MSG_TEXT_EDITOR_ACTION, frame.payload)
                PipeLog.log("TextEditorAction enqueued action=$action")
            } catch (e: IllegalArgumentException) {
                warn("TextEditorAction rejected: ${e.message}")
            }
            else -> onOther(frame)
        }
    }
}
