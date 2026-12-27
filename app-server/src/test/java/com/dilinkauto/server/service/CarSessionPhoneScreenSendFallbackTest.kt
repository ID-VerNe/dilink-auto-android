package com.dilinkauto.server.service

import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.FrameCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel

/**
 * issue #349 回归钉子：`SET_DISPLAY_POWER` 发送失败（`inputConnection` 为空 / 发送抛异常）
 * 时，车机 Home 开关不得翻成新状态；发送成功才乐观更新；`PHONE_SCREEN_STATE` 回报
 * 直接覆盖本地状态且不反向回发控制命令。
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

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun createConnection(scope: CoroutineScope): Connection {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = (server.localAddress as InetSocketAddress).port
        val client = SocketChannel.open()
        client.connect(InetSocketAddress("127.0.0.1", port))
        server.accept()
        server.close()
        return Connection(client, scope)
    }

    private fun newService(coordinator: CarSessionCoordinator): CarConnectionService {
        val ctor = CarConnectionService::class.java.declaredConstructors[0]
        ctor.isAccessible = true
        val args = arrayOfNulls<Any>(ctor.parameterTypes.size)
        val service = ctor.newInstance(*args) as CarConnectionService

        val stateFlow = MutableStateFlow(CarConnectionService.State.STREAMING)
        setField(coordinator, "scope", newScope())
        setField(coordinator, "_state", stateFlow)
        // Unsafe 构造不跑字段初始化器，`state` 派生字段需单独回填，否则 service 闸门读到 null。
        setField(coordinator, "state", stateFlow.asStateFlow())
        setField(coordinator, "logWriter", CarLogWriter("test-349", { 0L }, { null }))
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))

        // 把 `PHONE_SCREEN_STATE` 回报 lambda 接到 service 的本地 flow（与生产接线一致）。
        val phoneHiddenField = CarConnectionService::class.java.getDeclaredField("_phoneScreenHidden")
        phoneHiddenField.isAccessible = true
        setField(coordinator, "onPhoneScreenHidden", { hidden: Boolean ->
            @Suppress("UNCHECKED_CAST")
            (phoneHiddenField.get(service) as MutableStateFlow<Boolean>).value = hidden
        })

        // 把 lazy 委托替换为桩 coordinator。
        val delegateField = CarConnectionService::class.java
            .getDeclaredField("sessionCoordinator\$delegate")
        delegateField.isAccessible = true
        delegateField.set(service, lazy { coordinator })
        return service
    }

    /** 取 service 失败事件流（底层 MutableSharedFlow），用于在测试内订阅失败事件。 */
    @Suppress("UNCHECKED_CAST")
    private fun failedFlow(service: CarConnectionService): MutableSharedFlow<Unit> =
        CarConnectionService::class.java.getDeclaredField("_phoneScreenToggleFailed")
            .apply { isAccessible = true }
            .get(service) as MutableSharedFlow<Unit>

    /** 取回报回调（等价于生产 `onPhoneScreenHidden` 触发点），避开私有构造 val 的源码访问。 */
    @Suppress("UNCHECKED_CAST")
    private fun reportCallback(coordinator: CarSessionCoordinator): (Boolean) -> Unit {
        val f = CarSessionCoordinator::class.java.getDeclaredField("onPhoneScreenHidden")
        f.isAccessible = true
        return f.get(coordinator) as (Boolean) -> Unit
    }

    @Test
    fun `null inputConnection keeps previous hidden state and emits failure`() = runBlocking {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        coordinator.inputConnection = null
        val service = newService(coordinator)

        val failures = mutableListOf<Unit>()
        val collectJob = launch { failedFlow(service).collect { failures.add(Unit) } }
        // 等待 collector 注册后再触发，避免发射早于订阅被丢进 replay=0 的缓冲区。
        delay(50)

        // 基线状态：隐藏=true；尝试切到显示(false)。未送达时本地开关必须保持 true。
        service.setPhoneScreenHidden(false)
        delay(50)

        assertEquals(
            "未送达时本地开关不得翻成新状态（issue #349）",
            true,
            service.phoneScreenHidden.value,
        )
        assertEquals("失败事件必须发出，供 UI toast", 1, failures.size)
        collectJob.cancel()
    }

    @Test
    fun `sendControl throws keeps previous hidden state and emits failure`() = runBlocking {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        // 未初始化的 Connection：sendFrame 读取 connected 标志时抛 NPE，走异常路径。
        coordinator.inputConnection = allocateInstance(Connection::class.java)
        val service = newService(coordinator)

        val failures = mutableListOf<Unit>()
        val collectJob = launch { failedFlow(service).collect { failures.add(Unit) } }
        delay(50)

        service.setPhoneScreenHidden(false)
        delay(50)

        assertEquals(
            "发送异常时本地开关回退原值（issue #349）",
            true,
            service.phoneScreenHidden.value,
        )
        assertEquals("异常路径失败事件必须发出", 1, failures.size)
        collectJob.cancel()
    }

    /** 反射关闭私有写队列，模拟「队列关闭 / 满载」导致 `sendControl` 返回 false 的窗口。 */
    @Suppress("UNCHECKED_CAST")
    private fun closeWriteQueue(conn: Connection) {
        val f = Connection::class.java.getDeclaredField("writeQueue")
        f.isAccessible = true
        val queue = f.get(conn) as kotlinx.coroutines.channels.Channel<FrameCodec.Frame>
        queue.close()
    }

    @Test
    fun `sendControl false keeps previous hidden state and emits failure`() = runBlocking {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val conn = createConnection(newScope())
        closeWriteQueue(conn)
        coordinator.inputConnection = conn
        val service = newService(coordinator)

        val failures = mutableListOf<Unit>()
        val collectJob = launch { failedFlow(service).collect { failures.add(Unit) } }
        delay(50)

        // 队列已关闭：sendControl 返回 false，本地开关必须保持原值并发出失败事件。
        service.setPhoneScreenHidden(false)
        delay(50)

        assertEquals(
            "入队失败（返回 false）时本地开关不得翻成新状态（issue #363）",
            true,
            service.phoneScreenHidden.value,
        )
        assertEquals("false 路径失败事件必须发出", 1, failures.size)
        collectJob.cancel()
    }

    @Test
    fun `successful send flips local hidden state`() {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        coordinator.inputConnection = createConnection(newScope())
        val service = newService(coordinator)

        service.setPhoneScreenHidden(false)

        assertFalse("送达成功后本地开关翻成显示状态", service.phoneScreenHidden.value)
    }

    @Test
    fun `phone screen state report overrides local state without reverse send`() {
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val conn = createConnection(newScope())
        coordinator.inputConnection = conn
        val service = newService(coordinator)

        // 手机本地切换到显示：回报直接覆盖本地 flow，不反向调用 setPhoneScreenHidden。
        reportCallback(coordinator)(false)

        assertEquals("PHONE_SCREEN_STATE 回报覆盖本地状态", false, service.phoneScreenHidden.value)
        assertEquals("回报路径不得反向回发控制命令", 0, conn.pendingSends)
    }
}
