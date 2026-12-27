package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Resources
import android.util.DisplayMetrics
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployExecutor
import com.dilinkauto.protocol.VdProbeResult
import com.dilinkauto.server.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 强类型连接反馈状态机与无线模式排障引导单测：
 *  1. [VdServerDeployer.runSequence] 的 4 个 fail-closed 分支全部发出 [ConnectionFeedbackState.RecoverableFailure]；
 *  2. 无线模式（`devMode == true`）下 [VdServerDeployer.deploy] 绝不误报 `status_no_adb`，改为发出 `status_no_wireless_adb`；
 *  3. [CarSessionCoordinator.retryProjection] 清除失败态进入 [ConnectionFeedbackState.InProgress] 并重新触发部署。
 */
class ConnectionFeedbackRecoveryTest {

    private class FakeResources : Resources(null, null, null) {
        private val metrics = DisplayMetrics().apply {
            widthPixels = 1920
            heightPixels = 1080
            density = 1.5f
            densityDpi = 240
        }

        override fun getDisplayMetrics(): DisplayMetrics = metrics

        override fun getString(id: Int): String = when (id) {
            R.string.status_preparing_vd -> "Preparing virtual display…"
            R.string.status_starting_vd -> "Starting virtual display…"
            R.string.status_vd_failed -> "Projection failed to start"
            R.string.status_no_adb -> "Connect phone to car USB port"
            R.string.status_no_wireless_adb -> "Could not reach your phone wirelessly"
            R.string.status_no_phone_ip -> "Could not find your phone on Wi-Fi"
            else -> "res#$id"
        }

