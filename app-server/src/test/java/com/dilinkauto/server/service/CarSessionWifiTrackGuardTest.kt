package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.Discovery
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PhoneStatus
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.protocol.Ports
import com.dilinkauto.server.AppIconCache
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.decoder.AudioPlayer
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import com.dilinkauto.server.decoder.VideoDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 验证 CarSessionCoordinator 的 WiFi 网关轮询 Job 追踪、同目标在途建连去重、
 * 不同目标/用户显式连接抢占、失败后恢复重试以及各生命周期清理。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CarSessionWifiTrackGuardTest {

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
            override fun commit(): Boolean {
                flush()
                return true
            }
            override fun apply() = flush()

            private fun flush() {
                removals.forEach { store.remove(it) }
                store.putAll(pending)
            }
        }
    }

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        ServerApp::class.java.getDeclaredField("iconCache").apply {
            isAccessible = true
            set(null, AppIconCache(File(System.getProperty("java.io.tmpdir"), "dilink-icon-test-wifi-guard")))
        }
    }

    @After
    fun tearDown() {
        testScope.cancel()
        Dispatchers.resetMain()
    }

    @Suppress("UNCHECKED_CAST")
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

    private fun getField(obj: Any, name: String): Any? {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                return f.get(obj)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun newCoordinator(
        initialState: CarConnectionService.State = CarConnectionService.State.CONNECTING,
        onAudioTeardown: (() -> Unit)? = null,
    ): CarSessionCoordinator {
        val carPrefs = allocateInstance(CarPrefs::class.java)
        setField(carPrefs, "prefs", InMemoryPrefs())

        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val baseAudioExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestAudioExec").apply { isDaemon = true }
        }
        val audioExec = if (onAudioTeardown == null) {
            baseAudioExec
        } else {
            object : java.util.concurrent.AbstractExecutorService() {
                override fun shutdown() = baseAudioExec.shutdown()
                override fun shutdownNow(): MutableList<Runnable> = baseAudioExec.shutdownNow()
                override fun isShutdown(): Boolean = baseAudioExec.isShutdown
                override fun isTerminated(): Boolean = baseAudioExec.isTerminated
                override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean =
                    baseAudioExec.awaitTermination(timeout, unit)
                override fun execute(command: Runnable) {
                    onAudioTeardown()
                    baseAudioExec.execute(command)
                }
            }
        }
        val decoderExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestDecoderExec").apply { isDaemon = true }
        }

        setField(coordinator, "context", ContextWrapper(null))
        setField(coordinator, "scope", testScope)
        setField(coordinator, "carPrefs", carPrefs)
        setField(coordinator, "videoDecoder", VideoDecoder())
        setField(coordinator, "audioPlayer", AudioPlayer())
        setField(coordinator, "touchSender", CarTouchSender({ null }, { CarConnectionService.State.IDLE }, { _, _ -> }))
        setField(coordinator, "logWriter", CarLogWriter("test-wifi-guard") { null })
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "appListReceiver", CarAppListReceiver(ContextWrapper(null)))
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(coordinator, "deployVdServer", {})
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "onPhoneStatus", { _: PhoneStatus? -> })
        setField(coordinator, "onPhoneScreenHidden", { _: Boolean -> })
        setField(coordinator, "wifiTrackLock", Any())
        setField(coordinator, "decoderExecutor", decoderExec)
        setField(coordinator, "audioExecutor", audioExec)
        setField(coordinator, "_state", MutableStateFlow(initialState))
        setField(coordinator, "_phoneName", MutableStateFlow(""))
        setField(coordinator, "_phoneAudioSupported", MutableStateFlow(false))
        setField(coordinator, "_phoneTextInputSupported", MutableStateFlow(false))
        setField(coordinator, "_textInputState", MutableStateFlow(0))
        setField(coordinator, "_videoReady", MutableStateFlow(false))
        setField(coordinator, "_statusMessage", MutableStateFlow(""))
        setField(coordinator, "_mediaMetadata", MutableStateFlow<MediaMetadata?>(null))
        setField(coordinator, "_playbackState", MutableStateFlow<PlaybackState?>(null))
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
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
        setField(coordinator, "connectionScope", Job())
        return coordinator
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("条件在 ${timeoutMs}ms 内未满足", predicate())
    }

    @Test
    fun `repeated startWifiTrack cancels previous gatewayPollJob and discoveryJob`() {
        val coordinator = newCoordinator()
        val discoveryFlow = MutableSharedFlow<Discovery.DiscoveredService>()
        coordinator.discoveryFlowProvider = { discoveryFlow }
        coordinator.gatewayIpProvider = { null }
        coordinator.gatewayPollInitialDelayMsOverride = 5_000L
        coordinator.gatewayPollIntervalMsOverride = 5_000L

        coordinator.startWifiTrack()
        val firstPollJob = getField(coordinator, "gatewayPollJob") as? Job
        val firstDiscoveryJob = getField(coordinator, "discoveryJob") as? Job
        assertNotNull("首次 startWifiTrack 必须记录 gatewayPollJob", firstPollJob)
        assertNotNull("首次 startWifiTrack 必须记录 discoveryJob", firstDiscoveryJob)
        assertTrue(firstPollJob!!.isActive)
        assertTrue(firstDiscoveryJob!!.isActive)

        coordinator.startWifiTrack()
        val secondPollJob = getField(coordinator, "gatewayPollJob") as? Job
        val secondDiscoveryJob = getField(coordinator, "discoveryJob") as? Job
        assertNotNull(secondPollJob)
        assertNotNull(secondDiscoveryJob)
        assertNotSame("重复 startWifiTrack 应替换为新 gatewayPollJob", firstPollJob, secondPollJob)
        assertNotSame("重复 startWifiTrack 应替换为新 discoveryJob", firstDiscoveryJob, secondDiscoveryJob)
        assertTrue("旧 gatewayPollJob 必须被取消，避免轮询叠加", firstPollJob.isCancelled)
        assertTrue("旧 discoveryJob 必须被取消", firstDiscoveryJob.isCancelled)
        assertTrue("新 gatewayPollJob 必须保持活跃", secondPollJob!!.isActive)
        assertTrue("新 discoveryJob 必须保持活跃", secondDiscoveryJob!!.isActive)

        coordinator.shutdown()
    }

    @Test
    fun `repeated automatic connectToPhone for same target skips cancel and teardown`() {
        val teardownCount = AtomicInteger(0)
        val coordinator = newCoordinator(onAudioTeardown = { teardownCount.incrementAndGet() })
        val connectStarted = CountDownLatch(1)
        val openCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val gate = CompletableDeferred<Connection>()

        coordinator.connectionOpener = { _, _, _ ->
            openCount.incrementAndGet()
            connectStarted.countDown()
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelledCount.incrementAndGet()
                throw e
            }
        }

        coordinator.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT)
        assertTrue("首个 connectJob 应进入 connectionOpener", connectStarted.await(2, TimeUnit.SECONDS))
        val firstJob = getField(coordinator, "connectJob") as Job
        val teardownAfterFirst = teardownCount.get()

        // 模拟网关轮询 / mDNS 多次重复命中同一 host:port
        repeat(4) {
            coordinator.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT)
        }

        assertSame("同目标自动重入不得替换在途 connectJob", firstJob, getField(coordinator, "connectJob"))
        assertTrue("同目标在途 connectJob 不得被取消", firstJob.isActive)
        assertEquals("同目标自动重入不得重复发起底层建连", 1, openCount.get())
        assertEquals("同目标自动重入不得触发 CancellationException", 0, cancelledCount.get())
        assertEquals("同目标自动重入不得调用 disconnectAllConnections", teardownAfterFirst, teardownCount.get())
        assertEquals(
            CarSessionCoordinator.ConnectTarget("192.168.43.1", Ports.DEFAULT_PORT),
            getField(coordinator, "activeConnectTarget"),
        )

        coordinator.shutdown()
    }

    @Test
    fun `connectToPhone with different host or port preempts prior attempt without clobbering new target`() {
        val teardownCount = AtomicInteger(0)
        val coordinator = newCoordinator(onAudioTeardown = { teardownCount.incrementAndGet() })
        val startedTargets = CopyOnWriteArrayList<Pair<String, Int>>()
        val gates = CopyOnWriteArrayList<CompletableDeferred<Connection>>()
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val thirdStarted = CountDownLatch(1)

        coordinator.connectionOpener = { host, port, _ ->
            startedTargets.add(host to port)
            val deferred = CompletableDeferred<Connection>()
            gates.add(deferred)
            when (startedTargets.size) {
                1 -> firstStarted.countDown()
                2 -> secondStarted.countDown()
                3 -> thirdStarted.countDown()
            }
            deferred.await()
        }

        // 1. 首个目标
        coordinator.connectToPhone("192.168.43.1", 9636)
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))
        val job1 = getField(coordinator, "connectJob") as Job
        val teardownBeforePreempt = teardownCount.get()

        // 2. 切换不同 host：必须取消 job1 并开启 job2
        coordinator.connectToPhone("192.168.43.2", 9636)
        assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
        val job2 = getField(coordinator, "connectJob") as Job
        assertNotSame(job1, job2)
        awaitCondition { job1.isCancelled && !job1.isActive }
        assertTrue("新目标 connectJob 必须保持活跃", job2.isActive)
        assertTrue("切换目标应触发一次清理", teardownCount.get() > teardownBeforePreempt)
        assertEquals(
            "旧 job1 取消收尾不得清空新目标 activeConnectTarget",
            CarSessionCoordinator.ConnectTarget("192.168.43.2", 9636),
            getField(coordinator, "activeConnectTarget"),
        )
        assertSame("旧 job1 取消收尾不得清空新 connectJob", job2, getField(coordinator, "connectJob"))

        // 3. 切换不同 port：必须取消 job2 并开启 job3
        coordinator.connectToPhone("192.168.43.2", 9637)
        assertTrue(thirdStarted.await(2, TimeUnit.SECONDS))
        val job3 = getField(coordinator, "connectJob") as Job
        assertNotSame(job2, job3)
        awaitCondition { job2.isCancelled && !job2.isActive }
        assertTrue(job3.isActive)
        assertEquals(
            CarSessionCoordinator.ConnectTarget("192.168.43.2", 9637),
            getField(coordinator, "activeConnectTarget"),
        )

        coordinator.shutdown()
    }

    @Test
    fun `explicit user beginConnect preempts in-flight automatic connect for same host and port`() {
        val coordinator = newCoordinator()
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val openCount = AtomicInteger(0)

        coordinator.connectionOpener = { _, _, _ ->
            val n = openCount.incrementAndGet()
            if (n == 1) firstStarted.countDown()
            if (n == 2) secondStarted.countDown()
            CompletableDeferred<Connection>().await()
        }

        coordinator.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT, force = false)
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))
        val autoJob = getField(coordinator, "connectJob") as Job

        // 用户手动输入同一 IP:port 发起显式连接，必须取消旧自动任务并立即重试
        coordinator.beginConnect("192.168.43.1", Ports.DEFAULT_PORT, ConnectTrigger.USER_MANUAL_IP)
        assertTrue("显式用户连接必须触发新一轮建连", secondStarted.await(2, TimeUnit.SECONDS))
        val manualJob = getField(coordinator, "connectJob") as Job

        assertNotSame("显式连接必须替换在途自动 connectJob", autoJob, manualJob)
        awaitCondition { autoJob.isCancelled && !autoJob.isActive }
        assertTrue(manualJob.isActive)
        assertEquals(2, openCount.get())

        coordinator.shutdown()
    }

    @Test
    fun `after failed connectJob next gateway poll tick starts a fresh attempt`() {
        val coordinator = newCoordinator()
        val discoveryFlow = MutableSharedFlow<Discovery.DiscoveredService>()
        val openCount = AtomicInteger(0)
        val secondAttemptStarted = CountDownLatch(1)

        coordinator.discoveryFlowProvider = { discoveryFlow }
        coordinator.gatewayIpProvider = { "192.168.43.1" }
        coordinator.gatewayPollInitialDelayMsOverride = 10L
        coordinator.gatewayPollIntervalMsOverride = 30L
        coordinator.connectionOpener = { _, _, _ ->
            val attempt = openCount.incrementAndGet()
            if (attempt == 1) {
                throw IOException("simulated connect timeout")
            }
            secondAttemptStarted.countDown()
            CompletableDeferred<Connection>().await()
        }

        coordinator.startWifiTrack()

        assertTrue(
            "首次建连失败清场后，下一拍网关轮询必须发起新的建连尝试",
            secondAttemptStarted.await(3, TimeUnit.SECONDS),
        )
        assertTrue("至少应发起两次建连尝试", openCount.get() >= 2)

        coordinator.shutdown()
    }

    @Test
    fun `gateway poll ticks do not cancel slow in-flight handshake to same target`() {
        val teardownCount = AtomicInteger(0)
        val coordinator = newCoordinator(onAudioTeardown = { teardownCount.incrementAndGet() })
        val discoveryFlow = MutableSharedFlow<Discovery.DiscoveredService>()
        val probeCount = AtomicInteger(0)
        val openCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fourProbesDone = CountDownLatch(4)

        coordinator.discoveryFlowProvider = { discoveryFlow }
        coordinator.gatewayIpProvider = {
            probeCount.incrementAndGet()
            fourProbesDone.countDown()
            "192.168.43.1"
        }
        coordinator.gatewayPollInitialDelayMsOverride = 10L
        coordinator.gatewayPollIntervalMsOverride = 25L
        coordinator.connectionOpener = { _, _, _ ->
            openCount.incrementAndGet()
            try {
                CompletableDeferred<Connection>().await()
            } catch (e: CancellationException) {
                cancelledCount.incrementAndGet()
                throw e
            }
        }

        coordinator.startWifiTrack()
        assertTrue("网关轮询应至少完成 4 拍探测", fourProbesDone.await(3, TimeUnit.SECONDS))
        // 留一点时间让第 4 拍 connectToPhone 返回
        Thread.sleep(30)

        assertTrue("网关探针应被多拍轮询调用", probeCount.get() >= 4)
        assertEquals("在途同目标握手期间，多拍网关轮询只应发起 1 次底层建连", 1, openCount.get())
        assertEquals("多拍网关轮询不得取消在途握手", 0, cancelledCount.get())
        assertEquals("只应在首次建连前调用 1 次 disconnectAllConnections", 1, teardownCount.get())

        coordinator.shutdown()
    }

    @Test
    fun `handleDisconnect shutdown and rehandshakeOnExistingControlLocked cancel and clear gatewayPollJob`() = runBlocking {
        // 1. handleDisconnect 清理
        val c1 = newCoordinator()
        c1.discoveryFlowProvider = { MutableSharedFlow() }
        c1.gatewayIpProvider = { null }
        c1.gatewayPollInitialDelayMsOverride = 5_000L
        c1.gatewayPollIntervalMsOverride = 5_000L
        c1.connectionOpener = { _, _, _ -> CompletableDeferred<Connection>().await() }
        c1.startWifiTrack()
        c1.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT)

        val poll1 = getField(c1, "gatewayPollJob") as Job
        val disc1 = getField(c1, "discoveryJob") as Job
        val conn1 = getField(c1, "connectJob") as Job

        c1.handleDisconnect()
        assertTrue("handleDisconnect 必须取消 gatewayPollJob", poll1.isCancelled)
        assertTrue("handleDisconnect 必须取消 discoveryJob", disc1.isCancelled)
        assertTrue("handleDisconnect 必须取消 connectJob", conn1.isCancelled)
        assertNull("handleDisconnect 必须清空 gatewayPollJob", getField(c1, "gatewayPollJob"))
        assertNull("handleDisconnect 必须清空 connectJob", getField(c1, "connectJob"))
        assertNull("handleDisconnect 必须清空 activeConnectTarget", getField(c1, "activeConnectTarget"))

        // 2. shutdown 清理
        val c2 = newCoordinator()
        c2.discoveryFlowProvider = { MutableSharedFlow() }
        c2.gatewayIpProvider = { null }
        c2.gatewayPollInitialDelayMsOverride = 5_000L
        c2.gatewayPollIntervalMsOverride = 5_000L
        c2.connectionOpener = { _, _, _ -> CompletableDeferred<Connection>().await() }
        c2.startWifiTrack()
        c2.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT)

        val poll2 = getField(c2, "gatewayPollJob") as Job
        val disc2 = getField(c2, "discoveryJob") as Job
        val conn2 = getField(c2, "connectJob") as Job

        c2.shutdown()
        assertTrue("shutdown 必须取消 gatewayPollJob", poll2.isCancelled)
        assertTrue("shutdown 必须取消 discoveryJob", disc2.isCancelled)
        assertTrue("shutdown 必须取消 connectJob", conn2.isCancelled)
        assertNull("shutdown 必须清空 gatewayPollJob", getField(c2, "gatewayPollJob"))
        assertNull("shutdown 必须清空 connectJob", getField(c2, "connectJob"))
        assertNull("shutdown 必须清空 activeConnectTarget", getField(c2, "activeConnectTarget"))

        // 3. rehandshakeOnExistingControlLocked 清理
        val c3 = newCoordinator()
        c3.discoveryFlowProvider = { MutableSharedFlow() }
        c3.gatewayIpProvider = { null }
        c3.gatewayPollInitialDelayMsOverride = 5_000L
        c3.gatewayPollIntervalMsOverride = 5_000L
        c3.connectionOpener = { _, _, _ -> CompletableDeferred<Connection>().await() }
        c3.startWifiTrack()
        c3.connectToPhone("192.168.43.1", Ports.DEFAULT_PORT)

        val poll3 = getField(c3, "gatewayPollJob") as Job
        val disc3 = getField(c3, "discoveryJob") as Job
        val conn3 = getField(c3, "connectJob") as Job

        val dummyCtrl = allocateInstance(Connection::class.java)
        // sendHandshake 阶段无真实 socket 会走异常捕获并调 handleDisconnect，但前置的 Job 清理必须已生效
        try {
            c3.rehandshakeOnExistingControlLocked(dummyCtrl, 1408, 792, 240)
        } catch (_: Exception) {
        }
        assertTrue("rehandshakeOnExistingControlLocked 必须取消 gatewayPollJob", poll3.isCancelled)
        assertTrue("rehandshakeOnExistingControlLocked 必须取消 discoveryJob", disc3.isCancelled)
        assertTrue("rehandshakeOnExistingControlLocked 必须取消 connectJob", conn3.isCancelled)
        assertNull("rehandshakeOnExistingControlLocked 必须清空 gatewayPollJob", getField(c3, "gatewayPollJob"))
        assertNull("rehandshakeOnExistingControlLocked 必须清空 activeConnectTarget", getField(c3, "activeConnectTarget"))
        c3.shutdown()
    }
}
