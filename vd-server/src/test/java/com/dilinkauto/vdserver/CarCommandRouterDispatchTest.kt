package com.dilinkauto.vdserver

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.ThermalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * CarCommandRouter.dispatch —— 车机可控命令的路由与 shell 引用（S-02）。
 *
 * 全 lambda 注入，无需 Android。这是"对端可控字符串进 shell-UID 的 am/pm/input"的调用点，
 * 此前零覆盖：shell 引用、resolve 输出校验、SET_DISPLAY_POWER 载荷语义都在这里。
 */
class CarCommandRouterDispatchTest {

    private fun control(type: Byte, payload: ByteArray) = FrameCodec.Frame(Channel.CONTROL, type, payload)

    private class Rig(
        /** issue #21：部署端下传的白名单；空 = 不过滤（车机/桌面 ADB 路径）。 */
        allowedPackages: Set<String> = emptySet(),
        /** issue #48：JVM 单测里 Build.VERSION.SDK_INT 是 0，需显式注入 29 才能走到 moveTopApp。 */
        sdkInt: () -> Int = { 29 },
        /** 阻塞控制命令执行器；默认使用生产的有界单线程守护执行器。 */
        commandExecutor: Executor = CarCommandRouter.createBlockingCommandExecutor(),
    ) {
        // 线程安全列表：quickSwitch / fillLaunchedApp / CarCmdWorker 在后台线程里追加，
        // 测试线程同时读取（轮询断言），普通 ArrayList 会偶发 CME。
        val execs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val execOuts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val powers = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val uninstallRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val thermalStates = java.util.concurrent.CopyOnWriteArrayList<ThermalState>()
        val syncRequests = java.util.concurrent.atomic.AtomicInteger(0)
        val layerRepairs = java.util.concurrent.atomic.AtomicInteger(0)
        var displayId = 7
        var launchResolve: String? = null
        var launchResolveByPkg: ((String) -> String?)? = null
        var appInfoResolve: String? = null
        var voiceCommandOutput: String? = "Starting: Intent { act=android.intent.action.VOICE_COMMAND }"
        var execOutHook: ((String) -> Unit)? = null
        var recentsDump: String? = null
        var activitiesDump: String? = null
        var windowDisplaysDump: String? = null

        /** 需要区分「移动前 / 移动后」两次 dump 时按序取用（issue #48）。 */
        var activitiesDumpSequence: java.util.concurrent.ConcurrentLinkedQueue<String>? = null

        /** issue #199：给 dumpsys 加人为延迟，用来驱动「单步预算到点」分支。 */
        var activitiesDumpDelayMs: Long = 0

        val router = CarCommandRouter(
            exec = { execs += it },
            execOut = { cmd ->
                execOuts += cmd
                execOutHook?.invoke(cmd)
                when {
                    cmd.startsWith("dumpsys activity recents") -> recentsDump
                    cmd.startsWith("dumpsys activity activities") -> {
                        if (activitiesDumpDelayMs > 0) Thread.sleep(activitiesDumpDelayMs)
                        activitiesDumpSequence?.poll() ?: activitiesDump
                    }
                    cmd.startsWith("dumpsys window displays") -> windowDisplaysDump
                    cmd.startsWith("wm size") -> "Physical size: 2340x1316"
                    cmd.contains("resolve-activity") && cmd.contains("android.intent.action.MAIN") ->
                        launchResolveByPkg?.invoke(cmd) ?: launchResolve
                    cmd.contains("resolve-activity") && cmd.contains("APPLICATION_DETAILS_SETTINGS") -> appInfoResolve
                    cmd == "am start -a android.intent.action.VOICE_COMMAND" -> voiceCommandOutput
                    cmd.startsWith("am start") -> "Starting: Intent { ... }"
                    else -> null // 其余 dumpsys 等
                }
            },
            displayId = { displayId },
            onStackEmpty = { },
            setDisplayPower = { powers += it },
            requestSyncFrame = { syncRequests.incrementAndGet() },
            repairLayerTree = { layerRepairs.incrementAndGet() },
            allowedPackages = allowedPackages,
            sdkInt = sdkInt,
            commandExecutor = commandExecutor,
            onRequestUninstall = { uninstallRequests += it },
            onThermalState = { thermalStates += it },
        )
    }

    @Test
    fun `go home emits keyevent three on the virtual display`() {
        val r = Rig()
        r.router.dispatch(control(ControlMsg.GO_HOME, ByteArray(0)))
        assertTrue(r.execs.contains("input -d 7 keyevent 3"))
    }

    @Test
    fun `go back emits keyevent four`() {
        val r = Rig()
        r.router.dispatch(control(ControlMsg.GO_BACK, ByteArray(0)))
        assertTrue(r.execs.contains("input -d 7 keyevent 4"))
    }

    @Test
    fun `go recent quick switches to the most recent other task via am start task`() {
        // 「最近」的语义（2026-10-10 实机拍板）：快速切换到上一个任务。
        // 不再注入 APP_SWITCH（keyevent 187）—— 它硬编码默认显示器，实测只会
        // toggle 物理屏的 recents，对 VD 无效（见 CarCommandRouter.quickSwitch 注释）。
        // 实机样本：twitter(2048) 是当前 VD 顶层、控制端(2040) 必须跳过、
        // 小红书(2047) 是切换目标。
        val r = Rig()
        r.recentsDump = """
  * RecentTaskInfo #0: 
    id=2048 userId=0 hasTask=true lastActiveTime=849748141
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.twitter.android/com.x.android.main.MainActivity }
  * RecentTaskInfo #1: 
    id=2040 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.dilinkauto.client/.MainActivity }
  * RecentTaskInfo #2: 
    id=2047 userId=0 hasTask=true lastActiveTime=848968398
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.xingin.xhs/.index.v2.IndexActivityV2 }
"""
        r.activitiesDump = """
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
"""
        r.router.dispatch(control(ControlMsg.GO_RECENT, ByteArray(0)))

        // quickSwitch 异步执行（两个 dumpsys 各几百毫秒，不能阻塞 TouchReader）——
        // 有界等待目标命令落地。
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline &&
            r.execOuts.none { it.startsWith("am start --display 7 --task") }
        ) {
            Thread.sleep(10)
        }

