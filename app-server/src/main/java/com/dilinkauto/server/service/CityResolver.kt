package com.dilinkauto.server.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.dilinkauto.protocol.CityFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 天气城市解析（issue #157）。
 *
 * 60s 接口不接受坐标，只接受城市名，所以「GPS 坐标 → 城市名」必须自己做。解析顺序：
 *
 * 1. **6 小时城市缓存优先**：命中有效缓存时仅用非阻塞 `getLastKnownLocation` 判断位移是否超过
 *    [CityFormat.CITY_RELOCATE_METERS]（50km），未移动则直接返回，不再等待 3s GPS 首帧。
 * 2. **GPS/网络定位 → 高德 regeo**（需 key：`BuildConfig.AMAP_KEY` 或 `CarPrefs.amapKey`）。
 *    仅在缓存未命中、已配置 key 且 last known 为空时，才短请求一次 GPS 首帧（3s）。
 * 3. **IP 城市并发兜底**（总预算 7s）：无 key 时并行竞速 `myip.ipip.net` 与 `ipwho.is`；
 *    有 key 时先发高德 `/v3/ip`，失败或超过 1.5s 对冲延迟后并发启动两个兜底源；
 *    任一返回有效城市或协程取消时立即 `disconnect()` 其余在途连接。
 * 4. 都失败 → 沿用过期缓存（若有），否则 null → 调用方退回「不带 query」的旧行为。
 *
 * 线程：所有定位与网络调用都在 [Dispatchers.IO]，服务的 scope 绑 Main（见 issue #41）。
 */
