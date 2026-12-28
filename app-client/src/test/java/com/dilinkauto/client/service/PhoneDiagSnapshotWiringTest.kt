package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 手机端快照接线守卫（issue #533，源码文本断言）。
 *
 * `ConnectionService` 与 #538-b 并行修改，本 PR 只允许出现 **2 行纯委托**；初始化放
 * `ClientApp.onCreate`，采集与落盘全在 [PhoneDiagSnapshot] / [PhoneDiagSampler]。
 * 源码断言钉住：
 *  1. `ConnectionService` 恰好 2 处 `PhoneDiagSnapshot` 调用（控制帧入口 + CarLog rx）；
 *  2. `FileLog.wUnconditional` 绕过 `enabled`（release 默认关日志也要落盘），
 *     且 `zipLogs` 带上环形快照文件；
 *  3. 采集覆盖 issue 要求的 Wi-Fi 链路 / socket 队列 / 内存 / CPU / `/proc` / 前台包名。
 */
class PhoneDiagSnapshotWiringTest {

    private val connectionService = sourceOf(CONNECTION_SERVICE_PATH)
    private val clientApp = sourceOf(CLIENT_APP_PATH)
    private val fileLog = sourceOf(FILE_LOG_PATH)
    private val snapshot = sourceOf(SNAPSHOT_PATH)
    private val sampler = sourceOf(SAMPLER_PATH)

    @Test
    fun `ConnectionService 只允许两行纯委托`() {
        val occurrences = Regex("PhoneDiagSnapshot").findAll(connectionService).count()
        assertEquals("ConnectionService 里只允许 2 行 PhoneDiagSnapshot 委托（issue #533 约束）", 2, occurrences)
        assertTrue(
            "控制帧入口一行委托（0x4 间隙判据在 gate 内）",
            connectionService.contains("PhoneDiagSnapshot.onControlFrame(frame.messageType) // issue #533"),
        )
        assertTrue(
            "CarLog 落盘后一行委托（rx 延迟来自 bridge）",
            connectionService.contains("PhoneDiagSnapshot.onCarLogRx(bridge?.lastAnnotatedDelayMs) // issue #533"),
        )
        val controlIdx = connectionService.indexOf("PhoneDiagSnapshot.onControlFrame")
        val logIdx = connectionService.indexOf("FileLog.d(TAG, \"Control frame: type=0x")
        assertTrue("委托必须紧跟在 Control frame 日志之后", controlIdx > logIdx)
        val rxIdx = connectionService.indexOf("PhoneDiagSnapshot.onCarLogRx")
        val annotateIdx = connectionService.indexOf("bridge?.annotate(line, SystemClock.elapsedRealtime())")
        assertTrue("委托必须紧跟在 annotate 之后", rxIdx > annotateIdx)
    }

    @Test
    fun `ClientApp 初始化快照采集`() {
        assertTrue(clientApp.contains("PhoneDiagSnapshot.init(this)"))
    }

    @Test
    fun `FileLog 强制落盘绕过 enabled 且打包带上环形文件`() {
        val signature = "fun w(tag: String, msg: String, force: Boolean = false)"
        val body = fileLog.substringAfter(signature).substringBefore("fun e(")
        assertTrue("必须写 logcat", body.contains("Log.w(tag, msg)"))
        assertTrue("必须写文件", body.contains("write(\"W\", tag, msg)"))
        assertTrue("force=true 时绕过 enabled（release 默认关日志）", body.contains("if (enabled || force)"))
        assertTrue("分享打包必须带上快照文件", fileLog.contains("PhoneDiagSnapshot.diagFiles()"))
    }

    @Test
    fun `PhoneDiagSnapshot 触发走 gate 主落盘走日志行并做环形裁剪`() {
        assertTrue(snapshot.contains("gate.onControlFrame(type, SystemClock.elapsedRealtime())"))
        assertTrue(snapshot.contains("gate.onCarLogRx(delayMs, SystemClock.elapsedRealtime())"))
        assertTrue(snapshot.contains("DiagSnapshot.format(fields)"))
        assertTrue(snapshot.contains("FileLog.w(TAG, line, force = true)"))
        assertTrue("文件环形裁剪", snapshot.contains("DiagSnapshot.ringPrune(names)"))
        assertTrue("必须标注来源 src=phone", snapshot.contains("\"src\" to \"phone\""))
        assertTrue("跳过计数必须入行", snapshot.contains("\"skipped\" to skipped.toString()"))
        assertTrue("只在触发后的一次性后台线程采样", snapshot.contains("Thread({ capture(trigger) }, \"DiagSnapshot\")"))
    }

    @Test
    fun `手机采集覆盖 Wi-Fi 链路 socket 队列 内存 CPU proc 与前台包名`() {
        assertTrue("Wi-Fi 链路指标", sampler.contains("wifi?.connectionInfo"))
        assertTrue("活动网络", sampler.contains("cm?.activeNetwork"))
        assertTrue("linkAddresses", sampler.contains("linkAddresses"))
        assertTrue("TrafficStats 收发字节", sampler.contains("TrafficStats.getUidRxBytes(uid)"))
        assertTrue("TrafficStats 增量", sampler.contains("\"rxDelta\" to"))
        assertTrue("内存", sampler.contains("runtime.totalMemory()"))
        assertTrue("CPU", sampler.contains("Process.getElapsedCpuTime()"))
        assertTrue("/proc/self/stat", sampler.contains("parseProcStat(File(\"/proc/self/stat\")"))
        assertTrue("/proc/self/schedstat", sampler.contains("parseSchedStat(File(\"/proc/self/schedstat\")"))
        assertTrue("/proc/net/tcp 本 uid", sampler.contains("parseOwnTcp(File(\"/proc/net/tcp\")"))
        assertTrue("前台包名", sampler.contains("\"fgPkg\" to fg.processName"))
        val privacy = listOf("ssid", "bssid", "macAddress")
        assertFalse("不采 SSID / BSSID / MAC 等隐私字段", privacy.any { sampler.contains(it) })
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录（同其他源码守卫测试）。 */
    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }

    private companion object {
        const val CONNECTION_SERVICE_PATH =
            "app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt"
        const val CLIENT_APP_PATH =
            "app-client/src/main/java/com/dilinkauto/client/ClientApp.kt"
        const val FILE_LOG_PATH =
            "app-client/src/main/java/com/dilinkauto/client/FileLog.kt"
        const val SNAPSHOT_PATH =
            "app-client/src/main/java/com/dilinkauto/client/service/PhoneDiagSnapshot.kt"
        const val SAMPLER_PATH =
            "app-client/src/main/java/com/dilinkauto/client/service/PhoneDiagSampler.kt"
    }
}
