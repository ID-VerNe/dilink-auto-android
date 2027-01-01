package com.dilinkauto.server.service

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.util.DisplayMetrics
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.VideoMsg
import com.dilinkauto.server.R
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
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
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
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

    private fun fakeContext(): Context {
        val metrics = DisplayMetrics().apply {
            widthPixels = 1920
            heightPixels = 1080
            density = 1.5f
            densityDpi = 240
        }
        val fakeResources = object : Resources(null, null, null) {
            override fun getDisplayMetrics(): DisplayMetrics = metrics
        }
        val pkgInfo = PackageInfo().apply {
            @Suppress("DEPRECATION")
            versionCode = 1
            versionName = "test"
        }
        val fakePm = object : PackageManager() {
            override fun getPackageInfo(packageName: String, flags: Int): PackageInfo = pkgInfo
            override fun getPackageInfo(versionedPackage: android.content.pm.VersionedPackage, flags: Int): PackageInfo = pkgInfo
            override fun currentToCanonicalPackageNames(names: Array<out String>): Array<String> = emptyArray()
            override fun canonicalToCurrentPackageNames(names: Array<out String>): Array<String> = emptyArray()
            override fun getLaunchIntentForPackage(packageName: String): android.content.Intent? = null
            override fun getLeanbackLaunchIntentForPackage(packageName: String): android.content.Intent? = null
            override fun getPackageGids(packageName: String): IntArray = IntArray(0)
            override fun getPackageGids(packageName: String, flags: Int): IntArray = IntArray(0)
            override fun getPackageUid(packageName: String, flags: Int): Int = 0
            override fun getPermissionInfo(permName: String, flags: Int): android.content.pm.PermissionInfo = throw UnsupportedOperationException()
            override fun queryPermissionsByGroup(permissionGroup: String?, flags: Int): MutableList<android.content.pm.PermissionInfo> = mutableListOf()
            override fun getPermissionGroupInfo(groupName: String, flags: Int): android.content.pm.PermissionGroupInfo = throw UnsupportedOperationException()
            override fun getAllPermissionGroups(flags: Int): MutableList<android.content.pm.PermissionGroupInfo> = mutableListOf()
            override fun getApplicationInfo(packageName: String, flags: Int): android.content.pm.ApplicationInfo = throw UnsupportedOperationException()
            override fun getActivityInfo(component: android.content.ComponentName, flags: Int): android.content.pm.ActivityInfo = throw UnsupportedOperationException()
            override fun getReceiverInfo(component: android.content.ComponentName, flags: Int): android.content.pm.ActivityInfo = throw UnsupportedOperationException()
            override fun getServiceInfo(component: android.content.ComponentName, flags: Int): android.content.pm.ServiceInfo = throw UnsupportedOperationException()
            override fun getProviderInfo(component: android.content.ComponentName, flags: Int): android.content.pm.ProviderInfo = throw UnsupportedOperationException()
            override fun getInstalledPackages(flags: Int): MutableList<PackageInfo> = mutableListOf()
            override fun getPackagesHoldingPermissions(permissions: Array<out String>, flags: Int): MutableList<PackageInfo> = mutableListOf()
            override fun checkPermission(permName: String, packageName: String): Int = PERMISSION_DENIED
            override fun isPermissionRevokedByPolicy(permName: String, packageName: String): Boolean = false
            override fun addPermission(info: android.content.pm.PermissionInfo): Boolean = false
            override fun addPermissionAsync(info: android.content.pm.PermissionInfo): Boolean = false
            override fun removePermission(permName: String) {}
            override fun checkSignatures(packageName1: String, packageName2: String): Int = SIGNATURE_NO_MATCH
            override fun checkSignatures(uid1: Int, uid2: Int): Int = SIGNATURE_NO_MATCH
            override fun getPackagesForUid(uid: Int): Array<String>? = null
            override fun getNameForUid(uid: Int): String? = null
            override fun getInstalledApplications(flags: Int): MutableList<android.content.pm.ApplicationInfo> = mutableListOf()
            override fun isInstantApp(): Boolean = false
            override fun isInstantApp(packageName: String): Boolean = false
            override fun getInstantAppCookieMaxBytes(): Int = 0
            override fun getInstantAppCookie(): ByteArray = ByteArray(0)
            override fun clearInstantAppCookie() {}
            override fun updateInstantAppCookie(cookie: ByteArray?) {}
            override fun getSystemSharedLibraryNames(): Array<String>? = null
            override fun getSharedLibraries(flags: Int): MutableList<android.content.pm.SharedLibraryInfo> = mutableListOf()
            override fun getChangedPackages(sequenceNumber: Int): android.content.pm.ChangedPackages? = null
            override fun getSystemAvailableFeatures(): Array<android.content.pm.FeatureInfo> = emptyArray()
            override fun hasSystemFeature(featureName: String): Boolean = false
            override fun hasSystemFeature(featureName: String, version: Int): Boolean = false
            override fun resolveActivity(intent: android.content.Intent, flags: Int): android.content.pm.ResolveInfo? = null
            override fun queryIntentActivities(intent: android.content.Intent, flags: Int): MutableList<android.content.pm.ResolveInfo> = mutableListOf()
            override fun queryIntentActivityOptions(caller: android.content.ComponentName?, specifics: Array<out android.content.Intent>?, intent: android.content.Intent, flags: Int): MutableList<android.content.pm.ResolveInfo> = mutableListOf()
            override fun queryBroadcastReceivers(intent: android.content.Intent, flags: Int): MutableList<android.content.pm.ResolveInfo> = mutableListOf()
            override fun resolveService(intent: android.content.Intent, flags: Int): android.content.pm.ResolveInfo? = null
            override fun queryIntentServices(intent: android.content.Intent, flags: Int): MutableList<android.content.pm.ResolveInfo> = mutableListOf()
            override fun queryIntentContentProviders(intent: android.content.Intent, flags: Int): MutableList<android.content.pm.ResolveInfo> = mutableListOf()
            override fun resolveContentProvider(authority: String, flags: Int): android.content.pm.ProviderInfo? = null
            override fun queryContentProviders(processName: String?, uid: Int, flags: Int): MutableList<android.content.pm.ProviderInfo> = mutableListOf()
            override fun getInstrumentationInfo(className: android.content.ComponentName, flags: Int): android.content.pm.InstrumentationInfo = throw UnsupportedOperationException()
            override fun queryInstrumentation(targetPackage: String, flags: Int): MutableList<android.content.pm.InstrumentationInfo> = mutableListOf()
            override fun getDrawable(packageName: String, resid: Int, appInfo: android.content.pm.ApplicationInfo?): android.graphics.drawable.Drawable? = null
            override fun getActivityIcon(activityName: android.content.ComponentName): android.graphics.drawable.Drawable = throw UnsupportedOperationException()
            override fun getActivityIcon(intent: android.content.Intent): android.graphics.drawable.Drawable = throw UnsupportedOperationException()
            override fun getActivityBanner(activityName: android.content.ComponentName): android.graphics.drawable.Drawable? = null
            override fun getActivityBanner(intent: android.content.Intent): android.graphics.drawable.Drawable? = null
            override fun getDefaultActivityIcon(): android.graphics.drawable.Drawable = throw UnsupportedOperationException()
            override fun getApplicationIcon(info: android.content.pm.ApplicationInfo): android.graphics.drawable.Drawable = throw UnsupportedOperationException()
            override fun getApplicationIcon(packageName: String): android.graphics.drawable.Drawable = throw UnsupportedOperationException()
            override fun getApplicationBanner(info: android.content.pm.ApplicationInfo): android.graphics.drawable.Drawable? = null
            override fun getApplicationBanner(packageName: String): android.graphics.drawable.Drawable? = null
            override fun getActivityLogo(activityName: android.content.ComponentName): android.graphics.drawable.Drawable? = null
            override fun getActivityLogo(intent: android.content.Intent): android.graphics.drawable.Drawable? = null
            override fun getApplicationLogo(info: android.content.pm.ApplicationInfo): android.graphics.drawable.Drawable? = null
            override fun getApplicationLogo(packageName: String): android.graphics.drawable.Drawable? = null
            override fun getUserBadgedIcon(drawable: android.graphics.drawable.Drawable, user: android.os.UserHandle): android.graphics.drawable.Drawable = drawable
            override fun getUserBadgedDrawableForDensity(drawable: android.graphics.drawable.Drawable, user: android.os.UserHandle, badgeLocation: android.graphics.Rect?, badgeDensity: Int): android.graphics.drawable.Drawable = drawable
            override fun getUserBadgedLabel(label: CharSequence, user: android.os.UserHandle): CharSequence = label
            override fun getText(packageName: String, resid: Int, appInfo: android.content.pm.ApplicationInfo?): CharSequence? = null
            override fun getXml(packageName: String, resid: Int, appInfo: android.content.pm.ApplicationInfo?): android.content.res.XmlResourceParser? = null
            override fun getApplicationLabel(info: android.content.pm.ApplicationInfo): CharSequence = ""
            override fun getResourcesForActivity(activityName: android.content.ComponentName): Resources = fakeResources
            override fun getResourcesForApplication(app: android.content.pm.ApplicationInfo): Resources = fakeResources
            override fun getResourcesForApplication(packageName: String): Resources = fakeResources
            override fun verifyPendingInstall(id: Int, verificationCode: Int) {}
            override fun extendVerificationTimeout(id: Int, verificationCodeAtTimeout: Int, millisecondsToDelay: Long) {}
            override fun setInstallerPackageName(targetPackage: String, installerPackageName: String?) {}
            override fun getInstallerPackageName(packageName: String): String? = null
            override fun addPackageToPreferred(packageName: String) {}
            override fun removePackageFromPreferred(packageName: String) {}
            override fun getPreferredPackages(flags: Int): MutableList<PackageInfo> = mutableListOf()
            override fun addPreferredActivity(filter: android.content.IntentFilter, match: Int, set: Array<out android.content.ComponentName>?, activity: android.content.ComponentName) {}
            override fun clearPackagePreferredActivities(packageName: String) {}
            override fun getPreferredActivities(outFilters: MutableList<android.content.IntentFilter>, outActivities: MutableList<android.content.ComponentName>, packageName: String?): Int = 0
            override fun setComponentEnabledSetting(componentName: android.content.ComponentName, newState: Int, flags: Int) {}
            override fun getComponentEnabledSetting(componentName: android.content.ComponentName): Int = COMPONENT_ENABLED_STATE_DEFAULT
            override fun setApplicationEnabledSetting(packageName: String, newState: Int, flags: Int) {}
            override fun getApplicationEnabledSetting(packageName: String): Int = COMPONENT_ENABLED_STATE_DEFAULT
            override fun isSafeMode(): Boolean = false
            override fun setApplicationCategoryHint(packageName: String, categoryHint: Int) {}
            override fun getPackageInstaller(): android.content.pm.PackageInstaller = throw UnsupportedOperationException()
            override fun canRequestPackageInstalls(): Boolean = false
        }
        val fakePrefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getInt" -> args[1]
                "getLong" -> args[1]
                "getFloat" -> args[1]
                "getBoolean" -> args[1]
                "getString" -> args[1]
                "getStringSet" -> args[1]
                "getAll" -> emptyMap<String, Any>()
                "contains" -> false
                else -> null
            }
        } as SharedPreferences

        return object : ContextWrapper(null) {
            override fun getResources(): Resources = fakeResources
            override fun getPackageManager(): PackageManager = fakePm
            override fun getPackageName(): String = "com.dilinkauto.server.test"
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = fakePrefs
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `connectToPhone enqueues HANDSHAKE_REQUEST before full offline CAR_LOG burst`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val audioExecutor = Executors.newSingleThreadExecutor()
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = (server.localAddress as InetSocketAddress).port

        val coordinator = allocateCoordinator()
        val ctx = fakeContext()
        val clock = AtomicLong(10)
        val logWriter = CarLogWriter("test-handshake-order", { clock.get() }, { coordinator.controlConnection })
        logWriter.setEnabled(true)
        logWriter.start()

        setField(coordinator, "context", ctx)
        setField(coordinator, "scope", testScope)
        setField(coordinator, "carPrefs", CarPrefs(ctx))
        setField(coordinator, "logWriter", logWriter)
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "audioExecutor", audioExecutor)
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "targetFps", 30)
        setField(coordinator, "handshakeDone", false)
        setField(coordinator, "reHandshakeInFlight", false)
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
        setField(coordinator, "_state", MutableStateFlow(CarConnectionService.State.CONNECTING))

        var serverConn: Connection? = null
        try {
            // 预先把离线缓冲填满到 10,000 行，模拟断线重连时的最坏日志突发。
            val bufCountField = CarLogWriter::class.java.getDeclaredField("bufferCount").apply { isAccessible = true }
            val bufCount = bufCountField.get(logWriter) as AtomicInteger
            for (i in 0 until 10_000) {
                logWriter.send("pre-reconnect-$i")
                if (i % 512 == 511) {
                    val target = i + 1
                    val deadline = System.currentTimeMillis() + 5000
                    while (bufCount.get() < target && System.currentTimeMillis() < deadline) {
                        Thread.sleep(5)
                    }
                }
            }
            val fillDeadline = System.currentTimeMillis() + 5000
            while (bufCount.get() < 10_000 && System.currentTimeMillis() < fillDeadline) {
                Thread.sleep(5)
            }
            assertEquals("离线缓冲应先填满 10,000 行", 10_000, bufCount.get())

            val receivedOrder = Collections.synchronizedList(ArrayList<Pair<Byte, Byte>>())
            val handshakeLatch = CountDownLatch(1)
            val firstLogLatch = CountDownLatch(1)

            val acceptThread = Thread {
                val accepted = server.accept()
                val conn = Connection(accepted, serverScope)
                serverConn = conn
                conn.onFrames(Channel.CONTROL) { frame ->
                    receivedOrder.add(frame.channel to frame.messageType)
                    if (frame.messageType == ControlMsg.HANDSHAKE_REQUEST) {
                        handshakeLatch.countDown()
                    }
                }
                conn.onFrames(Channel.DATA) { frame ->
                    receivedOrder.add(frame.channel to frame.messageType)
                    if (frame.messageType == DataMsg.CAR_LOG) {
                        firstLogLatch.countDown()
                    }
                }
                conn.start(enableHeartbeat = false)
            }.apply {
                isDaemon = true
                start()
            }

            coordinator.connectionOpener = { h, p, s -> Connection.connect(h, p, s) }
            coordinator.connectToPhone("127.0.0.1", port)

            assertTrue("对端必须在超时内收到 HANDSHAKE_REQUEST", handshakeLatch.await(5, TimeUnit.SECONDS))
            assertTrue("对端随后应收到离线 CAR_LOG 回放", firstLogLatch.await(5, TimeUnit.SECONDS))
            acceptThread.join(2000)

            val snapshot = synchronized(receivedOrder) { receivedOrder.toList() }
            assertEquals(
                "首个到达对端的帧必须是 HANDSHAKE_REQUEST，严禁被离线 CAR_LOG 抢先",
                Channel.CONTROL to ControlMsg.HANDSHAKE_REQUEST,
                snapshot.first(),
            )
            assertTrue("握手成功入队后 handshakeDone 应为 true", coordinator.handshakeDone)
        } finally {
            logWriter.shutdown()
            coordinator.disconnectAllConnections(clearListeners = true)
            serverConn?.disconnect()
            server.close()
            testScope.cancel()
            serverScope.cancel()
            audioExecutor.shutdownNow()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `connectToPhone triggers failure path and leaves handshakeDone false when sendControl returns false`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val audioExecutor = Executors.newSingleThreadExecutor()
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = (server.localAddress as InetSocketAddress).port
        val clientSock = SocketChannel.open()
        clientSock.connect(InetSocketAddress("127.0.0.1", port))
        val accepted = server.accept()
        server.close()

        val coordinator = allocateCoordinator()
        val ctx = fakeContext()
        val logWriter = CarLogWriter("test-handshake-fail", { 0L }, { coordinator.controlConnection })
        val stateFlow = MutableStateFlow(CarConnectionService.State.CONNECTING)

        setField(coordinator, "context", ctx)
        setField(coordinator, "scope", testScope)
        setField(coordinator, "carPrefs", CarPrefs(ctx))
        setField(coordinator, "logWriter", logWriter)
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "audioExecutor", audioExecutor)
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "targetFps", 30)
        setField(coordinator, "handshakeDone", false)
        setField(coordinator, "reHandshakeInFlight", false)
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
        setField(coordinator, "_state", stateFlow)
        val fakeConnectJob = Job()
        setField(coordinator, "connectJob", fakeConnectJob)

        val saturatedCtrl = Connection(clientSock, testScope)
        // 不启动 writer，先把 64 槽写队列填满，使 ctrl.sendControl(HANDSHAKE_REQUEST) 必然返回 false。
        repeat(Connection.QUEUE_CAPACITY) {
            saturatedCtrl.sendFrameSuspending(FrameCodec.Frame(Channel.VIDEO, VideoMsg.FRAME, ByteArray(16)))
        }

        try {
            coordinator.completeControlConnect(saturatedCtrl, "127.0.0.1", port)

            assertFalse("sendControl 返回 false 时绝不能置 handshakeDone=true", coordinator.handshakeDone)
            assertNull("握手入队失败时 controlConnection 应保持 null", coordinator.controlConnection)
            assertFalse("握手入队失败时应主动断开临时控制连接", saturatedCtrl.isConnected)
            val currentConnectJob = coordinator.javaClass.getDeclaredField("connectJob").apply { isAccessible = true }.get(coordinator)
            assertNull("建连失败路径应清空 connectJob", currentConnectJob)
        } finally {
            logWriter.shutdown()
            saturatedCtrl.disconnect()
            try {
                accepted.close()
            } catch (_: Exception) {}
            testScope.cancel()
            audioExecutor.shutdownNow()
            Dispatchers.resetMain()
        }
    }
}
