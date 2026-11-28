package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码钉子（issue #244，评审 P1 补强）：SKIP 的「不得跳过」契约必须钉在
 * **GlPipeline 循环消费侧**，而不只是 [planPipelineTick] 的返回值。
 *
 * 背景：评审实测把 `if (plan.drainEncoderOutput)` 植回
 * `if (plan.compose != ComposeDecision.Action.SKIP)`，[PipelineTickPlanTest] 仍然全绿 ——
 * 计划层没被改坏，但循环把计划丢了。这里的断言直接读取 `GlPipeline.kt` 源码，
 * 任一消费点被改回缺陷形式都会红。
 *
 * 与 `VirtualDisplayRefreshRateTest` / `VideoEncoderSelectorTest` 的源码钉子同法：
 * 真实循环依赖 MediaCodec/EGL，JVM 单测跑不起来，只能核调用点。
 */
class GlPipelineSkipConsumptionTest {

    private val src: String by lazy {
        sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt")
    }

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
        // 这条同时覆盖「把守卫改回 compose != SKIP」这类回退。
        assertEquals(
            "循环不得出现 `plan.compose != ComposeDecision.Action.SKIP` 的守卫",
            0,
            Regex("plan\\.compose\\s*!=\\s*ComposeDecision\\.Action\\.SKIP").findAll(src).count(),
        )
    }

    private fun assertContains(message: String, needle: String) {
        assertTrue("$message（源码里找不到：$needle）", src.contains(needle))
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
