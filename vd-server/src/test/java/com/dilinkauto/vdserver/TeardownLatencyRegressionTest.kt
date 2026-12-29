package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收尾任务搬迁与共享活动快照的确定性回归测试（仿 [StartupLatencyRegressionTest]）。
 *
 * 使用假时钟与 stub `execOut`，对比基线 4 次 `dumpsys activity activities` 路径与
 * 统一后的 [CarCommandRouter.relocateVirtualDisplayTasks] + [CarCommandRouter.logTeardownDisplaySnapshot]：
 *  - 多任务收尾最多 2 次 `dumpsys activity activities`、1 次 `dumpsys window displays`、1 次沉降；
 *  - 零搬迁收尾仅 1 次 `dumpsys activity activities`、0 次沉降；
 *  - 保留顶层优先搬迁顺序、home/非 root/display 0 过滤、1200ms 预算截断与 API < 29 守卫。
 */
class TeardownLatencyRegressionTest {

    private class FakeClock {
        var nowNanos = 0L
        val sleeps = mutableListOf<Long>()

        fun nanoTime(): Long = nowNanos

        fun sleep(ms: Long) {
            sleeps += ms
            nowNanos += ms * NANOS_PER_MS
        }

        fun advanceMs(ms: Long) {
            nowNanos += ms * NANOS_PER_MS
        }

        fun totalSleepMs(): Long = sleeps.sum()
    }

    private val multiTaskBeforeDump = """
Display #0 (activities from top to bottom):
  * Task{d0 #10 type=standard A=10010:com.example.phoneonly U=0 visible=true}
    * ActivityRecord{a0 u0 com.example.phoneonly/.MainActivity t10}
  * Task{h0 #942 type=home A=10001:com.android.launcher3 U=0 visible=false}
Display #7 (activities from top to bottom):
  * Task{t1 #201 type=standard A=10201:com.autonavi.minimap U=0 visible=true}
    topResumedActivity=ActivityRecord{a1 u0 com.autonavi.minimap/.MapActivity t201}
    * ActivityRecord{foreign u0 com.example.phoneonly/.MainActivity t10}
  * Task{t2 #202 type=standard A=10202:com.tencent.mm U=0 visible=false}
    * ActivityRecord{a2 u0 com.tencent.mm/.LauncherUI t202}
  * Task{h1 #940 type=home A=10001:com.android.launcher3 U=0 visible=false}
    * Task{h2 #946 type=home rootTaskId=940 A=10001:com.android.launcher3 U=0 visible=false}
"""

    private val multiTaskAfterDump = """
Display #0 (activities from top to bottom):
  * Task{t1 #201 type=standard A=10201:com.autonavi.minimap U=0 visible=true}
    mBounds=Rect(0, 0 - 1080, 2400)
    mWindowingMode=fullscreen
    densityDpi=440
    * ActivityRecord{a1 u0 com.autonavi.minimap/.MapActivity t201 compat={440dpi}}
  * Task{t2 #202 type=standard A=10202:com.tencent.mm U=0 visible=false}
    mBounds=Rect(0, 0 - 1080, 2400)
    mWindowingMode=fullscreen
    densityDpi=440
    * ActivityRecord{a2 u0 com.tencent.mm/.LauncherUI t202 compat={440dpi}}
  * Task{d0 #10 type=standard A=10010:com.example.phoneonly U=0 visible=false}
  * Task{h0 #942 type=home A=10001:com.android.launcher3 U=0 visible=false}
Display #7 (activities from top to bottom):
  * Task{h1 #940 type=home A=10001:com.android.launcher3 U=0 visible=false}
"""

    private val homeOnlyVdDump = """
Display #0 (activities from top to bottom):
  * Task{h0 #942 type=home A=10001:com.android.launcher3 U=0 visible=true}
Display #7 (activities from top to bottom):
  * Task{h1 #940 type=home A=10001:com.android.launcher3 U=0 visible=true}
    topResumedActivity=ActivityRecord{lh u0 com.android.launcher3/.Launcher t940}
"""

