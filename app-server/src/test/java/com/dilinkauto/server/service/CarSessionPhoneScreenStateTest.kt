package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.PhoneScreenState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * issue #345：车机端 `handleControlFrame` 消费 `ControlMsg.PHONE_SCREEN_STATE`，
 * 合法帧回调 [onPhoneScreenHidden]，非法帧只丢不崩、不回调。
 *
 * 沿用 [CarSessionUserDisconnectTest] 的 `Unsafe.allocateInstance` + 反射注入范式，
 * 因为 `CarSessionCoordinator` 的依赖包含 Android Context / SharedPreferences。
 */
class CarSessionPhoneScreenStateTest {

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

    private fun invokeHandleControlFrame(coordinator: CarSessionCoordinator, messageType: Byte, payload: ByteArray) {
        val method = CarSessionCoordinator::class.java.getDeclaredMethod(
            "handleControlFrame",
            FrameCodec.Frame::class.java,
        ).apply { isAccessible = true }
        method.invoke(coordinator, FrameCodec.Frame(Channel.CONTROL, messageType, payload))
    }

    private fun newCoordinator(onHidden: (Boolean) -> Unit): CarSessionCoordinator {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        setField(coordinator, "logWriter", CarLogWriter("test-345", { 0L }, { null }))
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "onPhoneScreenHidden", onHidden)
        return coordinator
    }

    @Test
    fun `valid hidden and visible frames update car state via callback`() {
        val seen = mutableListOf<Boolean>()
        val coordinator = newCoordinator { seen += it }

        invokeHandleControlFrame(
            coordinator,
            ControlMsg.PHONE_SCREEN_STATE,
            PhoneScreenState.encodeHidden(true),
        )
        invokeHandleControlFrame(
            coordinator,
            ControlMsg.PHONE_SCREEN_STATE,
            PhoneScreenState.encodeHidden(false),
        )

        assertEquals(listOf(true, false), seen)
    }

    @Test
    fun `malformed phone screen state frames are dropped without callback or crash`() {
        val seen = mutableListOf<Boolean>()
        val coordinator = newCoordinator { seen += it }

        invokeHandleControlFrame(coordinator, ControlMsg.PHONE_SCREEN_STATE, ByteArray(0))
        invokeHandleControlFrame(coordinator, ControlMsg.PHONE_SCREEN_STATE, byteArrayOf(0, 1))
        invokeHandleControlFrame(coordinator, ControlMsg.PHONE_SCREEN_STATE, byteArrayOf(2))
        invokeHandleControlFrame(coordinator, ControlMsg.PHONE_SCREEN_STATE, byteArrayOf(-1))

        assertEquals(emptyList<Boolean>(), seen)
    }
}
