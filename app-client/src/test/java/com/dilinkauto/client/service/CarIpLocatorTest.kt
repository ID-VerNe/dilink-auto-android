package com.dilinkauto.client.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for [CarIpLocator]. The locator is a plain object (no Service
 * dependency) so its non-network helpers are testable directly.
 *
 * Reachability itself is stubbed through [CarIpLocator.portProbeOverride] (the
 * JVM test stub makes the Android-aware paths return defaults, and a real
 * probe would assert something about the test machine's LAN, not about this
 * code). What is asserted: a closed local port times out within the deadline
 * rather than hanging, the strategy chain returns null without throwing when
 * nothing is reachable, the published subnet snapshot drives the sweep, and
 * concurrent scans are single-flight (A-M8).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CarIpLocatorTest {

    @Test
    fun probePortSync_returnsFalseOnClosedPort() {
        // Port 1 is reserved and never open on a test host — probe must time out
        // to false within the 500ms deadline rather than hanging.
        val start = System.currentTimeMillis()
        val result = CarIpLocator.probePortSync("127.0.0.1", 1)
        val elapsed = System.currentTimeMillis() - start
        assertFalse("Probe to closed port 1 must fail", result)
        // 500ms timeout + small slack; must not hang
        assertTrue(
            "Probe must respect the 500ms deadline (took ${elapsed}ms)",
            elapsed < 1500,
        )
    }

    @Test
    fun findCarAdb_returnsNullWhenNoControlConnectionAndNoInterfaces() = runTest {
        // A null remote IP, no WiFi manager, and a probe that reports every host
        // as closed. The probe is stubbed because findCarAdb sweeps real
        // subnets — without the stub this asserts "no machine on this LAN is
        // listening on 5555", which is a property of the test host, not of
        // CarIpLocator, and fails on any developer machine with a real car or
        // another ADB device on the same network.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.portProbeOverride = { _, _ -> false }
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = null)
            assertNull("findCarAdb must return null when no car is reachable", result)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
        }
    }

    @Test
    fun findCarAdb_prefersTheControlConnectionRemoteIpWhenItsPortIsOpen() = runTest {
        // With a reachable control connection the first strategy must win,
        // before any subnet scanning happens.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.portProbeOverride = { ip, port -> ip == "10.0.0.7" && port == 5555 }
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = "10.0.0.7")
            assertEquals("10.0.0.7", result)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
        }
    }

    @Test
    fun findCarAdb_ignoresAClosedControlConnectionAndKeepsSearching() = runTest {
        // A control connection whose ADB port is closed must not end the search —
        // the car may be reachable on another strategy.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            // Nothing is reachable, so this asserts the closed control IP is
            // discarded and the scan completes with null rather than short-circuit.
            CarIpLocator.portProbeOverride = { _, _ -> false }
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = "10.0.0.7")
            assertNull(result)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
        }
    }

    @Test
    fun concurrentFindCarAdbCallsAreSerializedIntoOneScan() = runTest {
        // A-M8: two concurrent installs used to run the whole strategy chain
        // twice, two /24 sweeps at the same time. The fix serializes the
        // whole scan behind a mutex; the observable contract is that the
        // second caller cannot make ANY progress — not even its first probe
        // — while the first is still scanning.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            // One published prefix keeps the sweep small and deterministic.
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))

            val aMarker = "10.0.0.1"
            val bMarker = "10.0.0.2"
            val markerProbes = CopyOnWriteArrayList<String>()
            val aScanning = CountDownLatch(1)
            val releaseA = CountDownLatch(1)
            CarIpLocator.portProbeOverride = { ip, _ ->
                when (ip) {
                    // Strategy 1 (the "control connection" probe) doubles as
                    // each call's entry marker: park call A here, mid-scan.
                    aMarker -> {
                        markerProbes.add(ip)
                        aScanning.countDown()
                        // Bounded, so a failed assertion above can never park
                        // this call (and the test) forever.
                        releaseA.await(10, TimeUnit.SECONDS)
                        false
                    }
                    bMarker -> {
                        markerProbes.add(ip)
                        false
                    }
                    else -> false
                }
            }

            val a = async(Dispatchers.Default) { CarIpLocator.findCarAdb(aMarker) }
            assertTrue("call A must reach its first probe", aScanning.await(5, TimeUnit.SECONDS))

            val b = async(Dispatchers.Default) { CarIpLocator.findCarAdb(bMarker) }
            // Real-time window (not the virtual clock): if the scan were not
            // single-flight, B would probe its marker within milliseconds.
            // While it is, B is parked on the mutex and probes nothing.
            TimeUnit.MILLISECONDS.sleep(500)
            assertTrue(markerProbes.contains(aMarker))
            assertFalse(
                "the second scan must not probe anything until the first finishes",
                markerProbes.contains(bMarker),
            )

            releaseA.countDown()
            val results = awaitAll(a, b)
            assertNull(results[0])
            assertNull(results[1])
            assertTrue("B must run only after A finished", markerProbes.contains(bMarker))
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun findCarAdb_usesThePublishedSubnetSnapshotForTheSweep() = runTest {
        // A-M8: the network-change owner publishes the subnet list once, and
        // the /24 sweep must run against that snapshot rather than a fresh
        // per-call interface walk. Prove it by publishing a prefix no test
        // host plausibly owns and answering only for one IP inside it.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))
            CarIpLocator.portProbeOverride = { ip, port -> ip == "10.99.99.7" && port == 5555 }
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = null)
            assertEquals("the sweep must follow the published snapshot", "10.99.99.7", result)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun findCarAdb_fallsBackToALiveWalkWithoutASnapshot() = runTest {
        // The snapshot is optional (published by the lead's call site): with
        // none published the locator must still enumerate interfaces itself.
        // Prove it by answering only for an IP derived from this host's own
        // live address — only a real per-call walk produces that prefix.
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.clearLocalSubnetSnapshot()
            val hostIp = NetUtil.localIpv4Addresses().firstOrNull() ?: return@runTest
            val prefix = hostIp.substringBeforeLast(".")
            val ownLast = hostIp.substringAfterLast(".").toInt()
            // A candidate the sweep will actually probe: not an own IP, in
            // 1..254, and arithmetic that can never circle back to ownLast.
            val candidateLast = if (ownLast >= 128) ownLast - 127 else ownLast + 127
            val candidate = "$prefix.$candidateLast"
            CarIpLocator.portProbeOverride = { ip, port -> ip == candidate && port == 5555 }
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = null)
            assertEquals("the sweep must follow the live interface walk", candidate, result)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun findCarAdb_deduplicatesIpsAcrossAllStrategies() = runTest {
        // 验证跨策略（控制连接、本机子网、ARP、ip neigh、/24 扫描、网关）不会重复探测同一 IP
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        val savedArp = CarIpLocator.arpLinesOverride
        val savedNeigh = CarIpLocator.neighOutputOverride
        val savedGateway = CarIpLocator.gatewayIpOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))
            CarIpLocator.arpLinesOverride = {
                listOf(
                    "0.0.0.0 0x1 0x2 00:00:00:00:00:00 * wlan0",
                    "10.99.99.5 0x1 0x2 aa:bb:cc:dd:ee:05 * wlan0",
                    "10.99.99.10 0x1 0x2 aa:bb:cc:dd:ee:10 * wlan0",
                    "10.99.99.20 0x1 0x2 aa:bb:cc:dd:ee:20 * wlan0",
                    "10.99.99.20 0x1 0x2 aa:bb:cc:dd:ee:20 * wlan0",
                    "10.99.99.21 0x1 0x2 aa:bb:cc:dd:ee:21 * wlan0",
                )
            }
            CarIpLocator.neighOutputOverride = {
                """
                10.99.99.5 dev wlan0 lladdr aa:bb:cc:dd:ee:05 REACHABLE
                10.99.99.20 dev wlan0 lladdr aa:bb:cc:dd:ee:20 STALE
                10.99.99.21 dev wlan0 lladdr aa:bb:cc:dd:ee:21 REACHABLE
                10.99.99.30 dev wlan0 lladdr aa:bb:cc:dd:ee:30 REACHABLE
                10.99.99.30 dev wlan0 lladdr aa:bb:cc:dd:ee:30 DELAY
                fe80::1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff REACHABLE
                """.trimIndent()
            }
            // 网关位于同一 /24，已在策略 5 扫描过，策略 6 不应再次探测
            CarIpLocator.gatewayIpOverride = { "10.99.99.1" }

            val probeCounts = ConcurrentHashMap<String, AtomicInteger>()
            CarIpLocator.portProbeOverride = { ip, _ ->
                probeCounts.computeIfAbsent(ip) { AtomicInteger(0) }.incrementAndGet()
                false
            }

            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = "10.99.99.10")
            assertNull(result)
            assertNull("本机 IP 不应被探测", probeCounts["10.99.99.5"])
            assertNull("0.0.0.0 不应被探测", probeCounts["0.0.0.0"])
            assertNull("IPv6 邻居不应被探测", probeCounts["fe80::1"])

            val duplicates = probeCounts.filterValues { it.get() > 1 }
            assertTrue("任何 IP 都不应被重复探测，实际重复: $duplicates", duplicates.isEmpty())
            assertEquals("10.99.99.1..254 排除本机 .5 共 253 个唯一 IP", 253, probeCounts.size)
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.arpLinesOverride = savedArp
            CarIpLocator.neighOutputOverride = savedNeigh
            CarIpLocator.gatewayIpOverride = savedGateway
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun findCarAdb_preservesStrategyPriorityOrder() = runTest {
        // 验证策略优先级严格保持：控制连接 > ARP > ip neigh > /24 子网 > 网关
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        val savedArp = CarIpLocator.arpLinesOverride
        val savedNeigh = CarIpLocator.neighOutputOverride
        val savedGateway = CarIpLocator.gatewayIpOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))
            CarIpLocator.arpLinesOverride = {
                listOf("10.99.99.20 0x1 0x2 aa:bb:cc:dd:ee:20 * wlan0")
            }
            CarIpLocator.neighOutputOverride = {
                "10.99.99.30 dev wlan0 lladdr aa:bb:cc:dd:ee:30 REACHABLE"
            }
            CarIpLocator.gatewayIpOverride = { "10.88.0.1" }

            // 1) 全部可达时，控制连接优先
            var reachable = setOf("10.99.99.10", "10.99.99.20", "10.99.99.30", "10.99.99.40", "10.88.0.1")
            CarIpLocator.portProbeOverride = { ip, port -> port == 5555 && ip in reachable }
            assertEquals("10.99.99.10", CarIpLocator.findCarAdb("10.99.99.10"))

            // 2) 控制连接不可达时，ARP 优先于 ip neigh / 子网 / 网关
            reachable = setOf("10.99.99.20", "10.99.99.30", "10.99.99.40", "10.88.0.1")
            assertEquals("10.99.99.20", CarIpLocator.findCarAdb("10.99.99.10"))

            // 3) ARP 不可达时，ip neigh 优先于子网 / 网关
            reachable = setOf("10.99.99.30", "10.99.99.40", "10.88.0.1")
            assertEquals("10.99.99.30", CarIpLocator.findCarAdb("10.99.99.10"))

            // 4) ip neigh 不可达时，/24 子网优先于网关
            reachable = setOf("10.99.99.40", "10.88.0.1")
            assertEquals("10.99.99.40", CarIpLocator.findCarAdb("10.99.99.10"))

            // 5) 仅未访问过的网关可达时，策略 6 经由 probe 返回网关 IP
            reachable = setOf("10.88.0.1")
            assertEquals("10.88.0.1", CarIpLocator.findCarAdb("10.99.99.10"))
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.arpLinesOverride = savedArp
            CarIpLocator.neighOutputOverride = savedNeigh
            CarIpLocator.gatewayIpOverride = savedGateway
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch() = runTest {
        // 首个目标命中后应立即停止继续探测，而不是扫完整个 /24。
        // 并发窗口固定为 1 + CountDownLatch 门闩：第一个探测被卡住处只允许它启动，
        // 放行后第二个目标命中即返回，不依赖线程调度或真实 sleep（防 #564 回归）。
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        val savedArp = CarIpLocator.arpLinesOverride
        val savedNeigh = CarIpLocator.neighOutputOverride
        val savedGateway = CarIpLocator.gatewayIpOverride
        val savedMaxConcurrent = CarIpLocator.maxConcurrentProbesOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))
            CarIpLocator.arpLinesOverride = { emptyList() }
            CarIpLocator.neighOutputOverride = { "" }
            CarIpLocator.gatewayIpOverride = { null }
            CarIpLocator.maxConcurrentProbesOverride = 1

            val firstProbeEntered = CountDownLatch(1)
            val releaseFirstProbe = CountDownLatch(1)
            val probedIps = CopyOnWriteArrayList<String>()
            CarIpLocator.portProbeOverride = { ip, _ ->
                probedIps.add(ip)
                when (ip) {
                    "10.99.99.1" -> {
                        firstProbeEntered.countDown()
                        // 有界等待，断言失败时也不会永远卡住扫描协程。
                        releaseFirstProbe.await(10, TimeUnit.SECONDS)
                        false
                    }
                    "10.99.99.2" -> true
                    else -> false
                }
            }

            val scan = async(Dispatchers.Default) { CarIpLocator.findCarAdb(controlConnectionRemoteIp = null) }
            assertTrue("首个探测应进入 10.99.99.1", firstProbeEntered.await(5, TimeUnit.SECONDS))
            assertEquals("第一个探测未放行前不得启动后续探测", listOf("10.99.99.1"), probedIps.toList())

            releaseFirstProbe.countDown()
            assertEquals("10.99.99.2", scan.await())
            assertEquals(
                "命中 10.99.99.2 后应立即停止，不得探测 .3 及之后的候选",
                listOf("10.99.99.1", "10.99.99.2"),
                probedIps.toList(),
            )
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.arpLinesOverride = savedArp
            CarIpLocator.neighOutputOverride = savedNeigh
            CarIpLocator.gatewayIpOverride = savedGateway
            CarIpLocator.maxConcurrentProbesOverride = savedMaxConcurrent
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }

    @Test
    fun probePortCancellable_closesSocketImmediatelyOnCancellation() = runTest {
        // 协程取消时必须主动 close Socket 以打断阻塞中的 connect，不能干等超时
        val connectEntered = CountDownLatch(1)
        val closeLatch = CountDownLatch(1)
        val socketClosed = AtomicBoolean(false)
        val recordedTimeout = AtomicInteger(-1)

        val blockingSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                recordedTimeout.set(timeout)
                connectEntered.countDown()
                // 模拟内核阻塞在 connect，直到外部调用 close() 打断
                closeLatch.await(5, TimeUnit.SECONDS)
                throw SocketException("Socket closed")
            }

            override fun close() {
                socketClosed.set(true)
                closeLatch.countDown()
            }
        }

        val probeJob = launch(Dispatchers.Default) {
            CarIpLocator.probePortCancellable(
                ip = "192.0.2.1",
                port = 5555,
                timeoutMs = 5000L,
                socketFactory = { blockingSocket },
            )
        }

        assertTrue("探测协程应进入 socket.connect", connectEntered.await(5, TimeUnit.SECONDS))
        assertEquals(5000, recordedTimeout.get())

        val cancelStart = System.currentTimeMillis()
        probeJob.cancel(CancellationException("sibling matched"))
        probeJob.join()
        val cancelElapsed = System.currentTimeMillis() - cancelStart

        assertTrue("取消时必须关闭底层 Socket", socketClosed.get())
        assertTrue("取消后应立即退出而非等待 5000ms 超时（耗时=${cancelElapsed}ms）", cancelElapsed < 1000)
    }

    @Test
    fun findCarAdb_concurrentSubnetScanCompletesFasterThanSequential() = runTest {
        // 模拟 253 台主机每台 20ms 探测延迟：顺序探测需 ~5060ms，32 并发滑动窗口应远小于 1500ms
        val savedConnectivity = CarIpLocator.connectivityManager
        val savedProbe = CarIpLocator.portProbeOverride
        val savedArp = CarIpLocator.arpLinesOverride
        val savedNeigh = CarIpLocator.neighOutputOverride
        val savedGateway = CarIpLocator.gatewayIpOverride
        try {
            CarIpLocator.connectivityManager = null
            CarIpLocator.setLocalSubnetSnapshot(listOf("10.99.99.5"))
            CarIpLocator.arpLinesOverride = { emptyList() }
            CarIpLocator.neighOutputOverride = { "" }
            CarIpLocator.gatewayIpOverride = { null }

            val inFlight = AtomicInteger(0)
            val maxInFlight = AtomicInteger(0)
            val totalProbed = AtomicInteger(0)
            CarIpLocator.portProbeOverride = { _, _ ->
                val active = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(active, ::maxOf)
                totalProbed.incrementAndGet()
                try {
                    TimeUnit.MILLISECONDS.sleep(20)
                    false
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            val startMs = System.currentTimeMillis()
            val result = CarIpLocator.findCarAdb(controlConnectionRemoteIp = null)
            val elapsedMs = System.currentTimeMillis() - startMs

            assertNull(result)
            assertEquals(253, totalProbed.get())
            assertTrue("并发度必须受限在 32 以内（实际峰值=${maxInFlight.get()}）", maxInFlight.get() <= 32)
            assertTrue("应当真正并发探测（实际峰值=${maxInFlight.get()}）", maxInFlight.get() >= 4)
            assertTrue(
                "32 并发扫描 253 主机（每主机 20ms）应远快于顺序扫描 ~5060ms（实际=${elapsedMs}ms）",
                elapsedMs < 1500,
            )
        } finally {
            CarIpLocator.connectivityManager = savedConnectivity
            CarIpLocator.portProbeOverride = savedProbe
            CarIpLocator.arpLinesOverride = savedArp
            CarIpLocator.neighOutputOverride = savedNeigh
            CarIpLocator.gatewayIpOverride = savedGateway
            CarIpLocator.clearLocalSubnetSnapshot()
        }
    }
}
