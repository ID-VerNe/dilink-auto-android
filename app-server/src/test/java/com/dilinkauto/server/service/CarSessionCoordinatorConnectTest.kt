package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dilinkauto.server.R
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 验证初次连接手机（WiFi 探测）失败时，不连坐取消父作用域 connectionScope 或调用 handleDisconnect（issue #127），
 * 以及手动 IP 连接失败复位、取消连接不写入 userDisconnected 的行为。
 */
class CarSessionCoordinatorConnectTest {

    private class FakeStringContext : ContextWrapper(null) {
        private val fakeRes = object : android.content.res.Resources(null, null, null) {
            override fun getString(id: Int): String = when (id) {
                R.string.status_connecting -> "Connecting…"
                R.string.status_connect_cancelled -> "Connection cancelled"
                else -> "res#$id"
            }

            override fun getString(id: Int, vararg formatArgs: Any?): String = when (id) {
                R.string.status_manual_connect_failed -> "Failed to connect to ${formatArgs.firstOrNull()}"
                else -> "res#$id(${formatArgs.joinToString()})"
            }
        }

        override fun getResources(): android.content.res.Resources = fakeRes
    }

    private class InMemoryPrefs : SharedPreferences {
        private val store = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = store
        override fun getString(key: String?, defValue: String?): String? = (store[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (store[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (store[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (store[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (store[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (store[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = store.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = also { pending[key!!] = values }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun remove(key: String?): SharedPreferences.Editor = also { removals.add(key!!) }
            override fun clear(): SharedPreferences.Editor = also { removals.addAll(store.keys) }
            override fun commit(): Boolean { flush(); return true }
            override fun apply() = flush()
            private fun flush() {
                removals.forEach { store.remove(it) }
                store.putAll(pending)
            }
        }
    }

    private fun allocateCoordinator(): CarSessionCoordinator {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, CarSessionCoordinator::class.java) as CarSessionCoordinator
    }

    private fun allocateAdbTracker(): CarAdbTracker {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, CarAdbTracker::class.java) as CarAdbTracker
    }

    private fun allocateCarPrefs(): CarPrefs {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return (allocateInstance.invoke(unsafe, CarPrefs::class.java) as CarPrefs).also {
            setField(it, "prefs", InMemoryPrefs())
        }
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

    @Test
    fun testConnectToPhoneFailureDoesNotCancelConnectionScopeOrEnterBackoff() = runBlocking {
        val coordinator = allocateCoordinator()
        val adbTracker = allocateAdbTracker()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val stateFlow = MutableStateFlow(CarConnectionService.State.CONNECTING)
        setField(coordinator, "scope", testScope)
        setField(coordinator, "_state", stateFlow)
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(coordinator, "audioExecutor", java.util.concurrent.Executors.newSingleThreadExecutor())
        setField(coordinator, "handshakeDone", false)
        setField(coordinator, "consecutiveFailures", 0)
        setField(coordinator, "teardownGuard", AtomicBoolean(false))

        val parentJob = Job()
        setField(coordinator, "connectionScope", parentJob)

        // 尝试连接一个不可达的主机/端口，connectToPhone 将抛出 IOException (Connection refused 等)
        coordinator.connectToPhone("127.0.0.1", 59999)

        // 等待 connectJob 完成
        var attempts = 0
        while (attempts < 50) {
            val job = coordinator.javaClass.getDeclaredField("connectJob").apply { isAccessible = true }.get(coordinator) as? Job
            if (job == null || !job.isActive) {
                break
            }
            Thread.sleep(50)
            attempts++
        }

        // 验证：
        // 1. connectionScope (parentJob) 仍然处于 active 状态，未被 cancel
        assertTrue("connectionScope 必须保持活跃，不能被单次 WiFi 建连异常连坐取消", parentJob.isActive)
        assertFalse("connectionScope 不应被标记为 cancelled", parentJob.isCancelled)

        // 2. 状态保持 CONNECTING，不跌入 IDLE
        assertEquals("状态应维持 CONNECTING", CarConnectionService.State.CONNECTING, stateFlow.value)

        // 3. 失败次数 consecutiveFailures 不递增
        val failures = coordinator.javaClass.getDeclaredField("consecutiveFailures").apply { isAccessible = true }.getInt(coordinator)
        assertEquals("consecutiveFailures 不应递增", 0, failures)

        parentJob.cancel()
    }

    @Test
    fun testManualConnectFailureResetsToIdleWithErrorMessage() = runBlocking {
        val coordinator = allocateCoordinator()
        val adbTracker = allocateAdbTracker()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val stateFlow = MutableStateFlow(CarConnectionService.State.CONNECTING)
        val statusFlow = MutableStateFlow("Connecting…")
        setField(coordinator, "context", FakeStringContext())
        setField(coordinator, "scope", testScope)
        setField(coordinator, "_state", stateFlow)
        setField(coordinator, "_statusMessage", statusFlow)
        setField(coordinator, "logWriter", CarLogWriter("test-manual-fail") { null })
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(coordinator, "audioPlayer", com.dilinkauto.server.decoder.AudioPlayer())
        setField(coordinator, "audioExecutor", java.util.concurrent.Executors.newSingleThreadExecutor())
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "handshakeDone", false)
        setField(coordinator, "consecutiveFailures", 0)
        setField(coordinator, "teardownGuard", AtomicBoolean(false))

        val parentJob = Job()
        setField(coordinator, "connectionScope", parentJob)

        coordinator.connectToPhone("127.0.0.1", 59999, manualAttempt = true)

        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline && stateFlow.value != CarConnectionService.State.IDLE) {
            Thread.sleep(20)
        }

        assertEquals("手动 IP 连接失败后必须回到 IDLE", CarConnectionService.State.IDLE, stateFlow.value)
        assertTrue("手动 IP 连接失败后必须取消 connectionScope", parentJob.isCancelled)
        assertTrue(
            "手动 IP 连接失败后必须写入包含目标主机的错误文案，实际=${statusFlow.value}",
            statusFlow.value.contains("127.0.0.1"),
        )
    }

    @Test
    fun testCancelConnectStopsActiveJobsWithoutSettingUserDisconnected() {
        val coordinator = allocateCoordinator()
        val carPrefs = allocateCarPrefs()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val stateFlow = MutableStateFlow(CarConnectionService.State.CONNECTING)
        val phoneNameFlow = MutableStateFlow("Pixel 9")
        val videoReadyFlow = MutableStateFlow(false)
        val statusFlow = MutableStateFlow("Connecting…")

        setField(coordinator, "context", FakeStringContext())
        setField(coordinator, "scope", testScope)
        setField(coordinator, "carPrefs", carPrefs)
        setField(coordinator, "_state", stateFlow)
        setField(coordinator, "_phoneName", phoneNameFlow)
        setField(coordinator, "_videoReady", videoReadyFlow)
        setField(coordinator, "_statusMessage", statusFlow)
        setField(coordinator, "logWriter", CarLogWriter("test-cancel") { null })
        setField(coordinator, "audioExecutor", java.util.concurrent.Executors.newSingleThreadExecutor())
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "surfaceWait", SurfaceWaitLogger())
        setField(
            coordinator,
            "viewportGate",
            ViewportRehandshakeGate(
                debounceMs = 700,
                schedule = { _, _ -> ViewportRehandshakeGate.Cancelable { } },
                request = { },
                isInFlight = { false },
            ),
        )

        val connectionScope = Job()
        val connectJob = Job()
        val discoveryJob = Job()
        setField(coordinator, "connectionScope", connectionScope)
        setField(coordinator, "connectJob", connectJob)
        setField(coordinator, "discoveryJob", discoveryJob)

        coordinator.cancelConnect()

        assertEquals("取消连接后应回到 IDLE", CarConnectionService.State.IDLE, stateFlow.value)
        assertTrue("connectionScope 必须被取消", connectionScope.isCancelled)
        assertTrue("connectJob 必须被取消", connectJob.isCancelled)
        assertTrue("discoveryJob 必须被取消", discoveryJob.isCancelled)
        assertFalse("取消连接不得写入 userDisconnected，避免永久抑制自动连接", carPrefs.userDisconnected)
        assertEquals("取消连接后应清空设备名", "", phoneNameFlow.value)
        assertEquals("取消连接后应展示取消文案", "Connection cancelled", statusFlow.value)
        assertNull(
            "connectionScope 引用应已清空",
            coordinator.javaClass.getDeclaredField("connectionScope").apply { isAccessible = true }.get(coordinator),
        )
    }
}
