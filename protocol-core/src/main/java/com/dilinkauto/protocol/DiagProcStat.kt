package com.dilinkauto.protocol

/** `/proc/self/stat` 的裁剪视图（issue #533）：CPU tick、线程数、常驻页。 */
data class ProcStat(
    val utimeTicks: Long,
    val stimeTicks: Long,
    val threads: Int,
    val rssPages: Long,
)

/** `/proc/self/schedstat` 的裁剪视图（issue #533）：累计运行与 runqueue 等待，换算成毫秒。 */
data class SchedStat(val runMs: Long, val waitMs: Long)

/** `/proc/net/tcp` 中本 uid 条目的汇总（issue #533）：条目数、ESTABLISHED 数、收发队列字节和。 */
data class TcpOwnSummary(
    val sockets: Int,
    val established: Int,
    val rxQueueBytes: Long,
    val txQueueBytes: Long,
)

/**
 * `/proc` 文本解析（issue #533）：纯逻辑，放 protocol-core 便于 JVM 单测。
 *
 * 现场用来区分「网络侧积压」与「本进程被挂起」：`/proc/self/stat` 给 CPU tick / 线程数 /
 * 常驻页，`/proc/self/schedstat` 的 runqueue 等待时间是「近似调度延迟」，`/proc/net/tcp`
 * 本 uid 条目的收发队列字节反映 socket 积压。Android 10+ 上 `/proc/net/tcp` 多数机型
 * 读不到 —— 解析失败一律返回 null，调用方跳过该字段，绝不抛异常。
 */
object DiagProcStat {

    private val WHITESPACE = Regex("\\s+")

    /** `/proc/self/stat` 字段 N 在 `)` 之后列表里的下标 = N - 3（字段 3 是 state）。 */
    private const val UTIME_INDEX = 14 - 3
    private const val STIME_INDEX = 15 - 3
    private const val THREADS_INDEX = 20 - 3
    private const val RSS_INDEX = 24 - 3

    private const val TCP_STATE_INDEX = 3
    private const val TCP_QUEUE_INDEX = 4
    private const val TCP_UID_INDEX = 7
    private const val TCP_STATE_ESTABLISHED = "01"
    private const val TCP_HEX_RADIX = 16
    private const val NANOS_PER_MS = 1_000_000L

    /**
     * 解析 `/proc/self/stat`：先按**最后一个 `)`** 切出 comm（进程名可含空格与括号），
     * 再按空白切剩余字段；字段不足或数字非法返回 null。
     */
    fun parseProcStat(text: String): ProcStat? {
        val close = text.lastIndexOf(')')
        val rest = if (close < 0) emptyList() else text.substring(close + 1).trim().split(WHITESPACE)
        val utime = rest.getOrNull(UTIME_INDEX)?.toLongOrNull()
        val stime = rest.getOrNull(STIME_INDEX)?.toLongOrNull()
        val threads = rest.getOrNull(THREADS_INDEX)?.toIntOrNull()
        val rss = rest.getOrNull(RSS_INDEX)?.toLongOrNull()
        return when {
            utime == null || stime == null -> null
            threads == null || rss == null -> null
            else -> ProcStat(utimeTicks = utime, stimeTicks = stime, threads = threads, rssPages = rss)
        }
    }

    /** 解析 `/proc/self/schedstat`：`<run_ns> <wait_ns> <timeslices>`，换算成毫秒。 */
    fun parseSchedStat(text: String): SchedStat? {
        val parts = text.trim().split(WHITESPACE)
        val runNs = parts.getOrNull(0)?.toLongOrNull()
        val waitNs = parts.getOrNull(1)?.toLongOrNull()
        return if (runNs != null && waitNs != null) {
            SchedStat(runMs = runNs / NANOS_PER_MS, waitMs = waitNs / NANOS_PER_MS)
        } else {
            null
        }
    }

    /**
     * 解析 `/proc/net/tcp`，只汇总 `uid` 列等于 [uid] 的条目。
     *
     * 列序：`sl local_address rem_address st tx_queue:rx_queue tr:tm->when retrnsmt uid ...`；
     * `st=01` 为 ESTABLISHED，队列两列是十六进制字节数。没有表头（空文本 / 被 SELinux 拒绝）
     * 或没有本 uid 条目时返回 null。
     */
    fun parseOwnTcp(text: String, uid: Int): TcpOwnSummary? {
        var sockets = 0
        var established = 0
        var rxBytes = 0L
        var txBytes = 0L
        var sawHeader = false
        for (line in text.lineSequence()) {
            val cols = line.trim().split(WHITESPACE)
            if (cols.firstOrNull() == "sl") {
                sawHeader = true
            } else if (cols.size > TCP_UID_INDEX && cols[TCP_UID_INDEX].toIntOrNull() == uid) {
                sockets++
                if (cols[TCP_STATE_INDEX].equals(TCP_STATE_ESTABLISHED, ignoreCase = true)) established++
                val queue = cols[TCP_QUEUE_INDEX].split(':')
                txBytes += queue.getOrNull(0)?.toLongOrNull(TCP_HEX_RADIX) ?: 0L
                rxBytes += queue.getOrNull(1)?.toLongOrNull(TCP_HEX_RADIX) ?: 0L
            }
        }
        return if (sawHeader && sockets > 0) {
            TcpOwnSummary(
                sockets = sockets,
                established = established,
                rxQueueBytes = rxBytes,
                txQueueBytes = txBytes,
            )
        } else {
            null
        }
    }
}
