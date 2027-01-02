package com.dilinkauto.protocol

/**
 * 手机温控档位（车机告警与编码降载共用）。
 *
 * 通过 [wireCode] 经 `ControlMsg.SET_THERMAL_STATE` 单字节下发给 `vd-server`，
 * 未知字节一律回退 [NORMAL]，保证向后兼容。
 */
enum class ThermalState(val wireCode: Byte) {
    /** 正常温度：满载编码，不显示温控告警。 */
    NORMAL(0),

    /** 偏热（≥43°C 进入，≤40°C 恢复）：显示琥珀色告警，码率上限降至 60%、帧率上限 15fps。 */
    WARM(1),

    /** 过热（≥47°C 进入，≤44°C 退回 WARM）：显示红色告警，码率与帧率降至最低安全档。 */
    CRITICAL(2),
    ;

    companion object {
        /** 解析单字节协议载荷，未知值默认回退 [NORMAL]。 */
        fun fromWireCode(code: Byte): ThermalState =
            entries.firstOrNull { it.wireCode == code } ?: NORMAL
    }
}

/**
 * 手机温控滞回状态机与编码降载策略（纯函数，无 Android 依赖）。
 *
 * 滞回带防止温度在临界点 ±1°C 抖动导致告警频繁闪烁或编码器反复重配：
 * - [ThermalState.NORMAL] → ≥43°C 进 [ThermalState.WARM]，≥47°C 直进 [ThermalState.CRITICAL]；
 * - [ThermalState.WARM] → ≥47°C 进 [ThermalState.CRITICAL]，≤40°C 恢复 [ThermalState.NORMAL]；
 * - [ThermalState.CRITICAL] → ≤40°C 直恢 [ThermalState.NORMAL]，≤44°C 退回 [ThermalState.WARM]；
 * - 温度缺失（`null`）→ 统一保持 [ThermalState.NORMAL]，避免在无传感器机型上误报。
 */
object ThermalPolicy {
    /** 进入偏热档的摄氏温度阈值。 */
    const val WARM_ENTER_C = 43

    /** 从偏热档恢复正常的摄氏温度阈值。 */
    const val WARM_RECOVER_C = 40

    /** 进入过热档的摄氏温度阈值。 */
    const val CRITICAL_ENTER_C = 47

    /** 从过热档退回偏热档的摄氏温度阈值。 */
    const val CRITICAL_RECOVER_C = 44

    /** 偏热档目标帧率上限。 */
    const val WARM_MAX_FPS = 15

    /** 偏热档码率上限占配置码率的百分比。 */
    const val WARM_BITRATE_PERCENT = 60

    private const val PERCENT_DENOMINATOR = 100

    /** 根据当前档位与最新温度计算下一档位。 */
    fun evaluate(current: ThermalState, temperatureC: Int?): ThermalState {
        if (temperatureC == null) return ThermalState.NORMAL
        return when (current) {
            ThermalState.NORMAL -> when {
                temperatureC >= CRITICAL_ENTER_C -> ThermalState.CRITICAL
                temperatureC >= WARM_ENTER_C -> ThermalState.WARM
                else -> ThermalState.NORMAL
            }
            ThermalState.WARM -> when {
                temperatureC >= CRITICAL_ENTER_C -> ThermalState.CRITICAL
                temperatureC <= WARM_RECOVER_C -> ThermalState.NORMAL
                else -> ThermalState.WARM
            }
            ThermalState.CRITICAL -> when {
                temperatureC <= WARM_RECOVER_C -> ThermalState.NORMAL
                temperatureC <= CRITICAL_RECOVER_C -> ThermalState.WARM
                else -> ThermalState.CRITICAL
            }
        }
    }

    /** 格式化 76dp 导航栏用的紧凑温度文案（如 `44°C`，≤4 字符）。 */
    fun formatTemperatureChip(temperatureC: Int?): String? =
        temperatureC?.let { "$it°C" }

    /** 计算温控生效后的目标帧率。 */
    fun targetFps(baseFps: Int, state: ThermalState): Int {
        val clampedBase = baseFps.coerceIn(VideoConfig.MIN_FPS, VideoConfig.MAX_FPS)
        return when (state) {
            ThermalState.NORMAL -> clampedBase
            ThermalState.WARM -> minOf(clampedBase, WARM_MAX_FPS).coerceAtLeast(VideoConfig.MIN_FPS)
            ThermalState.CRITICAL -> VideoConfig.MIN_FPS
        }
    }

    /** 计算温控生效后的自适应码率上限。 */
    fun bitrateCeiling(configuredCeiling: Int, minBitrate: Int, state: ThermalState): Int {
        val safeCeiling = maxOf(minBitrate, configuredCeiling)
        return when (state) {
            ThermalState.NORMAL -> safeCeiling
            ThermalState.WARM -> maxOf(
                minBitrate,
                (safeCeiling.toLong() * WARM_BITRATE_PERCENT / PERCENT_DENOMINATOR).toInt(),
            )
            ThermalState.CRITICAL -> minBitrate
        }
    }
}
