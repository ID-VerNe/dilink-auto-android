package com.dilinkauto.server.service

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 空调设置的反射读写层（issue #278-PA 温度档 / #278-PB 全量控制）。
 *
 * 把「反射拿设备实例 + 读全部空调状态 + 写 + 写后回读确认 + 失败回滚」从
 * [CarConnectionService] 拆出单独成类（SRP，仿 [AltitudeProvider] 形态）：
 * 服务只持有 `acState` 出口与 [start]/[stop] 生命周期调用。
 *
 * **写链路契约（#277 §2 矩阵 + 2026-11-28 实车反射摸底）**：
 * - 全反射（`Class.forName`，无编译期依赖，不引 `framework.jar`）；
 * - `getInstance` 必须包 [BydPermissionContext]（绕客户端权限检查）；
 * - 写来源恒传 `AC_CTRL_SOURCE_UI_KEY = 0`；温度签名 `setAcTemperature(area=1, t, 0, unit=1℃)`；
 * - 其余写方法签名：`start(0)` / `stop(0)`、`setAcWindLevel(0, level)`、
 *   `setAcWindMode(0, mode)`、`setAcCycleMode(0, mode)`、`setAcVentilationState(0, state)`、
 *   `setAcCompressorMode(0, mode)`；
 * - 返回码 0 = 成功，负值（BUSY/TIMEOUT/INVALID_VALUE/FAILED）一律按失败处理；
 * - **写后确认不走 listener**：`AbsBYDAutoAcListener` 是抽象类而非接口，`java.lang.reflect.Proxy`
 *   造不出子类（`BydVehicleProbe.kt` 对 engine listener 已有同类结论），统一用**写后回读**确认。
 *
 * **失效模式防线（issue #278 UX 表）**：
 * - 写失败静默（S4）：返回码非 0 / 抛异常 / 回读不一致 → **回滚显示 + [onWriteFailed]**
 *   （UI toast「设置未生效，请重试」），绝不让乐观更新冒充成功；
 * - 越界写：写前必过 `AcControlState` 的 clamp；边界步进直接不发写（UI 已置灰，这里兜底）；
 * - 初始化失败不留死入口（S2）：读不到有效温度 → `acState` 保持 null → chip 不渲染。
 *
 * 读时机：`start()` 启动读一次、[refresh]（弹出块打开时）、每次写后回读。
 *
 * 线程模型：反射是阻塞 binder 调用，全部走 [ioDispatcher]（调用方不得用 Main）；
 * 所有写操作（含温度）用 [writeMutex] 串行，保证连点按操作顺序落地而不是乱序覆盖。
 * 回读重试的等待走 [sleepMs] 接缝（默认真 `Thread.sleep`，单测注入 no-op）。
 */
/** 空调轮询档位（issue #278-PB 实车反馈：不可见时不轮询全量，省资源）。 */
internal enum class AcPollMode {
    /** 只在侧边栏显示 chip：只读温度 + 开关，5s 一次。 */
    IDLE,

    /** 弹出设置块打开：全量读 6 项，1s 一次。 */
    SHEET,
}

