package com.dilinkauto.vdserver

import com.dilinkauto.protocol.ImeRestore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 启动期子进程批处理、dumpsys 去重与诊断 sleep 消除的确定性基准与回归测试。
 *
 * 全程使用假时钟与 stub `execShellOutput`，不真睡、不依赖设备，分别对比基线路径与优化后路径的
 * 子进程次数及模拟 sleep 总时长。
 */
class StartupLatencyRegressionTest {

    private class FakeClock {
        var nowNanos = 0L
        val sleeps = mutableListOf<Long>()

        fun nanoTime(): Long = nowNanos
        fun sleep(ms: Long) {
            sleeps += ms
            nowNanos += ms * 1_000_000L
        }

        fun totalSleepMs(): Long = sleeps.sum()
    }

    private class CapturingShell : OutputStream() {
        val sb = StringBuilder()
        override fun write(b: ByteArray, off: Int, len: Int) {
            sb.append(String(b, off, len))
        }

        override fun write(b: Int) {
            sb.append(b.toChar())
        }

        fun lines(): List<String> = sb.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun batchedSettingsOutput(
        ime: String = "com.baidu.input/.ImeService",
        timeout: String = "300000",
        lift: String = "1",
        proximity: String = "1",
    ): String = buildString {
        appendLine("${DisplayPowerController.MARKER_IME}$ime")
        appendLine("${DisplayPowerController.MARKER_TIMEOUT}$timeout")
        appendLine("${DisplayPowerController.MARKER_LIFT}$lift")
        append("${DisplayPowerController.MARKER_PROXIMITY}$proximity")
    }

    private fun tempTimeoutSnapshot(): TimeoutSnapshotFile {
        val dir = Files.createTempDirectory("startup-timeout-snap").toFile()
        return TimeoutSnapshotFile(File(dir, "screen-timeout.snapshot").absolutePath)
    }

    private fun tempImeSnapshot(): ImeSnapshotFile {
        val dir = Files.createTempDirectory("startup-ime-snap").toFile()
        return ImeSnapshotFile(File(dir, "vd-server.ime").absolutePath)
    }

    private val initialWarmActivitiesDump = """
Display #0 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.autonavi.minimap U=0 visible=true visibleRequested=true mode=fullscreen}
    * ActivityRecord{751a1f5 u0 com.autonavi.minimap/com.autonavi.map.activity.SplashActivity t2048}
  * Task{h01 #1 type=home A=10001:com.android.launcher3 U=0 visible=false}
Display #7 (activities from top to bottom):
"""

    private val afterMoveWarmActivitiesDump = """
Display #0 (activities from top to bottom):
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.autonavi.minimap U=0 visible=true visibleRequested=true mode=fullscreen}
    topResumedActivity=ActivityRecord{751a1f5 u0 com.autonavi.minimap/com.autonavi.map.activity.SplashActivity t2048}
  * Task{h01 #1 type=home A=10001:com.android.launcher3 U=0 visible=false}
"""

    private val emptyVdActivitiesDump = """
Display #0 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.autonavi.minimap U=0 visible=true visibleRequested=true mode=fullscreen}
    * ActivityRecord{751a1f5 u0 com.autonavi.minimap/com.autonavi.map.activity.SplashActivity t2048}
  * Task{h01 #1 type=home A=10001:com.android.launcher3 U=0 visible=false}
Display #7 (activities from top to bottom):
"""

    private val recentsSample = """
  * RecentTaskInfo #0:
    id=2039 userId=0 hasTask=true lastActiveTime=849748141
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.autonavi.minimap/com.autonavi.map.activity.SplashActivity }
"""

    private val healthyFilteredSfDump = """
Display 0 name="Built-in Screen"
  DefaultTaskDisplayArea#45
Display 7 name="DiLinkAutoVD"
  DefaultTaskDisplayArea#128
Offscreen Hierarchy
"""

    private fun newRouter(
        clock: FakeClock,
        exec: (String) -> Unit,
        execOut: (String) -> String?,
    ): CarCommandRouter = CarCommandRouter(
        exec = exec,
        execOut = execOut,
        displayId = { 7 },
        onStackEmpty = {},
        setDisplayPower = {},
        requestSyncFrame = {},
        repairLayerTree = {},
        sdkInt = { 34 },
        settleWindow = ContentSettleWindow(500, 100, clock::nanoTime, clock::sleep),
    ).apply {
        sleepMs = clock::sleep
    }

