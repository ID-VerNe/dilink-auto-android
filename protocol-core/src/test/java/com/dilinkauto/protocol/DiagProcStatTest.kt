package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `/proc` 文本解析（issue #533，[DiagProcStat]）。
 *
 * 现场用 `/proc/self/stat`（CPU tick / 线程数 / 常驻页）、`/proc/self/schedstat`（runqueue
 * 等待，近似调度延迟）与 `/proc/net/tcp`（本 uid 条目与队列字节）解释「手机接收线程被挂起」
 * 还是「网络侧积压」。解析失败一律返回 null（调用方跳过该字段，不得抛异常）。
 */
class DiagProcStatTest {

    /** `)` 之后的 22 个字段：下标 11=utime、12=stime、17=num_threads、21=rss。 */
    private val statRest = listOf(
        "S", "1", "1", "1", "0", "-1", "4194304", "100", "0", "0", "0", "150", "30", "0", "0",
        "20", "0", "42", "0", "987654", "123456789", "2048",
    ).joinToString(" ")

    private val tcpHeader =
        "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"

    private fun tcpRow(sl: Int, st: String, queue: String, uid: Int): String =
        "   $sl: 0A00020F:C35$sl 0A00020F:1F90 $st $queue 01:00000000 00000000  $uid        0 23456 1 0 20 4 30 10 -1"

    @Test
    fun `comm 含空格与括号时仍按最后一个右括号切分`() {
        val line = "1234 (My (weird) app) $statRest"
        val stat = DiagProcStat.parseProcStat(line)
        assertEquals(ProcStat(utimeTicks = 150L, stimeTicks = 30L, threads = 42, rssPages = 2048L), stat)
    }

    @Test
    fun `stat 坏输入返回 null 不抛异常`() {
        assertNull(DiagProcStat.parseProcStat(""))
        assertNull(DiagProcStat.parseProcStat("1234 (no closing paren"))
        assertNull(DiagProcStat.parseProcStat("1234 (short) S 1 1"))
        val badUtime = statRest.replace(" 150 ", " x ")
        assertNull(DiagProcStat.parseProcStat("1234 (bad) $badUtime"))
    }

    @Test
    fun `schedstat 换算成毫秒`() {
        assertEquals(SchedStat(runMs = 123L, waitMs = 987L), DiagProcStat.parseSchedStat("123456789 987654321 42\n"))
        assertNull(DiagProcStat.parseSchedStat(""))
        assertNull(DiagProcStat.parseSchedStat("123456789"))
        assertNull(DiagProcStat.parseSchedStat("abc def 0"))
    }

    @Test
    fun `tcp 只统计本 uid 条目并累加收发队列字节`() {
        val text = listOf(
            tcpHeader,
            tcpRow(sl = 0, st = "0A", queue = "00000000:00000000", uid = 10123),
            tcpRow(sl = 1, st = "01", queue = "00000010:00000100", uid = 10123),
            tcpRow(sl = 2, st = "01", queue = "00000000:00000000", uid = 10000),
        ).joinToString("\n")
        val summary = DiagProcStat.parseOwnTcp(text, uid = 10123)
        assertEquals(TcpOwnSummary(sockets = 2, established = 1, rxQueueBytes = 256L, txQueueBytes = 16L), summary)
    }

    @Test
    fun `tcp 无表头或无本 uid 条目时返回 null`() {
        assertNull("空文本（Android 10+ 常见不可读）", DiagProcStat.parseOwnTcp("", uid = 10123))
        assertNull("只有表头没有本 uid 条目", DiagProcStat.parseOwnTcp(tcpHeader, uid = 10123))
        val otherUid = tcpHeader + "\n" + tcpRow(sl = 0, st = "0A", queue = "00000000:00000000", uid = 10000)
        assertNull("只有别的 uid", DiagProcStat.parseOwnTcp(otherUid, uid = 10123))
    }
}
