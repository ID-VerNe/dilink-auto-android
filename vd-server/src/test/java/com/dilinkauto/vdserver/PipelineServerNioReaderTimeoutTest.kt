package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码契约回归测试：确保 `PipelineServer.kt` 中的 `NioReader` 调用点使用默认的 500 ms 选择器超时，
 * 不得把 `frameIntervalNanos`（60 fps 下 16 ms）作为 `selectTimeoutMs` 传入，避免空闲线程高频唤醒。
 */
class PipelineServerNioReaderTimeoutTest {

    private val src: String by lazy {
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt")
    }

    private val codeOnly: String by lazy { deComment(src) }

    @Test
    fun `no NioReader call site in PipelineServer passes frameIntervalNanos`() {
        val sites = nioReaderSites(codeOnly)
        assertEquals("PipelineServer.kt 应包含 2 处 NioReader 构造点（Lifecycle 与 TouchReader）", 2, sites.size)
        for (site in sites) {
            assertFalse(
                "NioReader 不得传入 frameIntervalNanos 作为 selectTimeoutMs: $site",
                site.contains("frameIntervalNanos"),
            )
        }
        assertTrue(
            "readLifecycleCommands 必须使用默认超时构造 NioReader(ch, 4096): $sites",
            sites.any { it.replace(Regex("\\s+"), "") == "(ch,4096)" },
        )
        assertTrue(
            "readTouchAndCommands 必须使用默认超时构造 NioReader(ch, 65536): $sites",
            sites.any { it.replace(Regex("\\s+"), "") == "(ch,65536)" },
        )
    }

    private fun nioReaderSites(text: String): List<String> {
        val needle = "NioReader("
        val out = mutableListOf<String>()
        var from = 0
        while (true) {
            val open = text.indexOf(needle, from)
            if (open < 0) break
            val start = open + needle.length - 1
            val end = findMatchingCloseParen(text, start)
            out.add(text.substring(start, end + 1))
            from = end + 1
        }
        return out
    }

    private fun findMatchingCloseParen(text: String, openIndex: Int): Int {
        var depth = 0
        for (i in openIndex until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return text.length - 1
    }

    private fun deComment(text: String): String {
        val noBlocks = text.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return noBlocks.lineSequence().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0) line.substring(0, idx) else line
        }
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
}
