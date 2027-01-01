package com.dilinkauto.vdserver

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码钉子（issue #244，评审 P2 补强）：SKIP 的「不得跳过」契约必须钉在
 * **GlPipeline 循环消费侧**，而不只是 [planPipelineTick] 的返回值。
 *
 * 背景：评审实测把 `if (plan.drainEncoderOutput)` 植回
 * `if (plan.compose != ComposeDecision.Action.SKIP)`，[PipelineTickPlanTest] 仍然全绿 ——
 * 计划层没被改坏，但循环把计划丢了。这里的断言直接读取 `GlPipeline.kt` 源码，
 * 任一消费点被改回缺陷形式都会红。
 *
 * 2026-12-22 加固（PR #292 评审残余 P2）：
 *  1. 所有匹配先剥离 `//` 行注释与 `/* … */` 块注释，注释里保留旧串不再能骗过钉子；
 *  2. 反向断言从单条精确正则扩成正则族，覆盖 `action != SKIP` 这类变量名 / import 别名 /
 *     `!=`/`!==` 空白变体。
 *
 * 与 `VirtualDisplayRefreshRateTest` / `VideoEncoderSelectorTest` 的源码钉子同法：
 * 真实循环依赖 MediaCodec/EGL，JVM 单测跑不起来，只能核调用点。
 */
class GlPipelineSkipConsumptionTest {

    private val src: String by lazy {
        RepoSourceLoader.readText("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt")
    }

    /** 去注释后的代码文本：正向 / 反向断言都只在这份文本上做，注释留旧串不算命中。 */
    private val codeOnly: String by lazy { deComment(src) }

    @Test
    fun `every maintenance step is gated by its plan flag`() {
        assertContains(
            "排空编码器输出必须由 plan.drainEncoderOutput 守卫",
            "if (plan.drainEncoderOutput)",
        )
        assertContains(
            "写线程统计采样必须由 plan.sampleSenderStats 守卫",
            "if (plan.sampleSenderStats)",
        )
        assertContains(
            "自适应码率（写耗时分支）必须由 plan.applyAdaptiveBitrate 守卫",
            "if (plan.applyAdaptiveBitrate && stats.maxWriteNanos > 0)",
        )
        assertContains(
            "自适应码率（丢帧分支）必须由 plan.applyAdaptiveBitrate 守卫",
            "if (plan.applyAdaptiveBitrate && stats.dropped > 0)",
        )
        assertContains(
            "车机 IDR 请求必须由 plan.consumeSyncRequest 守卫",
            "if (plan.consumeSyncRequest && consumeSyncRequest())",
        )
        assertContains(
            "写线程断线检查必须由 plan.checkSenderFailure 守卫",
            "if (plan.checkSenderFailure && sender.failed)",
        )
        assertContains(
            "周期日志必须由 plan.periodicLog 守卫",
            "if (plan.periodicLog)",
        )
        assertContains(
            "取新纹理必须由 plan.updateTexture 守卫",
            "if (plan.updateTexture)",
        )
    }

    @Test
    fun `loop must not gate maintenance by the compose action`() {
        // 评审复现的缺陷形式：用 compose 动作代替计划标志决定维护动作。
        // 正则族覆盖：左值 plan.compose / action / compose / plan.action；
        // 比较符 != / !==（空白可变）；右值 ComposeDecision.Action.SKIP 或 import 别名后的裸 SKIP。
        // 既有合法代码 `if (action == ComposeDecision.Action.SKIP)` 是等值判断，不被不等式族命中。
        val hits = composeNotSkipGuardRegex.findAll(codeOnly).count()
        assertEquals(
            "循环不得出现以 compose 动作不等式（!= SKIP）守卫维护动作的写法，命中 $hits 处",
            0,
            hits,
        )
    }

    private fun assertContains(message: String, needle: String) {
        assertTrue("$message（源码里找不到：$needle）", codeOnly.contains(needle))
    }

    // ── deComment 扫描器边界钉子（issue #368）：字符串 / 字符字面量 / 嵌套块注释状态机 ──

    @Test
    fun `string literal containing line-comment marker is preserved`() {
        val code = "val url = \"https://example.com/path\""
        assertEquals("字符串内的 // 不得被当成行注释剥掉", code, deComment(code))
    }

    @Test
    fun `string literal containing block markers is preserved`() {
        val code = "val s = \"a /* nested-looking */ b\""
        assertEquals("字符串内的 /* */ 不得被当成块注释吞掉", code, deComment(code))
    }

    @Test
    fun `nested block comment is fully removed`() {
        val code = "val x = 1 /* outer /* inner */ still outer */ val y = 2"
        val out = deComment(code)
        assertTrue("嵌套块注释外的代码必须保留", out.contains("val x = 1"))
        assertTrue("嵌套块注释外的代码必须保留", out.contains("val y = 2"))
        assertFalse("内层注释文本不得残留", out.contains("inner"))
        assertFalse("外层注释残留文本不得参与匹配", out.contains("still outer"))
    }

    @Test
    fun `char literal with escaped quote is preserved`() {
        val code = "val c = '\\''"
        assertEquals("字符字面量（含转义引号）必须保留", code, deComment(code))
    }

    @Test
    fun `escaped quotes inside string are preserved`() {
        val code = "val s = \"he said \\\"hi\\\"\""
        assertEquals("字符串内转义双引号必须保留", code, deComment(code))
    }

    @Test
    fun `kdoc and ordinary line block comments are stripped`() {
        val code = "/** kdoc */\ncode() // line\n/* block */ code2()"
        val out = deComment(code)
        assertTrue("普通代码必须保留", out.contains("code()"))
        assertTrue("普通代码必须保留", out.contains("code2()"))
        assertFalse("KDoc 文本不得残留", out.contains("kdoc"))
        assertFalse("行注释文本不得残留", out.contains("line"))
        assertFalse("块注释文本不得残留", out.contains("block"))
    }

    /**
     * 去注释扫描器（issue #368）：带字符串 / 字符字面量与嵌套块注释状态机。
     *
     * - 字符串 `"..."`、字符字面量 `'.'`（含转义 `\"` `\'` `\\`）原样保留，
     *   其中的 `//`、`/*`、`*/` 不当注释处理；
     * - 行注释 `//` 剥到行尾（保留换行）；块注释 `/* ... /* ... */ ... */`
     *   按嵌套深度整体剥离；
     * - 代码文本原样保留。仅用于源码钉子，不参与运行时编码。
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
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

    private companion object {
        /**
         * 「以 compose 动作不等式守卫维护动作」的缺陷写法正则族。
         * 左值：`plan.compose` / `action` / `compose` / `plan.action`（词边界避免 `decompose` 这类子串）；
         * 比较符：`!=` / `!==`；右值：`ComposeDecision.Action.SKIP` 或别名裸 `SKIP`。
         */
        val composeNotSkipGuardRegex = Regex(
            "\\b(?:plan\\.compose|action|compose|plan\\.action)\\s*!={1,2}\\s*(?:ComposeDecision\\.Action\\.)?SKIP",
        )
    }
}
