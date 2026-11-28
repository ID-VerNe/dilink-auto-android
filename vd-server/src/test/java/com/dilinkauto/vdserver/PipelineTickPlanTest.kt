package com.dilinkauto.vdserver

import com.dilinkauto.protocol.ComposeDecision
import com.dilinkauto.protocol.VideoConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #244 的墓碑：issue #153-PA 的静止短路只允许跳过 GL 合成，
 * **不得**跳过编码器输出排空、写线程采样/自适应码率、车机 IDR 请求、写线程断线检查
 * 与周期日志。这条契约以前只写在 `GlPipeline.pipelineLoop` 的注释里，现在由
 * [planPipelineTick] 的可测结构承载。
 *
 * 缺陷注入基线见 PR 的「基线验证」：把 `drainEncoderOutput` 改成
 * `compose != SKIP`，本文件的 SKIP 用例必须转红。
 */
class PipelineTickPlanTest {

    private val intervalNs = VideoConfig.KEEP_ALIVE_COMPOSE_INTERVAL_MS * 1_000_000L
    private val t0 = 1_000_000_000_000L

    /** 断言除 [PipelineTickPlan.compose] / [PipelineTickPlan.updateTexture] 外的六项维护动作全部为 true。 */
    private fun assertMaintenanceAlwaysOn(plan: PipelineTickPlan) {
        assertTrue("SKIP 不得跳过编码器输出排空", plan.drainEncoderOutput)
        assertTrue("SKIP 不得跳过 sampleStats/自适应码率的采样", plan.sampleSenderStats)
        assertTrue("SKIP 不得跳过自适应码率响应", plan.applyAdaptiveBitrate)
        assertTrue("SKIP 不得跳过车机 IDR 请求", plan.consumeSyncRequest)
        assertTrue("SKIP 不得跳过写线程断线检查", plan.checkSenderFailure)
    }

    @Test
    fun `skip tick still runs every per tick maintenance step`() {
        // 无新帧 + 距上次合成为 0ms（未到 500ms 保活）→ 必然 SKIP。
        // tickCount 取 120 是为了同时证明：周期日志也不会因为 SKIP 而缺席。
        val plan = planPipelineTick(
            hasNewFrame = false,
            nowNanos = t0,
            lastComposeNanos = t0,
            keepAliveIntervalNanos = intervalNs,
            tickCount = 120,
            lastLogTick = 0,
        )
        assertEquals(ComposeDecision.Action.SKIP, plan.compose)
        assertFalse("SKIP 不应取新纹理", plan.updateTexture)
        assertMaintenanceAlwaysOn(plan)
        assertTrue("SKIP 拍到达 120 拍门槛时仍必须打周期日志", plan.periodicLog)
    }

    @Test
    fun `maintenance flags never depend on the compose action`() {
        // 三种 compose 各取一例：DRAW / KEEP_ALIVE / SKIP。
        val cases = listOf(
            "DRAW" to planPipelineTick(true, t0, 0L, intervalNs, tickCount = 1, lastLogTick = 0),
            "KEEP_ALIVE" to planPipelineTick(false, t0 + intervalNs, t0, intervalNs, tickCount = 1, lastLogTick = 0),
            "SKIP" to planPipelineTick(false, t0 + 1L, t0, intervalNs, tickCount = 1, lastLogTick = 0),
        )
        assertEquals(
            "三个用例必须覆盖三种动作，否则这条断言覆盖不到短路分支",
            setOf(ComposeDecision.Action.DRAW, ComposeDecision.Action.KEEP_ALIVE, ComposeDecision.Action.SKIP),
            cases.map { it.second.compose }.toSet(),
        )
        for ((name, plan) in cases) {
            assertMaintenanceAlwaysOn(plan)
            assertEquals("只有 DRAW 取新纹理", name == "DRAW", plan.updateTexture)
        }
    }

    @Test
    fun `periodic log fires every 120 ticks regardless of compose`() {
        // 周期日志按拍数触发（issue #153-PA / #206），与画面是否静止无关。
        assertEquals(120L, PIPELINE_LOG_TICK_INTERVAL)
        for (hasNewFrame in listOf(true, false)) {
            assertFalse(planPipelineTick(hasNewFrame, t0, 0L, intervalNs, 119, 0).periodicLog)
            assertTrue(planPipelineTick(hasNewFrame, t0, 0L, intervalNs, 120, 0).periodicLog)
            assertFalse(planPipelineTick(hasNewFrame, t0, 0L, intervalNs, 239, 120).periodicLog)
            assertTrue(planPipelineTick(hasNewFrame, t0, 0L, intervalNs, 240, 120).periodicLog)
        }
    }

    @Test
    fun `compose action delegates to ComposeDecision without drift`() {
        // 抽取计划结构不能顺手复制一份决策逻辑：异常输入（间隔为 0、时钟回退）逐例对照。
        data class Case(val hasNewFrame: Boolean, val nowNanos: Long, val lastComposeNanos: Long, val interval: Long)

        val cases = listOf(
            Case(true, t0, 0L, intervalNs),
            Case(false, t0 + intervalNs, t0, intervalNs),
            Case(false, t0 + 1L, t0, intervalNs),
            Case(false, t0, 0L, intervalNs),
            Case(false, t0 + 10 * intervalNs, t0, 0L),
            Case(false, t0 - 1L, t0, intervalNs),
        )
        for (c in cases) {
            assertEquals(
                "compose 必须与 ComposeDecision.decide 逐例一致",
                ComposeDecision.decide(c.hasNewFrame, c.nowNanos, c.lastComposeNanos, c.interval),
                planPipelineTick(c.hasNewFrame, c.nowNanos, c.lastComposeNanos, c.interval, 1, 0).compose,
            )
        }
    }
}
