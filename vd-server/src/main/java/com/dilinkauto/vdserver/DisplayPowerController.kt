package com.dilinkauto.vdserver

import com.dilinkauto.protocol.ImeRestore
import com.dilinkauto.protocol.ShellVerdict
import com.dilinkauto.protocol.TextInput
import java.io.OutputStream

/**
 * Powers the phone's physical display on/off and configures the IME policy on
 * the VirtualDisplay, via reflection into the framework's DisplayControl class
 * (shell-only; the VD server runs as shell via app_process).
 *
 * Also persists and restores the original IME so the VD's linkpc IME doesn't
 * outlive the session. The IME-restore path is used by [PipelineServer.cleanup].
 *
 * Extracted from [PipelineServer] to keep display/IME framework reflection
 * out of the pipeline body.
 */
internal class DisplayPowerController(
    private val shellProvider: () -> OutputStream?,
    private val execShellOutput: (String) -> String?,
    private val logErr: (String) -> Unit,
    /**
     * 反射调用（`DisplayControl.setDisplayPowerMode`）的注入口，**仅供单测**记录调用序列：
     * `true` = 反射成功（[DisplayControlCall.Ok]）；`false` = 本 ROM 反射能力不可用
     * （[DisplayControlCall.Unavailable]，按进程缓存）。生产为 null，走 [applyDisplayControlPower]。
     */
    private val reflectionPowerOverride: ((Boolean) -> Boolean)? = null,
    /** `screen_off_timeout` 原值存档（跨进程；见 [TimeoutSnapshotFile]，2026-10-17 S19 实证新增）。 */
    private val snapshotFile: TimeoutSnapshotFile = TimeoutSnapshotFile(),
    /** 原默认 IME 的跨进程存档（issue #337；kill 路径下恢复用户输入法）。 */
    private val imeSnapshotFile: ImeSnapshotFile = ImeSnapshotFile(),
) {
    /** 已解析的 `DisplayControl` 类；null = 尚未成功解析（issue #538）。 */
    private var displayControlClass: Class<*>? = null

    /**
     * `DisplayControl` 类解析的注入口，**仅供单测**注入假类，端到端验证真实反射路径的异常分类
     * （如 `getPhysicalDisplayIds()` 抛 `UnsatisfiedLinkError`，issue #538 538-a）；null 时走
     * [resolveDisplayControlClass]。做成属性而非构造参数：构造参数已达 detekt
     * `LongParameterList` 阈值，且它只给单测用。
     */
    internal var displayControlClassProviderForTest: (() -> Class<*>?)? = null

    /**
     * `DisplayControl` 反射能力在本进程内的结论（issue #538 538-a）：null = 未探测。
     *
     * vd-server 一进程一会话（`PipelineServer.kt:435` 每个进程只 new 一个 `PipelineServer`，
     * `PipelineServer.kt:222` 只建一个本类实例），所以结论缓存在实例字段上即进程级。
     * 只有不可恢复的能力缺失（类 / 方法 / native 符号不存在）才记为
     * [DisplayControlCapability.UNAVAILABLE]：之后 [reflectPower] 直接返回 false 走既有 shell
     * 降级，不再反射、不再每次刷 `InvocationTargetException` 栈。
     */
    @Volatile
    private var displayControlCapability: DisplayControlCapability? = null

    /** `cmd display help` 的能力：null = 未探测；见 [powerResetCapability]。 */
    private var powerResetCapabilityCached: PowerResetCapability? = null

    /**
     * 本会话是否**尝试过**深熄屏（issue #66）。
     *
     * 记「尝试」而不是「成功」：反射调用可能在已经生效之后才抛异常
     * （现场就是 `setDisplayPowerMode failed: null` 而屏幕确实黑了）。
     * **只用于日志**：收尾点亮不因它短路，因为面板状态是整机的、可能来自上个被 kill 的进程。
     */
    @Volatile
    private var deepOffAttempted = false

    /** [canDeepPowerOff] 的进程内结论：null = 未探测（主线程与命令线程都会读）。 */
    @Volatile
    private var deepOffRecoverable: Boolean? = null

    /** `cmd display` 对 `power-reset` 的支持程度（三态，见 [powerResetCapability]）。 */
    private enum class PowerResetCapability { SUPPORTED, UNSUPPORTED, UNKNOWN }

    /** `DisplayControl` 反射能力在本进程内的结论（issue #538 538-a）。 */
    private enum class DisplayControlCapability { USABLE, UNAVAILABLE }

    var savedDefaultIme: String? = null
        private set

    private var savedScreenOffTimeout: String? = null
    private var savedLiftWakeup: String? = null
    private var savedProximityWakeup: String? = null

    /** Persist the original IME and screen settings so they can be restored on teardown. */
    fun saveCurrentIme() {
        try {
            val raw = execShellOutput(SNAPSHOT_SETTINGS_COMMAND)
            if (raw == null) {
                recordOriginalIme(null)
                recordScreenSettings(timeout = null, liftWakeup = null, proximityWakeup = null)
                return
            }
            val parsed = parseBatchedSettings(raw)
            if (parsed != null) {
                recordOriginalIme(parsed.defaultIme)
                recordScreenSettings(
                    timeout = parsed.screenOffTimeout,
                    liftWakeup = parsed.liftWakeup,
                    proximityWakeup = parsed.proximityWakeup,
                )
                return
            }
            // 兼容旧单测 stub（仅按子串匹配返回单值、未携带批量行标记）：
            // 首条批量命令已命中 default_input_method，其余三项按原顺序补读。
            recordOriginalIme(raw.trim())
            recordScreenSettings(
                timeout = execShellOutput("settings get system screen_off_timeout")?.trim(),
                liftWakeup = execShellOutput("settings get system lift_wakeup_enabled")?.trim(),
                proximityWakeup = execShellOutput("settings get system proximity_wakeup_enabled")?.trim(),
            )
        } catch (_: Exception) {}
    }

    private fun recordScreenSettings(timeout: String?, liftWakeup: String?, proximityWakeup: String?) {
        // 2026-10-17 S19 实证：读到哨兵（上个会话被 kill）时先用文件存档修正，再落盘本次原值——
        // 纯内存快照在 SIGKILL 路径会丢，导致用户原值被 fallback 60000 永久覆盖（vd-server.log 行 148→205）。
        val effective = SessionScreenTimeout.effectiveSnapshot(timeout, snapshotFile.read())
        savedScreenOffTimeout = effective
        snapshotFile.write(effective)
        savedLiftWakeup = liftWakeup ?: "1"
        savedProximityWakeup = proximityWakeup ?: "1"
    }

    /**
     * 记录用户原始 IME（内存 + 文件存档）—— issue #337。
     *
     * 当前默认若是合法用户 IME：更新内存并把原值写进 [imeSnapshotFile]。
     * 若是不可恢复值（`null` / linkpc / 本端 Headless —— 例如上个会话被 kill、
     * 或本会话已切到无 UI IME）：**绝不覆盖**快照，改从文件存档回退到内存，
     * 否则用户输入法会被 Headless 永久顶替。
     */
    private fun captureOriginalIme() {
        try {
            val cur = execShellOutput("settings get secure default_input_method")?.trim()
            recordOriginalIme(cur)
        } catch (_: Exception) {}
    }

    private fun recordOriginalIme(cur: String?) {
        if (ImeRestore.shouldRestoreIme(cur)) {
            savedDefaultIme = cur
            imeSnapshotFile.write(cur!!)
            PipeLog.log("Saved original IME: $savedDefaultIme")
            return
        }
        val persisted = imeSnapshotFile.read()
        if (ImeRestore.shouldRestoreIme(persisted)) {
            savedDefaultIme = persisted
            PipeLog.log("Recovered original IME from snapshot: $savedDefaultIme")
        }
    }

    /**
     * 切换到无 UI IME（`HeadlessImeService`）并回报状态（issue #337）。
     *
     * 返回 [TextInput.STATE_READY]（当前默认已是 Headless）、
     * [TextInput.STATE_FAILED]（切换后回读不一致 / 异常）或
     * [TextInput.STATE_UNSUPPORTED]（当前默认值列表里没有注册该 IME，不尝试切换）。
     *
     * 判定以 `settings get secure default_input_method` 回读值为准，不只看命令是否写出 ——
     * `ShellExec.execShell` 会吞掉写流异常，没有回读校验就会把失败报成 READY。
     */
    fun enableHeadlessIme(): Int {
        val target = ImeRestore.HEADLESS_IME_COMPONENT
        // 兜底保存原值（正常路径 createVirtualDisplay 已存过；此处覆盖直接调用的场景）
        if (savedDefaultIme == null) captureOriginalIme()
        return try {
            // 确认无 UI IME 已被系统识别；未注册（如旧版本服务缺失）时不切换，
            // 否则 `settings put` 会把默认输入法指向不存在的组件、整机无键盘。
            val registered = execShellOutput("ime list -a -s")
                ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            if (registered.isNullOrEmpty()) {
                logErr("headless IME probe failed: ime list -a -s returned no ids")
                return TextInput.STATE_FAILED
            }
            if (target !in registered) {
                logErr("headless IME not registered (ime list -a -s has no $target) — leaving IME unchanged")
                return TextInput.STATE_UNSUPPORTED
            }
            ImeRestore.imeRestoreCommands(target).forEach { execShell(it) }
            // issue #337 真机（Meizu 20 / Flyme 12）：`ime set` 返回后 Settings 写入是异步
            // 落盘的，紧接着读一次仍可能是旧值（实测第一次回读拿到 wetype，随后才变成
            // Headless），一次判定会把已成功的切换误报成 FAILED。改为短暂轮询，
            // 最多约 1.5s；期间一直是旧值才判失败。
            var current: String? = null
            var attempt = 0
            while (attempt < HEADLESS_IME_READBACK_ATTEMPTS) {
                current = execShellOutput("settings get secure default_input_method")?.trim()
                if (current == target) break
                attempt++
                if (attempt < HEADLESS_IME_READBACK_ATTEMPTS) Thread.sleep(HEADLESS_IME_READBACK_INTERVAL_MS)
            }
            if (current == target) {
                PipeLog.log("Enabled headless IME: $target (restore to ${savedDefaultIme ?: "unknown"})")
                TextInput.STATE_READY
            } else {
                logErr("headless IME switch did not take effect: current=${current ?: "null"}")
                TextInput.STATE_FAILED
            }
        } catch (e: Exception) {
            logErr("headless IME switch failed: ${e.javaClass.simpleName}: ${e.message}")
            TextInput.STATE_FAILED
        }
    }

    /** Set the IME policy on display [id] to fall back to the physical IME (0). */
    fun setDisplayImePolicy(id: Int) {
        try {
            val wm = Class.forName("android.view.IWindowManager\$Stub").getDeclaredMethod("asInterface", android.os.IBinder::class.java).invoke(null, Class.forName("android.os.ServiceManager").getDeclaredMethod("getService", String::class.java).invoke(null, "window"))
            wm.javaClass.getDeclaredMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(wm, id, 0)
        } catch (_: Exception) {}
    }

    /**
     * Power the physical panel on ([on]=true) or off ([on]=false). Uses
     * DisplayControl reflection; falls back to `cmd display power-reset/off`
     * (API 29+) when the reflection path does not fully succeed. On API < 29 the
     * shell fallback is a no-op and the panel cannot be restored here — surfaced
     * via [logErr].
     *
     * 2026-10-27（issue #23）：
     *  - 反射路径改为返回布尔，**类加载失败也算失败**并进入 shell 兜底。旧实现
     *    在 `DisplayControl` 加载失败时 `displayControlClass` 为 null 后直接返回，
     *    shell 兜底根本不会执行 —— 这是「两层都死」的另一条路径。
     *  - `power-reset` 不再 fire-and-forget：命令带退出码标记，按
     *    [ShellVerdict] 判定，失败打 E 并带原始输出（Flyme 现场是
     *    `Unknown command: power-reset`，旧实现完全看不见）。
     *  - 该 ROM 是否支持 `power-reset` 用 `cmd display help` 探测一次并缓存；
     *    探测失败（拿不到 help）时仍然尝试，避免把可用 ROM 误判为不支持。
     *
     * 2026-11-15（issue #66）：
     *  - 熄屏前先证明「熄得掉也点得亮」，见 [canDeepPowerOff]。本 ROM 的
     *    `cmd display` 既没有 `power-off` 也没有 `power-reset`，屏幕上真正变黑的是
     *    反射那次「抛异常前已生效」的深熄屏 —— 闸门必须加在反射**之前**，
     *    加在 [shellPowerOff] 前面拦不住。
     *  - 点亮（[restorePanel]）**无条件执行**：熄屏标志是本进程的、面板状态是整机的，
     *    上个进程被 kill 掉一样会把面板留在深熄状态，收尾不能因为本进程没熄过就跳过。
     */
    fun powerOffPanel() {
        if (!canDeepPowerOff()) {
            logErr(
                "skip deep power-off: no recoverable path on this ROM " +
                    "(DisplayControl unusable and `cmd display help` has no power-reset) — leaving the panel on",
            )
            return
        }
        deepOffAttempted = true
        if (reflectPower(false)) return
        shellPowerOff()
    }

    /**
     * 点亮物理面板。收尾、看门狗强清、车机侧「手动亮屏」都走这里，**不做条件短路**：
     * 面板可能被上一个被 kill 的会话留在深熄状态，见类头 2026-11-15 说明。
     */
    fun restorePanel() {
        if (!deepOffAttempted) {
            PipeLog.log("panel restore: no deep power-off this session — attempting anyway (a killed session may have left the panel off)")
        }
        if (reflectPower(true)) return
        shellPowerOn()
    }

    /**
     * 熄屏是否**可逆**：只有确定能把面板再点亮，才允许深熄屏（issue #66）。
     *
     * 任一条件成立即视为可逆：
     *  1. `DisplayControl.setDisplayPowerMode(2)` 调用成功 —— 同一个方法也能把面板点亮；
     *  2. `cmd display help` **明确**列出 `power-reset`（[shellPowerOn] 的兜底路径）。
     *
     * help 拿不到时按不可逆处理：宁可投屏期间屏幕常亮，也不要把面板熄成单向门。
     * 结论按进程缓存（[deepOffRecoverable]）：熄屏可被车机侧手动重复下发，不能每次都
     * 先做一次「探测性点亮」，否则面板本来就黑时会被点亮、再熄掉，产生可见闪屏。
     */
    private fun canDeepPowerOff(): Boolean {
        deepOffRecoverable?.let { return it }
        val recoverable = reflectPower(true) || powerResetCapability() == PowerResetCapability.SUPPORTED
        deepOffRecoverable = recoverable
        return recoverable
    }

    /**
     * 反射路径的统一入口（issue #538 538-a）：能力探测结论按进程缓存。
     *
     * - [DisplayControlCall.Ok] → 记为 [DisplayControlCapability.USABLE]，之后每次调用仍照常反射下发电源模式；
     * - [DisplayControlCall.Unavailable] → 记为 [DisplayControlCapability.UNAVAILABLE] 并只落一条一次性
     *   debug 日志；本进程后续调用直接返回 false 走既有 shell 降级（[shellPowerOn] / [shellPowerOff]），
     *   不再反射、不再每次刷 `InvocationTargetException` 栈；
     * - [DisplayControlCall.Failed] → 瞬态失败不缓存，保持原有 `logErr`，下次调用仍重试。
     *
     * [reflectionPowerOverride] 仅供单测注入调用序列与能力结论。
     */
    private fun reflectPower(on: Boolean): Boolean {
        if (displayControlCapability == DisplayControlCapability.UNAVAILABLE) return false
        val override = reflectionPowerOverride
        val call = if (override != null) {
            if (override.invoke(on)) DisplayControlCall.Ok else TEST_REFLECTION_UNAVAILABLE
        } else {
            applyDisplayControlPower(on)
        }
        return when (call) {
            DisplayControlCall.Ok -> {
                displayControlCapability = DisplayControlCapability.USABLE
                true
            }
            is DisplayControlCall.Unavailable -> {
                displayControlCapability = DisplayControlCapability.UNAVAILABLE
                // 一次性 debug 日志（写 stdout，不走 logErr）：能力缺失只提示这一次，之后静默走降级。
                val line = "DisplayControl unavailable on this ROM " +
                    "(logged once, cached for this process): ${call.detail}"
                PipeLog.log(line)
                false
            }
            is DisplayControlCall.Failed -> {
                logErr(call.detail)
                false
            }
        }
    }

    /** 当前 `DisplayControl` 能力结论（issue #538）：`null` = 未探测；仅供单测断言缓存状态。 */
    internal val displayControlCapabilityForTest: Boolean?
        get() = when (displayControlCapability) {
            DisplayControlCapability.USABLE -> true
            DisplayControlCapability.UNAVAILABLE -> false
            null -> null
        }

    /**
     * 反射路径：完全成功返回 [DisplayControlCall.Ok]；任何一步失败都按
     * [classifyDisplayControlFailure] 分类，绝不向外抛出。
     */
    private fun applyDisplayControlPower(on: Boolean): DisplayControlCall {
        val cls = loadDisplayControlClass()
            ?: return DisplayControlCall.Unavailable(
                "DisplayControl load failed: class unavailable via Class.forName and DelegateLastClassLoader",
            )
        return try {
            val ids = physicalDisplayIds(cls)
            if (ids.isEmpty()) {
                DisplayControlCall.Failed("DisplayControl returned no physical displays")
            } else {
                invokeSetDisplayPowerMode(cls, ids, on)
                DisplayControlCall.Ok
            }
        } catch (e: Exception) {
            classifyDisplayControlFailure(e)
        }
    }

    /** 反射读物理屏 id 列表（`nativeGetPhysicalDisplayIds` 缺符号时在此抛 `UnsatisfiedLinkError`）。 */
    private fun physicalDisplayIds(cls: Class<*>): LongArray {
        val gid = cls.getDeclaredMethod("getPhysicalDisplayIds").apply { isAccessible = true }
        return gid.invoke(null) as LongArray
    }

    /** 对每个物理屏 token 反射下发 `setDisplayPowerMode(token, 2 点亮 / 0 熄屏)`。 */
    private fun invokeSetDisplayPowerMode(cls: Class<*>, ids: LongArray, on: Boolean) {
        val sp = cls.getDeclaredMethod(
            "setDisplayPowerMode",
            android.os.IBinder::class.java,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        for (id in ids) {
            val token = cls.getDeclaredMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(null, id)
            sp.invoke(null, token, if (on) 2 else 0)
        }
    }

    /** 解析并缓存 `DisplayControl` 类；单测可用 [displayControlClassProviderForTest] 注入假类。 */
    private fun loadDisplayControlClass(): Class<*>? {
        displayControlClass?.let { return it }
        val provider = displayControlClassProviderForTest
        val loaded = if (provider != null) provider.invoke() else resolveDisplayControlClass()
        if (loaded != null) displayControlClass = loaded
        return loaded
    }

    /**
     * 生产解析路径：系统类加载器优先，失败再经 `DelegateLastClassLoader` 从 `services.jar` 加载。
     * 两条都拿不到类时返回 null，由调用方归类为不可恢复的能力缺失。
     */
    private fun resolveDisplayControlClass(): Class<*>? {
        val direct = try {
            Class.forName(DISPLAY_CONTROL_CLASS)
        } catch (_: Exception) {
            null
        }
        if (direct != null) return direct
        return try {
            val clf = Class.forName("dalvik.system.DelegateLastClassLoader")
                .getDeclaredConstructor(String::class.java, String::class.java, ClassLoader::class.java)
            clf.isAccessible = true
            val loader = clf.newInstance(
                "/system/framework/services.jar",
                null,
                ClassLoader.getSystemClassLoader(),
            ) as ClassLoader
            loader.loadClass(DISPLAY_CONTROL_CLASS)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Shell 兜底点亮：`cmd display power-reset ID`（API 29+）。
     *
     * 2026-10-10 实机修正：这里原来写的是 `power-on` —— Android 15 实机
     * `cmd display help` 证明该子命令**不存在**（只有 power-off 和 power-reset
     * "Turn the display power to a state the display supposed to have"）。
     * 2026-10-27 Flyme 现场（issue #23）：连 `power-reset` 也不存在，
     * 返回 `Unknown command: power-reset`。
     */
    private fun shellPowerOn() {
        if (!powerResetSupported()) {
            logErr("cmd display power-reset is not supported on this ROM — physical panel may stay off")
            return
        }
        val out = execShellOutput(ShellVerdict.wrap(POWER_RESET_COMMAND))
        if (ShellVerdict.succeeded(out)) {
            PipeLog.log("Physical display restored via power-reset ($POWER_RESET_COMMAND)")
        } else {
            logErr("power-reset did not take effect: ${ShellVerdict.detail(out)}")
        }
    }

    /** Shell 兜底熄屏：`cmd display power-off 0`（fire-and-forget，失败不影响清理流程）。 */
    private fun shellPowerOff() {
        try {
            execShell("cmd display power-off 0")
        } catch (_: Exception) {}
    }

    /**
     * 该 ROM 的 `cmd display` 对 `power-reset` 的支持程度，探测一次并缓存。
     *
     * 三态（issue #66）：help 拿不到时是 [PowerResetCapability.UNKNOWN] 且**不缓存**。
     * 点亮链（[powerResetSupported]）对 UNKNOWN 仍然尝试，免得把能用的 ROM 误跳过；
     * 熄屏闸门（[canDeepPowerOff]）对 UNKNOWN 按不可逆处理。
     */
    private fun powerResetCapability(): PowerResetCapability {
        powerResetCapabilityCached?.let { return it }
        val help = execShellOutput("cmd display help")?.trim().orEmpty()
        val capability = when {
            help.isEmpty() -> PowerResetCapability.UNKNOWN
            help.contains("power-reset") -> PowerResetCapability.SUPPORTED
            else -> PowerResetCapability.UNSUPPORTED
        }
        if (capability == PowerResetCapability.UNKNOWN) return capability
        powerResetCapabilityCached = capability
        if (capability == PowerResetCapability.UNSUPPORTED) {
            logErr("cmd display help has no power-reset on this ROM — skipping shell fallback")
        }
        return capability
    }

    /** 点亮链的 fail-open 视图：UNKNOWN（help 拿不到）仍然尝试。 */
    private fun powerResetSupported(): Boolean =
        powerResetCapability() != PowerResetCapability.UNSUPPORTED

    /**
     * Restore the previously-saved IME and screen settings.
     *
     * Runs unconditionally on teardown (the caller re-powers the panel
     * separately) and is idempotent. Each setting is restored from the snapshot
     * taken in [saveCurrentIme].
     *
     * S-M10: `screen_off_timeout` is special. When the previous session was killed
     * abnormally (SIGKILL / `Runtime.halt(1)` — both reachable, see the watchdog and
     * the car's teardown), the setting still holds the sentinel we wrote, so the
     * snapshot is *our own sentinel* rather than the user's value. Restoring it would
     * keep the phone awake forever and be inherited by every later session. The
     * sentinel is therefore treated as "no valid snapshot" and replaced with the
     * documented default (60s) instead — see [SessionScreenTimeout].
     *
     * 2026-10-17（S19 真机实证）起：原值另有文件存档 [snapshotFile]，恢复时**优先**
     * 读它——kill 路径（快照仅存内存会丢）下个会话也能恢复真实原值而非 60s。
     * 存档缺失/损坏时退化为上述 S-M10 语义（哨兵 → 默认值）。
     */
    fun restoreIme() {
        val fromMemory = savedDefaultIme?.takeIf { ImeRestore.shouldRestoreIme(it) }
        val ime = fromMemory ?: imeSnapshotFile.read()?.takeIf { ImeRestore.shouldRestoreIme(it) }
        if (ime != null) {
            try {
                ImeRestore.imeRestoreCommands(ime).forEach { execShell(it) }
                PipeLog.log("Restored original IME: $ime")
            } catch (_: Exception) {}
        }
        // 恢复命令发出后清掉文件存档（无论来自内存还是文件）：幂等，下次会话不会再读到旧值
        imeSnapshotFile.delete()
        val timeout = snapshotFile.read() ?: savedScreenOffTimeout
        restoreSetting("screen_off_timeout", SessionScreenTimeout.valueToRestore(timeout))
        if (SessionScreenTimeout.isSentinel(timeout)) {
            PipeLog.log("screen_off_timeout snapshot was our own sentinel (previous session was killed) — falling back to ${SessionScreenTimeout.DEFAULT_TIMEOUT_MS}ms")
        }
        // issue #230：这两个开关的合法值域是 {0, 1}，原值是 0 也要原样写回——
        // 旧守卫把 0 当「无效快照」拒写，恢复成了空操作，设备被会话改成的 0 永不自愈。
        restoreSetting("lift_wakeup_enabled", savedLiftWakeup, allowZero = true)
        restoreSetting("proximity_wakeup_enabled", savedProximityWakeup, allowZero = true)
    }

    /**
     * 把快照 [value] 写回 `system.[key]`；只在通过键白名单与严格整数校验时执行。
     *
     * [key] 必须命中 [ALLOWED_SYSTEM_SETTING_KEYS]，[value] 必须能解析为合法整数
     * （拒绝空白、`null`/`undefined`、非数字及含 shell 元字符的文本）：默认要求正数
     * （`screen_off_timeout` 的 0 / 负值不是有效超时），[allowZero] 为 true 的键
     * （issue #230：`lift_wakeup_enabled` / `proximity_wakeup_enabled`，合法值域 {0, 1}）
     * 允许 0、只拒负值。传给 shell 的一律是规范整数串 `numeric.toString()`。
     */
    private fun restoreSetting(key: String, value: String?, allowZero: Boolean = false) {
        if (key !in ALLOWED_SYSTEM_SETTING_KEYS) return
        val v = value?.trim()
        val numeric = v?.toLongOrNull() ?: return
        if (if (allowZero) numeric < 0L else numeric <= 0L) return
        try {
            execShell("settings put system $key $numeric")
        } catch (_: Exception) {}
    }

    private fun execShell(cmd: String) = ShellExec.execShell(shellProvider(), cmd)

    companion object {
        /** 批量读取四项系统设置的每键行前缀，保证单次 shell 输出边界清晰、互不串值。 */
        const val MARKER_IME = "__DILINK_IME__="
        const val MARKER_TIMEOUT = "__DILINK_TIMEOUT__="
        const val MARKER_LIFT = "__DILINK_LIFT__="
        const val MARKER_PROXIMITY = "__DILINK_PROXIMITY__="

        /** 启动期将四次 `settings get` 合并为单次 `sh -c` 子进程调用。 */
        const val SNAPSHOT_SETTINGS_COMMAND =
            "printf '${MARKER_IME}%s\\n' \"\$(settings get secure default_input_method 2>/dev/null)\"; " +
                "printf '${MARKER_TIMEOUT}%s\\n' \"\$(settings get system screen_off_timeout 2>/dev/null)\"; " +
                "printf '${MARKER_LIFT}%s\\n' \"\$(settings get system lift_wakeup_enabled 2>/dev/null)\"; " +
                "printf '${MARKER_PROXIMITY}%s\\n' \"\$(settings get system proximity_wakeup_enabled 2>/dev/null)\""

        private val BATCH_MARKERS = listOf(MARKER_IME, MARKER_TIMEOUT, MARKER_LIFT, MARKER_PROXIMITY)

        internal data class BatchedSettings(
            val defaultIme: String?,
            val screenOffTimeout: String?,
            val liftWakeup: String?,
            val proximityWakeup: String?,
        )

        /**
         * 解析 [SNAPSHOT_SETTINGS_COMMAND] 的带标记多行输出。
         *
         * 按标记切片而非逐行切分，以保留跨行异常值（如含换行注入文本），交由后续
         * `toLongOrNull()` / `shouldRestoreIme()` 严格拒写。若输出不包含任何标记，
         * 返回 null（表示非批量格式输出）。
         */
        internal fun parseBatchedSettings(raw: String): BatchedSettings? {
            val positions = BATCH_MARKERS.mapNotNull { marker ->
                val idx = findMarkerPosition(raw, marker)
                if (idx >= 0) marker to idx else null
            }.sortedBy { it.second }
            if (positions.isEmpty()) return null
            val values = mutableMapOf<String, String>()
            for (i in positions.indices) {
                val (marker, start) = positions[i]
                val valueStart = start + marker.length
                val valueEnd = if (i + 1 < positions.size) positions[i + 1].second else raw.length
                values[marker] = raw.substring(valueStart, valueEnd).trim()
            }
            return BatchedSettings(
                defaultIme = values[MARKER_IME],
                screenOffTimeout = values[MARKER_TIMEOUT],
                liftWakeup = values[MARKER_LIFT],
                proximityWakeup = values[MARKER_PROXIMITY],
            )
        }

        private fun findMarkerPosition(raw: String, marker: String): Int {
            if (raw.startsWith(marker)) return 0
            val idx = raw.indexOf("\n$marker")
            return if (idx >= 0) idx + 1 else -1
        }

        /** 允许经 [restoreSetting] 写回的 `system` 设置键白名单（防键名拼入 shell 元字符）。 */
        private val ALLOWED_SYSTEM_SETTING_KEYS = setOf(
            "screen_off_timeout",
            "lift_wakeup_enabled",
            "proximity_wakeup_enabled",
        )

        /** 点亮物理屏的子命令；退出码由 [ShellVerdict] 判定。 */
        const val POWER_RESET_COMMAND = "cmd display power-reset 0"

        /** 框架隐藏类 `DisplayControl` 的全名；编译期不可直接引用，只能经反射加载。 */
        private const val DISPLAY_CONTROL_CLASS = "com.android.server.display.DisplayControl"

        /** 单测布尔注入口返回 false 时代表的不可恢复能力缺失（issue #538）。 */
        private val TEST_REFLECTION_UNAVAILABLE =
            DisplayControlCall.Unavailable("reflection override reported DisplayControl unavailable (test)")

        /**
         * 把反射路径抛出的异常归类（issue #538 538-a）。
         *
         * 沿 cause 链出现 [LinkageError]（含 `UnsatisfiedLinkError` / `NoSuchMethodError` /
         * `NoClassDefFoundError`）、[ClassNotFoundException]、[NoSuchMethodException]，说明
         * 类 / 方法 / native 符号在本 ROM 上不存在，属不可恢复的能力缺失
         * （[DisplayControlCall.Unavailable]）；其余（如 issue #66 现场 `setDisplayPowerMode failed: null`，
         * 调用可能已经生效）归为 [DisplayControlCall.Failed]，**不缓存**、保留重试。
         *
         * 公开为 `internal` 便于单测直接验证分类。
         */
        internal fun classifyDisplayControlFailure(e: Exception): DisplayControlCall {
            // issue #66：Flyme 现场只有 `failed: null`，看不出 NPE 出在 token 为 null
            // 还是框架调用内部；补上异常类型与 cause，后续现场可直接定位。
            val cause = e.cause?.let { " (cause=${it.javaClass.simpleName}: ${it.message})" } ?: ""
            val detail = "DisplayControl setDisplayPowerMode failed: ${e.javaClass.simpleName}: ${e.message}$cause"
            return if (isUnrecoverableCapabilityFailure(e)) {
                DisplayControlCall.Unavailable(detail)
            } else {
                DisplayControlCall.Failed(detail)
            }
        }

        /** 沿 cause 链判断 [e] 是否属于「类 / 方法 / native 符号不存在」这类不可恢复的能力缺失。 */
        private fun isUnrecoverableCapabilityFailure(e: Throwable): Boolean {
            var cur: Throwable? = e
            while (cur != null) {
                when (cur) {
                    is LinkageError, is ClassNotFoundException, is NoSuchMethodException -> return true
                }
                if (cur.cause === cur) break
                cur = cur.cause
            }
            return false
        }

        /** issue #337：Headless IME 切换后回读轮询次数与间隔（Flyme Settings 写入异步）。 */
        const val HEADLESS_IME_READBACK_ATTEMPTS = 10
        const val HEADLESS_IME_READBACK_INTERVAL_MS = 150L
    }
}

/**
 * `DisplayControl` 反射路径一次调用的结果分类（issue #538 538-a）。
 *
 * 现场（`vd-server.log:101/829/938/…` 共 11 处）：该 ROM 的 `libandroid_servers` 没有
 * `nativeGetPhysicalDisplayIds` 符号，`getPhysicalDisplayIds()` 每次 `invoke` 都抛
 * `InvocationTargetException`（cause 为 `UnsatisfiedLinkError`）。这一类「类 / 方法 / native
 * 符号不存在」在本进程内不可恢复，探测一次即可把能力记为不可用并一直走既有 shell 降级；
 * 而 issue #66 那种 `setDisplayPowerMode` 抛异常（抛之前可能已经生效）属于语义不确定的瞬态
 * 失败，不能当成「能力永久缺失」缓存掉，否则后续收尾点亮会跳过反射这条唯一可用的路。
 */
internal sealed class DisplayControlCall {
    /** 调用完成（`setDisplayPowerMode` 已下发）。 */
    object Ok : DisplayControlCall()

    /**
     * 本进程内不可恢复的能力缺失（类 / 方法 / native 符号不存在）。
     * [detail] 是唯一一条一次性 debug 日志的内容。
     */
    data class Unavailable(val detail: String) : DisplayControlCall()

    /**
     * 本次调用失败，但不能证明能力永久缺失（例：issue #66 现场 `setDisplayPowerMode failed: null`
     * 时面板其实已经熄了）。**不缓存**，下次调用仍重试，并保持原有 `logErr` 行为。
     */
    data class Failed(val detail: String) : DisplayControlCall()
}
