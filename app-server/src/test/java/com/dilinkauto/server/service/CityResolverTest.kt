package com.dilinkauto.server.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.CityFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [CityResolver] 缓存优先短路、无 key 跳过 GPS 首帧与 IP 并发竞速/对冲回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CityResolverTest {

    private lateinit var appContext: Application
    private lateinit var carPrefs: CarPrefs
    private val nowMs = 1_700_000_000_000L

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        val prefs = appContext.getSharedPreferences("city_resolver_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        carPrefs = CarPrefs(prefs)
    }

    @Test
    fun `cache hit skips fresh GPS wait and resolves in under 50ms`() = runBlocking {
        carPrefs.amapKey = "test-key"
        carPrefs.weatherQueryCity = "广州"
        carPrefs.weatherQueryCityAtMs = nowMs - 60_000L
        carPrefs.weatherQueryLat = 23.1103f
        carPrefs.weatherQueryLon = 113.4593f

        val freshCalls = AtomicInteger(0)
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = {
                    freshCalls.incrementAndGet()
                    delay(3_000L)
                    location(23.1103, 113.4593)
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertEquals("广州", city)
        assertEquals(0, freshCalls.get())
        assertTrue("缓存命中应在 50ms 内返回，实测 ${elapsedMs}ms", elapsedMs < 50L)
    }

    @Test
    fun `cache hit with zero saved coordinates skips both lastKnown and fresh GPS`() = runBlocking {
        carPrefs.amapKey = "test-key"
        carPrefs.weatherQueryCity = "广州"
        carPrefs.weatherQueryCityAtMs = nowMs - 60_000L
        carPrefs.weatherQueryLat = 0f
        carPrefs.weatherQueryLon = 0f

        val lastKnownCalls = AtomicInteger(0)
        val freshCalls = AtomicInteger(0)
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = {
                    lastKnownCalls.incrementAndGet()
                    location(22.5410, 114.0550)
                },
                freshLocationProvider = {
                    freshCalls.incrementAndGet()
                    delay(3_000L)
                    location(22.5410, 114.0550)
                },
            ),
        )

        val city = resolver.resolve()

        assertEquals("广州", city)
        assertEquals(0, lastKnownCalls.get())
        assertEquals(0, freshCalls.get())
    }

    @Test
    fun `cross-city displacement over 50km invalidates cache and reverse geocodes with lastKnown`() = runBlocking {
        carPrefs.amapKey = "test-key"
        carPrefs.weatherQueryCity = "广州"
        carPrefs.weatherQueryCityAtMs = nowMs - 60_000L
        carPrefs.weatherQueryLat = 23.1103f
        carPrefs.weatherQueryLon = 113.4593f

        val freshCalls = AtomicInteger(0)
        val requestedUrls = CopyOnWriteArrayList<String>()
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { location(22.5410, 114.0550) },
                freshLocationProvider = {
                    freshCalls.incrementAndGet()
                    null
                },
                openConnection = { url ->
                    requestedUrls += url
                    FakeHttpURLConnection(
                        url = url,
                        responseBody = "{\"status\":\"1\",\"regeocode\":" +
                            "{\"addressComponent\":{\"province\":\"广东省\",\"city\":\"深圳市\"}}}",
                    )
                },
            ),
        )

        val city = resolver.resolve()

        assertEquals("深圳", city)
        assertEquals(0, freshCalls.get())
        assertTrue(requestedUrls.any { it.startsWith("https://restapi.amap.com/v3/geocode/regeo") })
        assertEquals("深圳", carPrefs.weatherQueryCity)
    }

    @Test
    fun `non-blank amapKey on cache miss with null lastKnown requests fresh GPS and reverse geocodes`() = runBlocking {
        carPrefs.amapKey = "test-key"
        val freshCalls = AtomicInteger(0)
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = {
                    freshCalls.incrementAndGet()
                    location(23.1103, 113.4593)
                },
                openConnection = { url ->
                    FakeHttpURLConnection(
                        url = url,
                        responseBody = "{\"status\":\"1\",\"regeocode\":" +
                            "{\"addressComponent\":{\"province\":\"广东省\",\"city\":\"广州市\"}}}",
                    )
                },
            ),
        )

        val city = resolver.resolve()

        assertEquals("广州", city)
        assertEquals(1, freshCalls.get())
    }

    @Test
    fun `blank amapKey on cache miss skips fresh GPS and goes directly to ipCity`() = runBlocking {
        carPrefs.amapKey = ""
        val freshCalls = AtomicInteger(0)
        val connections = CopyOnWriteArrayList<FakeHttpURLConnection>()
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = {
                    freshCalls.incrementAndGet()
                    delay(3_000L)
                    location(23.1103, 113.4593)
                },
                openConnection = { url ->
                    val conn = if (url.contains("ipwho.is")) {
                        FakeHttpURLConnection(
                            url = url,
                            responseBody = """{"success":true,"city":"深圳"}""",
                        )
                    } else {
                        FakeHttpURLConnection(
                            url = url,
                            responseBody = "当前 IP：1.2.3.4  来自于：中国 广东 广州  电信",
                        )
                    }
                    connections += conn
                    conn
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertTrue("应返回有效 IP 城市，实测 $city", city == "广州" || city == "深圳")
        assertEquals(0, freshCalls.get())
        assertTrue("无 key 应直接进 IP 兜底，实测 ${elapsedMs}ms", elapsedMs < 500L)
        assertTrue(connections.all { it.getRequestProperty("Accept-Encoding") == "identity" })
        assertTrue(connections.all { it.url.protocol == "https" })
    }

    @Test
    fun `concurrent fallback returns fast ipwho winner and disconnects hanging ipip`() = runBlocking {
        carPrefs.amapKey = ""
        var ipipConn: FakeHttpURLConnection? = null
        val ipipStarted = CountDownLatch(1)

        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                openConnection = { url ->
                    if (url.contains("myip.ipip.net")) {
                        FakeHttpURLConnection(
                            url = url,
                            delayMs = 5_000L,
                            responseBody = "当前 IP：1.2.3.4  来自于：中国 广东 广州  电信",
                            onConnectStart = { ipipStarted.countDown() },
                        ).also { ipipConn = it }
                    } else {
                        FakeHttpURLConnection(
                            url = url,
                            delayMs = 100L,
                            responseBody = """{"success":true,"city":"深圳"}""",
                        )
                    }
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertEquals("深圳", city)
        assertTrue("并发竞速应在 500ms 内完成，实测 ${elapsedMs}ms", elapsedMs < 500L)
        assertTrue("ipip 请求应已发出", ipipStarted.await(500L, TimeUnit.MILLISECONDS))
        assertTrue("落败的挂起 ipip 连接必须被立即 disconnect", ipipConn?.disconnected?.get() == true)
    }

    @Test
    fun `non-blank amapKey hedges ipip and ipwho when amapIpCity stalls past hedge delay`() = runBlocking {
        carPrefs.amapKey = "test-key"
        var amapConn: FakeHttpURLConnection? = null
        var ipipConn: FakeHttpURLConnection? = null

        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = { null },
                timeouts = CityResolver.Timeouts(
                    ipCityDeadlineMs = 7_000L,
                    amapHedgeDelayMs = 200L,
                ),
                openConnection = { url ->
                    when {
                        url.contains("restapi.amap.com/v3/ip") -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 5_000L,
                            responseBody = """{"status":"1","city":"广州市"}""",
                        ).also { amapConn = it }

                        url.contains("myip.ipip.net") -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 5_000L,
                            responseBody = "当前 IP：1.2.3.4  来自于：中国 广东 广州  电信",
                        ).also { ipipConn = it }

                        else -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 80L,
                            responseBody = """{"success":true,"city":"深圳"}""",
                        )
                    }
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertEquals("深圳", city)
        assertTrue("对冲应在 1s 内返回，实测 ${elapsedMs}ms", elapsedMs < 1_000L)
        assertTrue("挂起的高德连接应被 disconnect", amapConn?.disconnected?.get() == true)
        assertTrue("落败的 ipip 连接应被 disconnect", ipipConn?.disconnected?.get() == true)
    }

    @Test
    fun `fast amapIpCity success does not start fallback providers`() = runBlocking {
        carPrefs.amapKey = "test-key"
        val requestedUrls = CopyOnWriteArrayList<String>()

        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = { null },
                openConnection = { url ->
                    requestedUrls += url
                    FakeHttpURLConnection(
                        url = url,
                        delayMs = 30L,
                        responseBody = """{"status":"1","city":"广州市"}""",
                    )
                },
            ),
        )

        val city = resolver.resolve()

        assertEquals("广州", city)
        assertEquals(1, requestedUrls.size)
        assertTrue(requestedUrls[0].startsWith("https://restapi.amap.com/v3/ip"))
    }

    @Test
    fun `fast amapIpCity failure immediately starts fallbacks without waiting hedge delay`() = runBlocking {
        carPrefs.amapKey = "test-key"

        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                freshLocationProvider = { null },
                timeouts = CityResolver.Timeouts(
                    ipCityDeadlineMs = 7_000L,
                    amapHedgeDelayMs = 1_500L,
                ),
                openConnection = { url ->
                    when {
                        url.contains("restapi.amap.com/v3/ip") -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 20L,
                            statusCode = 500,
                            responseBody = "",
                        )

                        url.contains("ipwho.is") -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 50L,
                            responseBody = """{"success":true,"city":"深圳"}""",
                        )

                        else -> FakeHttpURLConnection(
                            url = url,
                            delayMs = 5_000L,
                            responseBody = "",
                        )
                    }
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertEquals("深圳", city)
        assertTrue("高德快速失败不应干等 1.5s 对冲延迟，实测 ${elapsedMs}ms", elapsedMs < 600L)
    }

    @Test
    fun `all hanging IP providers hit single overall deadline and fall back to expired cache`() = runBlocking {
        carPrefs.amapKey = ""
        carPrefs.weatherQueryCity = "广州"
        carPrefs.weatherQueryCityAtMs = nowMs - CityFormat.CITY_TTL_MS - 1_000L

        val connections = CopyOnWriteArrayList<FakeHttpURLConnection>()
        val deadlineMs = 700L
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                timeouts = CityResolver.Timeouts(ipCityDeadlineMs = deadlineMs),
                openConnection = { url ->
                    FakeHttpURLConnection(
                        url = url,
                        delayMs = 15_000L,
                        responseBody = "",
                    ).also { connections += it }
                },
            ),
        )

        val startMs = System.nanoTime() / 1_000_000L
        val city = resolver.resolve()
        val elapsedMs = System.nanoTime() / 1_000_000L - startMs

        assertEquals("广州", city)
        assertTrue("总超时应受单一预算限制，实测 ${elapsedMs}ms", elapsedMs < deadlineMs + 500L)
        assertEquals(2, connections.size)
        assertTrue("超时后所有挂起连接必须被 disconnect", connections.all { it.disconnected.get() })
    }

    @Test
    fun `all hanging IP providers without cache return null within default 7s deadline`() = runBlocking {
        carPrefs.amapKey = ""
        val connections = CopyOnWriteArrayList<FakeHttpURLConnection>()
        val resolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                timeouts = CityResolver.Timeouts(ipCityDeadlineMs = 600L),
                openConnection = { url ->
                    FakeHttpURLConnection(
                        url = url,
                        delayMs = 15_000L,
                        responseBody = "",
                    ).also { connections += it }
                },
            ),
        )

        val city = resolver.resolve()

        assertNull(city)
        assertEquals(2, connections.size)
        assertTrue(connections.all { it.disconnected.get() })
    }

    @Test
    @Suppress("DEPRECATION")
    fun `cancelling parent coroutine aborts active HTTP connections and removes location listeners`() = runBlocking {
        // 1) 验证取消父协程时立即断开在途 HTTP 连接。
        carPrefs.amapKey = ""
        val connections = CopyOnWriteArrayList<FakeHttpURLConnection>()
        val bothStarted = CountDownLatch(2)
        val httpResolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                lastKnownLocationProvider = { null },
                openConnection = { url ->
                    FakeHttpURLConnection(
                        url = url,
                        delayMs = 10_000L,
                        responseBody = "",
                        onConnectStart = { bothStarted.countDown() },
                    ).also { connections += it }
                },
            ),
        )

        val httpJob = async(Dispatchers.IO) { httpResolver.resolve() }
        assertTrue("两个并发请求应已发出", bothStarted.await(1_000L, TimeUnit.MILLISECONDS))
        httpJob.cancel()
        val httpResult = runCatching { httpJob.await() }
        assertTrue(httpResult.exceptionOrNull() is CancellationException)
        assertTrue("取消父协程必须 disconnect 所有在途 HTTP 连接", connections.all { it.disconnected.get() })

        // 2) 验证取消父协程时清理 LocationManager 监听器，无泄漏。
        Shadows.shadowOf(appContext).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = Shadows.shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, null)
        shadowLm.setLastKnownLocation(LocationManager.NETWORK_PROVIDER, null)

        carPrefs.amapKey = "test-key"
        val gpsResolver = CityResolver(
            context = appContext,
            carPrefs = carPrefs,
            log = {},
            seams = CityResolver.Seams(
                clockMs = { nowMs },
                timeouts = CityResolver.Timeouts(freshLocationMs = 3_000L),
            ),
        )

        val gpsJob = async(Dispatchers.IO) { gpsResolver.resolve() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1L)
        while (shadowLm.requestLocationUpdateListeners.isEmpty() && System.nanoTime() < deadline) {
            delay(10L)
        }
        assertFalse("应已注册 GPS LocationListener", shadowLm.requestLocationUpdateListeners.isEmpty())

        gpsJob.cancel()
        runCatching { gpsJob.await() }
        assertTrue(
            "取消父协程后不得残留 LocationListener，实际残留=${shadowLm.requestLocationUpdateListeners.size}",
            shadowLm.requestLocationUpdateListeners.isEmpty(),
        )
    }

    private fun location(lat: Double, lon: Double): Location = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = lat
        longitude = lon
    }

    /**
     * 可控延迟且响应 [disconnect] 的假 [HttpURLConnection]，用于在离线单测中复现挂起连接与取消释放。
     */
    private class FakeHttpURLConnection(
        url: String,
        private val delayMs: Long = 0L,
        private val statusCode: Int = 200,
        private val responseBody: String = "",
        private val onConnectStart: () -> Unit = {},
    ) : HttpURLConnection(URL(url)) {

        val disconnected = AtomicBoolean(false)
        private val cancelLatch = CountDownLatch(1)

        override fun connect() {
            onConnectStart()
            if (delayMs > 0L) {
                val cancelled = cancelLatch.await(delayMs, TimeUnit.MILLISECONDS)
                if (cancelled || disconnected.get()) {
                    throw SocketException("Socket closed")
                }
            }
            if (disconnected.get()) {
                throw SocketException("Socket closed")
            }
        }

        override fun getResponseCode(): Int {
            connect()
            return statusCode
        }

        override fun getInputStream(): InputStream {
            if (disconnected.get()) {
                throw SocketException("Socket closed")
            }
            return ByteArrayInputStream(responseBody.toByteArray(Charsets.UTF_8))
        }

        override fun disconnect() {
            disconnected.set(true)
            cancelLatch.countDown()
        }

        override fun usingProxy(): Boolean = false
    }
}