    private val windowDisplaysDump = """
WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)
  Display: mDisplayId=0 (organized)
    init=1080x2400 440dpi mMinSizeOfResizeableTaskDp=220 cur=1080x2400 app=1080x2400 rng=1080x969-2400x2289
"""

    private fun newRouter(
        clock: FakeClock,
        exec: (String) -> Unit,
        execOut: (String) -> String?,
        sdkInt: Int = 34,
    ): CarCommandRouter = CarCommandRouter(
        exec = exec,
        execOut = execOut,
        displayId = { VD_DISPLAY_ID },
        onStackEmpty = {},
        setDisplayPower = {},
        requestSyncFrame = {},
        repairLayerTree = {},
        sdkInt = { sdkInt },
    ).apply {
        sleepMs = clock::sleep
        nanoTime = clock::nanoTime
    }

    private fun scriptedExecOut(
        dumps: List<String>,
        sink: MutableList<String>,
    ): (String) -> String {
        var dumpIdx = 0
        return { cmd ->
            sink += cmd
            when {
                cmd.startsWith("dumpsys activity activities") ->
                    dumps.getOrElse(dumpIdx++) { multiTaskAfterDump }
                cmd.startsWith("dumpsys window displays") -> windowDisplaysDump
                cmd.startsWith("wm size") -> "Physical size: 1080x2400"
                else -> ""
            }
        }
    }

    @Test
    fun `multi-task teardown cuts dumpsys activity activities from 4 to 2 and preserves top-first order`() {
        // 1) 基线路径（旧 moveTopApp + moveAllTasksToDisplay + 无参 logTeardownDisplaySnapshot）
        val baselineCmds = mutableListOf<String>()
        val baselineRouter = newRouter(
            clock = FakeClock(),
            exec = {},
            execOut = scriptedExecOut(
                listOf(multiTaskBeforeDump, multiTaskBeforeDump, multiTaskAfterDump, multiTaskAfterDump),
                baselineCmds,
            ),
        )
        val movedTop = baselineRouter.moveTopApp(VD_DISPLAY_ID, 0, probe = false)
        baselineRouter.moveAllTasksToDisplay(VD_DISPLAY_ID, 0, skipTasks = setOfNotNull(movedTop))
        baselineRouter.logTeardownDisplaySnapshot(VD_DISPLAY_ID)
        assertEquals(
            "基线多任务收尾应产生 4 次 dumpsys activity activities",
            4,
            baselineCmds.count { it.startsWith("dumpsys activity activities") },
        )

        // 2) 优化路径（relocateVirtualDisplayTasks + 共享快照给 logTeardownDisplaySnapshot）
        val clock = FakeClock()
        val execs = mutableListOf<String>()
        val execOuts = mutableListOf<String>()
        val router = newRouter(
            clock = clock,
            exec = { execs += it },
            execOut = scriptedExecOut(listOf(multiTaskBeforeDump, multiTaskAfterDump), execOuts),
        )

        var pendingReported: List<Int>? = null
        val result = router.relocateVirtualDisplayTasks(VD_DISPLAY_ID, 0) { pendingReported = it }
        router.logTeardownDisplaySnapshot(VD_DISPLAY_ID, result.latestActivitiesDump)

        assertTrue("多任务收尾应成功完成", result.completed)
        assertEquals(multiTaskAfterDump, result.latestActivitiesDump)
        assertEquals(emptyList<Int>(), pendingReported)
        assertEquals(
            "优化后多任务收尾最多 2 次 dumpsys activity activities: $execOuts",
            2,
            execOuts.count { it.startsWith("dumpsys activity activities") },
        )
        assertEquals(
            "应仅执行 1 次 dumpsys window displays: $execOuts",
            1,
            execOuts.count { it.startsWith("dumpsys window displays") },
        )
        assertEquals("应仅等待 1 次沉降窗口", listOf(EXPECTED_SETTLE_DELAY_MS), clock.sleeps)
        assertEquals(
            "必须按顶层优先顺序各搬一次（201 再 202），绝不搬 home(940/946) 或 display#0(10)",
            listOf("am display move-stack 201 0", "am display move-stack 202 0"),
            execs,
        )
        assertEquals(
            "所有被搬任务都必须 resize 到物理屏尺寸",
            listOf("am task resize 201 0 0 1080 2400", "am task resize 202 0 0 1080 2400"),
            execOuts.filter { it.startsWith("am task resize") },
        )
    }

