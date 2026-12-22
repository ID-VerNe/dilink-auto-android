package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码钉子（issue #340，评审 P2 补强）：`LifecycleWriter` 装配必须走命名参数，
 * 不得用尾随 lambda 误绑末位函数参数。
 *
 * 背景：`PipelineServer` 曾因 `LifecycleWriter { running }` 尾随 lambda 被绑到末位
 * 函数参数（`writeBuffer`/`log`）而非 `running`，写线程不落帧（issue #337 真机 E2E
 * 抓到：生命周期帧永不落线）。这里读取 `PipelineServer.kt` 源码断言：
 *  1. `LifecycleWriter(` 装配点仅一处；
 *  2. 该装配以命名参数显式绑定 `running = { running }` 与 `log = { PipeLog.log(it) }`。
 * 任一装配被改回位置参数 / 尾随 lambda 误绑，对应字符串消失即红。
 *
 * 与 `GlPipelineSkipConsumptionTest` / `VirtualDisplayRefreshRateTest` 的源码钉子同法：
 * 真实管线依赖 MediaCodec/EGL 上下文，JVM 单测跑不起来，只能核调用点。
 */
class PipelineServerLifecycleBindingTest {

    private val src: String by lazy {
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt")
    }

    /** 去注释后的代码文本：正向断言只在这份文本上做，注释里保留旧串不算命中。 */
    private val codeOnly: String by lazy { deComment(src) }

    @Test
    fun `lifecycle writer is wired with named running and log params`() {
        val sites = lifecycleWriterSites(codeOnly)
        assertEquals("LifecycleWriter 装配点必须仅一处", 1, sites.size)

        val block = sites.single()
        assertTrue(
            "running 必须以命名参数显式绑定（尾随 lambda 会误绑末位函数参数）",
            block.contains("running = { running }"),
        )
        assertTrue(
            "log 必须以命名参数显式绑定",
            block.contains("log = { PipeLog.log(it) }"),
        )
    }

    /** 提取每个 `LifecycleWriter(` 调用括号配平后的参数块。 */
    private fun lifecycleWriterSites(text: String): List<String> {
        val needle = "LifecycleWriter("
        val out = mutableListOf<String>()
        var from = 0
        while (true) {
            val open = text.indexOf(needle, from)
            if (open < 0) break
            var depth = 0
            var i = open + needle.length - 1
            val start = i
            while (i < text.length) {
                val c = text[i]
                if (c == '(') {
                    depth++
                } else if (c == ')') {
                    depth--
                    if (depth == 0) break
                }
                i++
            }
            out.add(text.substring(start, i))
            from = i + 1
        }
        return out
    }

    /**
     * 剥离块注释与行注释。已核对本文件字符串字面量内不含 `//`；KDoc 全部为 `/** … */`。
     * 若未来在字符串里写了 `//`，这里需要升级为带引号状态的扫描器。
     */
    private fun deComment(text: String): String {
        val noBlocks = text.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return noBlocks.lineSequence().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0) line.substring(0, idx) else line
        }
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
    private fun sourceOf(relativePath: String): String {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${java.io.File(".").absolutePath}")
    }
}