internal class CityResolver(
    private val context: Context,
    private val carPrefs: CarPrefs,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val seams: Seams = Seams(),
) {

    /** 供单测注入的超时参数（生产使用默认值）。 */
    internal data class Timeouts(
        val freshLocationMs: Long = FRESH_LOCATION_TIMEOUT_MS,
        val ipCityDeadlineMs: Long = IP_CITY_DEADLINE_MS,
        val amapHedgeDelayMs: Long = AMAP_HEDGE_DELAY_MS,
    )

    /** 供单测注入的时钟、调度器、网络连接与定位接缝（生产全部走默认实现）。 */
    internal data class Seams(
        val clockMs: () -> Long = { System.currentTimeMillis() },
        val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        val openConnection: (String) -> HttpURLConnection = {
            URL(it).openConnection() as HttpURLConnection
        },
        val lastKnownLocationProvider: (() -> Location?)? = null,
        val freshLocationProvider: (suspend () -> Location?)? = null,
        val timeouts: Timeouts = Timeouts(),
    )

    /** 解析当前城市；失败返回 null（调用方不应阻断天气刷新）。 */
    suspend fun resolve(): String? = withContext(seams.ioDispatcher) {
        val now = seams.clockMs()
        val cached = carPrefs.weatherQueryCity.takeIf { it.isNotBlank() }
        val cachedAt = carPrefs.weatherQueryCityAtMs
        val cacheFresh = cached != null && now - cachedAt in 0 until CityFormat.CITY_TTL_MS
        val amapKey = carPrefs.amapKey

        val location = if (cacheFresh) {
            val hasSavedCoords =
                carPrefs.weatherQueryLat.toDouble() != 0.0 || carPrefs.weatherQueryLon.toDouble() != 0.0
            val lastKnown = if (hasSavedCoords) lastKnownLocation() else null
            if (!movedFar(lastKnown)) {
                return@withContext cached
            }
            lastKnown
        } else {
            resolveCacheMissLocation(amapKey)
        }

        // 1) GPS 坐标 → 高德反查（需要 key）。
        if (amapKey.isNotBlank() && location != null) {
            reverseGeocodeWithAmap(amapKey, location)?.let { city ->
                saveCity(city, location)
                log("city resolved by gps: $city (${location.latitude},${location.longitude})")
                return@withContext city
            }
            log("amap reverse geocode failed, falling back to ip city")
        } else if (amapKey.isBlank()) {
            log("amap key not configured, using ip city")
        }

        // 2) IP 城市兜底（受单次总超时预算约束的并发竞速/对冲）。
        ipCity(amapKey)?.let { city ->
            saveCity(city, location)
            log("city resolved by ip: $city")
            return@withContext city
        }

        // 3) 全部失败：沿用旧缓存（可能过期，但比没有强），否则 null。
        log("city resolve failed, cached=${cached ?: "-"}")
        cached
    }

    /** 缓存未命中时获取定位：先读非阻塞 last known，仅在有高德 key 且为空时请求一次 GPS 首帧。 */
    private suspend fun resolveCacheMissLocation(amapKey: String): Location? {
        val lastKnown = lastKnownLocation()
        if (lastKnown != null || amapKey.isBlank()) {
            return lastKnown
        }
        val fresh = seams.freshLocationProvider?.invoke() ?: requestFreshLocationIfPermitted()
        Log.i(TAG, "location from fresh request: ${fresh?.let { "${it.latitude},${it.longitude}" } ?: "none"}")
        return fresh
    }

    /** 读取非阻塞 last known 定位（GPS → 网络）。无权限或异常返回 null。 */
    private fun lastKnownLocation(): Location? {
        val provider = seams.lastKnownLocationProvider
        if (provider != null) return provider()
        val lm = if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED
        ) {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        } else {
            Log.i(TAG, "location permission not granted")
            null
        }
        val cached = if (lm == null) {
            null
        } else {
            try {
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            } catch (e: Exception) {
                Log.w(TAG, "getLastKnownLocation failed: ${e.javaClass.simpleName}", e)
                null
            }
        }
        if (cached != null) {
            Log.i(TAG, "location from cache: ${cached.latitude},${cached.longitude} provider=${cached.provider}")
        }
        return cached
    }

    /** 有权限时最多等 [Timeouts.freshLocationMs]（默认 3s）拿一次 GPS 定位；超时/异常返回 null。 */
    @SuppressLint("MissingPermission")
    private suspend fun requestFreshLocationIfPermitted(): Location? {
        val lm = if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED
        ) {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        } else {
            Log.i(TAG, "location permission not granted")
            null
        }
        return lm?.let { manager ->
            withTimeoutOrNull(seams.timeouts.freshLocationMs) {
                suspendCancellableCoroutine { cont ->
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            manager.removeUpdates(this)
                            if (cont.isActive) cont.resume(location)
                        }

                        override fun onProviderEnabled(provider: String) = Unit
                        override fun onProviderDisabled(provider: String) = Unit

                        @Deprecated("API 29 起弃用，仍需实现")
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                    }
                    cont.invokeOnCancellation { manager.removeUpdates(listener) }
                    try {
                        manager.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            0L,
                            0f,
                            listener,
                            android.os.Looper.getMainLooper(),
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "requestLocationUpdates failed: ${e.javaClass.simpleName}", e)
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }

    /** 缓存点与当前点位移是否超过阈值（当前无定位时不算移动）。 */
    private fun movedFar(location: Location?): Boolean {
        if (location == null) return false
        val lat = carPrefs.weatherQueryLat.toDouble()
        val lon = carPrefs.weatherQueryLon.toDouble()
        if (lat == 0.0 && lon == 0.0) return false
        return CityFormat.distanceMeters(lat, lon, location.latitude, location.longitude) >
            CityFormat.CITY_RELOCATE_METERS
    }

    /** 高德逆地理编码：`/v3/geocode/regeo`（注意 `location` 是「经度,纬度」）。 */
    private suspend fun reverseGeocodeWithAmap(key: String, location: Location): String? {
        val url = "https://restapi.amap.com/v3/geocode/regeo" +
            "?key=${URLEncoder.encode(key, "UTF-8")}" +
            "&location=${location.longitude},${location.latitude}" +
            "&extensions=base"
        return httpGet(url)?.let { CityFormat.parseAmapCity(it) }
    }

    /**
     * IP 城市兜底（受 [Timeouts.ipCityDeadlineMs] 总超时约束）：
     *
     * - 无 key 时并行请求 `myip.ipip.net` 与 `ipwho.is`，取最先返回有效城市者并立即断开其余连接；
     * - 有 key 时优先请求高德 `/v3/ip`，若快速失败或超过 [Timeouts.amapHedgeDelayMs] 对冲延迟，
     *   则并行启动 `myip.ipip.net` 与 `ipwho.is` 同场竞速。
     *
     * 注意 IP 城市本质不可靠：本机双出口时同一分钟内 IP 会在广州/深圳间漂移，仅作兜底。
     */
    private suspend fun ipCity(key: String): String? = withTimeoutOrNull(seams.timeouts.ipCityDeadlineMs) {
        val fallbacks: List<suspend () -> String?> = listOf(
            { httpGet(IPIP_URL, readTimeoutMs = IPIP_READ_TIMEOUT_MS)?.let { CityFormat.parseIpCity(it) } },
            { httpGet(IPWHO_URL, readTimeoutMs = IPWHO_READ_TIMEOUT_MS)?.let { CityFormat.parseIpwhoCity(it) } },
        )
        if (key.isBlank()) {
            raceCityProviders(seams.ioDispatcher, fallbacks)
        } else {
            raceWithHedge(
                dispatcher = seams.ioDispatcher,
                hedgeDelayMs = seams.timeouts.amapHedgeDelayMs,
                primary = { amapIpCity(key) },
                fallbacks = fallbacks,
            )
        }
    }

    /** 有 key 时先用高德 IP 定位（服务端按请求方 IP 判城市，稳定且中文）。 */
    private suspend fun amapIpCity(key: String): String? {
        if (key.isBlank()) return null
        val url = "https://restapi.amap.com/v3/ip?key=${URLEncoder.encode(key, "UTF-8")}"
        return httpGet(url)?.let { CityFormat.parseAmapIpCity(it) }
    }

    /** 极简可取消 HTTPS GET，5s 连接 / 默认 8s 读；协程取消时立即 `disconnect()` 释放 I/O 线程。 */
    private suspend fun httpGet(url: String, readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS): String? {
        val safeUrl = CityFormat.redactUrlForLog(url)
        return withContext(seams.ioDispatcher) {
            val connRef = AtomicReference<HttpURLConnection?>(null)
            // Job.invokeOnCompletion 默认在协程体结束后才回调，无法打断阻塞 socket；
            // 用 UNDISPATCHED 子协程挂在 awaitCancellation()，父协程取消时立即在 IO 线程 disconnect()。
            val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    connRef.getAndSet(null)?.disconnect()
                }
            }
            try {
                if (!isActive) return@withContext null
                val conn = seams.openConnection(url).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = readTimeoutMs
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    // 部分 WAF 对 gzip 透明解压路径会挂住（车机实测 ipip 偶发 0 字节），显式关掉。
                    setRequestProperty("Accept-Encoding", "identity")
                }
                connRef.set(conn)
                if (!isActive) {
                    connRef.getAndSet(null)?.disconnect()
                    return@withContext null
                }
                try {
                    if (conn.responseCode != HTTP_OK) {
                        Log.w(TAG, "http ${conn.responseCode} url=$safeUrl")
                        return@withContext null
                    }
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    connRef.getAndSet(null)?.disconnect()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) throw CancellationException("httpGet cancelled", e)
                // 不传 e 本身，避免 FileNotFoundException / MalformedURLException 等异常消息回显含 key/坐标的原始 URL。
                Log.w(TAG, "http failed: ${e.javaClass.simpleName} url=$safeUrl")
                null
            } finally {
                cancelWatcher.cancel()
            }
        }
    }

    private fun saveCity(city: String, location: Location?) {
        carPrefs.weatherQueryCity = city
        carPrefs.weatherQueryCityAtMs = seams.clockMs()
        if (location != null) {
            carPrefs.weatherQueryLat = location.latitude.toFloat()
            carPrefs.weatherQueryLon = location.longitude.toFloat()
        }
    }

    private companion object {
        const val TAG = "CityResolver"
        const val USER_AGENT = "DiLinkAuto/1.0 (car)"
        const val IPIP_URL = "https://myip.ipip.net"
        const val IPWHO_URL = "https://ipwho.is/?lang=zh-CN"
        const val HTTP_OK = 200
        const val FRESH_LOCATION_TIMEOUT_MS = 3_000L
        const val CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_READ_TIMEOUT_MS = 8_000
        const val IPIP_READ_TIMEOUT_MS = 5_000
        const val IPWHO_READ_TIMEOUT_MS = 6_000
        const val IP_CITY_DEADLINE_MS = 7_000L
        const val AMAP_HEDGE_DELAY_MS = 1_500L
    }
}

