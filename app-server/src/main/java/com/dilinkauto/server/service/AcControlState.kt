package com.dilinkauto.server.service

/**
 * 空调控制的 UI 状态（issue #278-PA 温度档 / #278-PB 全量控制）。
 *
 * - [temperatureC]：主驾区设定温度（℃），恒在 [AcControlState.TEMP_MIN_C] 到 [AcControlState.TEMP_MAX_C] 之间；
 * - [started]：空调是否开启（`getAcStartState()`，1/0）；`null` = 读不到；
 * - [windLevel]：风量 0–7（`getAcWindLevel()`）；`null` = 读不到；
 * - [windMode]：出风方向 1–7（`getAcWindMode()`，见 [AcWindMode]）；`null` = 读不到；
 * - [cycleMode]：内外循环 0/1（`getAcCycleMode()`，[AcControlState.CYCLE_IN]/[AcControlState.CYCLE_OUT]）；
 * - [ventilation]：通风开/关（`getAcVentilationState()`）；
 * - [compressor]：A/C 压缩机开/关（`getAcCompressorMode()`）。
 *
 * 子项读不到时为 `null`，UI 只渲染有效项；温度仍是 chip 渲染的前置条件（PA 契约不变）。
 */
data class AcUiState(
    val temperatureC: Int,
    val started: Boolean?,
    val windLevel: Int? = null,
    val windMode: Int? = null,
    val cycleMode: Int? = null,
    val ventilation: Boolean? = null,
    val compressor: Boolean? = null,
)

/**
 * 出风方向（`AC_WINDMODE_*`）。取值来源：issue #277 §2 空调写链路矩阵（SDK 常量名
 * `AC_WINDMODE_FACE=1 / FACEFOOT=2 / FOOT=3 / FOOTDEFROST=4 / DEFROST=5 /
 * FACEFOOTDEFROST=6 / FACEDEFROST=7`）；2026-11-28 实车 `getAcWindMode()` 回读 1
 * 与面板「吹面」一致，其余档位由矩阵常量名映射。
 */
enum class AcWindMode(val raw: Int) {
    FACE(1),
    FACE_FOOT(2),
    FOOT(3),
    FOOT_DEFROST(4),
    DEFROST(5),
    FACE_FOOT_DEFROST(6),
    FACE_DEFROST(7),
    ;

    companion object {
        fun from(raw: Int?): AcWindMode? = entries.firstOrNull { it.raw == raw }

        /** 循环切到下一个模式（7 → 1）。 */
        fun next(current: Int?): AcWindMode {
            val idx = entries.indexOfFirst { it.raw == current }
            return if (idx < 0) entries.first() else entries[(idx + 1) % entries.size]
        }
    }
}

/**
 * 空调控制的纯函数与边界常量（issue #278-PA 温度 + #278-PB 全量，全单测钉死）。
 *
 * 常量值逐条对照实车反射（2026-11-28，车机 logcat）：
 * - 温度边界 `AC_TEMP_IN_CELSIUS_MIN/MAX = 17/33`；
 * - 主驾温区 `AC_TEMPERATURE_MAIN = 1`；
 * - 写来源恒传 `AC_CTRL_SOURCE_UI_KEY = 0`；
 * - 温度单位恒传 `AC_TEMPERATURE_UNIT_OC = 1`（℃）；
 * - 写返回码 `AC_COMMAND_SUCCESS = 0`，失败为负值；
 * - 风量 `AC_WINDLEVEL_0..7`；
 * - 出风 `AC_WINDMODE_FACE=1 … FACEDEFROST=7`；
 * - 循环 `AC_CYCLEMODE_INLOOP=1 / OUTLOOP=0`；
 * - 通风 `AC_VENTILATION_STATE_ON/OFF=1/0`；
 * - 压缩机 `AC_COMPRESSOR_ON/OFF=1/0`。
 */
object AcControlState {
    const val TEMP_MIN_C = 17
    const val TEMP_MAX_C = 33

    /** 主驾温区 `AC_TEMPERATURE_MAIN = 1`（温度读写都只走主驾，issue 明确不做分区）。 */
    const val TEMP_AREA_MAIN = 1

    /** `getAcStartState()` 的开/关取值（`AC_POWER_ON/OFF = 1/0`）。 */
    const val AC_START_ON = 1
    const val AC_START_OFF = 0

