package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * issue #370 follow-up：诊断采样开关解析纯函数契约。
 *
 * 载体优先级：进程环境变量 `DILINK_DIAG_PTS` 优先；未设（null）时回退到标记文件
 * `/sdcard/DiLinkAuto/diag_pts`。未设 / `=0` / 空白 / 文件不存在 / 文件内容为 `0` 均为关闭；
 * 空文件视为开启。开关读取不碰 EGL/Android，文件存在性与内容由引擎侧注入。
 */
class PtsDiagFlagTest {

    @Test
    fun `env unset and marker absent is off`() {
        assertFalse(PtsDiagFlag.enabled(env = null, markerExists = false, markerContent = null))
    }

    @Test
    fun `env zero wins over an on marker file`() {
        assertFalse(PtsDiagFlag.enabled(env = "0", markerExists = true, markerContent = "1"))
    }

    @Test
    fun `env one enables even without marker`() {
        assertTrue(PtsDiagFlag.enabled(env = "1", markerExists = false, markerContent = null))
    }

    @Test
    fun `empty marker file is on`() {
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = null))
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = ""))
    }

    @Test
    fun `marker file with zero content is off`() {
        assertFalse(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = "0"))
    }

    @Test
    fun `marker file with one content is on`() {
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = "1"))
    }

    @Test
    fun `blank-wrapped zero is off`() {
        assertFalse(PtsDiagFlag.enabled(env = " 0 ", markerExists = true, markerContent = "1"))
    }

    @Test
    fun `non-blank env short-circuits before reading marker file`() {
        var markerReads = 0
        assertTrue(
            evaluateDiagFlag(env = "1") {
                markerReads++
                false to null
            },
        )
        assertFalse(
            evaluateDiagFlag(env = "0") {
                markerReads++
                true to "1"
            },
        )
        assertFalse(
            evaluateDiagFlag(env = " 0 ") {
                markerReads++
                true to "1"
            },
        )
        assertEquals("非空白环境变量必须短路，不得触碰标记文件", 0, markerReads)
    }

    @Test
    fun `null or blank env falls back to marker file and catches IO failures`() {
        var markerReads = 0
        assertTrue(
            evaluateDiagFlag(env = null) {
                markerReads++
                true to "1"
            },
        )
        assertTrue(
            evaluateDiagFlag(env = "   ") {
                markerReads++
                true to ""
            },
        )
        assertFalse(
            evaluateDiagFlag(env = "") {
                markerReads++
                false to null
            },
        )
        assertEquals("未设或空白环境变量应回退读取标记文件", 3, markerReads)

        assertFalse(
            evaluateDiagFlag(env = null) {
                throw IOException("simulated /sdcard read failure")
            },
        )
    }

    @Test
    fun `cadence benchmark over 1200 ticks reduces flagCheck calls and file IO runtime`() {
        val totalTicks = 1200
        val frameIntervalNanos = 16_666_667L
        val keepAliveIntervalNanos = 500_000_000L
        val marker = File.createTempFile("diag_pts_bench_", ".flag")
        try {
            marker.writeText("1")

            fun fileFlagCheck(): Boolean = evaluateDiagFlag(env = null) {
                val exists = marker.exists()
                val content = if (exists) marker.readText().trim() else null
                exists to content
            }

            // 预热，避免首次 JIT 编译影响计时对比。
            repeat(20) { fileFlagCheck() }

            // 改动前：每帧合成 + 每帧编码输出排空 + 周期节拍各调用一次 flagCheck()。
            var beforeCalls = 0
            var beforeLastLogTick = 0L
            var beforeLastComposeNanos = 0L
            val beforeStartNs = System.nanoTime()
            for (tick in 1..totalTicks) {
                val nowNanos = tick * frameIntervalNanos
                val plan = planPipelineTick(
                    hasNewFrame = true,
                    nowNanos = nowNanos,
                    lastComposeNanos = beforeLastComposeNanos,
                    keepAliveIntervalNanos = keepAliveIntervalNanos,
                    tickCount = tick.toLong(),
                    lastLogTick = beforeLastLogTick,
                )
                beforeCalls++
                fileFlagCheck() // recordPresentation
                beforeLastComposeNanos = nowNanos
                if (plan.drainEncoderOutput) {
                    beforeCalls++
                    fileFlagCheck() // recordEncoderBuffer
                }
                if (plan.periodicLog) {
                    beforeLastLogTick = tick.toLong()
                    beforeCalls++
                    fileFlagCheck() // [PtsDiag] summary
                }
            }
            val beforeElapsedNs = System.nanoTime() - beforeStartNs

            // 改动后：仅循环入口初始化一次 + 每个 plan.periodicLog 节拍刷新一次。
            var afterCalls = 0
            var afterLastLogTick = 0L
            var afterLastComposeNanos = 0L
            val afterStartNs = System.nanoTime()
            var diagEnabled = run {
                afterCalls++
                fileFlagCheck()
            }
            for (tick in 1..totalTicks) {
                val nowNanos = tick * frameIntervalNanos
                val plan = planPipelineTick(
                    hasNewFrame = true,
                    nowNanos = nowNanos,
                    lastComposeNanos = afterLastComposeNanos,
                    keepAliveIntervalNanos = keepAliveIntervalNanos,
                    tickCount = tick.toLong(),
                    lastLogTick = afterLastLogTick,
                )
                if (diagEnabled) { /* recordPresentation */ }
                afterLastComposeNanos = nowNanos
                if (plan.drainEncoderOutput && diagEnabled) { /* recordEncoderBuffer */ }
                if (plan.periodicLog) {
                    afterLastLogTick = tick.toLong()
                    afterCalls++
                    diagEnabled = fileFlagCheck()
                }
            }
            val afterElapsedNs = System.nanoTime() - afterStartNs

            val expectedPeriodicTicks = totalTicks / PIPELINE_LOG_TICK_INTERVAL.toInt()
            assertEquals(totalTicks * 2 + expectedPeriodicTicks, beforeCalls)
            assertEquals(1 + expectedPeriodicTicks, afterCalls)
            assertTrue(
                "缓存后调用次数应大幅低于每帧调用（before=$beforeCalls, after=$afterCalls）",
                afterCalls * 100 < beforeCalls,
            )
            assertTrue(
                "缓存后 1200 拍耗时应低于每帧读盘（before=${beforeElapsedNs / 1000}us, after=${afterElapsedNs / 1000}us）",
                afterElapsedNs < beforeElapsedNs,
            )
        } finally {
            marker.delete()
        }
    }
}
