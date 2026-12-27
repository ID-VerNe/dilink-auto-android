package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ShellExecTest {

    private class MockProcess(
        private val outputData: String = "",
        private val delayMs: Long = 0,
        private val exitCode: Int = 0,
    ) : Process() {
        val destroyedForcibly = AtomicBoolean(false)

        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) {}
        }

        override fun getInputStream(): InputStream = ByteArrayInputStream(outputData.toByteArray())

        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            if (delayMs > 0) Thread.sleep(delayMs)
            return exitCode
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val timeoutMillis = unit.toMillis(timeout)
            if (delayMs > timeoutMillis) {
                Thread.sleep(timeoutMillis)
                return false
            }
            if (delayMs > 0) Thread.sleep(delayMs)
            return true
        }

        override fun exitValue(): Int = exitCode

        override fun destroy() {
            destroyedForcibly.set(true)
        }

        override fun destroyForcibly(): Process {
            destroyedForcibly.set(true)
            return this
        }
    }

    private fun legacySummarize(input: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        return input.trim().replace(Regex("\\s+"), " ").take(maxChars)
    }

    private fun syntheticDumpsys(targetBytes: Int): String {
        val block =
            "  Display #9 (activities from top to bottom):\n" +
                "\t* Task{bbb222 #178 type=standard\t\tA=10001:com.example   U=0}\r\n" +
                "    ActivityRecord{22 u0 com.example/.Main t178}\n\n"
        val sb = StringBuilder(targetBytes + block.length)
        sb.append("   \t\r\n")
        while (sb.length < targetBytes) {
            sb.append(block)
        }
        sb.append("   \r\n\t")
        return sb.toString()
    }

    @Test
    fun execShellOutputCapturesOutputSuccessfully() {
        val proc = MockProcess(outputData = "test output\n")
        val result = ShellExec.execShellOutput(
            cmd = "echo test",
            timeoutMs = 1000,
            processStarter = { proc },
        )
        assertEquals("test output\n", result)
        assertFalse(proc.destroyedForcibly.get())
    }

    @Test
    fun execShellOutputTimesOutAndDestroysForcibly() {
        val proc = MockProcess(outputData = "partial output", delayMs = 1000)
        val result = ShellExec.execShellOutput(
            cmd = "sleep 1",
            timeoutMs = 50,
            processStarter = { proc },
        )
        assertNull("超时应返回 null", result)
        assertTrue("超时后必须强制销毁挂起进程", proc.destroyedForcibly.get())
    }

    @Test
    fun execShellOutputHandlesProcessStartException() {
        val result = ShellExec.execShellOutput(
            cmd = "bad cmd",
            timeoutMs = 1000,
            processStarter = { throw java.io.IOException("Cannot run program") },
        )
        assertNull("启动异常应捕获并安全返回 null", result)
    }

    @Test
    fun summarizeForLogMatchesLegacyRegexAcrossEdgeCases() {
        val cases = listOf(
            Triple("", 10, ""),
            Triple("   \t\n\r  ", 10, ""),
            Triple("  hello   world  ", 50, "hello world"),
            Triple("a\t\n\r b\r\n\tc", 50, "a b c"),
            Triple("ab   cd", 3, "ab "),
            Triple("ab   ", 3, "ab"),
            Triple("ab   cd", 2, "ab"),
            Triple("  a  b  ", 1, "a"),
            Triple("abc def", 0, ""),
            Triple("abc def", -5, ""),
        )
        for ((input, maxChars, expected) in cases) {
            val actual = PipeLog.summarizeForLog(input, maxChars)
            assertEquals("input='$input' maxChars=$maxChars", expected, actual)
            assertEquals("legacy parity input='$input' maxChars=$maxChars", legacySummarize(input, maxChars), actual)
        }
    }

    @Test
    fun summarizeForLogMatchesLegacyRegexOnOneMegabyteDumpsys() {
        val dump = syntheticDumpsys(1024 * 1024)
        for (limit in listOf(400, 2000)) {
            assertEquals(
                "1 MB dumpsys 摘要必须与旧正则实现完全一致 (maxChars=$limit)",
                legacySummarize(dump, limit),
                PipeLog.summarizeForLog(dump, limit),
            )
        }
    }

    @Test
    fun execShellOutputLogsBoundedNormalizedSummary() {
        val raw = "  line1\t\tline2\r\n  " + "token ".repeat(120)
        val expectedSummary = legacySummarize(raw, 400)
        val captured = ByteArrayOutputStream()
        val prevOut = System.out
        System.setOut(PrintStream(captured, true, Charsets.UTF_8.name()))
        val result = try {
            ShellExec.execShellOutput(
                cmd = "dumpsys test",
                timeoutMs = 1000,
                processStarter = { MockProcess(outputData = raw) },
            )
        } finally {
            System.setOut(prevOut)
        }
        assertEquals(raw, result)
        val logged = captured.toString(Charsets.UTF_8.name())
        assertTrue(
            "日志行应包含与旧正则一致的 400 字符截断摘要",
            logged.contains("sh# dumpsys test -> exit=0 out='$expectedSummary'"),
        )
    }

    private fun currentThreadAllocatedBytes(): Long = try {
        val factory = Class.forName("java.lang.management.ManagementFactory")
        val bean = factory.getMethod("getThreadMXBean").invoke(null)
        val sunBeanClass = Class.forName("com.sun.management.ThreadMXBean")
        val getter = sunBeanClass.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        getter.invoke(bean, Thread.currentThread().id) as Long
    } catch (_: Throwable) {
        -1L
    }

    @Test
    fun summarizeForLogBenchmarkOver360IterationsOf500KbDumpsys() {
        val dump = syntheticDumpsys(500 * 1024)
        val iterations = 360
        val limit = 400

        // 预热 JIT，减少编译期波动。
        repeat(10) {
            legacySummarize(dump, limit)
            PipeLog.summarizeForLog(dump, limit)
        }

        val beforeAllocStart = currentThreadAllocatedBytes()
        val beforeStartNs = System.nanoTime()
        var beforeOut = ""
        repeat(iterations) { beforeOut = legacySummarize(dump, limit) }
        val beforeElapsedNs = System.nanoTime() - beforeStartNs
        val beforeAllocEnd = currentThreadAllocatedBytes()
        val beforeAllocBytes = if (beforeAllocStart >= 0 && beforeAllocEnd >= 0) {
            beforeAllocEnd - beforeAllocStart
        } else {
            -1L
        }

        val afterAllocStart = currentThreadAllocatedBytes()
        val afterStartNs = System.nanoTime()
        var afterOut = ""
        repeat(iterations) { afterOut = PipeLog.summarizeForLog(dump, limit) }
        val afterElapsedNs = System.nanoTime() - afterStartNs
        val afterAllocEnd = currentThreadAllocatedBytes()
        val afterAllocBytes = if (afterAllocStart >= 0 && afterAllocEnd >= 0) {
            afterAllocEnd - afterAllocStart
        } else {
            -1L
        }

        println(
            "[Bench summarizeForLog 360x500KB] " +
                "before=${beforeElapsedNs / 1_000_000.0}ms (${beforeAllocBytes / 1024}KB alloc) " +
                "after=${afterElapsedNs / 1_000_000.0}ms (${afterAllocBytes / 1024}KB alloc)",
        )

        assertEquals(beforeOut, afterOut)
        assertTrue(
            "有界单遍扫描耗时应显著低于全量正则（before=${beforeElapsedNs}ns, after=${afterElapsedNs}ns）",
            afterElapsedNs < beforeElapsedNs,
        )
        if (beforeAllocBytes > 0 && afterAllocBytes >= 0) {
            assertTrue(
                "有界单遍扫描堆分配应远小于全量正则（before=${beforeAllocBytes}B, after=${afterAllocBytes}B）",
                afterAllocBytes * 100 < beforeAllocBytes,
            )
        }
    }
}
