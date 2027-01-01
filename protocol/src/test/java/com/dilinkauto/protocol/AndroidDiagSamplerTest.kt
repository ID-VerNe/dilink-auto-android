package com.dilinkauto.protocol

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [AndroidDiagSampler] 单元测试：覆盖 8 组共享采样、可选前台包名门控、
 * 隐私字段排除（不采 ssid/bssid/macAddress）以及无 Android 运行环境下的降级与增量计算。
 */
class AndroidDiagSamplerTest {
    private val samplerSource = sourceOf(SAMPLER_PATH)

    @Test
    fun `shared sampler covers all eight groups and gates foreground app sampling`() {
        assertTrue("Wi-Fi 链路指标", samplerSource.contains("wifi?.connectionInfo"))
        assertTrue("活动网络", samplerSource.contains("cm?.activeNetwork"))
        assertTrue("linkAddresses", samplerSource.contains("linkAddresses"))
        assertTrue("TrafficStats 收发字节", samplerSource.contains("TrafficStats.getUidRxBytes(uid)"))
        assertTrue("TrafficStats 增量", samplerSource.contains("\"rxDelta\" to"))
        assertTrue("内存", samplerSource.contains("runtime.totalMemory()"))
        assertTrue("CPU", samplerSource.contains("Process.getElapsedCpuTime()"))
        assertTrue("/proc/self/stat", samplerSource.contains("parseProcStat(File(\"/proc/self/stat\")"))
        assertTrue("/proc/self/schedstat", samplerSource.contains("parseSchedStat(File(\"/proc/self/schedstat\")"))
        assertTrue("/proc/net/tcp 本 uid", samplerSource.contains("parseOwnTcp(File(\"/proc/net/tcp\")"))
        assertTrue("前台包名字段", samplerSource.contains("\"fgPkg\" to fg.processName"))
        assertTrue("前台包名必须受 includeForegroundApp 门控", samplerSource.contains("if (includeForegroundApp)"))

        val expectedOrder =
            listOf(
                "sampleWifi(out)",
                "sampleNetwork(out)",
                "sampleTraffic(out)",
                "sampleMemory(out)",
                "sampleCpu(out)",
                "sampleProcStat(out)",
                "sampleSchedStat(out)",
                "sampleTcp(out)",
                "sampleForeground(out)",
            )
        var prevIndex = -1
        for (call in expectedOrder) {
            val idx = samplerSource.indexOf(call)
            assertTrue("缺少采样调用 $call", idx > prevIndex)
            prevIndex = idx
        }
    }

    @Test
    fun `privacy fields ssid bssid and macAddress are excluded`() {
        val privacy = listOf("ssid", "bssid", "macAddress")
        assertFalse("不采 SSID / BSSID / MAC 等隐私字段", privacy.any { samplerSource.contains(it) })
    }

    @Test
    fun `sample never throws on jvm and tracks traffic delta and foreground gating`() {
        val fakeContext = object : ContextWrapper(null) {}
        val withoutFg = AndroidDiagSampler(fakeContext, includeForegroundApp = false)
        val withFg = AndroidDiagSampler(fakeContext, includeForegroundApp = true)

        val firstOut = mutableListOf<Pair<String, String>>()
        val skippedWithoutFg = withoutFg.sample(firstOut)

        val keys1 = firstOut.map { it.first }.toSet()
        assertTrue("应采集内存指标", keys1.contains("memTotalKB") && keys1.contains("memFreeKB"))
        assertTrue("应采集 CPU 指标", keys1.contains("cpuMs"))
        assertTrue("首次采样应记录 rxBytes/txBytes", keys1.contains("rxBytes") && keys1.contains("txBytes"))
        assertFalse("首次采样无上次基准，不应产出 rxDelta", keys1.contains("rxDelta"))
        assertFalse("未启用前台采集时不应产出 fgPkg", keys1.contains("fgPkg"))

        val secondOut = mutableListOf<Pair<String, String>>()
        withoutFg.sample(secondOut)
        val keys2 = secondOut.map { it.first }.toSet()
        assertTrue("第二次采样应产出 rxDelta/txDelta", keys2.contains("rxDelta") && keys2.contains("txDelta"))

        val fgOut = mutableListOf<Pair<String, String>>()
        val skippedWithFg = withFg.sample(fgOut)
        assertEquals(
            "启用 includeForegroundApp 且系统服务不可用时应比未启用多跳过 1 组",
            skippedWithoutFg + 1,
            skippedWithFg,
        )
    }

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
        const val SAMPLER_PATH =
            "protocol/src/main/java/com/dilinkauto/protocol/AndroidDiagSampler.kt"
    }
}
