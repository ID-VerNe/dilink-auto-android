package com.dilinkauto.client.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.dilinkauto.protocol.AppListMessage
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.DataMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [AppListBuilder] 与 [IconHashGate] 合并防抖、串行发送与发送后提交的并发回归测试。
 */
class AppListBuilderCoalescingTest {

    private class TestResolveInfo(
        pkg: String,
        private val label: String,
    ) : ResolveInfo() {
        init {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = ".MainActivity"
            }
        }

        override fun loadLabel(pm: PackageManager): CharSequence = label
    }

    @Suppress("DEPRECATION")
    private class CountingPackageManager(
        private val resolveInfos: List<ResolveInfo>,
    ) : StubPackageManager() {
        val queryCalls = AtomicInteger(0)
        val componentCalls = AtomicInteger(0)
        val packageInfoCalls = AtomicInteger(0)

        override fun onQueryIntentActivities(flags: Int): MutableList<ResolveInfo> {
            queryCalls.incrementAndGet()
            return resolveInfos.toMutableList()
        }

        override fun onGetComponentEnabledSetting(): Int {
            componentCalls.incrementAndGet()
            return PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }

        override fun onGetPackageInfo(packageName: String?, flags: Int): PackageInfo {
            packageInfoCalls.incrementAndGet()
            return PackageInfo().apply {
                this.packageName = packageName ?: ""
                lastUpdateTime = DEFAULT_UPDATE_TIME
            }
        }
    }

    private class FakeContext(private val pm: PackageManager) : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager = pm
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) =
                apply { pending[key!!] = values?.toSet() }

            override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }
            override fun remove(key: String?) = apply { pending[key!!] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }

    private fun openLoopbackPair(): Pair<SocketChannel, SocketChannel> {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        val port = (server.localAddress as InetSocketAddress).port
        val client = SocketChannel.open(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
        val accepted = server.accept()
        server.close()
        return client to accepted
    }

    @Test
    fun `rapid allowlist burst coalesces into single build and single wire frame`() {
        val allPkgs = (0 until BURST_APP_COUNT).map { "com.example.app$it" }
        val pm = CountingPackageManager(allPkgs.map { TestResolveInfo(it, it) })
        val ctx = FakeContext(pm)
        val repo = AllowlistRepository(ctx, InMemoryPrefs(), isServiceRunning = { false })
        val provider = AppInfoProvider(ctx) { _, _, _, _ -> byteArrayOf(1, 2, 3, 4) }

        val (clientSock, serverSock) = openLoopbackPair()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val clientConn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        val received = CopyOnWriteArrayList<AppListMessage>()
        val firstFrameLatch = CountDownLatch(1)
        serverConn.onFrames(Channel.DATA) { frame ->
            if (frame.messageType == DataMsg.APP_LIST) {
                received.add(AppListMessage.decode(frame.payload))
                firstFrameLatch.countDown()
            }
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        try {
            val builder = AppListBuilder(ctx, scope, provider, repo)
            var finalSet = emptySet<String>()
            repeat(BURST_TOGGLE_COUNT) { step ->
                finalSet = allPkgs.take(step + 1).toSet()
                repo.saveAllowedPackages(finalSet, notifyService = false)
                builder.sendAppList(clientConn, debounceMs = TEST_DEBOUNCE_MS)
            }

            assertTrue("合并后的唯一 APP_LIST 帧应按时到达", firstFrameLatch.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))
            Thread.sleep(SETTLE_WAIT_MS)

            assertEquals("10 次快速切换应仅发送 1 帧", 1, received.size)
            assertEquals("唯一帧应匹配最终白名单", finalSet, received[0].apps.map { it.packageName }.toSet())
            assertEquals("PackageManager.queryIntentActivities 应只调用 1 次", 1, pm.queryCalls.get())
            assertEquals("component 查询应仅执行最终白名单数量次", finalSet.size, pm.componentCalls.get())
            assertEquals("packageInfo 查询应仅执行最终白名单数量次", finalSet.size, pm.packageInfoCalls.get())
        } finally {
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `zero debounce dispatches immediately without waiting`() {
        val pm = CountingPackageManager(listOf(TestResolveInfo("com.example.a", "App A")))
        val ctx = FakeContext(pm)
        val repo = AllowlistRepository(ctx, InMemoryPrefs(), isServiceRunning = { false })
        repo.saveAllowedPackages(setOf("com.example.a"), notifyService = false)
        val provider = AppInfoProvider(ctx) { _, _, _, _ -> byteArrayOf(5, 6) }

        val (clientSock, serverSock) = openLoopbackPair()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val clientConn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        val latch = CountDownLatch(1)
        serverConn.onFrames(Channel.DATA) { frame ->
            if (frame.messageType == DataMsg.APP_LIST) latch.countDown()
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        try {
            val builder = AppListBuilder(ctx, scope, provider, repo)
            val startNs = System.nanoTime()
            builder.sendAppList(clientConn, debounceMs = 0L)
            assertTrue("0ms 防抖发送应立即到达", latch.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))
            val elapsedMs = (System.nanoTime() - startNs) / NANOS_PER_MS
            assertTrue("立即发送不应等待白名单防抖窗口（实测 ${elapsedMs}ms）", elapsedMs < AppListBuilder.ALLOWLIST_DEBOUNCE_MS)
        } finally {
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `cancelled build does not commit hashes so subsequent rebuild still sends icons`() {
        val pm = CountingPackageManager(listOf(TestResolveInfo("com.example.a", "App A")))
        val ctx = FakeContext(pm)
        val repo = AllowlistRepository(ctx, InMemoryPrefs(), isServiceRunning = { false })
        repo.saveAllowedPackages(setOf("com.example.a"), notifyService = false)
        val gate = IconHashGate()
        val firstBuildStarted = CountDownLatch(1)
        val allowFirstBuildFinish = CountDownLatch(1)
        val iconLoadCount = AtomicInteger(0)
        val provider = AppInfoProvider(ctx) { _, _, _, _ ->
            if (iconLoadCount.incrementAndGet() == 1) {
                firstBuildStarted.countDown()
                allowFirstBuildFinish.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS)
            }
            byteArrayOf(9, 8, 7)
        }

        val (clientSock, serverSock) = openLoopbackPair()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val clientConn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        val received = CopyOnWriteArrayList<AppListMessage>()
        val frameLatch = CountDownLatch(1)
        serverConn.onFrames(Channel.DATA) { frame ->
            if (frame.messageType == DataMsg.APP_LIST) {
                received.add(AppListMessage.decode(frame.payload))
                frameLatch.countDown()
            }
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        try {
            val builder = AppListBuilder(ctx, scope, provider, repo, gate)
            builder.sendAppList(clientConn)
            assertTrue("首次构建应进入图标加载阶段", firstBuildStarted.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))

            // 触发新构建取消旧构建，再放行旧构建退出
            builder.sendAppList(clientConn)
            allowFirstBuildFinish.countDown()

            assertTrue("新构建应完成发送", frameLatch.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))
            Thread.sleep(SETTLE_WAIT_MS)

            assertEquals("被取消的旧构建不应发送帧，仅新构建发 1 帧", 1, received.size)
            assertEquals("新构建必须携带完整图标字节", 3, received[0].apps.single().iconPng.size)
        } finally {
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `resetIconHashes during in-flight build prevents stale hash commit`() {
        val pm = CountingPackageManager(listOf(TestResolveInfo("com.example.a", "App A")))
        val ctx = FakeContext(pm)
        val repo = AllowlistRepository(ctx, InMemoryPrefs(), isServiceRunning = { false })
        repo.saveAllowedPackages(setOf("com.example.a"), notifyService = false)
        val gate = IconHashGate()
        val buildStarted = CountDownLatch(1)
        val resumeBuild = CountDownLatch(1)
        val loadCount = AtomicInteger(0)
        val provider = AppInfoProvider(ctx) { _, _, _, _ ->
            if (loadCount.incrementAndGet() == 1) {
                buildStarted.countDown()
                resumeBuild.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS)
            }
            byteArrayOf(4, 5, 6)
        }

        val (clientSock, serverSock) = openLoopbackPair()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val clientConn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        val received = CopyOnWriteArrayList<AppListMessage>()
        val firstFrame = CountDownLatch(1)
        val secondFrame = CountDownLatch(2)
        serverConn.onFrames(Channel.DATA) { frame ->
            if (frame.messageType == DataMsg.APP_LIST) {
                received.add(AppListMessage.decode(frame.payload))
                firstFrame.countDown()
                secondFrame.countDown()
            }
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        try {
            val builder = AppListBuilder(ctx, scope, provider, repo, gate)
            builder.sendAppList(clientConn)
            assertTrue("构建应已启动", buildStarted.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))

            // 模拟会话断连重置发生在在途构建提交之前
            builder.resetIconHashes()
            resumeBuild.countDown()
            assertTrue("第一帧应发送完成", firstFrame.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))
            Thread.sleep(SETTLE_WAIT_MS)

            // 重置后的下一次构建仍必须重发图标，因为第一帧的旧代数提交已被丢弃
            builder.sendAppList(clientConn)
            assertTrue("第二帧应发送完成", secondFrame.await(WAIT_TIMEOUT_SEC, TimeUnit.SECONDS))
            assertEquals("重置后的下一次发送仍应携带图标 PNG", 3, received[1].apps.single().iconPng.size)
        } finally {
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `send failure does not commit candidate hashes into IconHashGate`() {
        val gate = IconHashGate()
        val gen = gate.currentGeneration()
        val staged = HashMap<String, String>()
        val bytes = gate.iconForStaged("com.example.fail", "h1", staged) { byteArrayOf(1, 2, 3) }
        assertEquals(3, bytes.size)
        assertEquals("h1", staged["com.example.fail"])

        // 模拟 sendData 失败，未调用 commitIfGeneration：下一次仍必须重新加载图标
        val stagedRetry = HashMap<String, String>()
        val retryBytes = gate.iconForStaged("com.example.fail", "h1", stagedRetry) { byteArrayOf(1, 2, 3) }
        assertEquals("未提交前重试必须重新加载图标", 3, retryBytes.size)

        // 发送成功后提交，再次读取才被抑制
        assertTrue(gate.commitIfGeneration(gen, stagedRetry))
        val suppressed = gate.iconForStaged("com.example.fail", "h1", HashMap()) { byteArrayOf(1, 2, 3) }
        assertTrue("提交后相同哈希应跳过图标加载", suppressed.isEmpty())
    }

    companion object {
        private const val DEFAULT_UPDATE_TIME = 1_000L
        private const val BURST_APP_COUNT = 30
        private const val BURST_TOGGLE_COUNT = 10
        private const val TEST_DEBOUNCE_MS = 80L
        private const val SETTLE_WAIT_MS = 200L
        private const val WAIT_TIMEOUT_SEC = 5L
        private const val NANOS_PER_MS = 1_000_000L
    }
}
