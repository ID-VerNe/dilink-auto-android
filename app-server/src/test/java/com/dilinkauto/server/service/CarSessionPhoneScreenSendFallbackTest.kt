package com.dilinkauto.server.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * issue #349 回归钉子（基线复现单测）：`SET_DISPLAY_POWER` 发送失败（`inputConnection`
 * 为空 / 发送抛异常）时，车机 Home 开关不得翻成新状态。
 *
 * 沿用 [CarSessionUserDisconnectTest] / [CarSessionPhoneScreenStateTest] 的
 * `Unsafe.allocateInstance` + 反射注入范式：`CarSessionCoordinator` 的依赖包含
 * Android Context / SharedPreferences，纯 JVM 下只能这样构造。
 */
class CarSessionPhoneScreenSendFallbackTest {

    private fun <T> allocateInstance(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun newCoordinator(onHidden: (Boolean) -> Unit): CarSessionCoordinator {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val stateFlow = MutableStateFlow(CarConnectionService.State.STREAMING)
        setField(coordinator, "scope", CoroutineScope(SupervisorJob() + Dispatchers.IO))
        setField(coordinator, "_state", stateFlow)
        // Unsafe 构造不跑字段初始化器，`state` 派生字段需单独回填，否则 service 闸门读到 null。
        setField(coordinator, "state", stateFlow.asStateFlow())
        setField(coordinator, "logWriter", CarLogWriter("test-349", { 0L }, { null }))
        setField(coordinator, "onPhoneScreenHidden", onHidden)
        return coordinator
    }

    private fun newService(coordinator: CarSessionCoordinator): CarConnectionService {
        val ctor = CarConnectionService::class.java.declaredConstructors[0]
        ctor.isAccessible = true
        val args = arrayOfNulls<Any>(ctor.parameterTypes.size)
        val service = ctor.newInstance(*args) as CarConnectionService
        // 把 lazy 委托替换为桩 coordinator（基线尚未改 service，此处仅占位）。
        val delegateField = CarConnectionService::class.java
            .getDeclaredField("sessionCoordinator\$delegate")
        delegateField.isAccessible = true
        delegateField.set(service, lazy { coordinator })
        return service
    }

    @Test
    fun `null inputConnection keeps previous hidden state without flipping switch`() {
        val coordinator = newCoordinator { }
        coordinator.inputConnection = null
        val service = newService(coordinator)

        // 基线状态：隐藏=true；尝试切到显示(false)。未送达时本地开关必须保持 true。
        service.setPhoneScreenHidden(false)

        assertEquals(
            "发送未送达时本地开关不得翻成新状态（issue #349）",
            true,
            service.phoneScreenHidden.value,
        )
    }
}
