package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 温控滞回状态机与编码降载策略单测（[ThermalState] / [ThermalPolicy]）。
 */
class ThermalPolicyTest {

    @Test
    fun `43 度进入 WARM 且 41 到 46 度保持滞回 40 度恢复 NORMAL`() {
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.NORMAL, 42))
        assertEquals(ThermalState.WARM, ThermalPolicy.evaluate(ThermalState.NORMAL, 43))
        assertEquals(ThermalState.WARM, ThermalPolicy.evaluate(ThermalState.WARM, 41))
        assertEquals(ThermalState.WARM, ThermalPolicy.evaluate(ThermalState.WARM, 46))
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.WARM, 40))
    }

    @Test
    fun `47 度升级 CRITICAL 且 45 度保持 44 度退回 WARM 40 度直接恢复 NORMAL`() {
        assertEquals(ThermalState.CRITICAL, ThermalPolicy.evaluate(ThermalState.WARM, 47))
        assertEquals(ThermalState.CRITICAL, ThermalPolicy.evaluate(ThermalState.NORMAL, 47))
        assertEquals(ThermalState.CRITICAL, ThermalPolicy.evaluate(ThermalState.CRITICAL, 45))
        assertEquals(ThermalState.WARM, ThermalPolicy.evaluate(ThermalState.CRITICAL, 44))
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.CRITICAL, 40))
    }

    @Test
    fun `温度缺失时统一回退 NORMAL`() {
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.NORMAL, null))
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.WARM, null))
        assertEquals(ThermalState.NORMAL, ThermalPolicy.evaluate(ThermalState.CRITICAL, null))
    }

    @Test
    fun `单字节协议编解码与未知字节兜底 NORMAL`() {
        assertEquals(ThermalState.NORMAL, ThermalState.fromWireCode(ThermalState.NORMAL.wireCode))
        assertEquals(ThermalState.WARM, ThermalState.fromWireCode(ThermalState.WARM.wireCode))
        assertEquals(ThermalState.CRITICAL, ThermalState.fromWireCode(ThermalState.CRITICAL.wireCode))
        assertEquals(ThermalState.NORMAL, ThermalState.fromWireCode(0x7F))
        assertEquals(0x38.toByte(), ControlMsg.SET_THERMAL_STATE)
    }

    @Test
    fun `帧率与码率上限按温控档位正确换算`() {
        assertEquals(20, ThermalPolicy.targetFps(20, ThermalState.NORMAL))
        assertEquals(15, ThermalPolicy.targetFps(20, ThermalState.WARM))
        assertEquals(12, ThermalPolicy.targetFps(12, ThermalState.WARM))
        assertEquals(VideoConfig.MIN_FPS, ThermalPolicy.targetFps(20, ThermalState.CRITICAL))

        assertEquals(8_000_000, ThermalPolicy.bitrateCeiling(8_000_000, 1_500_000, ThermalState.NORMAL))
        assertEquals(4_800_000, ThermalPolicy.bitrateCeiling(8_000_000, 1_500_000, ThermalState.WARM))
        assertEquals(1_500_000, ThermalPolicy.bitrateCeiling(2_000_000, 1_500_000, ThermalState.WARM))
        assertEquals(1_500_000, ThermalPolicy.bitrateCeiling(8_000_000, 1_500_000, ThermalState.CRITICAL))

        assertEquals("44°C", ThermalPolicy.formatTemperatureChip(44))
        assertNull(ThermalPolicy.formatTemperatureChip(null))
    }
}
