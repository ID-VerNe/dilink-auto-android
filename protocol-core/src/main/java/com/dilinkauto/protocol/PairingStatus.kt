package com.dilinkauto.protocol

/**
 * 控制通道 [ControlMsg.PAIRING_STATUS] 的 1 字节载荷定义。
 *
 * 用于手机端向桌面/车机端显式告知 TOFU mTLS 配对进度，避免手机侧撤销信任后桌面端因本地仍保留
 * 证书指纹而隐藏 6 位 SAS 验证码，同时让拒绝与超时能展示针对性恢复引导。
 */
object PairingStatus {
    /** 手机端需要用户在弹窗中核对 6 位 SAS 验证码并确认信任。 */
    const val PAIRING_REQUIRED: Byte = 0x01

    /** 用户在手机端拒绝了本次配对请求。 */
    const val PAIRING_DECLINED: Byte = 0x02

    /** 手机端配对确认弹窗超时（60 秒内未操作）。 */
    const val PAIRING_TIMEOUT: Byte = 0x03

    /** 将状态码编码为 1 字节协议载荷。 */
    fun encode(status: Byte): ByteArray = byteArrayOf(status)

    /** 解码 1 字节配对状态载荷；空载荷或未知状态码返回 null。 */
    fun decode(payload: ByteArray): Byte? {
        if (payload.isEmpty()) return null
        return when (val value = payload[0]) {
            PAIRING_REQUIRED,
            PAIRING_DECLINED,
            PAIRING_TIMEOUT,
            -> value
            else -> null
        }
    }
}
