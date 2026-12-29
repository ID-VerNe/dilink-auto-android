package com.dilinkauto.server.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * 验证 AltitudeProvider 的后台 Looper、日志开关门控、重启状态复位，以及
 * CarConnectionService 按「诊断日志开启 || UI 订阅者存在」按需启停的行为。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AltitudeProviderGatingTest {

    private lateinit var app: Application
    private lateinit var locationManager: LocationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        Shadows.shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    @Test
    fun `start registers GPS listener on background HandlerThread looper and stop cleans up`() {
        val sink = MutableStateFlow<AltitudeUiState?>(null)
        val provider = AltitudeProvider(app, sink)

        provider.start()
        try {
            assertTrue("start 后应注册 GPS 监听", provider.isRunning)
            val shadowLm = Shadows.shadowOf(locationManager)
            assertEquals(1, shadowLm.requestLocationUpdateListeners.size)

            // 通过反射读取 ShadowLocationManager 记录的 Looper，验证不是主线程 Looper
            val threadField = AltitudeProvider::class.java.getDeclaredField("handlerThread").apply {
                isAccessible = true
            }
            val bgThread = threadField.get(provider) as android.os.HandlerThread
            assertTrue("后台 HandlerThread 应处于运行状态", bgThread.isAlive)
            assertNotEquals("GPS 回调不得运行在主线程 Looper", Looper.getMainLooper(), bgThread.looper)

            provider.stop()
            assertFalse("stop 后应注销监听", provider.isRunning)
            assertEquals(0, shadowLm.requestLocationUpdateListeners.size)
            bgThread.join(1_000L)
            assertFalse("stop 后后台 HandlerThread 应退出", bgThread.isAlive)
        } finally {
            provider.stop()
        }
    }

    @Test
    fun `handleLocation skips diagnose and clockOffset formatting when logging disabled`() {
        var loggingEnabled = false
        val logs = mutableListOf<String>()
        val sink = MutableStateFlow<AltitudeUiState?>(null)
        val provider = AltitudeProvider(
            context = app,
            sink = sink,
            log = { logs += it },
            isLogEnabled = { loggingEnabled },
        )

        val loc = freshLocation(altitude = 100.0, wallOffsetBehindMs = 5_000L)
        provider.handleLocation(loc)
        assertTrue("日志关闭时不得输出任何 [Altitude] 诊断日志：$logs", logs.isEmpty())

        loggingEnabled = true
        provider.handleLocation(loc)
        assertTrue(
            "日志开启后应输出 [Altitude] 诊断与时钟偏移日志：$logs",
            logs.any { it.contains("[Altitude] alt=100.0") } &&
                logs.any { it.contains("[Altitude] clock offset:") },
        )
    }

    @Test
    fun `stop and restart resets bootstrap and smoothed filter state`() {
        val sink = MutableStateFlow<AltitudeUiState?>(null)
        val logs = mutableListOf<String>()
        val provider = AltitudeProvider(
            context = app,
            sink = sink,
            log = { logs += it },
            isLogEnabled = { true },
        )

        provider.start()
        try {
            // 连续喂 3 个 100m 样本完成 bootstrap 初始化
            repeat(3) { provider.handleLocation(freshLocation(altitude = 100.0)) }
            assertEquals(100, sink.value?.meters)
        } finally {
            provider.stop()
        }

        // 重启后喂一个 500m 样本：若未清空旧状态会被 jump 闸门拒收，清空后应进入 bootstrap-wait
        logs.clear()
        provider.start()
        try {
            provider.handleLocation(freshLocation(altitude = 500.0))
            assertTrue(
                "重启后首个样本应重新进入 bootstrap-wait 而非被旧平滑值 jump 拒收：$logs",
                logs.any { it.contains("reason=bootstrap-wait") },
            )
            assertFalse(
                "重启后不得沿用旧会话平滑态触发 jump：$logs",
                logs.any { it.contains("reason=jump") },
            )
        } finally {
            provider.stop()
        }
    }

    @Test
    fun `CarLogWriter exposes read-only isEnabled reflecting setEnabled`() {
        val writer = CarLogWriter("TestTag") { null }
        assertFalse(writer.isEnabled)
        writer.setEnabled(true)
        assertTrue(writer.isEnabled)
        writer.setEnabled(false)
        assertFalse(writer.isEnabled)
    }

    @Test
    fun `CarConnectionService gates AltitudeProvider on logging and altitudeState subscribers`() {
        val controller = Robolectric.buildService(CarConnectionService::class.java).create()
        val service = controller.get()
        try {
            // 测试变体为 debug（BuildConfig.DEBUG=true），先将日志切回关闭态模拟 release 默认态
            service.logWriter.setEnabled(false)
            service.syncAltitudeProvider()
            assertFalse("无日志且无 UI 订阅者时 AltitudeProvider 应停止", service.altitudeProvider!!.isRunning)

            // 权限回调在无需求时不得偷偷启动 AltitudeProvider
            service.onLocationPermissionGranted()
            assertFalse("无需求时 onLocationPermissionGranted 不得启动监听", service.altitudeProvider!!.isRunning)

            // 模拟 LOG_TOGGLE 开启日志 -> 立即启动 AltitudeProvider
            service.logWriter.setEnabled(true)
            service.syncAltitudeProvider()
            assertTrue("开启日志后 AltitudeProvider 应启动", service.altitudeProvider!!.isRunning)

            // 模拟 LOG_TOGGLE 关闭日志且无订阅者 -> 立即停止
            service.logWriter.setEnabled(false)
            service.syncAltitudeProvider()
            assertFalse("关闭日志且无订阅者时 AltitudeProvider 应停止", service.altitudeProvider!!.isRunning)

            // 订阅 altitudeState -> 自动激活；取消订阅 -> 自动停止
            val collectJob = service.scope.launch(Dispatchers.Unconfined) {
                service.altitudeState.collect {}
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue("存在 altitudeState 订阅者时 AltitudeProvider 应启动", service.altitudeProvider!!.isRunning)

            collectJob.cancel()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse("最后一个订阅者取消且日志关闭时 AltitudeProvider 应停止", service.altitudeProvider!!.isRunning)
        } finally {
            controller.destroy()
        }
    }

    private fun freshLocation(
        altitude: Double,
        wallOffsetBehindMs: Long = 0L,
    ): Location = Location(LocationManager.GPS_PROVIDER).apply {
        this.altitude = altitude
        this.verticalAccuracyMeters = 5f
        this.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        this.time = System.currentTimeMillis() + wallOffsetBehindMs
    }
}
