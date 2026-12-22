package com.dilinkauto.protocol

/**
 * issue #345：手机 → 车机的黑遮罩实际状态回报（[ControlMsg.PHONE_SCREEN_STATE]）。
 *
 * 车载 `SET_DISPLAY_POWER` 只表达控制端意图，手机端仍可能通过双击黑屏、通知栏动作或
 * MainScreen 按钮本地切换。本编解码把手机的**实际** hidden 状态回传，供车机 Home 开关
 * 保持同步。
 *
 * 线格式固定 1 字节：`0` = 手机屏隐藏（黑遮罩生效），`1` = 手机屏显示（撤罩）。
 * 旧车机 `when` 无 else 分支会忽略未知类型；新车机对长度/取值非法的帧按解码异常丢弃。
 */
object PhoneScreenState {
    /** 1 字节 payload：0 = 隐藏（黑遮罩），1 = 显示。 */
    const val HIDDEN = 0
    const val VISIBLE = 1

    /** 编码 [ControlMsg.PHONE_SCREEN_STATE] 的 1 字节 payload。 */
    fun encodeHidden(hidden: Boolean): ByteArray = byteArrayOf(if (hidden) HIDDEN.toByte() else VISIBLE.toByte())

    /**
     * 解码 [ControlMsg.PHONE_SCREEN_STATE] 为 `hidden`；长度不是 1 或值不是 0/1 时抛
     * [IllegalArgumentException]（调用方必须捕获并丢弃该帧）。
     */
    fun decodeHidden(payload: ByteArray): Boolean {
        require(payload.size == 1) { "phone screen state payload must be 1 byte, got ${payload.size}" }
        return when (val value = payload[0].toInt() and 0xFF) {
            HIDDEN -> true
            VISIBLE -> false
            else -> throw IllegalArgumentException("phone screen state out of range: $value")
        }
    }
}
