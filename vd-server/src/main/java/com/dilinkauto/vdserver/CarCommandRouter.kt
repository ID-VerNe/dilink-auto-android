package com.dilinkauto.vdserver

import com.dilinkauto.protocol.AppTargets
import com.dilinkauto.protocol.AppUninstalledMessage
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DisplayWindowMode
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.LaunchAppMessage
import com.dilinkauto.protocol.LiveDisplayScalingMessage
import com.dilinkauto.protocol.RecentsParser
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.requireComponentName
import com.dilinkauto.protocol.requirePackageName
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Everything the car can ask for over `Channel.CONTROL`, plus the display
 * queries the lifecycle needs (audit R3-SRP-10).
 *
 * Extracted from [PipelineServer] so that class keeps only process-lifecycle
 * ownership and collaborator wiring. All shell access goes through the two
 * injected functions, so this class has no thread or socket state of its own.
 *
 * @param exec write a line to the persistent shell's stdin.
 * @param execOut run `sh -c` and capture stdout, or null on failure.
 * @param displayId the virtual display id; -1 before VD creation.
 * @param onStackEmpty signal the phone that the VD activity stack drained.
 * @param setDisplayPower toggle the physical panel (`SET_DISPLAY_POWER`).
 * @param requestSyncFrame ask the pipeline to emit an IDR on the video channel
 *   (`REQUEST_SYNC_FRAME`，issue #9). Pipeline-thread owned, hence a plain flag
 *   handoff rather than an encoder call from this (Lifecycle/Touch) thread.
 * @param repairLayerTree SF 层树脱同步的最后一级修复（`VirtualDisplayCreator.ensureDtaAttached()`），
 *   由 [healDisplay] 在 WM 侧判据都正常时调用（issue #15），以及 [recheckLayersAfterFill]
 *   在 `fill` 之后补一次复查（issue #19）。健康设备上它零副作用。
 * @param allowedPackages 车机可见应用的包名集合（issue #21，来自部署端 argv）。空集合 =
 *   部署端没下传，建屏恢复不做白名单过滤（车机/桌面 ADB 路径的既有行为）。
 */
@Suppress("LongParameterList", "LargeClass")
internal class CarCommandRouter(
    private val exec: (String) -> Unit,
    private val execOut: (String) -> String?,
    private val displayId: () -> Int,
    private val onStackEmpty: () -> Unit,
    private val setDisplayPower: (Boolean) -> Unit,
    private val requestSyncFrame: () -> Unit,
    private val repairLayerTree: () -> Unit,
    private val allowedPackages: Set<String> = emptySet(),
    /**
     * issue #48 取证的测试接缝：[moveTopApp] 的 API 门槛读取点。生产默认读
     * [android.os.Build.VERSION.SDK_INT]；JVM 单测里该值是 0，必须能注入 29
     * 才能覆盖移动命令序列与新增诊断日志。默认值保证行为不变。
     */
    private val sdkInt: () -> Int = { android.os.Build.VERSION.SDK_INT },
    /**
     * issue #202 C：建屏后判定"无可见窗口"之前的沉降窗口。生产用默认 500ms，
     * 单测注入假时钟 + no-op sleep，验证"窗口内探到内容就不报/不搬"。
     */
    private val settleWindow: ContentSettleWindow = ContentSettleWindow(),
    /**     * 阻塞控制命令（`LAUNCH_APP`、`APP_INFO`）的专用串行执行器。
     * 生产默认使用有界队列的单线程守护 `ExecutorService`，保证严格 FIFO 顺序
     * 且绝不阻塞 `TouchReader`；JVM 单测可注入自定义 `Executor` 或同步执行器。
     */
    private val commandExecutor: Executor = createBlockingCommandExecutor(),
    /**
     * 安全加固：卸载请求不再以 shell UID 直接执行 `pm uninstall`，而是转发给手机端 App
     * 弹出系统卸载确认框（仅限白名单内的应用）。
     */
    private val onRequestUninstall: (String) -> Unit = {},
    /**
     * issue #527：已知改变 VD 顶层（前台）应用时上报最新包名（`null` = 无前台/VD home），
     * 由 phone 端经 `ControlMsg.APP_STARTED` 转给车机，供导航栏快捷入口排除前台应用。
     * 去重后只在变化时回调；默认 no-op 保证既有单测构造不变。
     */
    private val onForegroundApp: (String?) -> Unit = {},
) {
    /** 注入的等待函数：生产用 [Thread.sleep]，单测可替换为假时钟统计模拟 sleep 时长。 */
    internal var sleepMs: (Long) -> Unit = { Thread.sleep(it) }

    /** 注入的单调时钟：生产用 [System.nanoTime]，单测可替换为假时钟验证预算截断。 */
    internal var nanoTime: () -> Long = { System.nanoTime() }

    /** issue #527：前台包名上次上报值（含「已上报过无前台」态），避免重复刷帧。 */
    private var hasReportedForeground = false
    private var lastForegroundPackage: String? = null

    /**
     * 上报 VD 前台包名变化（去重）。回调失败只记日志，绝不影响命令路径。
     * @param packageName 前台应用包名；`null` 表示当前无前台应用（VD home / 空栈）。
     */
    @Synchronized
    private fun notifyForegroundApp(packageName: String?) {
        if (hasReportedForeground && lastForegroundPackage == packageName) return
        hasReportedForeground = true
        lastForegroundPackage = packageName
        try {
            onForegroundApp(packageName)
        } catch (e: Exception) {
            PipeLog.err("foreground report failed: ${e.message}")
        }
    }

    private val healer = VdDisplayHealer(execOut, displayId, repairLayerTree)

    /**
     * [recheckLayersAfterFill] 的并发去重（issue #19）。
     *
     * 连点启动多个应用会并发跑出多个 fill 线程；旋转往返本身会抖动 display，
     * 同一时刻只允许一次。被跳过的那次由 #15 的 [healDisplay] 阶梯兜底
     * （车机侧 6s 判黑 → 15s 自愈）。
     */
    private val layerRecheckInFlight = AtomicBoolean(false)
    private val stackCheckInFlight = AtomicBoolean(false)
    private val voiceAssistLock = Any()
    private var lastVoiceAssistAtNs: Long = Long.MIN_VALUE
    private val liveScalingLock = Any()
    private var lastLiveScalingAtNs: Long = Long.MIN_VALUE

    /** 会话内标记为居中竖屏窗口模式的包名集合，后续重新拉起同应用时自动沿用。 */
    private val portraitPackages: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /**
     * 校验包名是否在车机可见应用白名单内。
     * 白名单非空时仅放行白名单内的应用；空集合表示旧部署端未下传。
     */
    private fun isPackageAllowed(pkg: String): Boolean =
        allowedPackages.isEmpty() || pkg in allowedPackages

    fun dispatch(f: FrameCodec.Frame) {
        PipeLog.log("Car command received: 0x${Integer.toHexString(f.messageType.toInt() and 0xFF)}")
        when (f.messageType) {
            ControlMsg.LAUNCH_APP -> { // S-02（issue #330）：decode 与包名校验必须在 TouchReader 内同步完成——
                // 恶意 payload 记日志后直接 return，异常不外逃，也不向后台队列提交任务
                // 或产生任何 am start / resolve-activity 命令。
                val safePkg = try {
                    requirePackageName(LaunchAppMessage.decode(f.payload).packageName)
                } catch (e: Exception) {
                    PipeLog.err("LAUNCH_APP: decode failed: ${e.message}")
                    return
                }
                if (!isPackageAllowed(safePkg)) {
                    PipeLog.err("LAUNCH_APP: rejected non-allowlisted package $safePkg")
                    return
                }
                submitBlockingCommand("launch") { launchApp(safePkg) }
            }
            ControlMsg.GO_BACK -> {
                exec("input -d ${displayId()} keyevent 4")
                checkStackEmpty()
            }
            ControlMsg.GO_HOME -> {
                exec("input -d ${displayId()} keyevent 3")
                checkStackEmpty()
            }
            ControlMsg.GO_RECENT -> quickSwitch()
            ControlMsg.APP_UNINSTALL -> {
                // 安全加固：不再由 vd-server 以 shell UID 静默执行 `pm uninstall`，
                // 仅在白名单校验通过后转发给手机端 App 调起系统卸载确认框。
                val pkg = try {
                    requirePackageName(AppUninstalledMessage.decode(f.payload).packageName)
                } catch (e: Exception) {
                    PipeLog.err("APP_UNINSTALL: decode failed: ${e.message}")
                    return
                }
                if (!isPackageAllowed(pkg)) {
                    PipeLog.err("APP_UNINSTALL: rejected non-allowlisted package $pkg")
                    return
                }
                onRequestUninstall(pkg)
                PipeLog.log("APP_UNINSTALL: forwarded uninstall request for $pkg to phone app")
            }
            ControlMsg.APP_INFO -> {
                val pkg = String(f.payload, Charsets.UTF_8)
                val safePkg = try {
                    requirePackageName(pkg)
                } catch (e: Exception) {
                    PipeLog.err("APP_INFO: ${e.message}")
                    return
                }
                if (!isPackageAllowed(safePkg)) {
                    PipeLog.err("APP_INFO: rejected non-allowlisted package $safePkg")
                    return
                }
                submitBlockingCommand("APP_INFO") { openAppInfo(safePkg) }
            }
            // 手动开关手机屏幕（payload: 1 字节，0=隐藏/黑屏遮罩 1=显示手机屏幕，issue #338）。
            // 默认连上即自动遮罩（bindAndAccept 拉起 MainActivity，客户端进入 STREAMING 后自动隐藏），
            // 这条用于控制端中途手动显示/重新隐藏；空 payload 按「隐藏」处理，
            // 避免对端漏填载荷时误把屏幕亮出来。
            ControlMsg.SET_DISPLAY_POWER -> {
                val on = f.payload.isNotEmpty() && f.payload[0].toInt() != 0
                setDisplayPower(on)
                PipeLog.log("Phone screen mask -> ${if (on) "VISIBLE" else "HIDDEN"}")
            }
            // 车机端参考链断了要一个 IDR（issue #9），payload 忽略。
            // 这里只置位；真正 setParameters 发生在 Pipeline 线程（见 GlPipeline.pipelineLoop）。
            ControlMsg.REQUEST_SYNC_FRAME -> {
                requestSyncFrame()
                PipeLog.log("Car requested sync frame (IDR)")
            }
            // 车机端"解码存活但内容持续纯黑"时请求显示自愈（issue #15），payload 忽略。
            ControlMsg.REQUEST_DISPLAY_HEAL -> healDisplay()
            // 方向盘语音键触发手机默认语音助手（500ms 防抖 + commandExecutor 异步执行，不阻塞 TouchReader）。
            ControlMsg.TRIGGER_VOICE_ASSIST -> {
                if (tryAcquireVoiceAssistDebounce()) {
                    submitBlockingCommand("TRIGGER_VOICE_ASSIST") { triggerVoiceAssist() }
                } else {
                    PipeLog.log("TRIGGER_VOICE_ASSIST: debounced within ${VOICE_ASSIST_DEBOUNCE_MS}ms")
                }
            }
            // 会话内实时调整虚拟屏 DPI 与前台应用全屏/竖屏窗口形态（250ms 防抖，异步执行不阻塞 TouchReader）。
            ControlMsg.SET_LIVE_DISPLAY_SCALING -> {
                val msg = try {
                    LiveDisplayScalingMessage.decode(f.payload)
                } catch (e: Exception) {
                    PipeLog.err("SET_LIVE_DISPLAY_SCALING: decode failed: ${e.message}")
                    return
                }
                if (tryAcquireLiveScalingDebounce()) {
                    submitBlockingCommand("SET_LIVE_DISPLAY_SCALING") { applyLiveDisplayScaling(msg) }
                } else {
                    PipeLog.log("SET_LIVE_DISPLAY_SCALING: debounced within ${LIVE_SCALING_DEBOUNCE_MS}ms")
                }
            }
        }
    }

    /**
     * 停止阻塞控制命令的串行执行器。
     * 在 `PipelineServer` 收尾关闭 shell 之前调用，丢弃未执行的排队命令并中断进行中的任务，
     * 避免后台 `LAUNCH_APP` / `APP_INFO` 与收尾或已关闭的 shell 竞态。
     */
    fun shutdown() {
        (commandExecutor as? ExecutorService)?.shutdownNow()
    }

    private fun submitBlockingCommand(label: String, task: () -> Unit) {
        try {
            commandExecutor.execute {
                try {
                    task()
                } catch (e: Throwable) {
                    if (e is InterruptedException) Thread.currentThread().interrupt()
                    PipeLog.err("$label: ${e.message}")
                }
            }
        } catch (_: RejectedExecutionException) {
            PipeLog.err("$label: dropped (command queue full or shut down)")
        }
    }

    private fun tryAcquireVoiceAssistDebounce(): Boolean = synchronized(voiceAssistLock) {
        val now = nanoTime()
        if (lastVoiceAssistAtNs != Long.MIN_VALUE && now - lastVoiceAssistAtNs < VOICE_ASSIST_DEBOUNCE_NS) {
            return false
        }
        lastVoiceAssistAtNs = now
        true
    }

    private fun tryAcquireLiveScalingDebounce(): Boolean = synchronized(liveScalingLock) {
        val now = nanoTime()
        if (lastLiveScalingAtNs != Long.MIN_VALUE && now - lastLiveScalingAtNs < LIVE_SCALING_DEBOUNCE_NS) {
            return false
        }
        lastLiveScalingAtNs = now
        true
    }

    /**
     * 在当前虚拟屏上实时执行 DPI 变更与/或前台任务窗口形态切换（全屏 vs 居中竖屏），不重建会话。
     */
    private fun applyLiveDisplayScaling(msg: LiveDisplayScalingMessage) {
        val id = displayId()
        if (id < 0) {
            PipeLog.log("SET_LIVE_DISPLAY_SCALING: ignored (virtual display not ready)")
            return
        }
        when {
            msg.dpi == LiveDisplayScalingMessage.DPI_AUTO -> {
                exec("wm density reset -d $id")
                PipeLog.log("SET_LIVE_DISPLAY_SCALING: reset DPI on display=$id")
            }
            msg.dpi > 0 -> {
                val clamped = clampLiveDpi(msg.dpi)
                exec("wm density $clamped -d $id")
                PipeLog.log("SET_LIVE_DISPLAY_SCALING: set DPI=$clamped on display=$id")
            }
        }
        if (msg.windowMode != DisplayWindowMode.UNCHANGED) {
            val sec = ActivityDumpParser.displaySection(execOut("dumpsys activity activities 2>/dev/null") ?: "", id)
            val topMatch = sec?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }
            val topPkg = topMatch?.groupValues?.get(1)?.substringBefore('/')?.takeIf { it.isNotEmpty() }
            val topTaskId = topMatch?.groupValues?.get(2)?.toIntOrNull()
            val targetPkg = msg.packageName.ifEmpty { topPkg.orEmpty() }
            val usePortrait = msg.windowMode == DisplayWindowMode.ADAPTIVE_PORTRAIT
            if (targetPkg.isNotEmpty()) {
                if (usePortrait) {
                    portraitPackages.add(targetPkg)
                } else {
                    portraitPackages.remove(targetPkg)
                }
            }
            if (topTaskId != null && topTaskId > 0) {
                resizeTaskForMode(topTaskId, id, portrait = usePortrait)
            } else {
                PipeLog.log("SET_LIVE_DISPLAY_SCALING: no top task on display=$id for mode=${msg.windowMode}")
            }
        }
    }

    internal fun isPortraitPackage(pkg: String): Boolean = pkg in portraitPackages

    private fun triggerVoiceAssist() {
        val primaryOut = execOut(VOICE_COMMAND_CMD)
        if (isUnresolvedAmStart(primaryOut)) {
            PipeLog.log("TRIGGER_VOICE_ASSIST: VOICE_COMMAND unresolved ($primaryOut), falling back to ASSIST")
            execOut(ASSIST_COMMAND_CMD)
        } else {
            PipeLog.log("TRIGGER_VOICE_ASSIST: launched VOICE_COMMAND")
        }
    }

    private fun isUnresolvedAmStart(output: String?): Boolean =
        output.isNullOrBlank() ||
            output.contains("Error:", ignoreCase = true) ||
            output.contains("Unable to resolve", ignoreCase = true) ||
            output.contains("No Activity found", ignoreCase = true)

    private fun openAppInfo(safePkg: String) {
        val s = execOut("cmd package resolve-activity --brief -a android.settings.APPLICATION_DETAILS_SETTINGS com.android.settings")?.trim()
        if (!s.isNullOrEmpty()) {
            exec("am start --display ${displayId()} -n $s -d ${VdDeploy.shellQuote("package:$safePkg")}")
        } else {
            exec("am start --display ${displayId()} -a android.settings.APPLICATION_DETAILS_SETTINGS -d ${VdDeploy.shellQuote("package:$safePkg")}")
        }
    }

    private fun launchApp(pkg: String) {
        try {
            // S-02: pkg is peer-controlled (the car) and reaches `sh -c` as shell
            // UID. Validate the shape here as well as at the decoder, and
            // shell-quote every interpolation. The resolve-activity *output* is
            // validated as a component before it is used in `am start -n`.
            val safePkg = requirePackageName(pkg)
            val quotedPkg = VdDeploy.shellQuote(safePkg)
            PipeLog.log("launchApp: pkg=$safePkg display=${displayId()}")
            val raw = execOut("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $quotedPkg 2>/dev/null | tail -1")?.trim()
            // resolve-activity 失败时会返回 "No activity found" 之类的文本，不是组件名；
            // 只有形如 "pkg/activity" 且不含空格的输出才可信，否则回退到隐式 intent。
            val component = raw?.takeIf { it.contains('/') && !it.contains(' ') }
            val out = if (component != null) {
                val safeComponent = try {
                    requireComponentName(component)
                } catch (e: Exception) {
                    PipeLog.err("launchApp: rejecting non-component resolve output")
                    null
                }
                if (safeComponent != null) {
                    PipeLog.log("launchApp: resolved component=$safeComponent")
                    val o = execOut("am start --display ${displayId()} -n ${VdDeploy.shellQuote(safeComponent)}")
                    fillLaunchedApp(safePkg)
                    o
                } else {
                    null
                }
            } else {
                PipeLog.log("launchApp: resolve raw='${raw ?: "<null>"}' not a component — fallback to implicit intent")
                val o = execOut("am start --display ${displayId()} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $quotedPkg")
                fillLaunchedApp(safePkg)
                o
            }
            // 同步执行并记录 am start 的完整输出（成功是 "Starting: Intent ..."，失败会带 Error/Exception）
            PipeLog.log("launchApp: am start result='${out?.trim()?.replace(Regex("\\s+"), " ") ?: "<no output>"}'")
        } catch (e: Exception) {
            PipeLog.err("launch: ${e.message}")
        }
    }

    /** Ping the phone when the last VD activity finishes, so it can stop mirroring. */
    private fun checkStackEmpty() {
        if (!stackCheckInFlight.compareAndSet(false, true)) {
            PipeLog.log("checkStackEmpty: debounced (already in flight)")
            return
        }
        daemonThread("StackCheck") {
            try {
                Thread.sleep(300) // 等 keyevent 生效后再查询
                val id = displayId()
                val sec = ActivityDumpParser.displaySection(execOut("dumpsys activity activities 2>/dev/null") ?: "", id)
                val empty = sec == null || sec.lines().none { it.contains("Task{") }
                PipeLog.log("checkStackEmpty: display=$id empty=$empty")
                if (empty) {
                    notifyForegroundApp(null)
                    onStackEmpty()
                } else {
                    // issue #527：Back/Home 后按顶层组件更新前台包名；VD home（SELF_PACKAGE 的
                    // VirtualDisplayHomeActivity）视为无前台；解析不到顶层时保持上次结果不猜。
                    val topComponent = sec?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }?.groupValues?.get(1)
                    val topPackage = topComponent?.substringBefore('/')?.takeIf { it.isNotEmpty() }
                    when {
                        topPackage == null -> Unit
                        topPackage == SELF_PACKAGE -> notifyForegroundApp(null)
                        else -> notifyForegroundApp(topPackage)
                    }
                }
            } catch (e: Exception) {
                PipeLog.err("checkStackEmpty: ${e.message}")
            } finally {
                stackCheckInFlight.set(false)
            }
        }
    }

    /**
     * VD 内容持续纯黑时的显示自愈阶梯（issue #15）。
     * 委托给 [VdDisplayHealer] 统一执行。
     */
    private fun healDisplay() {
        healer.healDisplay()
    }

    /**
     * 会话建立后确认 VD 里真的有窗口（issue #17）。
     *
     * 现场证据（`dilinkauto-logs(10).zip`）：新建 VD 后 `am start --display N -a MAIN
     * -c HOME` 对已存在的 launcher 任务只做 bring-to-front（`Warning: Activity not
     * started, its current task has been brought to the front`），不会在 N 上建任务；
     * [moveTopApp] 又显式跳过 launcher / systemui / 自家控制端 —— 于是 display 段里
     * 连一个 `Task{` 都没有，编码器只能输出纯黑关键帧（`Pipeline: … tex=0 cb=0`），
     * 车机侧判定黑屏后反复重握手，用户看到的一直是黑屏；[healDisplay] 对"空段"按
     * 空栈语义直接返回，救不了它。
     *
     * 补救：把最近一次被镜像的应用迁回 VD —— `am start --display N --task <id> -n <cmp>`
     * 的跨 display 迁移能力已在实机验证（见 [quickSwitch]），目标选择沿用
     * [RecentsParser.pickQuickSwitchTarget]，因此不会把自家控制端搬进来（会踩
     * "no focused window" → ANR）。
     *
     * 不搬 launcher/home 任务：`type=home` 任务跨 display 迁移没有实机证据，VD 释放时
     * home task 的回收语义也不明确（有连 launcher 一起销毁的风险）。
     *
     * 同步执行（创建期命令本来就在同一线程串行）：沉降窗口 ≤500ms + 2 次 dumpsys +
     * 1 次 am start + 400ms 复查，远小于 30s 的 car accept 超时；失败只记日志，绝不阻塞会话。
     *
     * issue #111：没有可迁移的活任务时再降一级 —— 从 recents 的 `hasTask=false` 条目里
     * 挑白名单内的最近应用，用 `am start --display N -n <cmp>` 重新拉起（复用 [launchApp]
     * 的组件启动命令面与 [fillLaunchedApp] 的铺满链路），避免空 VD 首帧纯黑；白名单为空
     * 或没有可用条目时仍维持「黑屏待用户操作」。
     */
    fun ensureDisplayHasContent(id: Int) {
        if (id < 0) return
        try {
            val sec = ActivityDumpParser.displaySection(execOut("dumpsys activity activities 2>/dev/null") ?: "", id)
            if (sec != null && sec.contains("Task{") && ActivityDumpParser.isTopTaskVisible(sec)) {
                PipeLog.log("ensureContent: display=$id already has a visible task")
                return
            }
            // issue #202 C：新建 VD 后"暂时没有可见窗口"是正常过渡态（现场 display=6
            // 建屏后立刻判定无内容，几百毫秒后任务就能被拉回来）。先给一个沉降窗口，
            // 窗口内探到可见任务就直接返回 —— 不误报、也不再搬任务。
            // 上面已做过初始 dumpsys 检查，直接走沉降轮询避免零延迟重复探测。
            val settled = settleWindow.awaitContentAfterInitialCheck {
                val probe = ActivityDumpParser.displaySection(
                    execOut("dumpsys activity activities 2>/dev/null") ?: "",
                    id,
                )
                probe != null && ActivityDumpParser.isTopTaskVisible(probe)
            }
            if (settled) {
                PipeLog.log("ensureContent: display=$id became visible within the ${ContentSettleWindow.DEFAULT_SETTLE_MS}ms settle window — nothing to restore")
                return
            }
            val current = sec?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }?.groupValues?.get(2)?.toIntOrNull()
            // issue #111：一次 dumpsys 同时拿到活任务（建屏恢复用）与 hasTask=false 的
            // 历史条目（降级启动用）—— 降级只发生在下面 target == null 的分支。
            val recentsAll = execOut("dumpsys activity recents 2>/dev/null")
                ?.let { RecentsParser.parseAll(it) } ?: emptyList()
            val recents = recentsAll.filter { it.hasTask }
            // issue #21：建屏恢复属于系统替用户做的动作，只在车机白名单内挑选目标；
            // 白名单外的应用（银行/相册/Shizuku 管理器等）不得被拉到车机屏。
            val target = RecentsParser.pickQuickSwitchTarget(recents, current, SELF_PACKAGE, allowedPackages)
            PipeLog.log(
                "ensureContent: display=$id has no visible window (before='${ActivityDumpParser.summarizeDisplay(sec)}'), " +
                    "${recents.size} live tasks, allowlist=" +
                    (allowedPackages.size.takeIf { it > 0 }?.toString() ?: "<not handed down>") +
                    ", target=" +
                    (target?.let { "${it.packageName}#${it.taskId}" } ?: "<none>"),
            )
            if (target == null) {
                // issue #111（候选 1）：没有可迁移的活任务时，降级启动「最近用过、但当前
                // 没有活跃 task」的白名单应用（例如用户上次在车机上看过的高德）。只用
                // allowedPackages 白名单内的条目；白名单为空 / 没有该形态的条目时维持
                // 原行为（黑屏待用户操作）。启动失败只记日志，不 bad()、不阻塞会话。
                val fallback = RecentsParser.pickFallbackTarget(recentsAll, allowedPackages, SELF_PACKAGE)
                if (fallback == null) {
                    PipeLog.log("ensureContent: display=$id nothing to restore — first frames stay black until an app is launched")
                    return
                }
                PipeLog.log(
                    "ensureContent: display=$id fallback: launching recent allowlisted app " +
                        "${fallback.packageName} (Task ${fallback.taskId} hasTask=false) via am start -n ${fallback.component}",
                )
                val fbOut = execOut("am start --display $id -n ${VdDeploy.shellQuote(fallback.component)}")
                PipeLog.log(
                    "ensureContent: fallback am start -> " +
                        (fbOut?.trim()?.replace(Regex("\\s+"), " ")?.take(200) ?: "<no output>"),
                )
                // issue #527：降级启动的 fallback 应用即 VD 前台，立即上报（fillLaunchedApp 确认后仍会再报，去重）。
                notifyForegroundApp(fallback.packageName)
                // 铺满与层树复查复用 launchApp 的后台链路（异步，不阻塞建屏线程）。
                fillLaunchedApp(fallback.packageName)
                return
            }
            val out = execOut("am start --display $id --task ${target.taskId} -n ${VdDeploy.shellQuote(target.component)}")
            PipeLog.log("ensureContent: am start -> ${out?.trim()?.replace(Regex("\\s+"), " ")?.take(200) ?: "<no output>"}")
            sleepMs(VdDisplayHealer.HEAL_VERIFY_MS)
            val after = ActivityDumpParser.displaySection(execOut("dumpsys activity activities 2>/dev/null") ?: "", id)
            if (after != null && ActivityDumpParser.isTopTaskVisible(after)) {
                PipeLog.log("ensureContent: restored ${target.packageName} (Task ${target.taskId}) on display=$id")
                // issue #527：自愈恢复把目标任务拉回 VD 前台，上报该前台应用。
                notifyForegroundApp(target.packageName)
                resizeTaskForMode(target.taskId, id, portrait = isPortraitPackage(target.packageName))
            } else {
                PipeLog.err("ensureContent: ${target.packageName} did not become display $id's visible task (after='${ActivityDumpParser.summarizeDisplay(after)}')")
            }
        } catch (e: Exception) {
            PipeLog.err("ensureContent: ${e.message}")
        }
    }

    /**
     * 启动期虚拟屏任务准备（同步执行，供 `PipelineServer.bindAndAccept` 调用）：
     * 仅执行一次 `dumpsys activity activities`，只迁入物理屏 home 任务（issue #17）保证
     * VD 段里有 task，跳过启动期 400ms / 300ms 诊断 sleep 与冗余回读。
     *
     * issue #530：**不再**预搬物理屏顶层应用（旧实现额外调用
     * `moveTopAppFromDump(0, id, dump, probe = false)`）。预搬的当前前台应用会成为
     * VD 栈底「地板」：当用户在手机上切到车机正在显示的应用、系统把该 task 跨 display
     * 迁回 display 0 后，VD 顶层回落到这个无关旧应用，车机画面自动跳到别的应用。
     * VD 初始只保留 home/launcher，应用一律由车机 `LAUNCH_APP` /
     * [ensureDisplayHasContent] 白名单路径启动。
     *
     * @param id 目标虚拟屏 displayId。
     */
    fun prepareStartupDisplay(id: Int) {
        if (id < 0) return
        val api = sdkInt()
        if (api < 29) {
            PipeLog.log("homeTask: skipped, am display move-stack requires API 29")
            return
        }
        val dump = execOut("dumpsys activity activities 2>/dev/null")
        if (dump != null) {
            ensureHomeTaskFromDump(id, dump, verify = false)
        }
    }

    /**
     * issue #17：新建 VD 之后，把物理屏的 home 任务整条迁进 VD，保证 display 段里有 task。
     *
     * 现场证据：`am start --display N -a MAIN -c HOME` 对**已存在**的 launcher 任务只做
     * bring-to-front（`Warning: Activity not started, its current task has been brought to
     * the front`），不会在 N 上建任务；[moveTopApp] 又显式跳过 launcher —— 于是 Display #N
     * 段里连一个 `Task{` 都没有，编码器只能出纯黑帧（`Pipeline: … tex=0`），车机侧
     * `[BLACK] rendered=0`。
     *
     * 与 [ensureDisplayHasContent] 分工：这里只搬 home 任务，不改 [moveTopApp] 的
     * 「跳过 launcher/systemui/自家 App」语义，也不挑 recents。
     *
     * 认任务的两条路：先按 `type=home`（[ActivityDumpParser.homeTaskId]），认不出再用
     * `resolve-activity` 解析出的 launcher 包名按 `A=` 兜底（[ActivityDumpParser.taskIdByPackage]）。
     *
     * 同步执行（创建期命令本来就串行）：
     * 独立调用保持 1 次 dumpsys + 1 次 move-stack + 400ms 复查；启动协调路径（[prepareStartupDisplay]）
     * 复用共享 dump 并跳过诊断 sleep 与二次回读。失败只记日志，绝不阻塞会话。
     */
    fun ensureHomeTaskInDisplay(id: Int) {
        if (id < 0) return
        val api = sdkInt()
        if (api < 29) {
            PipeLog.log("homeTask: skipped, am display move-stack requires API 29")
            return
        }
        try {
            val dump = execOut("dumpsys activity activities 2>/dev/null") ?: ""
            ensureHomeTaskFromDump(id, dump, verify = true)
        } catch (e: Throwable) {
            // issue #256：类初始化/链接错误是 Error 而不是 Exception，必须一起兜住，
            // 否则会把建屏线程带死（本方法契约是「失败只记日志」）。
            PipeLog.err("homeTask: ${e.message}")
        }
    }

    private fun ensureHomeTaskFromDump(id: Int, dump: String, verify: Boolean) {
        try {
            val target = ActivityDumpParser.displaySection(dump, id)
            if (target != null && target.contains("Task{")) {
                PipeLog.log("homeTask: display=$id already has a task")
                return
            }
            val zero = ActivityDumpParser.displaySection(dump, 0) ?: ""
            val homeId = ActivityDumpParser.homeTaskId(zero)
                ?: launcherPackage()?.let { ActivityDumpParser.taskIdByPackage(zero, it) }
            if (homeId == null) {
                PipeLog.log("homeTask: no home task on display 0")
            } else {
                exec("am display move-stack $homeId $id")
                verifyMovedHomeTask(homeId, id, verify)
            }
        } catch (e: Throwable) {
            PipeLog.err("homeTask: ${e.message}")
        }
    }

    private fun verifyMovedHomeTask(homeId: Int, id: Int, verify: Boolean) {
        if (verify) {
            sleepMs(HOME_TASK_VERIFY_MS)
            val afterDump = execOut("dumpsys activity activities 2>/dev/null") ?: ""
            val after = ActivityDumpParser.displaySection(afterDump, id)
            val ok = after != null && after.contains("Task{")
            PipeLog.log("homeTask: moved task=$homeId display=$id ok=$ok")
        } else {
            PipeLog.log("homeTask: moved task=$homeId display=$id (startup verify skipped)")
        }
    }

    /**
     * `cmd package resolve-activity --brief` 的 home 解析结果里的 launcher 包名。
     *
     * 输出末行形如 `com.android.launcher3/.uioverrides.QuickstepLauncher`；
     * 部分 ROM 把 `priority=0 … ` 前缀混在同一行，因此取最后一个空白分隔的 token
     * 再截 `/` 前段。
     */
    private fun launcherPackage(): String? {
        val out = execOut(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null",
        )
        val line = out?.lineSequence()?.map { it.trim() }?.lastOrNull { it.contains('/') } ?: return null
        return line.substringAfterLast(' ')
            .substringBefore('/')
            .takeIf { it.isNotEmpty() && !it.contains(' ') && !it.contains(':') }
    }

    /**
     * 「最近」= 快速切换到上一个任务（2026-10-10 用户拍板的语义）。
     *
     * 不用 `input -d N keyevent 187`：AOSP 的系统 recents 硬编码作用于默认显示器
     * —— `-d N` 注入的 APP_SWITCH 实测只会 toggle **物理屏**的最近任务（搅乱用户
     * 正在用的物理屏），对 VD 完全无效；系统也没有 per-display recents 的 shell
     * 接口（`wm shell` 无相关命令、Launcher 的 RecentsActivity 未导出）。
     *
     * 替代实现：`dumpsys activity recents` 选「最近活跃、非当前 VD 顶层、非自家
     * 控制端」的任务 → `am start --display N --task <id> -n <cmp>` 拉到 VD 前台
     * —— 实测该命令可把任务从任意 display 迁移过来，语义与「双击 recents 快速
     * 切换」一致。整段异步（两个 dumpsys 各几百毫秒），绝不阻塞 TouchReader。
     */
    private fun quickSwitch() {
        daemonThread("QuickSwitch") {
            try {
                val id = displayId()
                val recents = execOut("dumpsys activity recents 2>/dev/null")
                    ?.let { RecentsParser.parse(it) } ?: emptyList()
                val activities = execOut("dumpsys activity activities 2>/dev/null")
                val current = activities?.let { ActivityDumpParser.displaySection(it, id) }
                    ?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }?.groupValues?.get(2)?.toIntOrNull()
                val target = RecentsParser.pickQuickSwitchTarget(recents, current, SELF_PACKAGE, allowedPackages)
                PipeLog.log(
                    "quickSwitch: ${recents.size} live tasks, current=$current, target=" +
                        (target?.let { "${it.packageName}#${it.taskId}" } ?: "<none>"),
                )
                if (target != null) {
                    val out = execOut("am start --display $id --task ${target.taskId} -n ${VdDeploy.shellQuote(target.component)}")
                    PipeLog.log("quickSwitch: am start -> ${out?.trim()?.replace(Regex("\\s+"), " ")?.take(200) ?: "<no output>"}")
                    // issue #527：快速切换目标是明确的前台应用，立即上报。
                    notifyForegroundApp(target.packageName)
                    // 旧会话遗留的小窗任务切回前台时按已记录形态铺满或居中竖屏（新任务由 launchApp 处理）。
                    resizeTaskForMode(target.taskId, id, portrait = isPortraitPackage(target.packageName))
                    // 跨 display 迁移 + resize 同样是脱同步的触发形态（issue #19）。
                    recheckLayersAfterFill()
                }
            } catch (e: Exception) {
                PipeLog.err("quickSwitch: ${e.message}")
            }
        }
    }

    /**
     * VD 上的 app 默认落成 freeform 小窗（2026-10-10 实机：启动参数
     * `--windowingMode 1` 被框架忽略，任务仍 `mode=freeform`、bounds 只有
     * 853,51-1487,1220），铺满 VD 的可靠做法是启动后
     * `am task resize <taskId> 0 0 <W> <H>` —— 实测窗口铺满 0,0-2340,1316。
     *
     * 目标 task 取自 `dumpsys activity activities` display 段的**首个
     * ActivityRecord**（= 该段顶层任务的顶层 activity），并要求其组件以刚启动
     * 的包名开头 —— 启动是异步的，轮询至多 [FILL_RETRIES] 次；顶层还是旧 app
     * 时不会被误改（这正是「按包名在整个段里搜」会踩的坑：同包旧任务会先被搜到）。
     *
     * 全程后台线程（dumpsys + resize 合计数百毫秒，绝不阻塞 TouchReader）。
     * 失败只记日志 —— 窗口小不是错误，不值得惊动车机。
     */
    private fun fillLaunchedApp(pkg: String) {
        daemonThread("FillDisplay") {
            try {
                val id = displayId()
                if (id >= 0) {
                    var taskId: Int? = null
                    var attempts = 0
                    while (attempts < FILL_RETRIES) {
                        attempts++
                        val sec = ActivityDumpParser.displaySection(execOut("dumpsys activity activities 2>/dev/null") ?: "", id)
                        val m = sec?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }
                        val comp = m?.groupValues?.get(1)
                        if (comp != null && comp.startsWith("$pkg/")) {
                            taskId = m.groupValues[2].toIntOrNull()
                            break
                        }
                        Thread.sleep(FILL_POLL_MS)
                    }
                    if (taskId == null) {
                        PipeLog.log("launchApp: fill skipped — '$pkg' never became display $id's top task")
                    } else {
                        // issue #527：顶层已确认是刚启动的包，上报真实前台（供车机隐藏快捷入口）。
                        notifyForegroundApp(pkg)
                        resizeTaskForMode(taskId, id, portrait = isPortraitPackage(pkg))
                        // issue #19：DTA 被踢出层树就发生在这次 resize 之后约 1.6s
                        // （创建期那次检查必然读到健康），所以 fill 完必须再查一次。
                        recheckLayersAfterFill()
                    }
                }
            } catch (e: Exception) {
                PipeLog.err("launchApp fill: ${e.message}")
            }
        }
    }

    /**
     * resize 一个 task 铺满 display：`am task resize <taskId> 0 0 <W> <H>`，
     * 尺寸取 `wm size -d <id>` 的首个 `WxH`（实机输出 "Physical size: 2340x1316"）。
     * 只对 freeform 任务生效；非 resizeable / 非 freeform 任务上 am 会打印
     * 错误并返回 —— best-effort，仅记日志。也用于 [quickSwitch]。
     *
     * @param dims issue #199：调用方已读到的目标屏尺寸（批量搬迁只读一次 `wm size -d`）。
     *   为 null 时按老行为自己读一次。
     */
    private fun fillTask(taskId: Int, id: Int, dims: Pair<Int, Int>? = null) {
        val size = if (dims == null) execOut("wm size -d $id 2>/dev/null") else null
        val parsed = dims ?: ActivityDumpParser.parseWmSize(size)
        val w = parsed?.first
        val h = parsed?.second
        if (taskId <= 0 || w == null || h == null) {
            PipeLog.log("fill: skipping task $taskId (display $id size='${size?.trim() ?: "<null>"}')")
            return
        }
        val out = execOut("am task resize $taskId 0 0 $w $h")
        PipeLog.log("fill: task $taskId -> 0,0-$w,$h out='${out?.trim()?.replace(Regex("\\s+"), " ")?.take(120) ?: "<no output>"}'")
    }

    /**
     * 按目标窗口形态（全屏或居中竖屏）调整 task 边界；虚拟屏为竖屏时自动退回全屏。
     */
    private fun resizeTaskForMode(
        taskId: Int,
        id: Int,
        portrait: Boolean,
        dims: Pair<Int, Int>? = null,
    ) {
        if (!portrait) {
            fillTask(taskId, id, dims)
            return
        }
        val size = if (dims == null) execOut("wm size -d $id 2>/dev/null") else null
        val parsed = dims ?: ActivityDumpParser.parseWmSize(size)
        val w = parsed?.first
        val h = parsed?.second
        if (taskId <= 0 || w == null || h == null) {
            PipeLog.log("portrait resize: skipping task $taskId (display $id size='${size?.trim() ?: "<null>"}')")
            return
        }
        val bounds = computePortraitBounds(w, h)
        val out = execOut("am task resize $taskId ${bounds.joinToString(" ")}")
        PipeLog.log(
            "portrait resize: task $taskId -> ${bounds.joinToString(",")} " +
                "out='${out?.trim()?.replace(Regex("\\s+"), " ")?.take(120) ?: "<no output>"}'",
        )
    }

    /**
     * `fill` 之后延迟复查一次 SF 层树（issue #19）。
     *
     * 为什么不能紧跟着查：实车证据是 `am task resize` 之后**约 1.6s** 才看到
     * `DefaultTaskDisplayArea` 被挪到根的 `Offscreen Hierarchy` 下。立刻查会读到
     * 脱同步之前的状态（健康）→ 判定"无需修复"，正好漏掉这次故障。
     *
     * 为什么挂在 fill 之后而不是帧循环轮询（候选 B）：健康会话不必持续付出
     * dumpsys 开销；fill 是已确认的唯一触发点（创建期检查由
     * `PipelineServer` 建屏后那次覆盖）。
     *
     * 全程在当前后台线程（"FillDisplay"/"QuickSwitch"）里跑，绝不阻塞 TouchReader。
     * 健康设备上 [repairLayerTree] 只做一次 dumpsys 就返回；只有在真的孤立时才
     * 会做旋转往返（最多 2 轮 × 3s）。
     */
    private fun recheckLayersAfterFill() {
        if (!layerRecheckInFlight.compareAndSet(false, true)) {
            PipeLog.log("layer recheck: already in flight, skip")
            return
        }
        try {
            Thread.sleep(LAYER_RECHECK_DELAY_MS)
            repairLayerTree()
        } catch (e: Exception) {
            PipeLog.err("layer recheck: ${e.message}")
        } finally {
            layerRecheckInFlight.set(false)
        }
    }

    /**
     * @param probe issue #199：是否紧跟着回读一次目标 task 的配置（`[teardown-move]` 日志）。
     *   teardown 里由 [moveAllTasksToDisplay] 用**一次** dumpsys 统一回读，这里传 `false`
     *   可省掉 300ms 沉降 + 一次整份 dumpsys（现场 `apps-moved` 单步 3079ms 的主因之一）。
     * @return issue #220：实际发出 `move-stack` 的 task id；没搬（无顶层 / 跳过自家 /
     *   launcher / systemui）或命令失败时为 null。teardown 把它交给
     *   [moveAllTasksToDisplay] 的 `skipTasks` 去重 —— `am display move-stack` 是异步入队的，
     *   紧接着读到的 dumpsys 仍是迁移前快照，不去重就会把同一个 task 再搬一次并必报
     *   `Trying to move rootTask … to its current taskDisplayArea`。
     */
    fun moveTopApp(fromDisplay: Int, toDisplay: Int, probe: Boolean = true): Int? {
        if (fromDisplay < 0 || toDisplay < 0) return null
        // `am display move-stack` was added in API 29 (Android 10). On API 26-28 the
        // subcommand is absent — am prints a usage error and exits non-zero. Skip the
        // whole feature on older levels so the foreground app is left in place rather
        // than a silent shell failure masking as success.
        val api = sdkInt()
        if (api < 29) {
            PipeLog.log("moveTopApp: skipping, am display move-stack requires API 29 (current $api)")
            return null
        }
        return try {
            val dump = execOut("dumpsys activity activities 2>/dev/null") ?: return null
            moveTopAppFromDump(fromDisplay, toDisplay, dump, probe)
        } catch (e: Exception) {
            PipeLog.err("Failed to move app: ${e.message}")
            null
        }
    }

    private fun moveTopAppFromDump(
        fromDisplay: Int,
        toDisplay: Int,
        dump: String,
        probe: Boolean,
    ): Int? {
        val sec = ActivityDumpParser.displaySection(dump, fromDisplay)
        if (sec == null) {
            PipeLog.log("moveTopApp: no 'Display #$fromDisplay' section found, skip")
            return null
        }
        val match = ActivityDumpParser.TOP_ACTIVITY_RE.find(sec)
        val topComponent = match?.groupValues?.get(1)
        val taskId = match?.groupValues?.get(2)
        // 跳过自家控制端、launcher 与 systemui（见 moveTopApp 注释）
        val isSelf = topComponent != null && topComponent.startsWith("$SELF_PACKAGE/")
        return if (!shouldSkipTopApp(topComponent, taskId, isSelf)) {
            PipeLog.log("Moving app $topComponent (Task $taskId) from display $fromDisplay to $toDisplay")
            exec("am display move-stack $taskId $toDisplay")
            val parsedId = taskId?.toIntOrNull()
            if (probe) logMovedTaskConfig(parsedId, toDisplay)
            parsedId
        } else {
            PipeLog.log("moveTopApp: nothing to move (top=${topComponent ?: "<none>"}, task=${taskId ?: "-"}, self=$isSelf)")
            null
        }
    }

    private fun shouldSkipTopApp(topComponent: String?, taskId: String?, isSelf: Boolean): Boolean =
        topComponent == null ||
            taskId == null ||
            topComponent.contains("launcher", true) ||
            topComponent.contains("systemui", true) ||
            isSelf

    /**
     * issue #48：cleanup 时把 VD 上**所有** task 搬回物理屏，并在目标屏重算 bounds。
     *
     * 只搬顶层会留下 quickSwitch 历史任务（xhs/bilibili/...）：VD 释放后框架把它们
     * 挪到 display 0，但 task 的 `mGlobalConfig` 仍是 VD 的 density/bounds
     * （2026-11-13 实机：xhs `271dpi / Rect(718,0-1356,1020)`）。这里按段内 task id
     * 逐个 `am display move-stack`，再 `am task resize` 到物理屏尺寸；`fillTask`
     * 复用 `wm size -d <to>`，因此不需要另写一套尺寸解析。
     *
     * issue #199（A：把单步压到百毫秒级）：原来每个 task 各付一次「300ms 沉降 + 整份
     * `dumpsys activity activities`」，耗时随残留 task 数线性膨胀（2026-11-16 现场 3 个
     * task = 3079ms，4 个 task 直接把 18 步收尾顶穿）。现在固定成：1 次取列表 dumpsys
     * → 逐条 move-stack → **1 次**沉降 → **1 次** `wm size -d` → 逐 task resize
     * → **1 次** dumpsys 批量回读。
     *
     * @param budgetMs 本步软预算：到点立刻放弃剩余动作，并通过 [onPending] 交回还没搬回
     *   的 task id（日志里能直接看到卡在哪一段、还剩哪些 task）。
     * @param skipTasks issue #220：调用方已经搬走的 task id（teardown 传入 [moveTopApp] 的
     *   返回值）。`am display move-stack` 异步入队，紧接着读到的 dumpsys 仍是迁移前快照，
     *   不去重就会把同一个 task 再搬一次并必报 "current taskDisplayArea"。
     * @param onPending 剩余 task id 回调（跑完时回调空列表）。
     * @return true 表示全部 task 都走了 move + resize + 回读。
     */
    fun moveAllTasksToDisplay(
        fromDisplay: Int,
        toDisplay: Int,
        budgetMs: Long = TEARDOWN_PROBE_DELAY_MS * 4,
        skipTasks: Set<Int> = emptySet(),
        onPending: (List<Int>) -> Unit = {},
    ): Boolean {
        if (fromDisplay < 0 || toDisplay < 0 || fromDisplay == toDisplay) return true
        val startedAt = System.nanoTime()
        val elapsedMs = { (System.nanoTime() - startedAt) / 1_000_000 }
        fun bail(stage: String, pending: List<Int>): Boolean {
            PipeLog.err(
                "[teardown-move-all] budget exceeded at $stage (${elapsedMs()}ms > ${budgetMs}ms) — " +
                    "remainingTasks=${pending.joinToString(prefix = "[", postfix = "]")}",
            )
            onPending(pending)
            return false
        }
        val api = sdkInt()
        if (api < 29) {
            PipeLog.log("moveAllTasks: skipping, am display move-stack requires API 29 (current $api)")
            onPending(emptyList())
            return true
        }
        try {
            val dump = execOut("dumpsys activity activities 2>/dev/null") ?: return false
            // issue #258：home root task 归系统所有 —— VD 里这条（#17 从物理屏迁入）不能
            // 当普通 task 搬回去。物理屏的 home root task 已由系统重建（现场 #942），
            // 再搬 #940 必然触发
            // `addRootTaskReferenceIfNeeded: root home task=…#942 already exist … rootTask=…#940`，
            // 白占 apps-moved 步预算，还会把收尾拖到被 watchdog halt。
            val section = ActivityDumpParser.displaySection(dump, fromDisplay)
            // issue #258 实测补充：home 根任务下面还挂着 `type=home` 的子任务（#946 rootTaskId=945），
            // 子任务不是 root task，`move-stack` 会报 `Unknown rootTaskId`。整棵 home 树一起跳过。
            val homeIds = section?.let { ActivityDumpParser.homeTaskIds(it) }.orEmpty()
            // 只认行首 `* Task{` 且不带 rootTaskId 的 root task：ActivityRecord 引用（t<id>）可能属于别的屏。
            val candidates = section?.let { ActivityDumpParser.rootTaskIds(it) }.orEmpty()
            // 已经在目标屏上的任务不再搬（`am display move-stack` 是异步的，快照可能滞后）。
            val displayOf = ActivityDumpParser.taskDisplays(dump)
            val tasks = candidates.filterNot {
                it in homeIds || it in skipTasks || displayOf[it] == toDisplay
            }
            val skipped = candidates.filter { it !in tasks }
            if (skipped.isNotEmpty()) {
                PipeLog.log(
                    "[teardown-move-all] skipping tasks=${skipped.joinToString(prefix = "[", postfix = "]")} " +
                        "home=${homeIds.joinToString(prefix = "[", postfix = "]")} " +
                        "alreadyMoved=${skipTasks.joinToString(prefix = "[", postfix = "]")}",
                )
            }
            if (tasks.isEmpty()) {
                PipeLog.log("[teardown-move-all] display=$fromDisplay has no movable tasks, nothing to move")
                onPending(emptyList())
                return true
            }
            PipeLog.log(
                "[teardown-move-all] from=$fromDisplay to=$toDisplay tasks=" +
                    tasks.joinToString(prefix = "[", postfix = "]"),
            )
            for (taskId in tasks) {
                exec("am display move-stack $taskId $toDisplay")
                PipeLog.log("[teardown-move-all] move task=$taskId")
            }
            if (elapsedMs() > budgetMs) return bail("move", tasks)
            // issue #199：一次沉降窗口覆盖**全部** move（原来每 task 各等一次 300ms）。
            Thread.sleep(TEARDOWN_PROBE_DELAY_MS)
            if (elapsedMs() > budgetMs) return bail("settle", tasks)
            // 目标屏尺寸只读一次（原来每 task 一次 `wm size -d`）。
            val dims = ActivityDumpParser.parseWmSize(execOut("wm size -d $toDisplay 2>/dev/null"))
            val resized = mutableListOf<Int>()
            for (taskId in tasks) {
                if (elapsedMs() > budgetMs) return bail("resize", tasks.filterNot { it in resized })
                fillTask(taskId, toDisplay, dims)
                resized += taskId
            }
            // 一次 dumpsys 批量回读（原来每 task 一次 dumpsys + 一次 300ms 沉降）。
            val after = execOut("dumpsys activity activities 2>/dev/null")
            for (taskId in tasks) logTaskConfig(after, taskId, toDisplay)
            onPending(emptyList())
            return true
        } catch (e: Exception) {
            PipeLog.err("[teardown-move-all] failed: ${e.message}")
            onPending(emptyList())
            return false
        }
    }

    /**
     * issue #48 取证：`move-stack` 之后回读目标 task 的 `displayId / bounds /
     * compat / windowMode / densityDpi`，只落一条 `[teardown-move]` 日志。
     *
     * issue #238：`compat=` 只打 ActivityRecord 的 screen-compat 标志（`compat={560dpi}`，
     * 读不到记 `<unknown>`）；窗口模式单独落 `windowMode=`。此前 `compat=` 下打的是
     * `winConfig` 的 `mWindowingMode`（恒 `fullscreen`），与标签名不符。
     *
     * `am display move-stack` 是异步入队的（这里是 fire-and-forget 的 `exec`），
     * 立刻 `dumpsys` 会读到迁移前的状态，所以先等一个很短的时间再读。任何字段
     * 在当前 ROM 的 dump 里读不到都记 `<unknown>`，不猜测。探测本身也不改任何
     * 状态：读失败只记日志，[moveTopApp] 的流程照旧返回。
     */
    private fun logMovedTaskConfig(taskId: Int?, toDisplay: Int) {
        if (taskId == null || taskId <= 0) return
        try {
            sleepMs(TEARDOWN_PROBE_DELAY_MS)
            logTaskConfig(execOut("dumpsys activity activities 2>/dev/null"), taskId, toDisplay)
        } catch (e: Exception) {
            PipeLog.err("[teardown-move] task=$taskId probe failed: ${e.message}")
        }
    }

    /**
     * issue #199：从**已经读到的一份** dumpsys 里落 `[teardown-move]`（批量路径用）。
     *
     * 与 [logMovedTaskConfig] 的唯一区别：不自己 sleep、不自己执行 dumpsys —— 批量搬迁
     * 用「一次沉降 + 一次 dumpsys」覆盖所有 task。日志格式逐字保持一致。
     */
    private fun logTaskConfig(dump: String?, taskId: Int, toDisplay: Int) {
        TeardownTaskRelocator.logTaskConfig(dump, taskId, toDisplay)
    }

    internal fun relocateVirtualDisplayTasks(
        fromDisplay: Int,
        toDisplay: Int,
        budgetMs: Long = TEARDOWN_PROBE_DELAY_MS * 4,
        onPending: (List<Int>) -> Unit = {},
    ): TeardownRelocationResult = TeardownTaskRelocator.relocate(
        fromDisplay = fromDisplay,
        toDisplay = toDisplay,
        budgetMs = budgetMs,
        onPending = onPending,
        hooks = TeardownTaskRelocator.Hooks(
            selfPackage = SELF_PACKAGE,
            settleDelayMs = TEARDOWN_PROBE_DELAY_MS,
            exec = exec,
            execOut = execOut,
            sdkInt = sdkInt,
            sleepMs = sleepMs,
            nanoTime = nanoTime,
            shouldSkipTopApp = ::shouldSkipTopApp,
            fillTask = ::fillTask,
            logTaskConfig = ::logTaskConfig,
        ),
    )

    /**
     * issue #48 取证：cleanup 时打一行物理屏与 VD 残留任务的快照。
     * 若调用方已传入 [activitiesDump]（如 [relocateVirtualDisplayTasks] 的后置/前置快照），
     * 则直接复用而不再重复执行 `dumpsys activity activities`。
     */
    fun logTeardownDisplaySnapshot(vdDisplayId: Int, activitiesDump: String? = null) {
        TeardownTaskRelocator.logDisplaySnapshot(vdDisplayId, activitiesDump, execOut)
    }

    internal companion object {
        /**
         * 手机控制端包名，从跨模块常量派生（见 [AppTargets] 的说明：applicationId
         * 变更时集中在这里改，不在各模块散落硬编码）。[moveTopApp] 用它跳过
         * 把控制端自身搬进 VD —— 理由见那段的注释。[quickSwitch] 用它跳过
         * 把「切换目标」选成控制端自身。
         */
        private val SELF_PACKAGE = AppTargets.PHONE_MAIN_ACTIVITY.substringBefore('/')

        /**
         * 「铺满 VD」的轮询预算：8 × 300ms ≈ 2.4s，覆盖 am start 的异步落地
         * （见 [fillLaunchedApp]）。
         */
        private const val FILL_RETRIES = 8
        private const val FILL_POLL_MS = 300L

        /**
         * issue #48：`am display move-stack` 是异步入队的，回读前等一个很短的时间；
         * 300ms 与其它复查点同量级，不改变清理流程。
         */
        private const val TEARDOWN_PROBE_DELAY_MS = 300L

        /**
         * [recheckLayersAfterFill] 的等待：实车是 `am task resize` 之后约 1.6s 才
         * 观察到 DTA 被踢出层树（issue #19），1.5s 会早于故障发生，取 1.8s 留余量。
         */
        private const val LAYER_RECHECK_DELAY_MS = 1_800L

        /**
         * issue #17：`am display move-stack` 是异步入队的，把 home 任务搬进 VD 后
         * 等 400ms 再回读，避免读到迁移前的 display 段。
         */
        private const val HOME_TASK_VERIFY_MS = 400L

        /**
         * 阻塞控制命令（`LAUNCH_APP` / `APP_INFO`）有界队列上限：防止子进程挂起时
         * 队列无限膨胀；超出上限的请求直接记日志丢弃。
         */
        const val BLOCKING_COMMAND_QUEUE_CAPACITY = 16

        /** 方向盘语音键防抖窗口：500ms 内重复帧丢弃，避免连续拉起多次语音助手。 */
        const val VOICE_ASSIST_DEBOUNCE_MS = 500L
        private const val VOICE_ASSIST_DEBOUNCE_NS = VOICE_ASSIST_DEBOUNCE_MS * 1_000_000L

        /** 实时显示缩放防抖窗口：250ms 内合并连续点击，避免频繁触发系统配置重载。 */
        const val LIVE_SCALING_DEBOUNCE_MS = 250L
        private const val LIVE_SCALING_DEBOUNCE_NS = LIVE_SCALING_DEBOUNCE_MS * 1_000_000L
        private const val PORTRAIT_ASPECT_NUMERATOR = 9
        private const val PORTRAIT_ASPECT_DENOMINATOR = 16

        /** 将实时 DPI 夹紧到协议允许区间 [120, 480]。 */
        internal fun clampLiveDpi(dpi: Int): Int =
            dpi.coerceIn(LiveDisplayScalingMessage.MIN_DPI, LiveDisplayScalingMessage.MAX_DPI)

        /**
         * 计算居中 9:16 竖屏窗口边界 `[left, top, right, bottom]`。
         * 若当前显示本身为竖屏或正方形（`displayWidth <= displayHeight`），直接返回全屏边界。
         */
        internal fun computePortraitBounds(displayWidth: Int, displayHeight: Int): IntArray {
            if (displayWidth <= 0 || displayHeight <= 0) return intArrayOf(0, 0, 0, 0)
            return if (displayWidth <= displayHeight) {
                intArrayOf(0, 0, displayWidth, displayHeight)
            } else {
                val portraitWidth = (displayHeight * PORTRAIT_ASPECT_NUMERATOR / PORTRAIT_ASPECT_DENOMINATOR)
                    .coerceIn(1, displayWidth)
                val left = (displayWidth - portraitWidth) / 2
                val right = (left + portraitWidth).coerceAtMost(displayWidth)
                intArrayOf(left, 0, right, displayHeight)
            }
        }
        private const val VOICE_COMMAND_CMD = "am start -a android.intent.action.VOICE_COMMAND"
        private const val ASSIST_COMMAND_CMD = "am start -a android.intent.action.ASSIST"

        fun createBlockingCommandExecutor(
            queueCapacity: Int = BLOCKING_COMMAND_QUEUE_CAPACITY,
        ): ExecutorService = ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(queueCapacity),
            ThreadFactory { runnable ->
                Thread(runnable, "CarCmdWorker").apply { isDaemon = true }
            },
            ThreadPoolExecutor.AbortPolicy(),
        )
    }
}