internal class AcSettingsProvider(
    private val scope: CoroutineScope,
    private val context: Context?,
    private val sink: MutableStateFlow<AcUiState?>,
    /** 写失败（显示已回滚）通知出口——UI 据此 toast（S4：写失败绝不静默）。 */
    private val onWriteFailed: () -> Unit,
    /** 常规诊断日志（受 LOG_TOGGLE 控制，release 默认关）。 */
    private val log: (String) -> Unit = {},
    /** 关键行（初始化失败/写失败/确认成功）：不受开关控制，release 也能 grep。 */
    private val logUnconditional: (String) -> Unit = {},
    /** 类查找接缝：生产走 `Class.forName`，单测注入假类。 */
    private val classLookup: (String) -> Class<*>? = { name -> runCatching { Class.forName(name) }.getOrNull() },
    /** 回读重试间隔接缝：单测注入 no-op 避免真睡眠。 */
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
    /** IO 调度器接缝。 */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** 只读出口，供 UI `collectAsState`。 */
    val state: StateFlow<AcUiState?> = sink.asStateFlow()

    private var readJob: Job? = null

    /** 连点串行：同一时刻只允许一条写链路在飞（后到的写排队，基于内存最新值算目标）。 */
    private val writeMutex = Mutex()

    @Volatile private var device: Any? = null

    /** 最近一次写反射抛异常的详情（writeMutex 串行内写读，仅随失败行输出）。 */
    private var lastWriteError: String? = null

    /** 连续读失败次数（轮询下用于避免刷屏日志）。 */
    private var readFailures = 0

    /** 当前轮询档位（弹窗打开 = 全量，关闭 = 只刷 chip 温度）。 */
    @Volatile private var pollMode = AcPollMode.IDLE

    /**
     * 切换轮询档位（issue #278-PB 实车反馈）：
     * - [AcPollMode.SHEET]：弹窗打开，全量读 + 1s 间隔；
     * - [AcPollMode.IDLE]：只在侧边栏显示 chip，读温度 + 开关 + 5s 间隔，不空转不可见项。
     */
    fun setPollMode(mode: AcPollMode) {
        pollMode = mode
    }

    fun start() {
        if (readJob?.isActive == true) return
        // 车机原生面板也能改空调（2026-11-28 实车反馈）：只认自己写的值会让面板停留在旧值。
        // 读与写共用 writeMutex，避免轮询读到旧值把刚提交的乐观更新覆盖回去。
        readJob = scope.launch(ioDispatcher) {
            while (isActive) {
                val mode = pollMode
                writeMutex.withLock {
                    if (mode == AcPollMode.SHEET) readAllNow(reason = "sheet") else readChipNow()
                }
                delay(if (mode == AcPollMode.SHEET) SHEET_POLL_MS else IDLE_POLL_MS)
            }
        }
    }

    fun stop() {
        readJob?.cancel()
        readJob = null
    }

    /** 弹出块打开时全量读一次初始状态（车况助手 initAutoData 模式）。 */
    fun refresh() {
        // 与轮询/写共用 writeMutex：避免弹窗打开瞬间读到旧值把乐观更新覆盖回去，也避免并发读。
        scope.launch(ioDispatcher) { writeMutex.withLock { readAllNow(reason = "refresh") } }
    }

    // ---- 写入口（全部 fire-and-forget 到 IO 线程，内部 writeMutex 串行）----

    /** 温度步进（±1）。 */
    fun adjustTemperature(delta: Int) {
        scope.launch(ioDispatcher) { adjustTemperatureNow(delta) }
    }

    /** 风量步进（±1，0–7）。 */
    fun stepWindLevel(delta: Int) {
        scope.launch(ioDispatcher) { stepWindLevelNow(delta) }
    }

    /** 出风方向循环切换（吹面 → 面脚 → 脚 → … → 面除霜 → 吹面）。 */
    fun cycleWindMode() {
        scope.launch(ioDispatcher) { cycleWindModeNow() }
    }

    /** 内外循环切换。 */
    fun toggleCycleMode() {
        scope.launch(ioDispatcher) { toggleCycleModeNow() }
    }

    /** 通风开/关切换。 */
    fun toggleVentilation() {
        scope.launch(ioDispatcher) { toggleVentilationNow() }
    }

    /** A/C 压缩机开/关切换。 */
    fun toggleCompressor() {
        scope.launch(ioDispatcher) { toggleCompressorNow() }
    }

    /** 空调开/关切换（`start(0)` / `stop(0)`）。 */
    fun togglePower() {
        scope.launch(ioDispatcher) { togglePowerNow() }
    }

    // ---- 读 ----

    /** 读的同步核（阻塞反射，只能在 IO 线程调；拆出来供单测直接覆盖）。 */
    internal fun readAllNow(reason: String) {
        val dev = obtainDevice() ?: return
        val temp = invokeGetTemp(dev)
        if (temp == null || !AcControlState.isValidTemp(temp)) {
            readFailures++
            // 读失败但有旧值：保留旧值不清屏（避免一次读抖就把 chip 抹掉，同 Altitude 处理）；
            // 首次读失败：sink 保持 null → chip 不渲染 + 一行原因（不留死入口，S2）。
            // 轮询下失败会重复发生，只有前两次打 unconditional，避免刷屏。
            if (sink.value == null && readFailures <= 2) {
                logUnconditional("init failed: no valid temperature (reason=$reason raw=$temp)")
            } else {
                log("read invalid raw=$temp failures=$readFailures reason=$reason — keep last shown value")
            }
            return
        }
        readFailures = 0
        val windLevel = invokeGetInt(dev, "getAcWindLevel")?.takeIf { AcControlState.isValidWind(it) }
        val windMode = invokeGetInt(dev, "getAcWindMode")?.takeIf { AcControlState.isValidWindMode(it) }
        val cycleMode = invokeGetInt(dev, "getAcCycleMode")?.takeIf { AcControlState.isValidCycle(it) }
        val ventilation = AcControlState.parseOnOff(invokeGetInt(dev, "getAcVentilationState"))
        val compressor = AcControlState.parseOnOff(invokeGetInt(dev, "getAcCompressorMode"))
        val next = AcUiState(
            temperatureC = temp,
            started = AcControlState.parseStartState(invokeGetInt(dev, "getAcStartState")),
            windLevel = windLevel,
            windMode = windMode,
            cycleMode = cycleMode,
            ventilation = ventilation,
            compressor = compressor,
        )
        // 状态没变就不 emit、不打日志（轮询 2s 一次，避免无意义刷屏）。
        if (next != sink.value) {
            sink.value = next
            log(
                "read t=$temp started=${next.started} wind=$windLevel/${AcWindMode.from(windMode)} " +
                    "cycle=$cycleMode vent=$ventilation ac=$compressor reason=$reason"
            )
        }
    }

    /**
     * chip 专用轻量读（IDLE 档）：只读温度 + 开关，不碰不可见的 5 个子项。
     * 保留已有子项字段，避免弹窗刚关就把数据裁掉（下次打开 refresh 再补全）。
     */
    internal fun readChipNow() {
        val dev = obtainDevice() ?: return
        val temp = invokeGetTemp(dev)
        if (temp == null || !AcControlState.isValidTemp(temp)) {
            readFailures++
            log("chip read invalid raw=$temp failures=$readFailures")
            return
        }
        readFailures = 0
        val started = AcControlState.parseStartState(invokeGetInt(dev, "getAcStartState"))
        val cur = sink.value
        if (cur != null && cur.temperatureC == temp && cur.started == started) return
        sink.value = (cur ?: AcUiState(temperatureC = temp, started = started))
            .copy(temperatureC = temp, started = started)
        log("chip read t=$temp started=$started (idle)")
    }

    // ---- 写的同步核（阻塞反射 + 回读重试，只能在 IO 线程调；writeMutex 保证串行）----

    internal suspend fun adjustTemperatureNow(delta: Int) = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val currentTemp = current.temperatureC
        val target = AcControlState.clampTemp(currentTemp + delta)
        if (target == currentTemp) {
            // 边界步进（17 再 − / 33 再 +）：UI 已置灰，这里兜底不发无效写。
            log("step ignored: t=$currentTemp delta=$delta at bound")
            return@withLock
        }
        writeAndConfirm(
            current = current,
            optimistic = current.copy(temperatureC = target),
            methodName = "setAcTemperature",
            args = intArrayOf(AcControlState.TEMP_AREA_MAIN, target, SET_SOURCE_UI_KEY, TEMP_UNIT_CELSIUS),
            expected = target,
            readBack = { invokeGetTemp(it) },
        )
    }

    internal suspend fun stepWindLevelNow(delta: Int) = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val cur = current.windLevel ?: return@withLock
        val target = AcControlState.clampWind(cur + delta)
        if (target == cur) {
            log("wind step ignored: level=$cur delta=$delta at bound")
            return@withLock
        }
        writeAndConfirm(
            current = current,
            optimistic = current.copy(windLevel = target),
            methodName = "setAcWindLevel",
            args = intArrayOf(SET_SOURCE_UI_KEY, target),
            expected = target,
            readBack = { invokeGetInt(it, "getAcWindLevel") },
        )
    }

    internal suspend fun cycleWindModeNow() = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val next = AcWindMode.next(current.windMode)
        writeAndConfirm(
            current = current,
            optimistic = current.copy(windMode = next.raw),
            methodName = "setAcWindMode",
            args = intArrayOf(SET_SOURCE_UI_KEY, next.raw),
            expected = next.raw,
            readBack = { invokeGetInt(it, "getAcWindMode") },
        )
    }

    internal suspend fun toggleCycleModeNow() = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val cur = current.cycleMode ?: return@withLock
        val target = AcControlState.toggleCycle(cur)
        writeAndConfirm(
            current = current,
            optimistic = current.copy(cycleMode = target),
            methodName = "setAcCycleMode",
            args = intArrayOf(SET_SOURCE_UI_KEY, target),
            expected = target,
            readBack = { invokeGetInt(it, "getAcCycleMode") },
        )
    }

    internal suspend fun toggleVentilationNow() = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val cur = current.ventilation ?: return@withLock
        val turnOn = !cur
        val target = if (turnOn) AcControlState.SWITCH_ON else AcControlState.SWITCH_OFF
        val prevWind = current.windLevel
        val ok = writeAndConfirm(
            current = current,
            optimistic = current.copy(ventilation = turnOn),
            methodName = "setAcVentilationState",
            args = intArrayOf(SET_SOURCE_UI_KEY, target),
            expected = target,
            readBack = { invokeGetInt(it, "getAcVentilationState") },
        )
        // 实车反馈（2026-11-28）：开通风会被 HAL 顺手把风量拉到 1 档。
        // 原风量 ≥1 时强制写回，保证「通风不改风量」；原风量为 0（空调关）时不回写，
        // 否则通风没有风，与用户预期相反。
        if (ok && turnOn) {
            val dev = obtainDevice() ?: return@withLock
            val now = invokeGetInt(dev, "getAcWindLevel")
            if (prevWind != null && prevWind > 0 && now != null && now != prevWind) {
                log("ventilation pulled wind to $now, restoring $prevWind")
                restoreWindLevel(dev, prevWind)
            } else if (now != null && now != current.windLevel) {
                // 原风量 0（空调关）时 HAL 会把风量设为 1：显示同步为真实值，避免面板停留 0。
                sink.value = (sink.value ?: current).copy(windLevel = now)
            }
        }
    }

    /**
     * 通风后把风量写回原值（HAL 会把风量拉到 1 档）。
     * 失败时显示真实读数，不让 UI 停在「以为保住了」的旧值上；toast 仍要弹
     * （用户设置的风量确实没保住）。
     */
    private fun restoreWindLevel(dev: Any, target: Int) {
        val ret = invokeWrite(dev, "setAcWindLevel", intArrayOf(SET_SOURCE_UI_KEY, target))
        if (ret == AcControlState.COMMAND_SUCCESS) {
            for (attempt in 0 until CONFIRM_ATTEMPTS) {
                if (attempt > 0) sleepMs(CONFIRM_RETRY_MS)
                val actual = invokeGetInt(dev, "getAcWindLevel")
                if (actual == target) {
                    logUnconditional("write setAcWindLevel expect=$target ret=$ret confirmed=$actual")
                    return
                }
            }
        }
        val actual = invokeGetInt(dev, "getAcWindLevel")
        val current = sink.value ?: return
        sink.value = current.copy(windLevel = actual)
        logUnconditional("vent wind restore FAILED expect=$target ret=$ret actual=$actual")
        onWriteFailed()
    }

    internal suspend fun toggleCompressorNow() = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val cur = current.compressor ?: return@withLock
        val target = if (cur) AcControlState.SWITCH_OFF else AcControlState.SWITCH_ON
        writeAndConfirm(
            current = current,
            optimistic = current.copy(compressor = target == AcControlState.SWITCH_ON),
            methodName = "setAcCompressorMode",
            args = intArrayOf(SET_SOURCE_UI_KEY, target),
            expected = target,
            readBack = { invokeGetInt(it, "getAcCompressorMode") },
        )
    }

    internal suspend fun togglePowerNow() = writeMutex.withLock {
        val current = sink.value ?: return@withLock
        val turnOn = current.started != true
        val target = if (turnOn) AcControlState.AC_START_ON else AcControlState.AC_START_OFF
        writeAndConfirm(
            current = current,
            optimistic = current.copy(started = turnOn),
            methodName = if (turnOn) "start" else "stop",
            args = intArrayOf(SET_SOURCE_UI_KEY),
            expected = target,
            readBack = { invokeGetInt(it, "getAcStartState") },
        )
    }

    /**
     * 通用写链路：乐观更新 → 反射写 → 返回码判定 → 回读确认（最多
     * [CONFIRM_ATTEMPTS] 次）→ 不一致回滚 + [onWriteFailed]。
     * 调用方必须已持有 [writeMutex]。
     */
    private fun writeAndConfirm(
        current: AcUiState,
        optimistic: AcUiState,
        methodName: String,
        args: IntArray,
        expected: Int,
        readBack: (Any) -> Int?,
    ): Boolean {
        // 乐观更新（车况助手反例：写后不回读也不看返回值；这里写失败必回滚）。
        sink.value = optimistic

        val dev = obtainDevice()
        if (dev == null) {
            rollback(current, methodName, reason = "no-device")
            return false
        }
        val ret = invokeWrite(dev, methodName, args)
        if (ret == null) {
            rollback(current, methodName, reason = "write-exception ${lastWriteError.orEmpty()}".trimEnd())
            return false
        }
        if (ret != AcControlState.COMMAND_SUCCESS) {
            rollback(current, methodName, reason = "ret=$ret")
            return false
        }

        // 写后回读确认（最多 2 次；首次不 match 多半是车上 CAN 还没生效）。
        for (attempt in 0 until CONFIRM_ATTEMPTS) {
            if (attempt > 0) sleepMs(CONFIRM_RETRY_MS)
            val actual = readBack(dev)
            if (actual != null && actual == expected) {
                // 温度行保持 #278-PA 实车验收契约 `write t=NN ret=0 confirmed=NN`；
                // PB 的其它方法带方法名，便于实车逐项 grep。
                val label = if (methodName == "setAcTemperature") "t=$expected" else "$methodName expect=$expected"
                logUnconditional("write $label ret=$ret confirmed=$actual")
                return true
            }
            log("confirm mismatch $methodName read=$actual expect=$expected attempt=$attempt")
        }
        rollback(current, methodName, reason = "confirm-timeout")
        return false
    }

    private fun rollback(previous: AcUiState, methodName: String, reason: String) {
        sink.value = previous
        logUnconditional("write FAILED $methodName reason=$reason rolledBack")
        onWriteFailed()
    }

    /**
     * `Class.forName` → `getInstance(BydPermissionContext)`，成功后缓存实例。
     * 失败（无类/无 context/抛异常/返回 null）返回 null 并留一行原因日志。
     */
    private fun obtainDevice(): Any? {
        device?.let { return it }
        val ctx = context ?: run {
            logUnconditional("init failed: no context")
            return null
        }
        val cls = classLookup(AC_DEVICE_CLASS) ?: run {
            logUnconditional("init failed: class missing ($AC_DEVICE_CLASS)")
            return null
        }
        return try {
            val instance = cls.getMethod("getInstance", Context::class.java)
                .invoke(null, BydPermissionContext(ctx))
            if (instance == null) {
                logUnconditional("init failed: getInstance returned null")
                null
            } else {
                device = instance
                log("device ready (via BydPermissionContext)")
                instance
            }
        } catch (t: Throwable) {
            logUnconditional("init failed: ${describe(t)}")
            null
        }
    }

    private fun invokeGetTemp(dev: Any): Int? = runCatching {
        dev.javaClass
            .getMethod("getTemprature", Int::class.javaPrimitiveType)
            .invoke(dev, AcControlState.TEMP_AREA_MAIN) as? Int
    }.getOrElse {
        log("getTemprature failed: ${describe(it)}")
        null
    }

    /** 无参 int 读方法（`getAcWindLevel` / `getAcWindMode` / …）。 */
    private fun invokeGetInt(dev: Any, method: String): Int? = runCatching {
        dev.javaClass.getMethod(method).invoke(dev) as? Int
    }.getOrElse {
        log("$method failed: ${describe(it)}")
        null
    }

    /** 全 int 参数的写方法（`start(0)` / `setAcWindLevel(0, n)` / …）。 */
    private fun invokeWrite(dev: Any, method: String, args: IntArray): Int? = runCatching {
        val types = Array<Class<*>>(args.size) { Int::class.javaPrimitiveType!! }
        val boxed = Array<Any>(args.size) { args[it] as Any }
        dev.javaClass.getMethod(method, *types).invoke(dev, *boxed) as? Int
    }.getOrElse {
        lastWriteError = describe(it)
        log("$method failed: $lastWriteError")
        null
    }

    /** 剥到最内层异常（`InvocationTargetException.cause` 才是真相），同探针。 */
    private fun describe(e: Throwable): String {
        var root = e
        while (root.cause != null && root.cause !== root) root = root.cause!!
        val msg = root.message?.replace('\n', ' ')?.take(160) ?: "-"
        return "${root.javaClass.simpleName}:$msg"
    }

    private companion object {
        /** SDK `BYDAutoAcDevice` 全限定名（与探针 #188 同源）。 */
        const val AC_DEVICE_CLASS = "android.hardware.bydauto.ac.BYDAutoAcDevice"

        /** 写来源恒传 `AC_CTRL_SOURCE_UI_KEY = 0`（所有写操作第一参数）。 */
        const val SET_SOURCE_UI_KEY = 0

        /** 温度单位恒传 `AC_TEMPERATURE_UNIT_OC = 1`（℃）。 */
        const val TEMP_UNIT_CELSIUS = 1

        /** 回读确认尝试次数（首次立即读，不 match 再等一轮重读一次）。 */
        const val CONFIRM_ATTEMPTS = 2

        /** 回读重试间隔（毫秒）。 */
        const val CONFIRM_RETRY_MS = 400L

        /** IDLE 档轮询间隔：只刷 chip（温度 + 开关），车机原生面板改动最多滞后这么久。 */
        const val IDLE_POLL_MS = 5000L

        /** SHEET 档轮询间隔：弹窗打开，全量 6 项，保证面板内的手动改动快速跟上。 */
        const val SHEET_POLL_MS = 1000L
    }
}
