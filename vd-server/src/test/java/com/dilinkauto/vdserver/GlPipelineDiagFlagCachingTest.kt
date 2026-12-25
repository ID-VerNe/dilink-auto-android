package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码钉子：确保 [GlPipeline.pipelineLoop] 只在循环入口与周期节拍（`if (plan.periodicLog)`）
 * 调用 `flagCheck()`，绝不在每帧合成或每帧编码器输出排空热路径里同步触发文件系统 I/O；
 * 同时确保 [PipelineServer.diagFlagEnabled] 在读取标记文件前先检查环境变量 `DILINK_DIAG_PTS`。
 *
 * 复用与 [GlPipelineSkipConsumptionTest] 一致的去注释扫描器，注释里的旧写法不参与匹配。
 */
class GlPipelineDiagFlagCachingTest {

    private val glPipelineCode: String by lazy {
        deComment(sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt"))
    }

    private val pipelineServerCode: String by lazy {
        deComment(sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt"))
    }

    @Test
    fun `GlPipeline calls flagCheck only at loop entry and inside periodicLog`() {
        val loopStart = glPipelineCode.indexOf("fun pipelineLoop(")
        assertTrue("找不到 pipelineLoop 定义", loopStart >= 0)
        val whileStart = glPipelineCode.indexOf("while (running())", loopStart)
        assertTrue("找不到 while (running()) 循环头", whileStart > loopStart)
        val periodicStart = glPipelineCode.indexOf("if (plan.periodicLog)", whileStart)
        assertTrue("找不到 if (plan.periodicLog) 周期节拍块", periodicStart > whileStart)
        val finallyStart = glPipelineCode.indexOf("} finally {", periodicStart)
        assertTrue("找不到 pipelineLoop 的 finally 块", finallyStart > periodicStart)

        val beforeWhile = glPipelineCode.substring(loopStart, whileStart)
        val hotPathBeforePeriodic = glPipelineCode.substring(whileStart, periodicStart)
        val periodicBlock = glPipelineCode.substring(periodicStart, finallyStart)

        val entryCalls = flagCheckCallRegex.findAll(beforeWhile).count()
        val hotPathCalls = flagCheckCallRegex.findAll(hotPathBeforePeriodic).count()
        val periodicCalls = flagCheckCallRegex.findAll(periodicBlock).count()

        assertEquals(
            "循环入口应调用且仅调用一次 flagCheck() 初始化 diagEnabled",
            1,
            entryCalls,
        )
        assertEquals(
            "while(running()) 到 if(plan.periodicLog) 之间的每帧热路径不得调用 flagCheck()",
            0,
            hotPathCalls,
        )
        assertEquals(
            "if (plan.periodicLog) 周期节拍块内应调用且仅调用一次 flagCheck() 刷新 diagEnabled",
            1,
            periodicCalls,
        )
    }

    @Test
    fun `GlPipeline gates per-frame diagnostic recording with cached diagEnabled`() {
        assertTrue(
            "合成帧记录应由缓存变量 diagEnabled 守卫",
            glPipelineCode.contains("if (diagEnabled) diagSampler?.recordPresentation(ptsNanos)"),
        )
        assertTrue(
            "编码器输出记录应由缓存变量 diagEnabled 守卫",
            glPipelineCode.contains("if (!isConfig && diagEnabled) diagSampler?.recordEncoderBuffer(bufInfo.presentationTimeUs)"),
        )
        assertTrue(
            "循环入口初始化 diagEnabled 需先判定 diagSampler != null",
            glPipelineCode.contains("var diagEnabled = if (diagSampler != null) flagCheck() else false"),
        )
        assertFalse(
            "不得直接以 flagCheck() 守卫 recordPresentation",
            glPipelineCode.contains("flagCheck()) diagSampler?.recordPresentation"),
        )
        assertFalse(
            "不得直接以 flagCheck() 守卫 recordEncoderBuffer",
            glPipelineCode.contains("flagCheck()) diagSampler?.recordEncoderBuffer"),
        )
    }

    @Test
    fun `PipelineServer reads DILINK_DIAG_PTS env before touching DIAG_MARKER_PATH`() {
        val fnStart = pipelineServerCode.indexOf("private fun diagFlagEnabled(): Boolean")
        assertTrue("找不到 PipelineServer.diagFlagEnabled()", fnStart >= 0)
        val fnSlice = pipelineServerCode.substring(fnStart, minOf(fnStart + 600, pipelineServerCode.length))
        val envIdx = fnSlice.indexOf("System.getenv(\"DILINK_DIAG_PTS\")")
        val markerIdx = fnSlice.indexOf("DIAG_MARKER_PATH")
        assertTrue("diagFlagEnabled() 必须读取环境变量 DILINK_DIAG_PTS", envIdx >= 0)
        assertTrue("diagFlagEnabled() 必须保留 DIAG_MARKER_PATH 回退路径", markerIdx >= 0)
        assertTrue(
            "diagFlagEnabled() 必须先读取环境变量再触碰标记文件",
            envIdx < markerIdx,
        )
    }

    private fun deComment(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        val n = text.length
        var state = State.Code
        var blockDepth = 0
        while (i < n) {
            val c = text[i]
            when (state) {
                State.Code -> when {
                    c == '"' -> {
                        state = State.Str
                        out.append(c)
                        i++
                    }
                    c == '\'' -> {
                        state = State.Char
                        out.append(c)
                        i++
                    }
                    c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                        state = State.Line
                        i += 2
                    }
                    c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                        state = State.Block
                        blockDepth = 1
                        out.append(' ')
                        i += 2
                    }
                    else -> {
                        out.append(c)
                        i++
                    }
                }
                State.Str -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < n) {
                        out.append(text[i + 1])
                        i += 2
                    } else {
                        if (c == '"') state = State.Code
                        i++
                    }
                }
                State.Char -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < n) {
                        out.append(text[i + 1])
                        i += 2
                    } else {
                        if (c == '\'') state = State.Code
                        i++
                    }
                }
                State.Line -> {
                    if (c == '\n') {
                        state = State.Code
                        out.append(c)
                    }
                    i++
                }
                State.Block -> when {
                    c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                        blockDepth++
                        i += 2
                    }
                    c == '*' && i + 1 < n && text[i + 1] == '/' -> {
                        blockDepth--
                        i += 2
                        if (blockDepth == 0) state = State.Code
                    }
                    else -> i++
                }
            }
        }
        return out.toString()
    }

    private enum class State { Code, Line, Block, Str, Char }

    private fun sourceOf(relativePath: String): String {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${java.io.File(".").absolutePath}")
    }

    private companion object {
        val flagCheckCallRegex = Regex("\\bflagCheck\\s*\\(")
    }
}
