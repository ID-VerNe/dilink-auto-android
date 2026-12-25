package com.dilinkauto.client.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.dilinkauto.protocol.AppCategory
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
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Unit tests, regression test, and before/after benchmark for early allowlist
 * filtering across [LauncherApps], [AppInfoProvider], and [AppListBuilder].
 */
class AppListFilteringTest {

    private class FakeResolveInfo(
        pkg: String,
        activityName: String,
        private val labelText: String,
        private val onLoadLabel: (String) -> Unit = {},
    ) : ResolveInfo() {
        init {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = activityName
            }
        }

        override fun loadLabel(pm: PackageManager): CharSequence {
            onLoadLabel(activityInfo.packageName)
            return labelText
        }
    }

    @Suppress("DEPRECATION")
    private class FakePackageManager(
        private val resolveInfos: List<ResolveInfo>,
        private val updateTimes: Map<String, Long> = emptyMap(),
        private val componentStateByCallIndex: (Int) -> Int = { PackageManager.COMPONENT_ENABLED_STATE_DEFAULT },
    ) : StubPackageManager() {
        var queryIntentActivitiesCalls = 0
        var getComponentEnabledSettingCalls = 0
        val getPackageInfoCalls = mutableListOf<String>()

        val totalIpcCalls: Int
            get() = queryIntentActivitiesCalls + getComponentEnabledSettingCalls + getPackageInfoCalls.size

        override fun onQueryIntentActivities(flags: Int): MutableList<ResolveInfo> {
            queryIntentActivitiesCalls++
            return resolveInfos.toMutableList()
        }

        override fun onGetComponentEnabledSetting(): Int {
            val idx = getComponentEnabledSettingCalls++
            return componentStateByCallIndex(idx)
        }

        override fun onGetPackageInfo(packageName: String?, flags: Int): PackageInfo {
            val pkg = packageName ?: ""
            getPackageInfoCalls.add(pkg)
            return PackageInfo().apply {
                this.packageName = pkg
                lastUpdateTime = updateTimes[pkg] ?: 1000L
            }
        }
    }

    private class FakeContext(private val pm: PackageManager) : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager = pm
    }

    private class FakePrefs : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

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
        override fun edit(): SharedPreferences.Editor = FakeEditor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        class FakeEditor(private val prefs: FakePrefs) : SharedPreferences.Editor {
            private val temp = mutableMapOf<String, Any?>()
            private var clear = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                temp[key!!] = values?.toSet()
                return this
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun remove(key: String?): SharedPreferences.Editor {
                temp[key!!] = null
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clear = true
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) prefs.map.clear()
                temp.forEach { (k, v) ->
                    if (v == null) prefs.map.remove(k) else prefs.map[k] = v
                }
            }
        }
    }

    private fun createConnectedSockets(): Pair<SocketChannel, SocketChannel> {
        val server = ServerSocketChannel.open()
        server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        val port = (server.localAddress as InetSocketAddress).port
        val client = SocketChannel.open(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
        val accepted = server.accept()
        server.close()
        return client to accepted
    }

    @Test
    fun `non-empty allowlist filters before component checks metadata and icon encoding`() {
        val labelLoads = mutableListOf<String>()
        val iconLoads = mutableListOf<String>()
        val infos = listOf(
            FakeResolveInfo("com.example.blocked1", ".Main", "Blocked 1") { labelLoads.add(it) },
            FakeResolveInfo("com.autonavi.minimap", ".Main", "AMap") { labelLoads.add(it) },
            FakeResolveInfo("com.example.blocked2", ".Main", "Blocked 2") { labelLoads.add(it) },
            FakeResolveInfo("com.tencent.qqmusic", ".Main", "QQ Music") { labelLoads.add(it) },
        )
        val pm = FakePackageManager(
            resolveInfos = infos,
            updateTimes = mapOf("com.autonavi.minimap" to 101L, "com.tencent.qqmusic" to 202L),
        )
        val provider = AppInfoProvider(FakeContext(pm)) { _, pkg, _, _ ->
            iconLoads.add(pkg)
            byteArrayOf(1, 2, 3)
        }

        val allowlist = setOf("com.autonavi.minimap", "com.tencent.qqmusic")
        val apps = provider.build(IconHashGate(), allowlist)

        assertEquals(listOf("com.autonavi.minimap", "com.tencent.qqmusic"), apps.map { it.packageName })
        assertEquals(1, pm.queryIntentActivitiesCalls)
        assertEquals(2, pm.getComponentEnabledSettingCalls)
        assertEquals(listOf("com.autonavi.minimap", "com.tencent.qqmusic"), pm.getPackageInfoCalls)
        assertEquals(listOf("com.autonavi.minimap", "com.tencent.qqmusic"), labelLoads)
        assertEquals(listOf("com.autonavi.minimap", "com.tencent.qqmusic"), iconLoads)
    }

    @Test
    fun `empty allowlist short-circuits PackageManager and still sends empty AppListMessage`() {
        val labelLoads = mutableListOf<String>()
        val iconLoads = mutableListOf<String>()
        val infos = listOf(
            FakeResolveInfo("com.autonavi.minimap", ".Main", "AMap") { labelLoads.add(it) },
            FakeResolveInfo("com.tencent.qqmusic", ".Main", "QQ Music") { labelLoads.add(it) },
        )
        val pm = FakePackageManager(resolveInfos = infos)
        val ctx = FakeContext(pm)
        val provider = AppInfoProvider(ctx) { _, pkg, _, _ ->
            iconLoads.add(pkg)
            byteArrayOf(9, 9)
        }

        // Direct provider check: zero PackageManager IPCs and zero icon encodes
        assertTrue(LauncherApps.queryEnabled(pm, emptySet()).isEmpty())
        assertTrue(provider.build(IconHashGate(), emptySet()).isEmpty())
        assertEquals(0, pm.queryIntentActivitiesCalls)
        assertEquals(0, pm.getComponentEnabledSettingCalls)
        assertTrue(pm.getPackageInfoCalls.isEmpty())
        assertTrue(labelLoads.isEmpty())
        assertTrue(iconLoads.isEmpty())

        // End-to-end AppListBuilder.sendAppList still transmits an empty AppListMessage
        val prefs = FakePrefs()
        val repo = AllowlistRepository(context = ctx, prefs = prefs, isServiceRunning = { false })
        repo.saveAllowedPackages(emptySet(), notifyService = false)

        val (clientSock, serverSock) = createConnectedSockets()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val clientConn = Connection(clientSock, scope)
        val serverConn = Connection(serverSock, scope)
        val received = CopyOnWriteArrayList<AppListMessage>()
        val latch = CountDownLatch(1)

        serverConn.onFrames(Channel.DATA) { frame ->
            if (frame.messageType == DataMsg.APP_LIST) {
                received.add(AppListMessage.decode(frame.payload))
                latch.countDown()
            }
        }
        clientConn.start(enableHeartbeat = false)
        serverConn.start(enableHeartbeat = false)

        try {
            val builder = AppListBuilder(
                context = ctx,
                scope = scope,
                appInfoProvider = provider,
                allowlistRepo = repo,
            )
            builder.sendAppList(clientConn)

            assertTrue("Empty AppListMessage must still be sent to car", latch.await(5, TimeUnit.SECONDS))
            assertEquals(1, received.size)
            assertTrue("Wire AppListMessage should be empty", received[0].apps.isEmpty())
            assertEquals(0, pm.totalIpcCalls)
            assertTrue(iconLoads.isEmpty())
        } finally {
            clientConn.disconnect()
            serverConn.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `null allowlist passes all enabled launcher apps`() {
        val iconLoads = mutableListOf<String>()
        val infos = listOf(
            FakeResolveInfo("com.example.other", ".Main", "Other"),
            FakeResolveInfo("com.autonavi.minimap", ".Main", "AMap"),
            FakeResolveInfo("com.tencent.qqmusic", ".Main", "QQ Music"),
        )
        val pm = FakePackageManager(resolveInfos = infos)
        val provider = AppInfoProvider(FakeContext(pm)) { _, pkg, _, _ ->
            iconLoads.add(pkg)
            byteArrayOf(1, 2)
        }

        val apps = provider.build(IconHashGate(), allowedPackages = null)

        assertEquals(3, apps.size)
        assertEquals(1, pm.queryIntentActivitiesCalls)
        assertEquals(3, pm.getComponentEnabledSettingCalls)
        assertEquals(3, iconLoads.size)
    }

    @Test
    fun `disabled components are excluded even when allowlisted`() {
        val iconLoads = mutableListOf<String>()
        val infos = listOf(
            FakeResolveInfo("com.example.notallowed", ".Main", "Not Allowed"),
            FakeResolveInfo("com.example.disabled", ".Main", "Disabled"),
            FakeResolveInfo("com.example.enabled", ".Main", "Enabled"),
        )
        // Only the two allowlisted apps reach getComponentEnabledSetting:
        // call #0 is com.example.disabled -> DISABLED; call #1 is com.example.enabled -> ENABLED.
        val pm = FakePackageManager(
            resolveInfos = infos,
            componentStateByCallIndex = { idx ->
                if (idx == 0) {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
            },
        )
        val provider = AppInfoProvider(FakeContext(pm)) { _, pkg, _, _ ->
            iconLoads.add(pkg)
            byteArrayOf(7, 8)
        }

        val apps = provider.build(IconHashGate(), setOf("com.example.disabled", "com.example.enabled"))

        assertEquals(listOf("com.example.enabled"), apps.map { it.packageName })
        assertEquals(2, pm.getComponentEnabledSettingCalls)
        assertEquals(listOf("com.example.enabled"), iconLoads)
    }

    @Test
    fun `apps are sorted by category id after allowlist filtering`() {
        val infos = listOf(
            FakeResolveInfo("com.example.misc", ".Main", "Misc"),
            FakeResolveInfo("com.tencent.mm", ".Main", "WeChat"),
            FakeResolveInfo("com.tencent.qqmusic", ".Main", "QQ Music"),
            FakeResolveInfo("com.autonavi.minimap", ".Main", "AMap"),
        )
        val pm = FakePackageManager(resolveInfos = infos)
        val provider = AppInfoProvider(FakeContext(pm)) { _, _, _, _ -> byteArrayOf(1) }

        val apps = provider.build(
            IconHashGate(),
            setOf("com.example.misc", "com.tencent.mm", "com.tencent.qqmusic", "com.autonavi.minimap"),
        )

        assertEquals(
            listOf(
                AppCategory.NAVIGATION,
                AppCategory.MUSIC,
                AppCategory.COMMUNICATION,
                AppCategory.OTHER,
            ),
            apps.map { it.category },
        )
        assertEquals(
            listOf("com.autonavi.minimap", "com.tencent.qqmusic", "com.tencent.mm", "com.example.misc"),
            apps.map { it.packageName },
        )
    }

    @Test
    fun `mid-session allowlist addition sends icon PNG because excluded apps are not recorded in IconHashGate`() {
        val iconLoads = mutableListOf<String>()
        val infos = listOf(
            FakeResolveInfo("com.autonavi.minimap", ".Main", "AMap"),
            FakeResolveInfo("com.tencent.qqmusic", ".Main", "QQ Music"),
        )
        val pm = FakePackageManager(
            resolveInfos = infos,
            updateTimes = mapOf("com.autonavi.minimap" to 500L, "com.tencent.qqmusic" to 600L),
        )
        val gate = IconHashGate()
        val provider = AppInfoProvider(FakeContext(pm)) { _, pkg, _, _ ->
            iconLoads.add(pkg)
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        }

        // First send: only AMap is allowlisted. QQ Music must not be encoded or stamped in IconHashGate.
        val first = provider.build(gate, setOf("com.autonavi.minimap"))
        assertEquals(1, first.size)
        assertTrue("Initial allowlisted app must carry icon PNG", first[0].iconPng.isNotEmpty())
        assertEquals(listOf("com.autonavi.minimap"), iconLoads)

        // Mid-session update: user adds QQ Music to allowlist without calling resetIconHashes().
        val second = provider.build(gate, setOf("com.autonavi.minimap", "com.tencent.qqmusic"))
        assertEquals(2, second.size)
        val amap = second.first { it.packageName == "com.autonavi.minimap" }
        val music = second.first { it.packageName == "com.tencent.qqmusic" }
        assertTrue("Already-sent app should skip unchanged icon", amap.iconPng.isEmpty())
        assertTrue("Newly allowlisted app must send its icon PNG", music.iconPng.isNotEmpty())
        assertEquals(listOf("com.autonavi.minimap", "com.tencent.qqmusic"), iconLoads)
    }

    @Test
    fun `regression - icon loader must never run for a non-allowlisted package`() {
        val allowlist = setOf("com.allowed.one", "com.allowed.two")
        val infos = listOf(
            FakeResolveInfo("com.forbidden.app", ".Main", "Forbidden"),
            FakeResolveInfo("com.allowed.one", ".Main", "Allowed 1"),
            FakeResolveInfo("com.forbidden.another", ".Main", "Forbidden 2"),
            FakeResolveInfo("com.allowed.two", ".Main", "Allowed 2"),
        )
        val pm = FakePackageManager(resolveInfos = infos)
        val provider = AppInfoProvider(FakeContext(pm)) { _, pkg, _, _ ->
            if (pkg !in allowlist) {
                fail("Icon loader ran for non-allowlisted package: $pkg")
            }
            byteArrayOf(1, 2, 3)
        }

        val apps = provider.build(IconHashGate(), allowlist)
        assertEquals(allowlist, apps.map { it.packageName }.toSet())
    }

    @Test
    fun `benchmark - 200 installed apps with 10 allowlisted apps before vs after`() {
        val totalApps = 200
        val allowCount = 10
        val allowlist = (0 until allowCount).map { "com.example.app$it" }.toSet()
        val updateTimes = (0 until totalApps).associate { "com.example.app$it" to (10_000L + it) }

        fun makeInfos(labelCounter: () -> Unit): List<ResolveInfo> =
            (0 until totalApps).map { i ->
                FakeResolveInfo("com.example.app$i", ".MainActivity", "App $i") { labelCounter() }
            }

        // Simulated per-icon PNG encode work (deterministic CPU work so timing reflects encode ratio)
        fun simulateIconEncode(): ByteArray {
            var acc = 0
            val buf = ByteArray(4096)
            for (i in buf.indices) {
                acc = (acc * 31 + i) and 0xFF
                buf[i] = acc.toByte()
            }
            return buf
        }

        // Baseline ("before"): build all 200 apps with allowedPackages = null, then filterByAllowlist
        var beforeLabelCalls = 0
        var beforeIconEncodes = 0
        val beforePm = FakePackageManager(makeInfos { beforeLabelCalls++ }, updateTimes)
        val beforeProvider = AppInfoProvider(FakeContext(beforePm)) { _, _, _, _ ->
            beforeIconEncodes++
            simulateIconEncode()
        }
        val beforeStartNs = System.nanoTime()
        val beforeResult = beforeProvider.build(IconHashGate(), allowedPackages = null)
            .filter { it.packageName in allowlist }
        val beforeElapsedUs = (System.nanoTime() - beforeStartNs) / 1_000L

        // Optimized ("after"): pass allowlist into AppInfoProvider.build
        var afterLabelCalls = 0
        var afterIconEncodes = 0
        val afterPm = FakePackageManager(makeInfos { afterLabelCalls++ }, updateTimes)
        val afterProvider = AppInfoProvider(FakeContext(afterPm)) { _, _, _, _ ->
            afterIconEncodes++
            simulateIconEncode()
        }
        val afterStartNs = System.nanoTime()
        val afterResult = afterProvider.build(IconHashGate(), allowedPackages = allowlist)
        val afterElapsedUs = (System.nanoTime() - afterStartNs) / 1_000L

        // Note: each app also triggers loadLabel + getApplicationIcon IPCs in production
        val beforeTotalIpcs = beforePm.totalIpcCalls + beforeLabelCalls + beforeIconEncodes
        val afterTotalIpcs = afterPm.totalIpcCalls + afterLabelCalls + afterIconEncodes

        println(
            "[AppListFilteringBenchmark] 200 installed / 10 allowlisted: " +
                "BEFORE(pmIpcs=$beforeTotalIpcs, iconEncodes=$beforeIconEncodes, elapsedUs=$beforeElapsedUs) -> " +
                "AFTER(pmIpcs=$afterTotalIpcs, iconEncodes=$afterIconEncodes, elapsedUs=$afterElapsedUs)",
        )

        assertEquals(allowCount, beforeResult.size)
        assertEquals(allowCount, afterResult.size)
        assertEquals(beforeResult.map { it.packageName }, afterResult.map { it.packageName })

        // Exact IPC & encode counts: 1 + 4*200 = 801 before vs 1 + 4*10 = 41 after
        assertEquals(801, beforeTotalIpcs)
        assertEquals(41, afterTotalIpcs)
        assertEquals(200, beforeIconEncodes)
        assertEquals(10, afterIconEncodes)
    }
}
