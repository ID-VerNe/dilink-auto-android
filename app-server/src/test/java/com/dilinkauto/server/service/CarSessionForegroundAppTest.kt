package com.dilinkauto.server.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.VdLifecycle
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * issue #527：车机端 `handleControlFrame` 消费 `ControlMsg.APP_STARTED`（VD 前台应用回报）
 * 更新 `foregroundApp`；坏帧只丢不崩、不清空已有前台；`VD_STACK_EMPTY` 清空前台。
 *
 * 沿用 [CarSessionPhoneScreenStateTest] 的 `Unsafe.allocateInstance` + 反射注入范式。
 */
class CarSessionForegroundAppTest {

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

    private fun newCoordinator(): Pair<CarSessionCoordinator, MutableStateFlow<String?>> {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        setField(coordinator, "logWriter", CarLogWriter("test-527", { 0L }, { null }))
        val flow = MutableStateFlow<String?>(null)
        setField(coordinator, "_foregroundApp", flow)
        setField(coordinator, "_vdStackEmpty", MutableSharedFlow<Unit>(extraBufferCapacity = 1))
        return coordinator to flow
    }

    @Test
    fun `app started with valid package updates foreground app`() {
        val (coordinator, flow) = newCoordinator()
        assertNull("初始应为无前台", flow.value)

        invokeHandleControlFrame(
            coordinator,
            ControlMsg.APP_STARTED,
            VdLifecycle.encodeForegroundApp("com.music.player"),
        )
        assertEquals("com.music.player", flow.value)
    }

    @Test
    fun `app started with none marker clears foreground app`() {
        val (coordinator, flow) = newCoordinator()
        flow.value = "com.music.player"

        invokeHandleControlFrame(
            coordinator,
            ControlMsg.APP_STARTED,
            VdLifecycle.encodeForegroundApp(null),
        )
        assertNull("收到无前台标记应清空", flow.value)
    }

    @Test
    fun `malformed app started frames are dropped without crashing or changing state`() {
        val (coordinator, flow) = newCoordinator()
        flow.value = "com.nav.maps"

        invokeHandleControlFrame(coordinator, ControlMsg.APP_STARTED, ByteArray(0))
        invokeHandleControlFrame(coordinator, ControlMsg.APP_STARTED, byteArrayOf(2))
        invokeHandleControlFrame(
            coordinator,
            ControlMsg.APP_STARTED,
            byteArrayOf(1) + ByteArray(256) { 'a'.code.toByte() },
        )
        invokeHandleControlFrame(
            coordinator,
            ControlMsg.APP_STARTED,
            VdLifecycle.encodeForegroundApp("com.nav.maps") + byteArrayOf(0),
        )

        assertEquals("坏帧不得改变已有前台", "com.nav.maps", flow.value)
    }

    @Test
    fun `vd stack empty clears foreground app`() {
        val (coordinator, flow) = newCoordinator()
        flow.value = "com.music.player"

        invokeHandleControlFrame(coordinator, ControlMsg.VD_STACK_EMPTY, ByteArray(0))
        assertNull("空栈后前台应清空", flow.value)
    }
}