        assertTrue(
            r.execOuts.contains(
                "am start --display 7 --task 2047 -n 'com.xingin.xhs/.index.v2.IndexActivityV2'",
            ),
        )
        // 旧行为的回归钉子：不得再往（物理屏硬编码的）APP_SWITCH 注入任何 keyevent。
        assertTrue("GO_RECENT 不得再注入 keyevent 187", r.execs.isEmpty())
    }

    @Test
    fun `go recent issues nothing when every candidate is filtered out`() {
        // 只剩自家控制端与 launcher → 无可切换目标 → 什么都不发（只记日志）。
        val r = Rig()
        r.recentsDump = """
  * RecentTaskInfo #0: 
    id=2040 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { cmp=com.dilinkauto.client/.MainActivity }
  * RecentTaskInfo #1: 
    id=3000 userId=0 hasTask=true lastActiveTime=849625000
    baseIntent=Intent { cmp=com.google.android.apps.nexuslauncher/.NexusLauncherActivity }
"""
        r.activitiesDump = "Display #7 (activities from top to bottom):\n"
        r.router.dispatch(control(ControlMsg.GO_RECENT, ByteArray(0)))

        // 等两个 dumpsys 都跑过（= 选择逻辑已走完），再给潜在命令一个落地窗口。
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline &&
            r.execOuts.count { it.startsWith("dumpsys activity") } < 2
        ) {
            Thread.sleep(10)
        }
        Thread.sleep(100)

        assertTrue("无可切换目标时不得发 am start", r.execOuts.none { it.startsWith("am start") })
    }

    @Test
    fun `display id is read at dispatch time not cached`() {
        val r = Rig()
        r.displayId = -1
        r.router.dispatch(control(ControlMsg.GO_HOME, ByteArray(0)))
        assertTrue(r.execs.contains("input -d -1 keyevent 3"))
    }

    @Test
    fun `app uninstall forwards request to phone app instead of running pm uninstall`() {
        val r = Rig(allowedPackages = setOf("com.foo.bar"))
        r.router.dispatch(control(ControlMsg.APP_UNINSTALL, "com.foo.bar".toByteArray()))
        assertTrue("vd-server 不得再以 shell UID 直接执行 pm uninstall", r.execs.none { it.contains("pm uninstall") })
        assertEquals(listOf("com.foo.bar"), r.uninstallRequests.toList())
    }

    @Test
    fun `app uninstall rejects non allowlisted package and never runs pm uninstall`() {
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.router.dispatch(control(ControlMsg.APP_UNINSTALL, "com.banking.secret".toByteArray()))
        assertTrue(r.execs.isEmpty())
        assertTrue(r.uninstallRequests.isEmpty())
    }

    @Test
    fun `launch app rejects non allowlisted package when allowlist is configured`() {
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.launchResolve = "com.banking.secret/.MainActivity"
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.banking.secret".toByteArray()))
        assertTrue("非白名单包不得触发 resolve-activity 或 am start", r.execOuts.isEmpty())
        assertTrue(r.execs.isEmpty())
    }

    @Test
    fun `app info rejects non allowlisted package when allowlist is configured`() {
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.appInfoResolve = "com.android.settings/.Settings"
        r.router.dispatch(control(ControlMsg.APP_INFO, "com.banking.secret".toByteArray()))
        assertTrue("非白名单包不得打开系统应用信息页", r.execs.isEmpty())
        assertTrue(r.execOuts.isEmpty())
    }

    @Test
    fun `go recent filters quick switch candidates by allowedPackages`() {
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.recentsDump = """
  * RecentTaskInfo #0: 
    id=2048 userId=0 hasTask=true lastActiveTime=849748141
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.banking.secret/.MainActivity }
  * RecentTaskInfo #1: 
    id=2049 userId=0 hasTask=true lastActiveTime=848968398
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.autonavi.minimap/com.autonavi.map.activity.SplashActivity }
"""
        r.activitiesDump = "Display #7 (activities from top to bottom):\n"
        r.router.dispatch(control(ControlMsg.GO_RECENT, ByteArray(0)))

        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline &&
            r.execOuts.none { it.startsWith("am start --display 7 --task") }
        ) {
            Thread.sleep(10)
        }

        assertTrue(
            "quickSwitch 必须跳过非白名单的银行 App，只切到白名单内的高德",
            r.execOuts.contains("am start --display 7 --task 2049 -n 'com.autonavi.minimap/com.autonavi.map.activity.SplashActivity'"),
        )
        assertTrue(r.execOuts.none { it.contains("com.banking.secret") })
    }

    @Test
    fun `set display power payload semantics`() {
        val one = Rig()
        one.router.dispatch(control(ControlMsg.SET_DISPLAY_POWER, byteArrayOf(1)))
        assertEquals(listOf(true), one.powers)

        val zero = Rig()
        zero.router.dispatch(control(ControlMsg.SET_DISPLAY_POWER, byteArrayOf(0)))
        assertEquals(listOf(false), zero.powers)

        val empty = Rig()
        empty.router.dispatch(control(ControlMsg.SET_DISPLAY_POWER, ByteArray(0)))
        assertEquals(listOf(false), empty.powers)

        val two = Rig()
        two.router.dispatch(control(ControlMsg.SET_DISPLAY_POWER, byteArrayOf(2)))
        assertEquals(listOf(true), two.powers)
    }

    @Test
    fun `request sync frame asks the pipeline for an IDR`() {
        // issue #9：车机端参考链断裂 → 手机端在 Pipeline 线程索要 IDR。
        // 空 payload 也必须生效（车机端不需要携带参数）。
        val r = Rig()
        r.router.dispatch(control(ControlMsg.REQUEST_SYNC_FRAME, ByteArray(0)))
        assertEquals(1, r.syncRequests.get())
        // 不得误触发屏电源开关（两条命令相邻，编号错位会立刻被这条钉住）
        assertTrue(r.powers.isEmpty())
    }

    @Test
    fun `launch app with resolvable component uses explicit intent and shell quotes both`() {
        val r = Rig()
        r.launchResolve = "com.foo.bar/.MainActivity"
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))
        waitFor { r.execOuts.any { it.startsWith("am start") } }
        // resolve 调用把 pkg 引起来
        assertTrue(r.execOuts.any { it.contains("android.intent.category.LAUNCHER 'com.foo.bar'") })
        // am start -n 用组件名并整体引用
        assertTrue(r.execOuts.any { it == "am start --display 7 -n 'com.foo.bar/.MainActivity'" })
        r.router.shutdown()
    }

    @Test
    fun `launch app falls back to implicit intent when resolve emits non component text`() {
        val r = Rig()
        r.launchResolve = "No activity found"
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))
        waitFor { r.execOuts.any { it.startsWith("am start") } }
        assertTrue(
            r.execOuts.any {
                it.startsWith("am start --display 7 -a android.intent.action.MAIN") &&
                    it.contains("android.intent.category.LAUNCHER 'com.foo.bar'") &&
                    !it.contains(" -n ")
            },
        )
        r.router.shutdown()
    }

    @Test
    fun `launch app resizes the launched task to fill the virtual display`() {
        // 2026-10-10 实机：VD 上 app 默认落成 freeform 小窗（853,51-1487,1220），
        // 启动参数 --windowingMode 1 被框架忽略；铺满 = 启动后
        // `am task resize <taskId> 0 0 <W> <H>`（实测铺满 0,0-2340,1316）。
        val r = Rig()
        r.launchResolve = "com.foo.bar/.MainActivity"
        r.activitiesDump = """
Display #7 (activities from top to bottom):
  * Task{a11 #77 type=standard A=1000:com.foo.bar}
    * ActivityRecord{751a1f5 u0 com.foo.bar/.MainActivity t77}
"""
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))

        // 铺满是异步的（后台线程）——有界等待目标命令落地。
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline &&
            r.execOuts.none { it.startsWith("am task resize") }
        ) {
            Thread.sleep(10)
        }

        assertTrue(r.execOuts.contains("am task resize 77 0 0 2340 1316"))
    }

    // ─── issue #19：fill 之后的层树复查 ───

    /** fill 能找到顶层任务时的 dump（实车形态）。 */
    private val filledDisplayDump = """
Display #7 (activities from top to bottom):
  * Task{a11 #77 type=standard A=1000:com.foo.bar}
    * ActivityRecord{751a1f5 u0 com.foo.bar/.MainActivity t77}
"""

    @Test
    fun `launch app rechecks the layer tree after filling the task`() {
        // issue #19：DTA 脱同步发生在 `am task resize … fill` 之后约 1.6s
        // （创建期那次检查必然读到健康），所以 fill 完成后必须再查一次层树。
        val r = Rig()
        r.launchResolve = "com.foo.bar/.MainActivity"
        r.activitiesDump = filledDisplayDump
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))

        waitFor(6_000) { r.layerRepairs.get() > 0 }
        assertEquals("fill 之后必须复查一次层树（且只一次）", 1, r.layerRepairs.get())
    }

    @Test
    fun `fill that never finds the launched task does not recheck the layer tree`() {
        // 没铺满就没有那次导致脱同步的 resize 事务，复查纯属空跑 —— 不应发生。
        val r = Rig()
        r.launchResolve = "com.foo.bar/.MainActivity"
        r.activitiesDump = "Display #7 (activities from top to bottom):\n"
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))

        // 等 fill 的轮询预算（8 × 300ms）走完，再多给一点落地窗口。
        waitFor(6_000) { r.execOuts.count { it.startsWith("dumpsys activity activities") } >= 8 }
        Thread.sleep(200)
        assertEquals("未发生 fill 时不得复查层树", 0, r.layerRepairs.get())
    }

    @Test
    fun `launch app rejects resolve output that is not a valid component`() {
        val r = Rig()
        r.launchResolve = "com.foo.bar/-weird" // 有 '/' 无空格 → 被当成组件候选，但 requireComponentName 拒绝
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))
        waitFor { r.execOuts.any { it.contains("resolve-activity") } }
        Thread.sleep(50)
        assertTrue("非法组件名不得触发 am start", r.execOuts.none { it.startsWith("am start") })
        r.router.shutdown()
    }

    @Test
    fun `app info uses resolved activity and quotes the data uri`() {
        val r = Rig()
        r.appInfoResolve = "com.android.settings/.Settings"
        r.router.dispatch(control(ControlMsg.APP_INFO, "com.foo.bar".toByteArray()))
        waitFor { r.execs.any { it.startsWith("am start") } }
        // -n 不引用（$s 来自系统 resolve），-d 引用
        assertTrue(r.execs.contains("am start --display 7 -n com.android.settings/.Settings -d 'package:com.foo.bar'"))
        r.router.shutdown()
    }

    @Test
    fun `app info falls back to detail settings action when resolve is empty`() {
        val r = Rig()
        r.appInfoResolve = ""
        r.router.dispatch(control(ControlMsg.APP_INFO, "com.foo.bar".toByteArray()))
        waitFor { r.execs.any { it.startsWith("am start") } }
        assertTrue(r.execs.contains("am start --display 7 -a android.settings.APPLICATION_DETAILS_SETTINGS -d 'package:com.foo.bar'"))
        r.router.shutdown()
    }

    // ─── 阻塞控制命令异步串行执行（不阻塞 TouchReader） ───

    @Test
    fun `launch app and app info do not block dispatch or request sync frame while execOut is blocked`() {
        val launchEntered = CountDownLatch(1)
        val releaseLaunch = CountDownLatch(1)
        val appInfoEntered = CountDownLatch(1)
        val releaseAppInfo = CountDownLatch(1)

        val r = Rig()
        r.launchResolve = "com.foo.bar/.MainActivity"
        r.appInfoResolve = "com.android.settings/.Settings"
        r.execOutHook = { cmd ->
            when {
                cmd.contains("resolve-activity") && cmd.contains("android.intent.action.MAIN") -> {
                    launchEntered.countDown()
                    releaseLaunch.await(5, TimeUnit.SECONDS)
                }
                cmd.contains("resolve-activity") && cmd.contains("APPLICATION_DETAILS_SETTINGS") -> {
                    appInfoEntered.countDown()
                    releaseAppInfo.await(5, TimeUnit.SECONDS)
                }
            }
        }

        // 1. LAUNCH_APP 阻塞在 execOut 时，dispatch 必须立即返回并继续处理 REQUEST_SYNC_FRAME
        val launchStartNs = System.nanoTime()
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo.bar".toByteArray()))
        val launchDispatchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - launchStartNs)
        assertTrue("LAUNCH_APP dispatch 必须非阻塞（实际 ${launchDispatchMs}ms）", launchDispatchMs < 500)
        assertTrue("后台串行工作线程应已进入 LAUNCH_APP 的 execOut", launchEntered.await(2, TimeUnit.SECONDS))

        r.router.dispatch(control(ControlMsg.REQUEST_SYNC_FRAME, ByteArray(0)))
        assertEquals("execOut 阻塞期间 REQUEST_SYNC_FRAME 必须立即生效", 1, r.syncRequests.get())

        releaseLaunch.countDown()
        waitFor { r.execOuts.any { it == "am start --display 7 -n 'com.foo.bar/.MainActivity'" } }
        assertTrue(r.execOuts.contains("am start --display 7 -n 'com.foo.bar/.MainActivity'"))

        // 2. APP_INFO 阻塞在 execOut 时，dispatch 同样必须立即返回并继续处理 REQUEST_SYNC_FRAME
        val infoStartNs = System.nanoTime()
        r.router.dispatch(control(ControlMsg.APP_INFO, "com.foo.bar".toByteArray()))
        val infoDispatchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - infoStartNs)
        assertTrue("APP_INFO dispatch 必须非阻塞（实际 ${infoDispatchMs}ms）", infoDispatchMs < 500)
        assertTrue("后台串行工作线程应已进入 APP_INFO 的 execOut", appInfoEntered.await(2, TimeUnit.SECONDS))

        r.router.dispatch(control(ControlMsg.REQUEST_SYNC_FRAME, ByteArray(0)))
        assertEquals("APP_INFO 阻塞期间 REQUEST_SYNC_FRAME 必须立即生效", 2, r.syncRequests.get())

        releaseAppInfo.countDown()
        waitFor { r.execs.contains("am start --display 7 -n com.android.settings/.Settings -d 'package:com.foo.bar'") }
        assertTrue(r.execs.contains("am start --display 7 -n com.android.settings/.Settings -d 'package:com.foo.bar'"))
        r.router.shutdown()
    }

    @Test
    fun `two rapid launch app frames execute in strict FIFO order on the background worker`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)

        val r = Rig()
        r.launchResolveByPkg = { cmd ->
            when {
                cmd.contains("'com.app.first'") -> "com.app.first/.MainActivity"
                cmd.contains("'com.app.second'") -> "com.app.second/.MainActivity"
                else -> null
            }
        }
        r.execOutHook = { cmd ->
            if (cmd.contains("resolve-activity") && cmd.contains("'com.app.first'")) {
                firstEntered.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
            }
        }

        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.first".toByteArray()))
        assertTrue("首个 LAUNCH_APP 应已进入后台执行", firstEntered.await(2, TimeUnit.SECONDS))

        // 首个启动尚未结束时连续派发第二个 LAUNCH_APP
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.second".toByteArray()))
        Thread.sleep(50)
        assertFalse(
            "第二个 LAUNCH_APP 不得在第一个完成前并发启动",
            r.execOuts.any { it.contains("com.app.second") },
        )

        releaseFirst.countDown()
        waitFor { r.execOuts.any { it == "am start --display 7 -n 'com.app.second/.MainActivity'" } }

        val launchSeq = r.execOuts.filter {
            it.contains("resolve-activity") || it.startsWith("am start")
        }
        assertEquals(4, launchSeq.size)
        assertTrue("第 1 步必须是 first 的 resolve", launchSeq[0].contains("'com.app.first'"))
        assertEquals("am start --display 7 -n 'com.app.first/.MainActivity'", launchSeq[1])
        assertTrue("第 3 步必须是 second 的 resolve", launchSeq[2].contains("'com.app.second'"))
        assertEquals("am start --display 7 -n 'com.app.second/.MainActivity'", launchSeq[3])
        r.router.shutdown()
    }

    @Test
    fun `malformed launch app and app info payloads fail inline without submitting any task`() {
        val submitted = AtomicInteger(0)
        val countingExecutor = Executor { runnable ->
            submitted.incrementAndGet()
            runnable.run()
        }
        val r = Rig(commandExecutor = countingExecutor)

        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo;x".toByteArray()))
        r.router.dispatch(control(ControlMsg.APP_INFO, "com.foo;x".toByteArray()))
        r.router.dispatch(control(ControlMsg.APP_INFO, ByteArray(0)))

        assertEquals("非法载荷必须在内联校验阶段拦截，不得向执行器提交任何任务", 0, submitted.get())
        assertTrue(r.execOuts.isEmpty())
        assertTrue(r.execs.isEmpty())
    }

    @Test
    fun `bounded command queue drops excess requests when full and worker survives exceptions`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)

        val r = Rig(commandExecutor = CarCommandRouter.createBlockingCommandExecutor(queueCapacity = 1))
        r.launchResolveByPkg = { cmd ->
            when {
                cmd.contains("'com.app.one'") -> "com.app.one/.MainActivity"
                cmd.contains("'com.app.two'") -> "com.app.two/.MainActivity"
                cmd.contains("'com.app.three'") -> "com.app.three/.MainActivity"
                cmd.contains("'com.app.after'") -> "com.app.after/.MainActivity"
                else -> null
            }
        }
        r.execOutHook = { cmd ->
            when {
                cmd.contains("resolve-activity") && cmd.contains("'com.app.one'") -> {
                    firstEntered.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                cmd.contains("resolve-activity") && cmd.contains("'com.app.two'") -> {
                    throw RuntimeException("simulated execOut boom")
                }
            }
        }

        // 任务 1 占用工作线程，任务 2 占满容量为 1 的队列，任务 3 超出容量必须被丢弃且不抛异常
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.one".toByteArray()))
        assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.two".toByteArray()))
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.three".toByteArray()))

        releaseFirst.countDown()
        waitFor { r.execOuts.any { it.contains("'com.app.two'") } }
        Thread.sleep(50)
        assertFalse("队列满时超出的请求必须被丢弃", r.execOuts.any { it.contains("com.app.three") })

        // 任务 2 抛异常后工作线程必须存活并继续处理后续任务
        r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.after".toByteArray()))
        waitFor { r.execOuts.contains("am start --display 7 -n 'com.app.after/.MainActivity'") }
        assertTrue(r.execOuts.contains("am start --display 7 -n 'com.app.after/.MainActivity'"))
        r.router.shutdown()
    }

    @Test
    fun `shutdown stops queued and subsequent blocking commands`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val executor = CarCommandRouter.createBlockingCommandExecutor()

        val r = Rig(commandExecutor = executor)
        // 按包名返回各自的组件，避免正在执行的任务把 "com.app.queued" 带进 am start 造成误报。
        r.launchResolveByPkg = { cmd ->
            when {
                cmd.contains("'com.app.running'") -> "com.app.running/.MainActivity"
                cmd.contains("'com.app.queued'") -> "com.app.queued/.MainActivity"
                else -> null
            }
        }
        r.execOutHook = { cmd ->
            if (cmd.contains("resolve-activity") && cmd.contains("'com.app.running'")) {
                firstEntered.countDown()
                // 无超时等待：由 shutdownNow() 中断，避免墙钟超时后首任务继续执行造成竞态。
                releaseFirst.await()
            }
        }

        try {
            r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.running".toByteArray()))
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.app.queued".toByteArray()))

            r.router.shutdown()
            releaseFirst.countDown()
            assertTrue("shutdown 后阻塞命令执行器应尽快终止", executor.awaitTermination(5, TimeUnit.SECONDS))
            r.router.dispatch(control(ControlMsg.APP_INFO, "com.app.aftershutdown".toByteArray()))

            assertFalse("shutdown 后排队中的 LAUNCH_APP 不得执行", r.execOuts.any { it.contains("com.app.queued") })
            assertFalse("shutdown 后新增的 APP_INFO 不得执行", r.execOuts.any { it.contains("APPLICATION_DETAILS_SETTINGS") })
        } finally {
            releaseFirst.countDown()
            r.router.shutdown()
        }
    }

    @Test
    fun `a malicious launch app payload is dropped without escaping or issuing a shell command`() {
        // S-02（issue #330）：LAUNCH_APP 的 decode 必须在 dispatch 内保护——非法包名令
        // requirePackageName 抛 ProtocolDecodeException；异常只记日志后 return，不得逃逸到
        // 读帧线程，也不得产生任何 am start / resolve-activity 命令。
        val r = Rig()
        val thrown = mutableListOf<Throwable>()
        try {
            r.router.dispatch(control(ControlMsg.LAUNCH_APP, "com.foo;x".toByteArray()))
        } catch (e: Throwable) {
            thrown += e
        }
        assertTrue(
            "decode 异常不得外逃到读帧线程（base 逃逸类型: ${thrown.firstOrNull()?.let { it::class.simpleName }}）",
            thrown.isEmpty(),
        )
        assertTrue("恶意 payload 不得产生 am start", r.execOuts.none { it.startsWith("am start") })
        assertTrue("恶意 payload 不得产生 resolve-activity", r.execOuts.none { it.contains("resolve-activity") })
        assertTrue(r.execs.isEmpty())
    }

    @Test
    fun `a malicious uninstall payload is dropped without escaping or issuing a shell command`() {
        // S-02：APP_UNINSTALL 分支的 decode 同样必须受保护；恶意包名不得落到 `pm uninstall`。
        val r = Rig()
        val thrown = mutableListOf<Throwable>()
        try {
            r.router.dispatch(control(ControlMsg.APP_UNINSTALL, "com.foo;x".toByteArray()))
        } catch (e: Throwable) {
            thrown += e
        }
        assertTrue(
            "decode 异常不得外逃到读帧线程（base 逃逸类型: ${thrown.firstOrNull()?.let { it::class.simpleName }}）",
            thrown.isEmpty(),
        )
        assertTrue("恶意 payload 不得产生 pm uninstall", r.execs.none { it.startsWith("pm uninstall") })
        assertTrue(r.execOuts.isEmpty())
    }

    // ─── issue #15：VD 内容持续纯黑时的显示自愈阶梯 ───

    private fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !cond()) Thread.sleep(10)
    }

    /** 实车原话（issue #15 证据链）：可见时带 `visibleRequested=true` + `topResumedActivity=`。 */
    private val visibleDump = """
Display #7 (activities from top to bottom):
  * Task{a11 #77 type=standard A=1000:com.foo.bar U=0 visible=true visibleRequested=true mode=fullscreen translucent=false sz=1}
    topResumedActivity=ActivityRecord{751a1f5 u0 com.foo.bar/.MainActivity t77}
    * ActivityRecord{751a1f5 u0 com.foo.bar/.MainActivity t77}
"""

    /** 黑屏时的同一行：`visible=true` 但 `visibleRequested=false`，且没有 topResumedActivity。 */
    private val invisibleDump = """
Display #7 (activities from top to bottom):
  * Task{e27 #34033 type=standard A=10265:com.autonavi.minimap U=0 visible=true visibleRequested=false mode=fullscreen translucent=true sz=1}
    * ActivityRecord{b68 u0 com.autonavi.minimap/com.autonavi.map.activity.SplashActivity t34033}
"""

    @Test
    fun `display heal skips task surgery but still verifies the layer tree when WM says visible`() {
        // WM 侧可见 ≠ SF 一定合成得出画面（issue #15 现场：会话结束 dump 已恢复
        // visibleRequested=true，车机仍是黑）→ 不能直接返回，要走一次层树检查；
        // 但不得再动任务（am start / move-stack 会白抖一次画面）。
        val r = Rig()
        r.activitiesDump = visibleDump
        r.router.dispatch(control(ControlMsg.REQUEST_DISPLAY_HEAL, ByteArray(0)))

        waitFor { r.layerRepairs.get() > 0 }
        assertTrue(
            "已可见时不得再动任务",
            r.execOuts.none {
                it.startsWith("am start") || it.startsWith("am display move-stack")
            },
        )
        assertEquals(1, r.layerRepairs.get())
        // 回归钉子：该 ROM 上 keyevent 3/4 对 VD 无效，不得被当作恢复手段。
        assertTrue(r.execs.isEmpty())
    }

    @Test
    fun `display heal re-fronts an invisible top task`() {
        val r = Rig()
        r.activitiesDump = invisibleDump
        r.router.dispatch(control(ControlMsg.REQUEST_DISPLAY_HEAL, ByteArray(0)))

        waitFor { r.execOuts.any { it.startsWith("am start --display 7 --task") } }
        assertTrue(
            r.execOuts.contains(
                "am start --display 7 --task 34033 -n 'com.autonavi.minimap/com.autonavi.map.activity.SplashActivity'",
            ),
        )
        assertTrue("不得注入 keyevent 3", r.execs.isEmpty())
    }

    @Test
    fun `display heal escalates to move stack round trip and layer tree repair`() {
        // 每步复查都读到同一份"仍不可见"的 dump → 阶梯必须走到底：
        // 1) am start --task  2) move-stack 0 → 7 往返  3) 层树修复。
        val r = Rig()
        r.activitiesDump = invisibleDump
        r.router.dispatch(control(ControlMsg.REQUEST_DISPLAY_HEAL, ByteArray(0)))

        waitFor(8_000) { r.layerRepairs.get() > 0 }
        assertTrue(r.execOuts.contains("am display move-stack 34033 0"))
        assertTrue(r.execOuts.contains("am display move-stack 34033 7"))
        assertEquals(1, r.layerRepairs.get())
    }

    // ─── issue #17：会话建立后 VD 里必须有窗口 ───

    private val emptyDisplayDump = "Display #7 (activities from top to bottom):\n"

    /** 实车样本（`dumpsys activity recents`）：自家控制端必须被排除。 */
    private val recentsSample = """
  * RecentTaskInfo #0: 
    id=2039 userId=0 hasTask=true lastActiveTime=849748141
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.autonavi.minimap/com.autonavi.map.activity.SplashActivity }
  * RecentTaskInfo #1: 
    id=2040 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.dilinkauto.client/.MainActivity }
"""

    @Test
    fun `ensure content leaves a display that already shows a window alone`() {
        // 已有可见 task（例如 moveTopApp 刚把前台应用搬进来）→ 不得再动任务，
        // 也不该再去读 recents（白抖一次画面）。
        val r = Rig()
        r.activitiesDump = visibleDump
        r.router.ensureDisplayHasContent(7)

        assertTrue("已有窗口时不得发 am 命令", r.execOuts.none { it.startsWith("am start") })
        assertTrue("已有窗口时不得读 recents", r.execOuts.none { it.startsWith("dumpsys activity recents") })
    }

    @Test
    fun `ensure content restores the most recent app when the display is empty`() {
        // 实车缺陷（issue #17）：新建 VD 后 display 段里没有 Task{ }，编码器只能出
        // 纯黑帧。这里锁住补救动作 —— 把最近一次被镜像的应用（排除自家控制端）
        // 用 am start --task 迁进 VD。
        val r = Rig()
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = recentsSample
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            r.execOuts.contains(
                "am start --display 7 --task 2039 -n 'com.autonavi.minimap/com.autonavi.map.activity.SplashActivity'",
            ),
        )
        assertTrue("恢复后必须复查 display 段", r.execOuts.count { it.startsWith("dumpsys activity activities") } >= 2)
    }

    @Test
    fun `ensure content issues nothing when recents only has self and launcher`() {
        // 没有可恢复的应用（只剩自家控制端/launcher）且白名单未下传（空集合）→ 只记日志，
        // 不发 am 命令：不猜用户意图（issue #111 只在白名单可用时才降级启动）。
        val r = Rig()
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = """
  * RecentTaskInfo #0: 
    id=2040 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { cmp=com.dilinkauto.client/.MainActivity }
  * RecentTaskInfo #1: 
    id=3000 userId=0 hasTask=true lastActiveTime=849625000
    baseIntent=Intent { cmp=com.meizu.flyme.launcher/com.android.launcher3.uioverrides.QuickstepLauncher }
"""
        r.router.ensureDisplayHasContent(7)

        assertTrue("无可恢复目标时不得发 am start", r.execOuts.none { it.startsWith("am start") })
    }

    // ─── issue #111：空 VD 降级启动「最近用过的白名单 App」───────────────

    /** 活任务只剩自家控制端/launcher，外加两条 hasTask=false 的历史条目（淘宝、高德）。 */
    private val recentsOnlyDeadAllowlisted = """
  * RecentTaskInfo #0: 
    id=2040 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { cmp=com.dilinkauto.client/.MainActivity }
  * RecentTaskInfo #1: 
    id=3000 userId=0 hasTask=true lastActiveTime=849625000
    baseIntent=Intent { cmp=com.meizu.flyme.launcher/com.android.launcher3.uioverrides.QuickstepLauncher }
  * RecentTaskInfo #2: 
    id=34024 userId=0 hasTask=false lastActiveTime=849600000
    baseIntent=Intent { cmp=com.taobao.taobao/com.taobao.tao.welcome.Welcome }
  * RecentTaskInfo #3: 
    id=34033 userId=0 hasTask=false lastActiveTime=849590000
    baseIntent=Intent { cmp=com.autonavi.minimap/com.autonavi.map.activity.SplashActivity }
"""

    @Test
    fun `ensure content launches the recent allowlisted app when every live task is filtered out`() {
        // issue #111（候选 1）：没有可迁移的活任务时，白名单内「最近用过但当前没有活跃
        // task」的应用用 am start -n 降级拉起，避免 VD 首帧纯黑；白名单外的淘宝不得被碰。
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = recentsOnlyDeadAllowlisted
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            "白名单内的历史条目应被 am start -n 降级拉起: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.contains("am start --display 7 -n 'com.autonavi.minimap/com.autonavi.map.activity.SplashActivity'"),
        )
        assertTrue(
            "降级不得用 --task 迁移已死任务",
            r.execOuts.none { it.startsWith("am start --display 7 --task") },
        )
        assertTrue(
            "白名单外的淘宝不得被拉起: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.none { it.contains("com.taobao.taobao") },
        )
    }

    @Test
    fun `ensure content never falls back to the control app even when the allowlist contains it`() {
        // 评审 P1：白名单「全选」会把自家控制端也勾进去。把它拉进 VD 会踩
        // "no focused window" → ANR（见 moveTopApp 注释），降级路径必须同样排除。
        val r = Rig(allowedPackages = setOf("com.dilinkauto.client"))
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = """
  * RecentTaskInfo #0: 
    id=2040 userId=0 hasTask=false lastActiveTime=849625054
    baseIntent=Intent { cmp=com.dilinkauto.client/.MainActivity }
"""
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            "不得把自家控制端拉进 VD: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.none { it.startsWith("am start") },
        )
    }

    @Test
    fun `ensure content keeps the black screen when the dead tasks are outside the allowlist`() {
        // 只有白名单外的历史条目 → 不降级（隐私优先级高于"首帧非黑"，issue #21 口径）。
        val r = Rig(allowedPackages = setOf("com.baidu.BaiduMap"))
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = recentsOnlyDeadAllowlisted
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            "白名单外不得被拉进 VD: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.none { it.startsWith("am start") },
        )
    }

    // ─── issue #21：建屏恢复不得绕过车机白名单 ───

    /** 实车日志里的证据样本：Shizuku 管理器、淘宝都不在白名单（7/120）内。 */
    private val recentsOutsideAllowlist = """
  * RecentTaskInfo #0: 
    id=33952 userId=0 hasTask=true lastActiveTime=849748141
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity }
  * RecentTaskInfo #1: 
    id=34024 userId=0 hasTask=true lastActiveTime=849625054
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.taobao.taobao/com.taobao.tao.welcome.Welcome }
"""

    @Test
    fun `ensure content never pulls an app outside the car allowlist into the vd`() {
        // issue #21：5/5 次建屏都把 Shizuku 管理器 / 淘宝拉到了车机屏。白名单下传后，
        // recents 里只有白名单外应用时必须什么都不做（首次帧仍是纯黑，等用户从车机
        // App 列表启动），隐私优先级高于"首帧非黑"。
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap", "com.baidu.BaiduMap"))
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = recentsOutsideAllowlist
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            "白名单外的应用不得被拉进 VD: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.none { it.startsWith("am start") },
        )
    }

    @Test
    fun `ensure content picks the allowlisted app even when it is not the most recent`() {
        // 白名单内的应用即使不是 recents 第一条，也要被选中（按 allowlist 挑选，
        // 而不是"最近用过的那个"）。
        val r = Rig(allowedPackages = setOf("com.autonavi.minimap"))
        r.activitiesDump = emptyDisplayDump
        r.recentsDump = recentsOutsideAllowlist + """
  * RecentTaskInfo #2: 
    id=34033 userId=0 hasTask=true lastActiveTime=849600000
    baseIntent=Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.autonavi.minimap/com.autonavi.map.activity.SplashActivity }
"""
        r.router.ensureDisplayHasContent(7)

        assertTrue(
            "应按白名单选中高德（Task 34033）: ${r.execOuts.filter { it.startsWith("am start") }}",
            r.execOuts.contains(
                "am start --display 7 --task 34033 -n 'com.autonavi.minimap/com.autonavi.map.activity.SplashActivity'",
            ),
        )
    }

    // ─── issue #48：断开清理只加取证日志，不改行为 ───

    /** 捕获 stdout（[PipeLog.log] 直接写 System.out），用于断言新增的取证日志。 */
    private fun captureStdout(block: () -> Unit): String {
        val original = System.out
        val buffer = java.io.ByteArrayOutputStream()
        System.setOut(java.io.PrintStream(buffer, true))
        try {
            block()
        } finally {
            System.setOut(original)
        }
        return buffer.toString()
    }

    @Test
    fun `teardown move keeps the move stack command sequence and logs the moved task config`() {
        // issue #48：断开时 moveTopApp 仍然只发同一条 `am display move-stack`；
        // 新增的只是移动后回读目标 task 配置的 `[teardown-move]` 日志。
        val r = Rig()
        r.activitiesDumpSequence = java.util.concurrent.ConcurrentLinkedQueue(
            listOf(
                """
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android U=0 visible=true visibleRequested=true mode=fullscreen translucent=false sz=1}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
""",
                // issue #232：移动后回读的 dump 必须用**真实**形态（摘自实机
                // debug-logs/dpi-repro-20261103-213130/activities-with-baidumap-on-vd.txt
                // 的 task 块，参数换成物理屏 1368x3192 @560dpi）。旧的编造形态
                // （`bounds=[0,0][1368,3192]` / `densityDpi=560`）在真实 dump 里不存在，
                // 只能与错误实现互证（假绿）。
                """
Display #0 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android U=0 visible=true visibleRequested=true mode=fullscreen translucent=false sz=1}
    mLastNonFullscreenBounds=Rect(269, 536 - 811, 1616)
    isSleeping=false
    topResumedActivity=ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
    * Hist  #0: ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
      packageName=com.twitter.android processName=com.twitter.android
      launchedFromUid=10216 launchedFromPackage=com.twitter.android launchedFromFeature=null userId=0
      app=ProcessRecord{487f1ca 27234:com.twitter.android/u0a216}
      Intent { flg=0x10020000 cmp=com.twitter.android/com.x.android.main.MainActivity (has extras) }
      rootOfTask=true task=Task{a11 #2048 type=standard A=10216:com.twitter.android}
      taskAffinity=10216:com.twitter.android
      mActivityComponent=com.twitter.android/com.x.android.main.MainActivity
      stateNotNeeded=false componentSpecified=true mActivityType=standard
      compat={560dpi} theme=0x7f120168
      mLastReportedConfigurations:
        mGlobalConfig={1.0 460mcc2mnc [zh_CN] ldltr sw342dp w342dp h803dp 560dpi nrml long port -touch -keyb/v/h -nav/h winConfig={ mBounds=Rect(0, 0 - 1368, 3192) mAppBounds=Rect(0, 0 - 1368, 3192) mMaxBounds=Rect(0, 0 - 1368, 3192) mDisplayRotation=ROTATION_0 mWindowingMode=fullscreen mActivityType=undefined mAlwaysOnTop=undefined mRotation=ROTATION_0} as.5 s.3334 fontWeightAdjustment=163}
        mOverrideConfig={1.0 ?mcc0mnc ?localeList ?layoutDir sw342dp w342dp h803dp 560dpi nrml long port ?uimode ?night -touch -keyb/v/h -nav/h winConfig={ mBounds=Rect(0, 0 - 1368, 3192) mAppBounds=Rect(0, 0 - 1368, 3192) mMaxBounds=Rect(0, 0 - 1368, 3192) mDisplayRotation=ROTATION_0 mWindowingMode=fullscreen mActivityType=standard mAlwaysOnTop=undefined mRotation=ROTATION_0} s.60 ?fontWeightAdjustment}
      mLastReportedActivityWindowInfo=ActivityWindowInfo{isEmbedded=false, taskBounds=Rect(0, 0 - 1368, 3192), taskFragmentBounds=Rect(0, 0 - 1368, 3192)}
      CurrentConfiguration={1.0 460mcc2mnc [zh_CN] ldltr sw342dp w342dp h803dp 560dpi nrml long port -touch -keyb/v/h -nav/h winConfig={ mBounds=Rect(0, 0 - 1368, 3192) mAppBounds=Rect(0, 0 - 1368, 3192) mMaxBounds=Rect(0, 0 - 1368, 3192) mDisplayRotation=ROTATION_0 mWindowingMode=fullscreen mActivityType=standard mAlwaysOnTop=undefined mRotation=ROTATION_0} as.5 s.60 fontWeightAdjustment=163}
      RequestedOverrideConfiguration={1.0 ?mcc0mnc ?localeList ?layoutDir ?swdp ?wdp ?hdp ?density ?lsize ?long ?ldr ?wideColorGamut ?orien ?uimode ?night ?touch ?keyb/?/? ?nav/? winConfig={ mBounds=Rect(0, 0 - 0, 0) mAppBounds=null mMaxBounds=Rect(0, 0 - 0, 0) mDisplayRotation=undefined mWindowingMode=undefined mActivityType=undefined mAlwaysOnTop=undefined mRotation=undefined} ?fontWeightAdjustment}
      ResolvedOverrideConfiguration={1.0 ?mcc0mnc ?localeList ?layoutDir sw342dp w342dp h803dp ?density ?lsize ?long ?ldr ?wideColorGamut port ?uimode ?night ?touch ?keyb/?/? ?nav/? winConfig={ mBounds=Rect(0, 0 - 0, 0) mAppBounds=Rect(0, 0 - 1368, 3192) mMaxBounds=Rect(0, 0 - 0, 0) mDisplayRotation=undefined mWindowingMode=undefined mActivityType=undefined mAlwaysOnTop=undefined mRotation=undefined} s.60 ?fontWeightAdjustment}
""",
            ),
        )

        val log = captureStdout { r.router.moveTopApp(7, 0) }

        assertEquals("移动命令序列必须与修复前一致", listOf("am display move-stack 2048 0"), r.execs.toList())
        assertTrue("必须仍先读源 display 段", r.execOuts.first().startsWith("dumpsys activity activities"))
        assertTrue(log.contains("[teardown-move] task=2048 moved-to=0 displayId=0"))
        // issue #232：真实 dump 里 bounds 的形态是 `mBounds=Rect(0, 0 - 1368, 3192)`（WinConfiguration
        // 内），旧断言的 `bounds=[0,0][1368,3192]` 形态真实 dump 里不存在（0 命中 → <unknown>）。
        assertTrue(log.contains("bounds=Rect(0, 0 - 1368, 3192)"))
        // issue #238：窗口模式与 compat 拆成两个独立字段。旧断言 `compat=fullscreen` 把
        // winConfig 的 `mWindowingMode` 当成了 compat；真 compat 是 ActivityRecord 的
        // `compat={560dpi}`，窗口模式应叫 windowMode=。
        assertTrue("窗口模式必须单独落 windowMode= 字段", log.contains("windowMode=fullscreen"))
        assertTrue("compat= 必须打到 ActivityRecord 的 screen-compat 标志", log.contains("compat={560dpi}"))
        assertTrue("compat= 不得再打窗口模式值", !log.contains("compat=fullscreen"))
        assertTrue(log.contains("densityDpi=560"))
    }

    @Test
    fun `teardown moves every residual vd task and resizes each to the physical display`() {
        // issue #48：S25 后 xhs/bilibili 等历史任务仍在 VD 段；cleanup 不能只搬顶层。
        val r = Rig()
        r.activitiesDump = """
Display #0 (activities from top to bottom):
  * Task{a11 #0 type=standard A=10216:com.dilinkauto.client}
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android U=0 visible=true visibleRequested=true mode=fullscreen translucent=false sz=1}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
  * Task{b22 #2047 type=standard A=10235:com.xingin.xhs U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=1}
    * ActivityRecord{751a1f6 u0 com.xingin.xhs/.index.v2.IndexActivityV2 t2047}
"""
        val log = captureStdout { r.router.moveAllTasksToDisplay(7, 0) }

        assertEquals(
            "每个 VD task 都必须搬回物理屏",
            listOf("am display move-stack 2048 0", "am display move-stack 2047 0"),
            r.execs.filter { it.startsWith("am display move-stack") },
        )
        assertEquals(
            "每个搬回的 task 都必须按物理屏尺寸 resize",
            listOf("am task resize 2048 0 0 2340 1316", "am task resize 2047 0 0 2340 1316"),
            r.execOuts.filter { it.startsWith("am task resize") },
        )
        assertTrue(log.contains("[teardown-move-all] from=7 to=0 tasks=[2048, 2047]"))
    }

    @Test
    fun `move all tasks bails out at the budget and reports remaining task ids`() {
        // issue #199：单步预算到点必须放弃剩余动作并把「还没搬回的 task」交回去，
        // 否则现场只知道 apps-moved 超时、不知道欠了谁。
        val r = Rig()
        r.activitiesDumpDelayMs = 10
        r.activitiesDump = """
Display #0 (activities from top to bottom):
  * Task{a11 #0 type=standard A=10216:com.dilinkauto.client}
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android U=0 visible=true}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
  * Task{b22 #2047 type=standard A=10235:com.xingin.xhs U=0 visible=false}
    * ActivityRecord{751a1f6 u0 com.xingin.xhs/.index.v2.IndexActivityV2 t2047}
"""
        val pending = java.util.concurrent.CopyOnWriteArrayList<List<Int>>()

        // 预算 5ms，而首份 dumpsys 被拖了 10ms ⇒ 必然在 settle 之前就放弃。
        val ok = r.router.moveAllTasksToDisplay(7, 0, budgetMs = 5) { pending += it }

        assertTrue("预算到点必须返回 false", !ok)
        assertEquals("必须交回全部还没搬回的 task", listOf(2048, 2047), pending.last())
        assertTrue(
            "批量路径只读一次源 dumpsys（原来每 task 一次回读）",
            r.execOuts.count { it.startsWith("dumpsys activity activities") } == 1,
        )
    }

    @Test
    fun `move all tasks is a no-op on pre api 29`() {
        // 与 moveTopApp 同一门槛：API 26-28 没有 am display move-stack，不能静默发命令。
        val r = Rig(sdkInt = { 28 })
        r.activitiesDump = """
Display #7 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
"""
        r.router.moveAllTasksToDisplay(7, 0)

        assertTrue(r.execs.none { it.startsWith("am display move-stack") })
        assertTrue(r.execs.none { it.startsWith("am task resize") })
    }

    @Test
    fun `teardown display snapshot logs physical init cur and residual vd tasks`() {
        // issue #48：cleanup 的取证行要能直接对比物理屏 init/cur，并列出没被搬回
        // 物理屏、仍挂在 VD 上的任务。
        val r = Rig()
        r.windowDisplaysDump = """
Display: mDisplayId=0
  init=1368x3192 560dpi cur=1368x3192 app=1368x3192 560dpi
Display: mDisplayId=7
  init=2340x1316 240dpi cur=2340x1316 app=2340x1316 240dpi
"""
        r.activitiesDump = """
Display #0 (activities from top to bottom):
  * Task{a11 #2048 type=standard A=10216:com.twitter.android U=0 visible=true}
    * ActivityRecord{751a1f5 u0 com.twitter.android/com.x.android.main.MainActivity t2048}
Display #7 (activities from top to bottom):
  * Task{e27 #34033 type=standard A=10265:com.autonavi.minimap U=0 visible=true}
    * ActivityRecord{b68 u0 com.autonavi.minimap/com.autonavi.map.activity.SplashActivity t34033}
"""

        val log = captureStdout { r.router.logTeardownDisplaySnapshot(7) }

        assertTrue(log.contains("[teardown-display] display#0 init=1368x3192 560dpi cur=1368x3192"))
        assertTrue(log.contains("vd=7 residualTasks=[34033]"))
    }

    @Test
    fun `trigger voice assist launches VOICE_COMMAND via commandExecutor`() {
        val r = Rig(commandExecutor = Executor { it.run() })
        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))

        assertEquals(
            listOf("am start -a android.intent.action.VOICE_COMMAND"),
            r.execOuts.toList(),
        )
    }

    @Test
    fun `trigger voice assist falls back to ASSIST when VOICE_COMMAND is unresolved`() {
        val r = Rig(commandExecutor = Executor { it.run() })
        r.voiceCommandOutput =
            "Error: Activity not started, unable to resolve Intent { act=android.intent.action.VOICE_COMMAND }"

        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))

        assertEquals(
            listOf(
                "am start -a android.intent.action.VOICE_COMMAND",
                "am start -a android.intent.action.ASSIST",
            ),
            r.execOuts.toList(),
        )
    }

    @Test
    fun `trigger voice assist debounces duplicate frames within 500ms window`() {
        var nowNs = 1_000_000_000L
        val r = Rig(commandExecutor = Executor { it.run() })
        r.router.nanoTime = { nowNs }

        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))
        nowNs += 200_000_000L // +200ms -> debounced
        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))
        nowNs += 299_000_000L // +499ms -> still debounced
        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))
        nowNs += 1_000_000L // +500ms -> allowed again
        r.router.dispatch(control(ControlMsg.TRIGGER_VOICE_ASSIST, ByteArray(0)))

        assertEquals(
            2,
            r.execOuts.count { it == "am start -a android.intent.action.VOICE_COMMAND" },
        )
    }

    @Test
    fun `set thermal state decodes 1-byte payload and falls back to NORMAL`() {
        val r = Rig()
        r.router.dispatch(control(ControlMsg.SET_THERMAL_STATE, byteArrayOf(ThermalState.WARM.wireCode)))
        r.router.dispatch(control(ControlMsg.SET_THERMAL_STATE, byteArrayOf(ThermalState.CRITICAL.wireCode)))
        r.router.dispatch(control(ControlMsg.SET_THERMAL_STATE, byteArrayOf(ThermalState.NORMAL.wireCode)))
        r.router.dispatch(control(ControlMsg.SET_THERMAL_STATE, ByteArray(0)))
        r.router.dispatch(control(ControlMsg.SET_THERMAL_STATE, byteArrayOf(0x7F)))

        assertEquals(
            listOf(
                ThermalState.WARM,
                ThermalState.CRITICAL,
                ThermalState.NORMAL,
                ThermalState.NORMAL,
                ThermalState.NORMAL,
            ),
            r.thermalStates.toList(),
        )
    }
}