        override fun getString(id: Int, vararg formatArgs: Any?): String = "res#$id(${formatArgs.joinToString()})"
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
        override fun registerOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            // no-op in memory fixture
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            // no-op in memory fixture
        }

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?): SharedPreferences.Editor =
                also { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
                also { pending[key!!] = values }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
                also { pending[key!!] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
                also { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
                also { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
                also { pending[key!!] = value }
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

    private fun <T> allocate(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return allocateInstance.invoke(unsafe, clazz) as T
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

    private fun newCarPrefs(devMode: Boolean): CarPrefs {
        val prefs = InMemoryPrefs()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        }
        return CarPrefs(ctx).also { it.devMode = devMode }
    }

    private fun newDeployFixture(
        devMode: Boolean = false,
        jarVerified: Boolean = true,
        validAuthToken: Boolean = true,
    ): DeployFixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val resources = FakeResources()
        val carPrefs = newCarPrefs(devMode = devMode)
        val adbTracker = allocate(CarAdbTracker::class.java).also {
            setField(it, "log", { _: String, _: String -> })
            setField(it, "autoReconnectAllowed", { _: ConnectTrigger -> false })
        }
        val coordinator = allocate(CarSessionCoordinator::class.java).also {
            it.vdServerStarted = true
            it.sessionAuthToken = if (validAuthToken) "a".repeat(64) else ""
            it.handshakeAllowedPackages = emptySet()
            it.handshakeLifecycleToken = ""
            it.targetFps = 24
            it.phoneHost = "192.168.43.1"
        }
        val failures = mutableListOf<Pair<Int, ConnectionFailureKind>>()
        val statuses = mutableListOf<Int>()
        val deployer = VdServerDeployer(
            resources = resources,
            scope = scope,
            carPrefs = carPrefs,
            adbTrackerProvider = { adbTracker },
            sessionCoordinatorProvider = { coordinator },
            setStatusMessage = { resId, _ -> statuses += resId },
            setFailureFeedback = { resId, kind, _ -> failures += (resId to kind) },
            logSink = { _, _ -> },
        )
        // 用受控 VdJarStaging 替代真实 ADB shell 校验，精准覆盖 4 条 fail-closed 路径。
        val staging = VdJarStaging(
            embeddedJarProvider = { null },
            executeAdb = { jarVerified },
            executeAdbWithInput = { _, _ -> false },
            logSink = { _, _ -> },
        )
        setField(deployer, "jarStaging", staging)
        return DeployFixture(scope, deployer, coordinator, adbTracker, failures, statuses)
    }

    private data class DeployFixture(
        val scope: CoroutineScope,
        val deployer: VdServerDeployer,
        val coordinator: CarSessionCoordinator,
        val adbTracker: CarAdbTracker,
        val failures: MutableList<Pair<Int, ConnectionFailureKind>>,
        val statuses: MutableList<Int>,
    )

    private fun stubExecutor(launchSucceeds: Boolean): VdDeployExecutor = object : VdDeployExecutor {
        override suspend fun shellSync(command: String) {
            // no-op in stub
        }
        override suspend fun launch(command: String): Boolean = launchSucceeds
        override suspend fun probe(): VdProbeResult = VdProbeResult.GONE
    }

    @Test
    fun `runSequence emits RecoverableFailure on invalid jar path or sha256`() = runBlocking {
        val f = newDeployFixture()
        try {
            f.deployer.runSequence(stubExecutor(true), "/sdcard/evil.jar", "not-a-sha")

            assertEquals(listOf(R.string.status_vd_failed to ConnectionFailureKind.PROJECTION), f.failures)
            assertFalse("fail-closed 后必须释放 vdServerStarted 以允许重试", f.coordinator.vdServerStarted)
        } finally {
            f.scope.cancel()
        }
    }

    @Test
    fun `runSequence emits RecoverableFailure when SHA-256 verification fails`() = runBlocking {
        val f = newDeployFixture(jarVerified = false)
        try {
            f.deployer.runSequence(stubExecutor(true), VdDeploy.JAR_PATH, "b".repeat(64))

            assertEquals(listOf(R.string.status_vd_failed to ConnectionFailureKind.PROJECTION), f.failures)
            assertFalse(f.coordinator.vdServerStarted)
        } finally {
            f.scope.cancel()
        }
    }

    @Test
    fun `runSequence emits RecoverableFailure when session auth token is missing`() = runBlocking {
        val f = newDeployFixture(jarVerified = true, validAuthToken = false)
        try {
            f.deployer.runSequence(stubExecutor(true), VdDeploy.JAR_PATH, "b".repeat(64))

            assertEquals(listOf(R.string.status_vd_failed to ConnectionFailureKind.PROJECTION), f.failures)
            assertFalse(f.coordinator.vdServerStarted)
        } finally {
            f.scope.cancel()
        }
    }

    @Test
    fun `runSequence emits RecoverableFailure when launch fails`() = runBlocking {
        val f = newDeployFixture(jarVerified = true, validAuthToken = true)
        try {
            f.deployer.runSequence(stubExecutor(launchSucceeds = false), VdDeploy.JAR_PATH, "b".repeat(64))

            assertEquals(listOf(R.string.status_vd_failed to ConnectionFailureKind.PROJECTION), f.failures)
            assertFalse(f.coordinator.vdServerStarted)
        } finally {
            f.scope.cancel()
        }
    }

    @Test
    fun `wireless mode deploy never emits USB status_no_adb`() {
        val f = newDeployFixture(devMode = true)
        try {
            f.coordinator.vdServerStarted = false
            // 直接跳过 2 次 500ms 瞬态重试，进入无 ADB 分支
            setField(f.deployer, "deployRetries", 2)

            f.deployer.deploy()

            assertEquals(
                listOf(R.string.status_no_wireless_adb to ConnectionFailureKind.WIRELESS),
                f.failures,
            )
            assertTrue(
                "无线模式下绝不能发出 status_no_adb",
                f.failures.none { it.first == R.string.status_no_adb } &&
                    f.statuses.none { it == R.string.status_no_adb },
            )
        } finally {
            f.scope.cancel()
        }
    }

    @Test
    fun `retryProjection clears RecoverableFailure and invokes deployVdServer`() {
        val coordinator = allocate(CarSessionCoordinator::class.java)
        val fakeRes = FakeResources()
        val fakeContext = object : ContextWrapper(null) {
            override fun getResources(): Resources = fakeRes
        }
        val statusFlow = MutableStateFlow("Projection failed to start")
        val feedbackFlow = MutableStateFlow<ConnectionFeedbackState>(
            ConnectionFeedbackState.RecoverableFailure(
                message = "Projection failed to start",
                kind = ConnectionFailureKind.PROJECTION,
            ),
        )
        val deployCalls = AtomicInteger(0)

        setField(coordinator, "context", fakeContext)
        setField(coordinator, "_videoReady", MutableStateFlow(false))
        setField(coordinator, "_statusMessage", statusFlow)
        setField(coordinator, "_connectionFeedback", feedbackFlow)
        setField(coordinator, "logWriter", CarLogWriter("test-retry") { null })
        setField(coordinator, "deployVdServer", {
            deployCalls.incrementAndGet()
            Unit
        })
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
        coordinator.vdServerStarted = true

        coordinator.retryProjection()

        assertEquals("retryProjection 必须触发 deployVdServer", 1, deployCalls.get())
        assertFalse("retryProjection 必须重置 vdServerStarted 以允许重新部署", coordinator.vdServerStarted)
        assertTrue(
            "retryProjection 必须将反馈状态切换为 InProgress，实际=${feedbackFlow.value}",
            feedbackFlow.value is ConnectionFeedbackState.InProgress,
        )
        assertNotEquals("Projection failed to start", statusFlow.value)
    }
}
