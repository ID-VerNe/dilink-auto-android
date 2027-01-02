package com.dilinkauto.server.service

import com.dilinkauto.protocol.PhoneStatus
import com.dilinkauto.protocol.ThermalState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 车机侧电量与温控状态的唯一写入路径（issue #151，[PhoneStatusProvider]）。
 *
 * 钉住四件事：收到合法状态后 UI 状态暴露电量与温控滞回档位；温度缺失回退 NORMAL；
 * 断开会话 [PhoneStatusProvider.clear] 回到 null 并重置滞回；[PhoneStatusProvider.stop]
 * 同样清空，避免服务重启后旧值或旧温控档位残留。
 */
class PhoneStatusProviderTest {

    private val sink = MutableStateFlow<PhoneStatusUiState?>(null)
    private val provider = PhoneStatusProvider(sink)

    @Test
    fun `初始状态为 null`() {
        assertNull(provider.state.value)
    }

    @Test
    fun `收到状态后暴露 level charging 与温度和温控档位`() {
        provider.onStatus(PhoneStatus(level = 86, charging = true, temperatureC = 30))
        assertEquals(
            PhoneStatusUiState(
                level = 86,
                charging = true,
                temperatureC = 30,
                thermalState = ThermalState.NORMAL,
            ),
            provider.state.value,
        )
    }

    @Test
    fun `温度达到 43 进入 WARM 41 保持滞回 40 恢复 NORMAL`() {
        provider.onStatus(PhoneStatus(level = 80, charging = true, temperatureC = 43))
        assertEquals(ThermalState.WARM, provider.state.value?.thermalState)
        assertEquals(43, provider.state.value?.temperatureC)

        provider.onStatus(PhoneStatus(level = 79, charging = true, temperatureC = 41))
        assertEquals(ThermalState.WARM, provider.state.value?.thermalState)

        provider.onStatus(PhoneStatus(level = 79, charging = true, temperatureC = 40))
        assertEquals(ThermalState.NORMAL, provider.state.value?.thermalState)
    }

    @Test
    fun `温度达到 47 升级 CRITICAL 且 44 退回 WARM`() {
        provider.onStatus(PhoneStatus(level = 70, charging = true, temperatureC = 47))
        assertEquals(ThermalState.CRITICAL, provider.state.value?.thermalState)

        provider.onStatus(PhoneStatus(level = 70, charging = true, temperatureC = 45))
        assertEquals(ThermalState.CRITICAL, provider.state.value?.thermalState)

        provider.onStatus(PhoneStatus(level = 70, charging = true, temperatureC = 44))
        assertEquals(ThermalState.WARM, provider.state.value?.thermalState)
    }

    @Test
    fun `温度为 null 时保持 NORMAL`() {
        provider.onStatus(PhoneStatus(level = 60, charging = false, temperatureC = 45))
        assertEquals(ThermalState.WARM, provider.state.value?.thermalState)

        provider.onStatus(PhoneStatus(level = 60, charging = false, temperatureC = null))
        assertEquals(ThermalState.NORMAL, provider.state.value?.thermalState)
        assertNull(provider.state.value?.temperatureC)
    }

    @Test
    fun `clear 后回到 null 并重置温控滞回状态`() {
        provider.onStatus(PhoneStatus(level = 42, charging = false, temperatureC = 44))
        assertEquals(ThermalState.WARM, provider.state.value?.thermalState)
        provider.clear()
        assertNull(provider.state.value)

        // 重连后 41°C 不应继承上一会话的 WARM 滞回
        provider.onStatus(PhoneStatus(level = 42, charging = false, temperatureC = 41))
        assertEquals(ThermalState.NORMAL, provider.state.value?.thermalState)
    }

    @Test
    fun `stop 清空状态并重置温控滞回状态`() {
        provider.onStatus(PhoneStatus(level = 42, charging = false, temperatureC = 47))
        provider.stop()
        assertNull(provider.state.value)

        provider.onStatus(PhoneStatus(level = 42, charging = false, temperatureC = 42))
        assertEquals(ThermalState.NORMAL, provider.state.value?.thermalState)
    }

    @Test
    fun `start 从干净状态开始`() {
        sink.value = PhoneStatusUiState(level = 99, charging = false)
        provider.start()
        assertNull(provider.state.value)
    }
}
