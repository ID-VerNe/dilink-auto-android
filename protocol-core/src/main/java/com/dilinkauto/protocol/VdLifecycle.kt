package com.dilinkauto.protocol

/**
 * Wire protocol for the phone ↔ VD-server *lifecycle channel*
 * (localhost TCP, see [Ports.LIFECYCLE_PORT]).
 *
 * Deliberately a separate object from the [FrameCodec]/ControlMsg message
 * numbering: this channel exchanges raw single bytes / tiny fixed records, and
 * its values (0x10/0x11) intentionally overlap ControlMsg's LAUNCH_APP/GO_HOME
 * numbers. The two protocols are unrelated — sharing a numbering space would
 * create false coupling, so a future ControlMsg renumber must never be allowed
 * to silently change this wire format.
 *
 * Both ends of the channel live off these constants so a change can never land
 * on only one side:
 *  - server (vd-server `PipelineServer`): sends READY / STACK_EMPTY, reads STOP
 *  - phone (app-client `VirtualDisplayClient`): reads READY / STACK_EMPTY, sends STOP
 */
object VdLifecycle {

    /**
     * VD server → phone: the virtual display is up.
     * Payload: 4-byte displayId, then 1-byte flags (bit0 = direct touch injection).
     */
    const val MSG_DISPLAY_READY: Byte = 0x10

    /**
     * VD server → phone: the last launched app left the display (stack empty,
     * launcher resumed). No payload — length byte only.
     */
    const val MSG_STACK_EMPTY: Byte = 0x11

    /**
     * VD server → phone: 提交最终文本（issue #337）。payload = UTF-8 字节（严格校验后原样转发）。
     * 帧格式与 [LifecycleWriter] 一致：type(1) + length(4, 大端) + payload。
     */
    const val MSG_TEXT_COMMIT: Byte = 0x12

    /** VD server → phone: 向前删除 count 个字符。payload = 4 字节大端整数（1..64）。 */
    const val MSG_TEXT_DELETE: Byte = 0x13

    /** VD server → phone: 编辑器动作。payload = 4 字节大端整数（1..7，EditorInfo.IME_ACTION_*）。 */
    const val MSG_TEXT_EDITOR_ACTION: Byte = 0x14

    /**
     * VD server → phone: 无 UI IME 切换结果（issue #337）。
     * payload = 1 字节：[TextInput.STATE_UNSUPPORTED] / [TextInput.STATE_READY] /
     * [TextInput.STATE_FAILED]。
     */
    const val MSG_TEXT_IME_STATE: Byte = 0x15

    /** Phone → VD server: graceful shutdown request (triggers running=false → cleanup()). */
    const val CMD_STOP: Int = 0xFF

    /**
     * Phone → VD server: 启用无 UI IME 并切换系统输入法（issue #337）。
     * vd-server 执行 [DisplayPowerController.enableHeadlessIme] 后回一条 [MSG_TEXT_IME_STATE]。
     */
    const val CMD_ENABLE_TEXT_IME: Int = 0xFE
}
