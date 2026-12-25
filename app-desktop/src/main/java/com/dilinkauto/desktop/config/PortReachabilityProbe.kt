package com.dilinkauto.desktop.config

import com.dilinkauto.protocol.Ports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 端口可达性检测结果（默认检测手机端控制端口 9637）。
 */
sealed class ProbeResult {
    data class Reachable(val port: Int, val latencyMs: Long) : ProbeResult()
    data class Unreachable(val port: Int, val reason: String) : ProbeResult()
}

/**
 * 非阻塞 TCP 端口连通性探针（在 [Dispatchers.IO] 上执行，避免卡住 Compose UI 线程）。
 */
object PortReachabilityProbe {

    const val DEFAULT_TIMEOUT_MS = 2_000

    suspend fun probe(
        host: String,
        port: Int = Ports.DEFAULT_PORT,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val trimmed = host.trim()
        val startNs = System.nanoTime()
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(trimmed, port), timeoutMs)
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            ProbeResult.Reachable(port = port, latencyMs = elapsedMs)
        } catch (_: SocketTimeoutException) {
            ProbeResult.Unreachable(
                port = port,
                reason = "连接超时（${timeoutMs} ms），请确认手机与本机在同一网络",
            )
        } catch (_: ConnectException) {
            ProbeResult.Unreachable(
                port = port,
                reason = "连接被拒绝，请确认手机端 DiLink Auto 已启动",
            )
        } catch (_: UnknownHostException) {
            ProbeResult.Unreachable(
                port = port,
                reason = "无法解析主机地址「$trimmed」",
            )
        } catch (e: IOException) {
            ProbeResult.Unreachable(
                port = port,
                reason = e.message?.takeIf { it.isNotBlank() } ?: "网络不可达",
            )
        }
    }
}