/** 并行竞速多个 IP 城市源，返回首个非空结果并立即取消其余在途请求。 */
private suspend fun raceCityProviders(
    dispatcher: CoroutineDispatcher,
    providers: List<suspend () -> String?>,
): String? = coroutineScope {
    val results = Channel<String?>(Channel.UNLIMITED)
    val jobs = providers.map { provider ->
        launch(dispatcher) {
            results.trySend(provider())
        }
    }
    var winner: String? = null
    try {
        for (ignored in jobs.indices) {
            val city = results.receive()
            if (city != null) {
                winner = city
                break
            }
        }
    } finally {
        jobs.forEach { it.cancel() }
        results.close()
    }
    winner
}

/** 先发主源，若快速失败或超过对冲延迟则并发拉起兜底源同场竞速，取首个非空结果并取消其余请求。 */
private suspend fun raceWithHedge(
    dispatcher: CoroutineDispatcher,
    hedgeDelayMs: Long,
    primary: suspend () -> String?,
    fallbacks: List<suspend () -> String?>,
): String? = coroutineScope {
    val results = Channel<String?>(Channel.UNLIMITED)
    val jobs = mutableListOf<Job>()
    val primaryDone = CompletableDeferred<Unit>()
    jobs += launch(dispatcher) {
        val city = primary()
        results.trySend(city)
        primaryDone.complete(Unit)
    }

    var winner: String? = null
    try {
        withTimeoutOrNull(hedgeDelayMs) { primaryDone.await() }
        var remaining = 1
        if (primaryDone.isCompleted) {
            winner = results.receive()
            remaining = 0
        }
        if (winner == null) {
            fallbacks.forEach { provider ->
                jobs += launch(dispatcher) {
                    results.trySend(provider())
                }
            }
            remaining += fallbacks.size
            for (ignored in 0 until remaining) {
                val city = results.receive()
                if (city != null) {
                    winner = city
                    break
                }
            }
        }
    } finally {
        jobs.forEach { it.cancel() }
        results.close()
    }
    winner
}
