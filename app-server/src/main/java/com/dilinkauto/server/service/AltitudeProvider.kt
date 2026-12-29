package com.dilinkauto.server.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.dilinkauto.protocol.AltitudeFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * 车机主屏海拔的 UI 状态（issue #40）。
 *
 * `null` 表示无有效数据（无定位权限 / 无卫星 / 传感器缺失），UI 渲染 `—`；
 * 恢复定位后自动回填数值（issue #40 验收标准 2）。
 */
data class AltitudeUiState(val meters: Int?)

/**
 * GPS 海拔采样与平滑（issue #40）。
 *
 * 把「注册 GPS listener + 判定有效定位 + EMA 平滑 + 取整」从 [CarConnectionService] 拆出
 * 单独成类（SRP，仿 [ClockProvider]）。服务只持有 `altitudeState` 出口与 [start]/[stop]
 * 两个生命周期调用。
 *
 * - 数据源：`LocationManager.GPS_PROVIDER` → `Location.getAltitude()`（米，WGS84 椭球高）。
 *   `requestLocationUpdates(1000ms, 0f, listener)`，只接受 [AltitudeFormat.acceptLocation] 为真的结果，
 *   避免拿过期缓存冒充实时（地库/隧道失锁场景）。
 * - 输入闸门（issue #50）：先过 [AltitudeFormat.acceptVerticalAccuracy]（垂直精度 >100m 拒收），
 *   再用 `elapsedRealtimeNanos` 做跳变闸门 [AltitudeFormat.isJumpPlausible]（物理不可能跳变拒收）。
 * - bootstrap（issue #50）：首样本不直采上屏，先缓存最近样本；凑齐 3 个两两差 ≤30m 的样本后
 *   取中位数初始化，再进入 EMA，避免冷启动瞬间把异常点显示出来。
 * - 平滑：EMA α=0.2 后四舍五入到整数米，避免 GPS 抖动（±10–20m）导致数字每帧跳。
 * - 失败态：权限拒绝 / Provider 关闭 / 无卫星 → `null` → UI 显示 `—`；恢复定位后自动回填。
 * - 不新增权限（`ACCESS_FINE_LOCATION` 已在 `AndroidManifest.xml:11` 声明），
 *   不引入第三方定位 SDK（不新增 Google Play Services 依赖）。
 *
 * 权限由 [com.dilinkauto.server.MainActivity] 在运行时一次性请求；本类在 [start] 时自查
 * `checkSelfPermission`，未授权则不注册 listener，直接保持 null。
 */