    private fun newCreator(
        clock: FakeClock,
        execShell: (String) -> Unit,
        execOut: (String) -> String?,
    ): VirtualDisplayCreator = VirtualDisplayCreator(
        displayWidth = 2340,
        displayHeight = 1316,
        dpi = 160,
        execShell = execShell,
        execShellOutput = execOut,
        log = {},
        err = {},
        sleepMs = clock::sleep,
    )

    private fun runWarmBaseline(): Pair<Int, Long> {
        val clock = FakeClock()
        val forks = mutableListOf<String>()
        var dumpsysIdx = 0
        val dumps = listOf(
            initialWarmActivitiesDump,
            afterMoveWarmActivitiesDump,
            initialWarmActivitiesDump,
            afterMoveWarmActivitiesDump,
            afterMoveWarmActivitiesDump,
        )
        val execOut: (String) -> String? = { cmd ->
            forks += cmd
            when {
                cmd.contains("default_input_method") -> "com.baidu.input/.ImeService"
                cmd.contains("screen_off_timeout") -> "300000"
                cmd.contains("lift_wakeup_enabled") -> "1"
                cmd.contains("proximity_wakeup_enabled") -> "1"
                cmd.startsWith("dumpsys activity activities") ->
                    dumps.getOrElse(dumpsysIdx++) { afterMoveWarmActivitiesDump }
                cmd.startsWith("dumpsys SurfaceFlinger") -> healthyFilteredSfDump
                else -> null
            }
        }
        val router = newRouter(clock, exec = {}, execOut = execOut)
        val creator = newCreator(clock, execShell = {}, execOut = execOut)
        execOut("settings get secure default_input_method")
        execOut("settings get system screen_off_timeout")
        execOut("settings get system lift_wakeup_enabled")
        execOut("settings get system proximity_wakeup_enabled")
        router.ensureHomeTaskInDisplay(7)
        router.moveTopApp(0, 7, probe = true)
        router.ensureDisplayHasContent(7)
        creator.ensureDtaAttached(targetDisplayId = 7)
        return forks.size to clock.totalSleepMs()
    }

    @Test
    fun `warm startup runs at most four shell subprocesses and zero diagnostic sleep`() {
        val (baselineForks, baselineSleepMs) = runWarmBaseline()
        assertEquals("基线热启动应有 10 次子进程 fork", 10, baselineForks)
        assertEquals("基线热启动应有 700ms 固定诊断 sleep（400+300）", 700L, baselineSleepMs)

        val patchedClock = FakeClock()
        val patchedForks = mutableListOf<String>()
        val patchedExecs = mutableListOf<String>()
        var patchedDumpsysIdx = 0
        val patchedDumps = listOf(initialWarmActivitiesDump, afterMoveWarmActivitiesDump)
        val patchedExecOut: (String) -> String? = { cmd ->
            patchedForks += cmd
            when {
                cmd == DisplayPowerController.SNAPSHOT_SETTINGS_COMMAND -> batchedSettingsOutput()
                cmd.startsWith("dumpsys activity activities") ->
                    patchedDumps.getOrElse(patchedDumpsysIdx++) { afterMoveWarmActivitiesDump }
                cmd == DTA_SURFACE_FLINGER_COMMAND -> healthyFilteredSfDump
                else -> null
            }
        }
        val dpc = DisplayPowerController(
            shellProvider = { CapturingShell() },
            execShellOutput = patchedExecOut,
            logErr = {},
            snapshotFile = tempTimeoutSnapshot(),
            imeSnapshotFile = tempImeSnapshot(),
        )
        val router = newRouter(patchedClock, exec = { patchedExecs += it }, execOut = patchedExecOut)
        val creator = newCreator(patchedClock, execShell = {}, execOut = patchedExecOut)

        dpc.saveCurrentIme()
        val movedTask = router.prepareStartupDisplay(7)
        router.ensureDisplayHasContent(7)
        creator.ensureDtaAttached(targetDisplayId = 7)

        assertEquals("优化后热启动最多 4 次子进程 fork: $patchedForks", 4, patchedForks.size)
        assertEquals("优化后热启动不得有任何诊断 sleep", 0L, patchedClock.totalSleepMs())
        assertEquals("moveTopApp 仍应正常搬运顶层应用", 2048, movedTask)
        assertEquals(
            "home 迁入与顶层应用搬运顺序保持同步一致",
            listOf("am display move-stack 1 7", "am display move-stack 2048 7"),
            patchedExecs,
        )
    }

