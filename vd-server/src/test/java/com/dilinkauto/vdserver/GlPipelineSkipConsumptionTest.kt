package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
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
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt")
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

    private companion object {
        /**
         * 「以 compose 动作不等式守卫维护动作」的缺陷写法正则族。
         * 左值：`plan.compose` / `action` / `compose` / `plan.action`（词边界避免 `decompose` 这类子串）；
         * 比较符：`!=` / `!==`；右值：`ComposeDecision.Action.SKIP` 或别名裸 `SKIP`。
         */
        val composeNotSkipGuardRegex = Regex(
            "\\b(?:plan\\.compose|action|compose|plan\\.action)\\s*!={1,2}\\s*(?:ComposeDecision\\.Action\\.)?SKIP"
        )
    }
}