    @Test
    fun `zero-move teardown runs 1 dumpsys activity activities and zero settle sleeps`() {
        val clock = FakeClock()
        val execs = mutableListOf<String>()
        val execOuts = mutableListOf<String>()
        val router = newRouter(
            clock = clock,
            exec = { execs += it },
            execOut = { cmd ->
                execOuts += cmd
                when {
                    cmd.startsWith("dumpsys activity activities") -> homeOnlyVdDump
                    cmd.startsWith("dumpsys window displays") -> windowDisplaysDump
                    else -> ""
                }
            },
        )

        val result = router.relocateVirtualDisplayTasks(VD_DISPLAY_ID, 0)
        router.logTeardownDisplaySnapshot(VD_DISPLAY_ID, result.latestActivitiesDump)

        assertTrue(result.completed)
        assertNotNull(result.latestActivitiesDump)
        assertTrue("只有 home 任务时不得发出 move-stack", execs.isEmpty())
        assertEquals("零搬迁不得产生任何沉降 sleep", 0L, clock.totalSleepMs())
        assertEquals(
            "零搬迁整个 APPS_MOVED + DISPLAY_SNAPSHOT 只执行 1 次 dumpsys activity activities",
            1,
            execOuts.count { it.startsWith("dumpsys activity activities") },
        )
    }

    @Test
    fun `logTeardownDisplaySnapshot falls back to dumpsys when activitiesDump is null`() {
        val clock = FakeClock()
        val execOuts = mutableListOf<String>()
        val router = newRouter(
            clock = clock,
            exec = {},
            execOut = { cmd ->
                execOuts += cmd
                when {
                    cmd.startsWith("dumpsys activity activities") -> homeOnlyVdDump
                    cmd.startsWith("dumpsys window displays") -> windowDisplaysDump
                    else -> ""
                }
            },
        )

        router.logTeardownDisplaySnapshot(VD_DISPLAY_ID)

        assertEquals(1, execOuts.count { it.startsWith("dumpsys window displays") })
        assertEquals(1, execOuts.count { it.startsWith("dumpsys activity activities") })
    }

    @Test
    fun `relocateVirtualDisplayTasks reports pending tasks on budget expiry and respects api 29 guard`() {
        val clock = FakeClock()
        val router = newRouter(
            clock = clock,
            exec = { clock.advanceMs(BUDGET_EXCEED_STEP_MS) },
            execOut = { cmd ->
                when {
                    cmd.startsWith("dumpsys activity activities") -> multiTaskBeforeDump
                    else -> ""
                }
            },
        )
        var pending: List<Int> = emptyList()
        val expired = router.relocateVirtualDisplayTasks(VD_DISPLAY_ID, 0, budgetMs = SHORT_BUDGET_MS) {
            pending = it
        }
        assertFalse("超预算时应返回 completed=false", expired.completed)
        assertEquals("超预算时应通过 onPending 回报剩余任务", listOf(201, 202), pending)

        val oldApiExecs = mutableListOf<String>()
        val oldApiOuts = mutableListOf<String>()
        val oldApiRouter = newRouter(
            clock = FakeClock(),
            exec = { oldApiExecs += it },
            execOut = { cmd ->
                oldApiOuts += cmd
                multiTaskBeforeDump
            },
            sdkInt = 28,
        )
        val skipped = oldApiRouter.relocateVirtualDisplayTasks(VD_DISPLAY_ID, 0)
        assertTrue(skipped.completed)
        assertTrue("API < 29 不得执行任何 move-stack", oldApiExecs.isEmpty())
        assertTrue("API < 29 不得执行任何 dumpsys", oldApiOuts.isEmpty())
    }

    companion object {
        private const val VD_DISPLAY_ID = 7
        private const val EXPECTED_SETTLE_DELAY_MS = 300L
        private const val NANOS_PER_MS = 1_000_000L
        private const val BUDGET_EXCEED_STEP_MS = 700L
        private const val SHORT_BUDGET_MS = 1_200L
    }
}