    /** 风量范围（`AC_WINDLEVEL_0..7`）。 */
    const val WIND_MIN = 0
    const val WIND_MAX = 7

    /** 内外循环（`AC_CYCLEMODE_INLOOP=1 / OUTLOOP=0`）。 */
    const val CYCLE_IN = 1
    const val CYCLE_OUT = 0

    /** 通用开关（通风/压缩机）取值。 */
    const val SWITCH_ON = 1
    const val SWITCH_OFF = 0

    /** SDK 写命令的成功返回码；其余（BUSY/TIMEOUT/INVALID_VALUE/FAILED）都按失败处理。 */
    const val COMMAND_SUCCESS = 0

    /** 温度钳制（写前必过，防止把越界值发给车机）。 */
    fun clampTemp(t: Int): Int = t.coerceIn(TEMP_MIN_C, TEMP_MAX_C)

    /** 温度行「+」是否可点（Nielsen #5：到 33 置灰，约束优于报错，不发 toast）。 */
    fun canStepUp(t: Int): Boolean = t < TEMP_MAX_C

    /** 温度行「−」是否可点（到 17 置灰）。 */
    fun canStepDown(t: Int): Boolean = t > TEMP_MIN_C

    /**
     * 读回的温度是否有效（读链路可能回哨兵/越界值——探针 #195 见过 8191/65535 这类无效值；
     * 无效读数不得当温度上屏，也不得触发写链路）。
     */
    fun isValidTemp(t: Int): Boolean = t in TEMP_MIN_C..TEMP_MAX_C

    /** 风量钳制（0–7）。 */
    fun clampWind(level: Int): Int = level.coerceIn(WIND_MIN, WIND_MAX)

    /** 风量「+」是否可点（到 7 置灰）。 */
    fun canWindUp(level: Int): Boolean = level < WIND_MAX

    /** 风量「−」是否可点（到 0 置灰）。 */
    fun canWindDown(level: Int): Boolean = level > WIND_MIN

    /** 读回的风量是否有效。 */
    fun isValidWind(level: Int): Boolean = level in WIND_MIN..WIND_MAX

    /** 读回的出风模式是否有效（1–7）。 */
    fun isValidWindMode(mode: Int): Boolean = AcWindMode.from(mode) != null

    /** 读回的循环模式是否有效。 */
    fun isValidCycle(mode: Int): Boolean = mode == CYCLE_IN || mode == CYCLE_OUT

    /** `0/1` → 布尔；其它（含哨兵）→ null。 */
    fun parseOnOff(raw: Int?): Boolean? = when (raw) {
        SWITCH_ON -> true
        SWITCH_OFF -> false
        else -> null
    }

    /** 循环模式取反（内 ↔ 外）。 */
    fun toggleCycle(current: Int): Int = if (current == CYCLE_IN) CYCLE_OUT else CYCLE_IN

    /**
     * chip 文本的结构化判定：[AcChipLabel.Hidden] = 不渲染 chip（无有效数据，不留死入口，
     * issue #278 UX 表 S2）；[AcChipLabel.Off] = 空调关；[AcChipLabel.Temp] = 当前设定温度。
     */
    fun chipLabel(state: AcUiState?): AcChipLabel {
        val t = state?.temperatureC ?: return AcChipLabel.Hidden
        if (!isValidTemp(t)) return AcChipLabel.Hidden
        return if (state.started == false) AcChipLabel.Off else AcChipLabel.Temp(t)
    }

    /** chip / 弹出块的温度文本：`24°`（≤4 字符，满足左栏 76dp 定宽 chip 约束）。 */
    fun formatChipTemp(t: Int): String = "$t°"

    /** `getAcStartState()` 原始返回值 → 三态（true 开 / false 关 / null 读不到）。 */
    fun parseStartState(raw: Int?): Boolean? = when (raw) {
        AC_START_ON -> true
        AC_START_OFF -> false
        else -> null
    }
}

/** 空调 chip 的渲染判定结果，文本本地化归 UI 层。 */
sealed interface AcChipLabel {
    /** 当前设定温度（`24°`）。 */
    data class Temp(val value: Int) : AcChipLabel

    /** 空调关闭（「关」/“Off”，本地化文本由 UI 层出）。 */
    object Off : AcChipLabel

    /** 无有效数据：整个 chip 不渲染。 */
    object Hidden : AcChipLabel
}