    @Test
    fun `cold startup eliminates duplicate zero-delay settle probe and saves fixed diagnostic sleep`() {
        val clock = FakeClock()
        val probeTimestampsMs = mutableListOf<Long>()
        val forks = mutableListOf<String>()
        val dumps = ConcurrentLinkedQueue(
            listOf(
                emptyVdActivitiesDump, // prepareStartupDisplay 共享 dump
                emptyVdActivitiesDump, // ensureDisplayHasContent 初始检查
                emptyVdActivitiesDump, // settleWindow 100ms
                emptyVdActivitiesDump, // settleWindow 200ms
                emptyVdActivitiesDump, // settleWindow 300ms
                emptyVdActivitiesDump, // settleWindow 400ms
                emptyVdActivitiesDump, // settleWindow 500ms
                afterMoveWarmActivitiesDump, // 恢复后的复查 dump
            ),
        )
        val execOut: (String) -> String? = { cmd ->
            forks += cmd
            when {
                cmd == DisplayPowerController.SNAPSHOT_SETTINGS_COMMAND -> batchedSettingsOutput()
                cmd.startsWith("dumpsys activity activities") -> {
                    probeTimestampsMs += clock.nowNanos / 1_000_000L
                    dumps.poll() ?: afterMoveWarmActivitiesDump
                }
                cmd.startsWith("dumpsys activity recents") -> recentsSample
                cmd.startsWith("am start") -> "Starting: Intent"
                cmd.startsWith("wm size") -> "Physical size: 2340x1316"
                cmd.startsWith("am task resize") -> ""
                cmd == DTA_SURFACE_FLINGER_COMMAND -> healthyFilteredSfDump
                else -> null
            }
        }
        val dpc = DisplayPowerController(
            shellProvider = { CapturingShell() },
            execShellOutput = execOut,
            logErr = {},
            snapshotFile = tempTimeoutSnapshot(),
            imeSnapshotFile = tempImeSnapshot(),
        )
        val router = newRouter(clock, exec = {}, execOut = execOut)
        val creator = newCreator(clock, execShell = {}, execOut = execOut)

        dpc.saveCurrentIme()
        router.prepareStartupDisplay(7)
        val probesBeforeEnsureContent = probeTimestampsMs.size
        router.ensureDisplayHasContent(7)
        creator.ensureDtaAttached(targetDisplayId = 7)

        val ensureContentProbeTimes = probeTimestampsMs.drop(probesBeforeEnsureContent)
        assertTrue("至少应有初始检查与首次轮询: $ensureContentProbeTimes", ensureContentProbeTimes.size >= 2)
        assertEquals("初始检查应在 0ms", 0L, ensureContentProbeTimes[0])
        assertEquals("首次沉降轮询必须在 100ms sleep 之后，不得零延迟重复 dumpsys", 100L, ensureContentProbeTimes[1])
        assertEquals("冷启动应只剩 500ms 沉降 + 400ms 恢复校验 = 900ms", 900L, clock.totalSleepMs())
        // 1 settings + 1 prepare + 1 init + 5 settle + 1 recents + 1 am start + 1 verify + 2 fill + 1 SF = 14
        assertEquals("冷启动子进程数应精确降至 14 次（较基线少 7 次）: $forks", 14, forks.size)
    }

    @Test
    fun `saveCurrentIme executes one batched shell call and preserves sentinel ime and injection semantics`() {
        // 1) 哨兵超时 + 已切换 Headless IME 时，单次批读仍正确从文件存档恢复原值
        val timeoutSnap = tempTimeoutSnapshot().apply { write("180000") }
        val imeSnap = tempImeSnapshot().apply { write("com.baidu.input/.ImeService") }
        val shell = CapturingShell()
        val calls = mutableListOf<String>()
        val dpc = DisplayPowerController(
            shellProvider = { shell },
            execShellOutput = { cmd ->
                calls += cmd
                batchedSettingsOutput(
                    ime = ImeRestore.HEADLESS_IME_COMPONENT,
                    timeout = SessionScreenTimeout.SESSION_TIMEOUT_SENTINEL.toString(),
                    lift = "0",
                    proximity = "0",
                )
            },
            logErr = {},
            snapshotFile = timeoutSnap,
            imeSnapshotFile = imeSnap,
        )
        dpc.saveCurrentIme()
        assertEquals("saveCurrentIme 必须仅执行 1 次 execShellOutput", 1, calls.size)
        assertEquals(DisplayPowerController.SNAPSHOT_SETTINGS_COMMAND, calls.single())

        dpc.restoreIme()
        val lines = shell.lines()
        assertTrue("应从存档恢复原 IME", lines.contains("ime set 'com.baidu.input/.ImeService'"))
        assertTrue("应从存档恢复真实超时 180000", lines.contains("settings put system screen_off_timeout 180000"))
        assertTrue("合法 0 必须原样写回", lines.contains("settings put system lift_wakeup_enabled 0"))
        assertTrue("合法 0 必须原样写回", lines.contains("settings put system proximity_wakeup_enabled 0"))

        // 2) 批量输出里混入跨行/shell 注入值时，仍被 restoreSetting 严格拒绝
        val injectShell = CapturingShell()
        val injectCalls = mutableListOf<String>()
        val injectDpc = DisplayPowerController(
            shellProvider = { injectShell },
            execShellOutput = { cmd ->
                injectCalls += cmd
                batchedSettingsOutput(
                    ime = "com.baidu.input/.ImeService",
                    timeout = "300000; id",
                    lift = "1 && touch /tmp/pwn",
                    proximity = "1\nid",
                )
            },
            logErr = {},
            snapshotFile = tempTimeoutSnapshot(),
            imeSnapshotFile = tempImeSnapshot(),
        )
        injectDpc.saveCurrentIme()
        assertEquals(1, injectCalls.size)
        injectDpc.restoreIme()
        assertFalse(
            "注入值不得发出任何 settings put system 命令: ${injectShell.lines()}",
            injectShell.lines().any { it.contains("settings put system") },
        )
    }