internal class AltitudeProvider(
    private val context: Context,
    private val sink: MutableStateFlow<AltitudeUiState?>,
    /** 诊断日志出口（默认 no-op，便于单测）；实际由 [CarConnectionService] 注入 `carLogSend`，
     *  沿用 [CarLogWriter] 的开关，release 构建默认不产生噪声。 */
    private val log: (String) -> Unit = {},
    /** 是否启用诊断日志；关闭时跳过 diagnose / clockOffset 的字符串格式化。 */
    private val isLogEnabled: () -> Boolean = { true },
) {
    /** 只读出口，供 UI `collectAsState`。 */
    val state: StateFlow<AltitudeUiState?> = sink.asStateFlow()

    private var locationManager: LocationManager? = null
    private var listener: LocationListener? = null
    private var handlerThread: HandlerThread? = null

    /** 当前是否已注册 GPS 监听（供单测验证按需启停门控）。 */
    internal val isRunning: Boolean
        @Synchronized get() = listener != null

    @Volatile private var smoothed: Double? = null

    /** bootstrap 滑动窗口（issue #50）：未初始化前缓存最近 [AltitudeFormat.BOOTSTRAP_SAMPLES] 个样本。 */
    private val bootstrapSamples = ArrayDeque<Double>()

    /** 最近一个「已采纳」样本的原始海拔（米）与其单调时钟时间戳，仅用于跳变闸门。 */
    private var lastAcceptedMeters: Double = 0.0
    private var lastAcceptedElapsedNanos: Long = 0L

    /** 上次输出时钟偏移诊断的单调时刻；issue #221 的限频基线。 */
    private var lastClockOffsetLogMs = Long.MIN_VALUE / 2

    /**
     * 启动 GPS 采样。权限未授予时安全降级为「不注册、保持 null」。
     *
     * `@SuppressLint("MissingPermission")`：权限在调用前已自查， lint 无法跨方法跟踪
     * [ContextCompat.checkSelfPermission] 的结果，此处显式声明已检查。
     */
    @Synchronized
    @SuppressLint("MissingPermission")
    fun start() {
        if (listener != null) return
        val lm = resolveReadyLocationManager() ?: return
        resetFilterStateLocked()
        val thread = HandlerThread("AltitudeProvider").apply { start() }
        val looper = thread.looper
        // minTimeMs=1000（1Hz）、minDistanceM=0f（不按距离过滤，海拔随行驶缓慢变化需每秒采样）。
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                handleLocation(location)
            }

            // 下面三个回调在 compileSdk 34 上是 default 方法（编译器不强制实现），
            // 但实车 API 28（issue #228 环境）上仍是抽象方法：不显式实现时
            // GPS provider 状态一变化就 AbstractMethodError 杀死进程，必须补齐空实现。
            // 写法与 CityResolver.kt:117-121 的正确对照一致。
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("API 29 起弃用，仍需实现")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        var registered = false
        try {
            // 传入独立后台 HandlerThread 的 Looper，避免 1Hz GPS 回调占用主线程。
            @Suppress("DEPRECATION")
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, looper)
            registered = true
        } finally {
            if (!registered) thread.quitSafely()
        }
        this.locationManager = lm
        this.listener = listener
        this.handlerThread = thread
    }

    private fun resolveReadyLocationManager(): LocationManager? {
        val lm = if (hasPermission()) {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        } else {
            null
        }
        val ready = lm?.takeIf { it.isProviderEnabled(LocationManager.GPS_PROVIDER) }
        if (ready == null) {
            // 未授权或 GPS 关闭 → 海拔显示 `—`，不阻塞启动，不影响其他功能（issue #40 验收标准 2）。
            sink.value = AltitudeUiState(meters = null)
        }
        return ready
    }

    @Synchronized
    fun stop() {
        listener?.let {
            try {
                locationManager?.removeUpdates(it)
            } catch (_: Exception) { /* already removed */ }
        }
        listener = null
        locationManager = null
        handlerThread?.let { thread ->
            try {
                thread.quitSafely()
            } catch (_: Exception) {
                thread.quit()
            }
        }
        handlerThread = null
        resetFilterStateLocked()
    }

    /**
     * 权限授予后由 [com.dilinkauto.server.MainActivity] 的回调调用，重新尝试注册 listener。
     * 首次 [start] 时若未授权会保持 null；用户在系统对话框授权后调此方法恢复采样。
     */
    fun onPermissionResult() {
        if (!isRunning) start()
    }

    private fun resetFilterStateLocked() {
        smoothed = null
        bootstrapSamples.clear()
        lastAcceptedMeters = 0.0
        lastAcceptedElapsedNanos = 0L
        lastClockOffsetLogMs = Long.MIN_VALUE / 2
    }

    @Synchronized
    internal fun handleLocation(location: Location) {
        val altitude = if (location.hasAltitude()) location.altitude else null
        val hasVAcc = location.hasVerticalAccuracy()
        val vAcc = if (hasVAcc) location.verticalAccuracyMeters else Float.NaN
        // issue #221：年龄判定改用单调时钟（两端都是 elapsedRealtimeNanos），与跳变闸门
        // 同口径。旧口径「车机墙钟 − GPS 时间戳」会随墙钟漂移失真（现场 24h 内 ~-1s →
        // ~-11.1s），负值被钳 0 后 stale 闸门实际阈值被越冲越宽。墙钟年龄只用于在相位
        // 不同步时限频记录 clockOffset，不再参与判定（#39 的「用户改系统时间」也随之免疫）。
        val elapsedNanos = location.elapsedRealtimeNanos
        val ageMs = if (elapsedNanos > 0L) {
            AltitudeFormat.monotonicAgeMs(SystemClock.elapsedRealtimeNanos(), elapsedNanos)
        } else {
            // 少数 provider/模拟定位不填单调时间戳：退回墙钟年龄并夹 0（旧口径兜底）。
            (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
        }
        logClockOffsetIfNeeded(location)

        val meta = SampleMeta(altitude, hasVAcc, vAcc, ageMs)
        val diagnose: (Boolean, String) -> Unit = { accepted, reason ->
            logSample(meta, accepted, reason)
        }
        val rejectReason = when {
            altitude == null -> "no-altitude"
            !AltitudeFormat.acceptLocation(altitude, ageMs) -> "stale"
            !AltitudeFormat.acceptVerticalAccuracy(hasVAcc, vAcc) -> "vertical-accuracy"
            else -> null
        }
        if (rejectReason != null) {
            diagnose(false, rejectReason)
            return
        }
        processValidatedAltitude(altitude!!, elapsedNanos, diagnose)
    }

    private fun processValidatedAltitude(
        altitude: Double,
        elapsedNanos: Long,
        diagnose: (Boolean, String) -> Unit,
    ) {
        if (smoothed == null) {
            // ── bootstrap（issue #50）：前 3 个稳定样本取中位数初始化，首样本不直采上屏 ──
            bootstrapSamples.addLast(altitude)
            while (bootstrapSamples.size > AltitudeFormat.BOOTSTRAP_SAMPLES) {
                bootstrapSamples.removeFirst()
            }
            if (!AltitudeFormat.bootstrapReady(bootstrapSamples)) {
                diagnose(false, "bootstrap-wait")
                return
            }
            val initial = AltitudeFormat.medianOfThree(bootstrapSamples[0], bootstrapSamples[1], bootstrapSamples[2])
            smoothed = initial
            lastAcceptedMeters = altitude
            lastAcceptedElapsedNanos = elapsedNanos
            sink.value = AltitudeUiState(meters = initial.toInt())
            diagnose(true, "bootstrap-init")
            return
        }

        // ── 跳变闸门（issue #50）：相对最近一次「已采纳」样本做物理合理性判断 ──
        if (!AltitudeFormat.isJumpPlausible(
                lastAcceptedMeters,
                lastAcceptedElapsedNanos,
                altitude,
                elapsedNanos,
            )
        ) {
            // 物理不可能跳变 → 不更新平滑值、不更新时间戳。
            diagnose(false, "jump")
        } else {
            smoothed = AltitudeFormat.emaSmooth(smoothed, altitude)
            lastAcceptedMeters = altitude
            lastAcceptedElapsedNanos = elapsedNanos
            sink.value = AltitudeUiState(meters = smoothed!!.toInt())
            diagnose(true, "ema")
        }
    }

    private fun logSample(meta: SampleMeta, accepted: Boolean, reason: String) {
        if (!isLogEnabled()) return
        // 每样本一行（1Hz），由 CarLogWriter 的开关控制；release 默认关闭，不产生格式化开销。
        val altText = meta.altitude?.let { String.format(Locale.US, "%.1f", it) } ?: "none"
        val vAccText = if (meta.hasVAcc) String.format(Locale.US, "%.1f", meta.vAcc) else "none"
        log(
            "[Altitude] alt=$altText vAcc=$vAccText ageMs=${meta.ageMs} " +
                "accept=$accepted reason=$reason",
        )
    }

    private data class SampleMeta(
        val altitude: Double?,
        val hasVAcc: Boolean,
        val vAcc: Float,
        val ageMs: Long,
    )

    /**
     * 墙钟年龄为负时留一条限频诊断（issue #221），显式记录车机时钟相对 GPS 时间戳的
     * 偏移量。年龄判定本身已改用单调时钟，这条日志只用于持续观察漂移趋势。
     */
    private fun logClockOffsetIfNeeded(location: Location) {
        if (!isLogEnabled()) return
        val offsetMs = AltitudeFormat.clockOffsetMs(System.currentTimeMillis(), location.time)
        val nowElapsed = SystemClock.elapsedRealtime()
        if (offsetMs < 0L && nowElapsed - lastClockOffsetLogMs >= CLOCK_OFFSET_LOG_INTERVAL_MS) {
            lastClockOffsetLogMs = nowElapsed
            log(
                "[Altitude] clock offset: wall clock is ${-offsetMs}ms behind GPS timestamp; " +
                    "ageMs now uses monotonic clock (issue #221)",
            )
        }
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        /** 时钟偏移诊断日志的最小间隔（issue #221）。 */
        const val CLOCK_OFFSET_LOG_INTERVAL_MS = 60_000L
    }
}
