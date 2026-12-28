package com.dilinkauto.server.diag

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.Process
import com.dilinkauto.protocol.DiagProcStat
import java.io.File

/**
 * 车机端现场快照的 Android 环境采样（issue #533）。
 *
 * 与手机端 `PhoneDiagSampler` 同一口径，**裁剪掉 `fgPkg`**（车机前台恒为本应用 / 桌面，
 * 诊断价值低）；流水线计数（renders/recv/fed/drops/queue）由 [CarDiagSnapshot] 另行追加。
 *
 * 约束（issue #533）：零新权限（`ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` 两个 Manifest
 * 本来就有）；每项独立 try/catch，取不到就跳过并计数，**绝不外抛**；只在触发后的一次性
 * 后台线程里调用（30s 去抖 → 不在播放路径高频采样）。
 */
internal class CarDiagSampler(private val context: Context) {

    private var lastRxBytes: Long? = null
    private var lastTxBytes: Long? = null

    /** 采样全部字段追加到 [out]；返回跳过（取不到 / 抛异常）的字段组数。 */
    fun sample(out: MutableList<Pair<String, String>>): Int {
        var skipped = 0
        skipped += sampleWifi(out)
        skipped += sampleNetwork(out)
        skipped += sampleTraffic(out)
        skipped += sampleMemory(out)
        skipped += sampleCpu(out)
        skipped += sampleProcStat(out)
        skipped += sampleSchedStat(out)
        skipped += sampleTcp(out)
        return skipped
    }

    @Suppress("DEPRECATION")
    private fun sampleWifi(out: MutableList<Pair<String, String>>): Int = try {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val info = wifi?.connectionInfo
        if (info == null || info.networkId == INVALID_NETWORK_ID) {
            1
        } else {
            out += "rssi" to info.rssi.toString()
            out += "linkMbps" to info.linkSpeed.toString()
            out += "freq" to info.frequency.toString()
            0
        }
    } catch (_: Exception) {
        1
    }

    private fun sampleNetwork(out: MutableList<Pair<String, String>>): Int = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        if (cm == null || network == null) {
            1
        } else {
            val caps = cm.getNetworkCapabilities(network)
            val transport = when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
                else -> "other"
            }
            out += "net" to transport
            out += "addrs" to (cm.getLinkProperties(network)?.linkAddresses?.joinToString(",") ?: "")
            0
        }
    } catch (_: Exception) {
        1
    }

    private fun sampleTraffic(out: MutableList<Pair<String, String>>): Int = try {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            1
        } else {
            val prevRx = lastRxBytes
            val prevTx = lastTxBytes
            out += "rxBytes" to rx.toString()
            out += "txBytes" to tx.toString()
            if (prevRx != null && prevTx != null) {
                out += "rxDelta" to (rx - prevRx).coerceAtLeast(0L).toString()
                out += "txDelta" to (tx - prevTx).coerceAtLeast(0L).toString()
            }
            lastRxBytes = rx
            lastTxBytes = tx
            0
        }
    } catch (_: Exception) {
        1
    }

    private fun sampleMemory(out: MutableList<Pair<String, String>>): Int = try {
        val runtime = Runtime.getRuntime()
        out += "memTotalKB" to (runtime.totalMemory() / BYTES_PER_KB).toString()
        out += "memFreeKB" to (runtime.freeMemory() / BYTES_PER_KB).toString()
        0
    } catch (_: Exception) {
        1
    }

    private fun sampleCpu(out: MutableList<Pair<String, String>>): Int = try {
        out += "cpuMs" to Process.getElapsedCpuTime().toString()
        0
    } catch (_: Exception) {
        1
    }

    private fun sampleProcStat(out: MutableList<Pair<String, String>>): Int = try {
        val stat = DiagProcStat.parseProcStat(File("/proc/self/stat").readText())
        if (stat == null) {
            1
        } else {
            out += "utime" to stat.utimeTicks.toString()
            out += "stime" to stat.stimeTicks.toString()
            out += "threads" to stat.threads.toString()
            out += "rssPages" to stat.rssPages.toString()
            0
        }
    } catch (_: Exception) {
        1
    }

    private fun sampleSchedStat(out: MutableList<Pair<String, String>>): Int = try {
        val sched = DiagProcStat.parseSchedStat(File("/proc/self/schedstat").readText())
        if (sched == null) {
            1
        } else {
            out += "schedRunMs" to sched.runMs.toString()
            out += "schedWaitMs" to sched.waitMs.toString()
            0
        }
    } catch (_: Exception) {
        1
    }

    private fun sampleTcp(out: MutableList<Pair<String, String>>): Int = try {
        val summary = DiagProcStat.parseOwnTcp(File("/proc/net/tcp").readText(), Process.myUid())
        if (summary == null) {
            1
        } else {
            out += "tcpSockets" to summary.sockets.toString()
            out += "tcpEstab" to summary.established.toString()
            out += "tcpRxQ" to summary.rxQueueBytes.toString()
            out += "tcpTxQ" to summary.txQueueBytes.toString()
            0
        }
    } catch (_: Exception) {
        1
    }

    private companion object {
        const val INVALID_NETWORK_ID = -1
        const val BYTES_PER_KB = 1024L
    }
}