    @Test
    fun `prepareStartupDisplay preserves moveTopApp skip rules for launcher systemui and self`() {
        val cases = listOf(
            "com.android.launcher3/.Launcher" to 10,
            "com.android.systemui/.recents.RecentsActivity" to 11,
            "com.dilinkauto.client/.MainActivity" to 12,
        )
        for ((component, taskId) in cases) {
            val execs = mutableListOf<String>()
            val dump = """
Display #0 (activities from top to bottom):
  * Task{t1 #$taskId type=standard U=0 visible=true}
    * ActivityRecord{a1 u0 $component t$taskId}
Display #7 (activities from top to bottom):
  * Task{h1 #1 type=home U=0 visible=false}
"""
            val router = CarCommandRouter(
                exec = { execs += it },
                execOut = { dump },
                displayId = { 7 },
                onStackEmpty = {},
                setDisplayPower = {},
                requestSyncFrame = {},
                repairLayerTree = {},
                sdkInt = { 34 },
            )
            val moved = router.prepareStartupDisplay(7)
            assertNull("应跳过 $component", moved)
            assertTrue("不应移动 $component: $execs", execs.isEmpty())
        }
    }

    @Test
    fun `ensureDtaAttached uses scoped SurfaceFlinger filter and preserves true false null semantics`() {
        // 1) 健康：仅命中目标 display 段内 DTA → 不旋转
        val cmdsHealthy = mutableListOf<String>()
        val shellsHealthy = mutableListOf<String>()
        val healthyCreator = VirtualDisplayCreator(
            displayWidth = 2340,
            displayHeight = 1316,
            dpi = 160,
            execShell = { shellsHealthy += it },
            execShellOutput = { cmd ->
                cmdsHealthy += cmd
                healthyFilteredSfDump
            },
            log = {},
            err = {},
            sleepMs = {},
        )
        healthyCreator.ensureDtaAttached(targetDisplayId = 7)
        assertEquals(listOf(DTA_SURFACE_FLINGER_COMMAND), cmdsHealthy)
        assertTrue(shellsHealthy.isEmpty())

        // 2) 孤立：DTA 落在 Offscreen Hierarchy（或下一个 Display 段）→ 触发旋转往返修复
        val orphanedDump = """
Display 0 name="Built-in Screen"
  DefaultTaskDisplayArea#45
Display 7 name="DiLinkAutoVD"
Display 8 name="OtherDisplay"
  DefaultTaskDisplayArea#999
Offscreen Hierarchy
  DefaultTaskDisplayArea#128
"""
        assertEquals(false, parseDtaAttached(orphanedDump, 7))
        assertEquals(true, parseDtaAttached(orphanedDump, 8))
        assertNull(parseDtaAttached(orphanedDump, 9))
        assertNull(parseDtaAttached(null, 7))
        assertNull(parseDtaAttached("", 7))

        var probeCount = 0
        val repairShells = mutableListOf<String>()
        val repairingCreator = VirtualDisplayCreator(
            displayWidth = 2340,
            displayHeight = 1316,
            dpi = 160,
            execShell = { repairShells += it },
            execShellOutput = { if (probeCount++ == 0) orphanedDump else healthyFilteredSfDump },
            log = {},
            err = {},
            sleepMs = {},
        )
        repairingCreator.ensureDtaAttached(targetDisplayId = 7)
        assertEquals(
            listOf("wm user-rotation -d 7 lock 1", "wm user-rotation -d 7 lock 0"),
            repairShells,
        )
    }
}
