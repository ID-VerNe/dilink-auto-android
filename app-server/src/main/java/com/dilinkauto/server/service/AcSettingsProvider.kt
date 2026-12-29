package com.dilinkauto.server.service

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.EnumMap

/** 空调轮询档位（issue #278-PB 实车反馈：不可见时不轮询全量，省资源）。 */
internal enum class AcPollMode {
    /** 只在侧边栏显示 chip：只读温度 + 开关，5s 一次。 */
    IDLE,

    /** 弹出设置块打开：全量读 6 项，1s 一次。 */
    SHEET,
}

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
 * 线程与并发模型：
 * - 反射是阻塞 binder 调用，全部走 [ioDispatcher]（调用方不得用 Main）；
 * - 写入口立即在内存施加限幅后的乐观更新并合入期望状态队列，由单一写协程顺序消费；
 *   连点温度/风量时自动合并到最新目标，并打断同控件正在挂起的回读重试等待；
 * - 回读重试使用挂起接缝 [delayMs]（默认 `kotlinx.coroutines.delay`），等待期间释放 [writeMutex]，
 *   不阻塞 `Dispatchers.IO` 线程，也不阻塞 [refresh] 与轮询读；
 * - 按控件维度追踪写代数，防止并发读覆盖尚未确认的乐观更新字段。
 */
@Suppress("LongParameterList", "LargeClass")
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
    /** 回读重试挂起等待接缝：生产走 `delay`，单测可走虚拟时钟或立即返回。 */
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    /** IO 调度器接缝。 */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private enum class Control {
        TEMP,
        WIND_LEVEL,
        WIND_MODE,
        CYCLE_MODE,
        VENTILATION,
        COMPRESSOR,
        POWER,
    }

    private data class RollbackSlot(val value: Any?)

    private class HalWriteCommand(
        val methodName: String,
        val args: IntArray,
        val expected: Int,
        val readBack: (Any) -> Int?,
    )

    private class PendingWrite(
        val control: Control,
        val generation: Long,
        val command: HalWriteCommand,
        val confirmedFieldValue: Any?,
        val prevWindForVentOn: Int? = null,
    )

    private sealed interface WriteOutcome {
        data object Confirmed : WriteOutcome
        data object Superseded : WriteOutcome
        data class Failed(val reason: String) : WriteOutcome
    }

    /** 只读出口，供 UI `collectAsState`。 */
    val state: StateFlow<AcUiState?> = sink.asStateFlow()

    private var readJob: Job? = null
    private var refreshJob: Job? = null
    private var writerJob: Job? = null

    /** 仅保护同步 HAL 反射读写调用；挂起重试 [delayMs] 期间必须释放。 */
    private val writeMutex = Mutex()

    /** 保护内存期望状态队列、乐观更新、每控件代数与回滚基线的轻量互斥锁（绝不做 IO/挂起）。 */
    private val stateLock = Any()

    private val pendingWrites = LinkedHashMap<Control, PendingWrite>()
    private val generations = EnumMap<Control, Long>(Control::class.java)
    private val confirmedGenerations = EnumMap<Control, Long>(Control::class.java)
    private val rollbackValues = EnumMap<Control, RollbackSlot>(Control::class.java)
    private val waiters = EnumMap<Control, MutableList<Pair<Long, CompletableDeferred<Unit>>>>(Control::class.java)

    private var activeConfirmControl: Control? = null
    private var activeConfirmJob: Job? = null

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
        // 读在 writeMutex 内只包裹同步 HAL 读，合并时按写代数跳过未确认的乐观更新字段。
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
        val jobsToCancel = mutableListOf<Job>()
        synchronized(stateLock) {
            writerJob?.let { jobsToCancel += it }
            writerJob = null
            activeConfirmJob?.cancel()
            activeConfirmJob = null
            activeConfirmControl = null
            pendingWrites.clear()
            rollbackValues.clear()
            for (control in Control.values()) {
                confirmedGenerations[control] = generations[control] ?: 0L
            }
            completeAllWaitersLocked()
        }
        readJob?.let { jobsToCancel += it }
        readJob = null
        refreshJob?.let { jobsToCancel += it }
        refreshJob = null
        jobsToCancel.forEach { it.cancel() }
    }

    /** 弹出块打开时全量读一次初始状态（车况助手 initAutoData 模式）。 */
    fun refresh() {
        // writeMutex 仅在同步反射读期间短暂持有，不等待任何 400ms 回读重试；
        // 写回 sink 时按控件代数保留未确认的乐观更新字段。
        refreshJob?.cancel()
        refreshJob = scope.launch(ioDispatcher) {
            writeMutex.withLock { readAllNow(reason = "refresh") }
        }
    }

    // ---- 写入口（立即乐观更新 + 合入期望状态队列，由单一写协程消费）----

    /** 温度步进（±1）。 */
    fun adjustTemperature(delta: Int) {
        enqueueTemperatureStep(delta, awaitResult = false)
    }

    /** 风量步进（±1，0–7）。 */
    fun stepWindLevel(delta: Int) {
        enqueueWindLevelStep(delta, awaitResult = false)
    }

    /** 出风方向循环切换（吹面 → 面脚 → 脚 → … → 面除霜 → 吹面）。 */
    fun cycleWindMode() {
        enqueueWindModeCycle(awaitResult = false)
    }

    /** 内外循环切换。 */
    fun toggleCycleMode() {
        enqueueCycleModeToggle(awaitResult = false)
    }

    /** 通风开/关切换。 */
    fun toggleVentilation() {
        enqueueVentilationToggle(awaitResult = false)
    }

    /** A/C 压缩机开/关切换。 */
    fun toggleCompressor() {
        enqueueCompressorToggle(awaitResult = false)
    }

    /** 空调开/关切换（`start(0)` / `stop(0)`）。 */
    fun togglePower() {
        enqueuePowerToggle(awaitResult = false)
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
        val snapshot = AcUiState(
            temperatureC = temp,
            started = AcControlState.parseStartState(invokeGetInt(dev, "getAcStartState")),
            windLevel = invokeGetInt(dev, "getAcWindLevel")?.takeIf { AcControlState.isValidWind(it) },
            windMode = invokeGetInt(dev, "getAcWindMode")?.takeIf { AcControlState.isValidWindMode(it) },
            cycleMode = invokeGetInt(dev, "getAcCycleMode")?.takeIf { AcControlState.isValidCycle(it) },
            ventilation = AcControlState.parseOnOff(invokeGetInt(dev, "getAcVentilationState")),
            compressor = AcControlState.parseOnOff(invokeGetInt(dev, "getAcCompressorMode")),
        )
        val updated = mergeAllSnapshot(snapshot)
        updated?.let { next ->
            val modeLabel = AcWindMode.from(next.windMode)
            log(
                "read t=${next.temperatureC} started=${next.started} wind=${next.windLevel}/$modeLabel " +
                    "cycle=${next.cycleMode} vent=${next.ventilation} ac=${next.compressor} reason=$reason",
            )
        }
    }

    private fun mergeAllSnapshot(snapshot: AcUiState): AcUiState? = synchronized(stateLock) {
        val cur = sink.value
        val next = if (cur == null) {
            snapshot
        } else {
            AcUiState(
                temperatureC = pickConfirmed(Control.TEMP, cur.temperatureC, snapshot.temperatureC),
                started = pickConfirmed(Control.POWER, cur.started, snapshot.started),
                windLevel = pickConfirmed(Control.WIND_LEVEL, cur.windLevel, snapshot.windLevel),
                windMode = pickConfirmed(Control.WIND_MODE, cur.windMode, snapshot.windMode),
                cycleMode = pickConfirmed(Control.CYCLE_MODE, cur.cycleMode, snapshot.cycleMode),
                ventilation = pickConfirmed(Control.VENTILATION, cur.ventilation, snapshot.ventilation),
                compressor = pickConfirmed(Control.COMPRESSOR, cur.compressor, snapshot.compressor),
            )
        }
        // 状态没变就不 emit、不打日志（轮询避免无意义刷屏）。
        if (next != cur) {
            sink.value = next
            next
        } else {
            null
        }
    }

    private fun <T> pickConfirmed(control: Control, currentValue: T, polledValue: T): T =
        if (isUnconfirmedLocked(control)) currentValue else polledValue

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
        var updated: Pair<Int, Boolean?>? = null
        synchronized(stateLock) {
            val cur = sink.value
            val nextTemp = if (cur != null && isUnconfirmedLocked(Control.TEMP)) cur.temperatureC else temp
            val nextStarted = if (cur != null && isUnconfirmedLocked(Control.POWER)) cur.started else started
            if (cur != null && cur.temperatureC == nextTemp && cur.started == nextStarted) return
            sink.value = (cur ?: AcUiState(temperatureC = nextTemp, started = nextStarted))
                .copy(temperatureC = nextTemp, started = nextStarted)
            updated = nextTemp to nextStarted
        }
        updated?.let { (nextTemp, nextStarted) ->
            log("chip read t=$nextTemp started=$nextStarted (idle)")
        }
    }

    // ---- 供单测直接等待收敛的内部挂起入口（复用同一期望状态队列与单写协程）----

    internal suspend fun adjustTemperatureNow(delta: Int) {
        enqueueTemperatureStep(delta, awaitResult = true)?.await()
    }

    internal suspend fun stepWindLevelNow(delta: Int) {
        enqueueWindLevelStep(delta, awaitResult = true)?.await()
    }

    internal suspend fun cycleWindModeNow() {
        enqueueWindModeCycle(awaitResult = true)?.await()
    }

    internal suspend fun toggleCycleModeNow() {
        enqueueCycleModeToggle(awaitResult = true)?.await()
    }

    internal suspend fun toggleVentilationNow() {
        enqueueVentilationToggle(awaitResult = true)?.await()
    }

    internal suspend fun toggleCompressorNow() {
        enqueueCompressorToggle(awaitResult = true)?.await()
    }

    internal suspend fun togglePowerNow() {
        enqueuePowerToggle(awaitResult = true)?.await()
    }

    // ---- 期望状态入队与乐观更新 ----

    private fun enqueueTemperatureStep(delta: Int, awaitResult: Boolean): CompletableDeferred<Unit>? {
        var boundLog: String? = null
        val result = enqueueWrite(Control.TEMP, awaitResult) { current ->
            val currentTemp = current.temperatureC
            val target = AcControlState.clampTemp(currentTemp + delta)
            if (target == currentTemp) {
                // 边界步进（17 再 − / 33 再 +）：UI 已置灰，这里兜底不发无效写。
                boundLog = "step ignored: t=$currentTemp delta=$delta at bound"
                return@enqueueWrite null
            }
            EnqueueSpec(
                optimistic = current.copy(temperatureC = target),
                rollbackValue = currentTemp,
                command = HalWriteCommand(
                    methodName = "setAcTemperature",
                    args = intArrayOf(AcControlState.TEMP_AREA_MAIN, target, SET_SOURCE_UI_KEY, TEMP_UNIT_CELSIUS),
                    expected = target,
                    readBack = { invokeGetTemp(it) },
                ),
                confirmedFieldValue = target,
            )
        }
        boundLog?.let { log(it) }
        return result
    }

    private fun enqueueWindLevelStep(delta: Int, awaitResult: Boolean): CompletableDeferred<Unit>? {
        var boundLog: String? = null
        val result = enqueueWrite(Control.WIND_LEVEL, awaitResult) { current ->
            val cur = current.windLevel ?: return@enqueueWrite null
            val target = AcControlState.clampWind(cur + delta)
            if (target == cur) {
                boundLog = "wind step ignored: level=$cur delta=$delta at bound"
                return@enqueueWrite null
            }
            EnqueueSpec(
                optimistic = current.copy(windLevel = target),
                rollbackValue = cur,
                command = HalWriteCommand(
                    methodName = "setAcWindLevel",
                    args = intArrayOf(SET_SOURCE_UI_KEY, target),
                    expected = target,
                    readBack = { invokeGetInt(it, "getAcWindLevel") },
                ),
                confirmedFieldValue = target,
            )
        }
        boundLog?.let { log(it) }
        return result
    }

    private fun enqueueWindModeCycle(awaitResult: Boolean): CompletableDeferred<Unit>? =
        enqueueWrite(Control.WIND_MODE, awaitResult) { current ->
            val next = AcWindMode.next(current.windMode)
            EnqueueSpec(
                optimistic = current.copy(windMode = next.raw),
                rollbackValue = current.windMode,
                command = HalWriteCommand(
                    methodName = "setAcWindMode",
                    args = intArrayOf(SET_SOURCE_UI_KEY, next.raw),
                    expected = next.raw,
                    readBack = { invokeGetInt(it, "getAcWindMode") },
                ),
                confirmedFieldValue = next.raw,
            )
        }

    private fun enqueueCycleModeToggle(awaitResult: Boolean): CompletableDeferred<Unit>? =
        enqueueWrite(Control.CYCLE_MODE, awaitResult) { current ->
            val cur = current.cycleMode ?: return@enqueueWrite null
            val target = AcControlState.toggleCycle(cur)
            EnqueueSpec(
                optimistic = current.copy(cycleMode = target),
                rollbackValue = cur,
                command = HalWriteCommand(
                    methodName = "setAcCycleMode",
                    args = intArrayOf(SET_SOURCE_UI_KEY, target),
                    expected = target,
                    readBack = { invokeGetInt(it, "getAcCycleMode") },
                ),
                confirmedFieldValue = target,
            )
        }

    private fun enqueueVentilationToggle(awaitResult: Boolean): CompletableDeferred<Unit>? =
        enqueueWrite(Control.VENTILATION, awaitResult) { current ->
            val cur = current.ventilation ?: return@enqueueWrite null
            val turnOn = !cur
            val target = if (turnOn) AcControlState.SWITCH_ON else AcControlState.SWITCH_OFF
            EnqueueSpec(
                optimistic = current.copy(ventilation = turnOn),
                rollbackValue = cur,
                command = HalWriteCommand(
                    methodName = "setAcVentilationState",
                    args = intArrayOf(SET_SOURCE_UI_KEY, target),
                    expected = target,
                    readBack = { invokeGetInt(it, "getAcVentilationState") },
                ),
                confirmedFieldValue = turnOn,
                prevWindForVentOn = if (turnOn) current.windLevel else null,
            )
        }

    private fun enqueueCompressorToggle(awaitResult: Boolean): CompletableDeferred<Unit>? =
        enqueueWrite(Control.COMPRESSOR, awaitResult) { current ->
            val cur = current.compressor ?: return@enqueueWrite null
            val turnOn = !cur
            val target = if (turnOn) AcControlState.SWITCH_ON else AcControlState.SWITCH_OFF
            EnqueueSpec(
                optimistic = current.copy(compressor = turnOn),
                rollbackValue = cur,
                command = HalWriteCommand(
                    methodName = "setAcCompressorMode",
                    args = intArrayOf(SET_SOURCE_UI_KEY, target),
                    expected = target,
                    readBack = { invokeGetInt(it, "getAcCompressorMode") },
                ),
                confirmedFieldValue = turnOn,
            )
        }

    private fun enqueuePowerToggle(awaitResult: Boolean): CompletableDeferred<Unit>? =
        enqueueWrite(Control.POWER, awaitResult) { current ->
            val turnOn = current.started != true
            val target = if (turnOn) AcControlState.AC_START_ON else AcControlState.AC_START_OFF
            EnqueueSpec(
                optimistic = current.copy(started = turnOn),
                rollbackValue = current.started,
                command = HalWriteCommand(
                    methodName = if (turnOn) "start" else "stop",
                    args = intArrayOf(SET_SOURCE_UI_KEY),
                    expected = target,
                    readBack = { invokeGetInt(it, "getAcStartState") },
                ),
                confirmedFieldValue = turnOn,
            )
        }

    private class EnqueueSpec(
        val optimistic: AcUiState,
        val rollbackValue: Any?,
        val command: HalWriteCommand,
        val confirmedFieldValue: Any?,
        val prevWindForVentOn: Int? = null,
    )

    private fun enqueueWrite(
        control: Control,
        awaitResult: Boolean,
        buildSpec: (AcUiState) -> EnqueueSpec?,
    ): CompletableDeferred<Unit>? {
        var jobToStart: Job? = null
        var deferred: CompletableDeferred<Unit>? = null
        synchronized(stateLock) {
            val spec = sink.value?.let(buildSpec) ?: return null
            if (!rollbackValues.containsKey(control)) {
                rollbackValues[control] = RollbackSlot(spec.rollbackValue)
            }
            val nextGen = (generations[control] ?: 0L) + 1L
            generations[control] = nextGen
            // 立即施加乐观更新，保证连点反馈零延迟。
            sink.value = spec.optimistic
            // 同控件旧的待写条目直接被最新目标覆盖（合并）。
            pendingWrites[control] = PendingWrite(
                control = control,
                generation = nextGen,
                command = spec.command,
                confirmedFieldValue = spec.confirmedFieldValue,
                prevWindForVentOn = spec.prevWindForVentOn,
            )
            // 若当前正在挂起等待同一控件的回读重试，立即打断以转向最新目标。
            if (activeConfirmControl == control) {
                activeConfirmJob?.cancel()
            }
            if (awaitResult) {
                val waiter = CompletableDeferred<Unit>()
                waiters.getOrPut(control) { mutableListOf() }.add(nextGen to waiter)
                deferred = waiter
            }
            if (writerJob == null) {
                val job = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    runWriterLoop()
                }
                writerJob = job
                jobToStart = job
            }
        }
        jobToStart?.start()
        return deferred
    }

    // ---- 单一写协程主循环 ----

    private suspend fun runWriterLoop() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (currentCoroutineContext().isActive) {
                val next = synchronized(stateLock) {
                    val iter = pendingWrites.entries.iterator()
                    if (!iter.hasNext()) {
                        if (writerJob === myJob) writerJob = null
                        null
                    } else {
                        val entry = iter.next()
                        iter.remove()
                        entry.value
                    }
                } ?: break
                processPendingWrite(next)
            }
        } finally {
            synchronized(stateLock) {
                if (writerJob === myJob) {
                    writerJob = null
                    // 若因取消提前退出，唤醒可能挂起的内部单测 waiter，避免永久悬挂。
                    if (pendingWrites.isEmpty()) {
                        completeAllWaitersLocked()
                    }
                }
            }
        }
    }

    private suspend fun processPendingWrite(write: PendingWrite) {
        when (val outcome = writeAndConfirm(write)) {
            WriteOutcome.Confirmed -> {
                val stillLatest = synchronized(stateLock) {
                    if (isSupersededLocked(write.control, write.generation)) {
                        // 虽然已有更新的点击到达，但本次 HAL 写已真实生效，更新回滚基线为最新确认值。
                        rollbackValues[write.control] = RollbackSlot(write.confirmedFieldValue)
                        completeWaitersUpToLocked(write.control, write.generation)
                        false
                    } else {
                        confirmedGenerations[write.control] = write.generation
                        rollbackValues.remove(write.control)
                        completeWaitersUpToLocked(write.control, write.generation)
                        true
                    }
                }
                // 实车反馈（2026-11-28）：开通风会被 HAL 顺手把风量拉到 1 档。
                // 原风量 ≥1 时强制写回，保证「通风不改风量」；原风量为 0（空调关）时不回写，
                // 否则通风没有风，与用户预期相反。
                val isVentOn = write.control == Control.VENTILATION &&
                    write.command.expected == AcControlState.SWITCH_ON
                if (stillLatest && isVentOn) {
                    handleVentilationWindPostWrite(write.prevWindForVentOn)
                }
            }

            WriteOutcome.Superseded -> {
                // 已被同控件新点击取代：不回滚、不报失败，由下一轮循环直接写最新目标。
                synchronized(stateLock) {
                    completeWaitersUpToLocked(write.control, write.generation)
                }
            }

            is WriteOutcome.Failed -> {
                var shouldNotifyFailure = false
                synchronized(stateLock) {
                    if (!isSupersededLocked(write.control, write.generation)) {
                        val rollback = rollbackValues.remove(write.control)
                        if (rollback != null) {
                            sink.value?.let { cur ->
                                sink.value = applyField(cur, write.control, rollback.value)
                            }
                        }
                        confirmedGenerations[write.control] = write.generation
                        shouldNotifyFailure = true
                    }
                    completeWaitersUpToLocked(write.control, write.generation)
                }
                if (shouldNotifyFailure) {
                    logUnconditional("write FAILED ${write.command.methodName} reason=${outcome.reason} rolledBack")
                    onWriteFailed()
                }
            }
        }
    }

    private suspend fun handleVentilationWindPostWrite(prevWind: Int?) {
        val dev = writeMutex.withLock { obtainDevice() } ?: return
        val now = writeMutex.withLock { invokeGetInt(dev, "getAcWindLevel") }
        if (prevWind != null && prevWind > 0 && now != null && now != prevWind) {
            // 若用户在通风期间已手动点过风量，则尊重用户的新风量指令，不覆盖。
            if (synchronized(stateLock) { isUnconfirmedLocked(Control.WIND_LEVEL) }) return
            log("ventilation pulled wind to $now, restoring $prevWind")
            restoreWindLevel(dev, prevWind)
        } else if (now != null && now != prevWind) {
            // 原风量 0（空调关）时 HAL 会把风量设为 1：显示同步为真实值，避免面板停留 0。
            synchronized(stateLock) {
                if (!isUnconfirmedLocked(Control.WIND_LEVEL)) {
                    sink.value?.let { cur -> sink.value = cur.copy(windLevel = now) }
                }
            }
        }
    }

    /**
     * 通风后把风量写回原值（HAL 会把风量拉到 1 档），使用挂起等待并在 [delayMs] 期间释放 [writeMutex]。
     * 失败时显示真实读数，不让 UI 停在「以为保住了」的旧值上；toast 仍要弹
     * （用户设置的风量确实没保住）。
     */
    private suspend fun restoreWindLevel(dev: Any, target: Int) {
        val ret = writeMutex.withLock {
            invokeWrite(dev, "setAcWindLevel", intArrayOf(SET_SOURCE_UI_KEY, target))
        }
        if (ret == AcControlState.COMMAND_SUCCESS && confirmWindRestore(dev, target, ret)) return
        val actual = writeMutex.withLock { invokeGetInt(dev, "getAcWindLevel") }
        val updated = synchronized(stateLock) {
            val current = sink.value
            if (isUnconfirmedLocked(Control.WIND_LEVEL) || current == null) {
                false
            } else {
                sink.value = current.copy(windLevel = actual)
                true
            }
        }
        if (updated) {
            logUnconditional("vent wind restore FAILED expect=$target ret=$ret actual=$actual")
            onWriteFailed()
        }
    }

    private suspend fun confirmWindRestore(dev: Any, target: Int, ret: Int): Boolean {
        var done = false
        var attempt = 0
        while (attempt < CONFIRM_ATTEMPTS && !done) {
            if (attempt > 0) delayMs(CONFIRM_RETRY_MS)
            val overridden = synchronized(stateLock) { isUnconfirmedLocked(Control.WIND_LEVEL) }
            if (overridden) {
                done = true
            } else {
                val actual = writeMutex.withLock { invokeGetInt(dev, "getAcWindLevel") }
                if (actual == target) {
                    logUnconditional("write setAcWindLevel expect=$target ret=$ret confirmed=$actual")
                    done = true
                }
            }
            attempt++
        }
        return done
    }

    /**
     * 通用写链路：反射写 → 返回码判定 → 回读确认（最多 [CONFIRM_ATTEMPTS] 次）。
     * 每次反射读写在 [writeMutex] 内执行，重试等待 [delayMs] 在锁外挂起，并支持同控件新点击打断。
     */
    private suspend fun writeAndConfirm(write: PendingWrite): WriteOutcome {
        val (dev, ret, writeErr) = writeMutex.withLock {
            val d = obtainDevice()
            if (d == null) {
                Triple(null, null, null)
            } else {
                lastWriteError = null
                val r = invokeWrite(d, write.command.methodName, write.command.args)
                Triple(d, r, lastWriteError)
            }
        }
        val immediateFailure = when {
            dev == null -> "no-device"
            ret == null -> "write-exception ${writeErr.orEmpty()}".trimEnd()
            ret != AcControlState.COMMAND_SUCCESS -> "ret=$ret"
            else -> null
        }
        return if (immediateFailure != null) {
            supersededOrFailed(write, immediateFailure)
        } else {
            confirmReadback(dev!!, write, ret!!)
        }
    }

    private suspend fun confirmReadback(dev: Any, write: PendingWrite, ret: Int): WriteOutcome {
        var outcome: WriteOutcome? = null
        var attempt = 0
        while (attempt < CONFIRM_ATTEMPTS && outcome == null) {
            if (attempt > 0 && !isSuperseded(write.control, write.generation)) {
                awaitConfirmRetry(write.control, write.generation)
            }
            outcome = if (attempt > 0 && isSuperseded(write.control, write.generation)) {
                WriteOutcome.Superseded
            } else {
                tryReadbackOnce(dev, write, ret, attempt)
            }
            attempt++
        }
        return outcome ?: supersededOrFailed(write, "confirm-timeout")
    }

    private suspend fun tryReadbackOnce(
        dev: Any,
        write: PendingWrite,
        ret: Int,
        attempt: Int,
    ): WriteOutcome? {
        val cmd = write.command
        val actual = writeMutex.withLock { cmd.readBack(dev) }
        if (actual != null && actual == cmd.expected) {
            // 温度行保持 #278-PA 实车验收契约 `write t=NN ret=0 confirmed=NN`；
            // PB 的其它方法带方法名，便于实车逐项 grep。
            val label = if (cmd.methodName == "setAcTemperature") {
                "t=${cmd.expected}"
            } else {
                "${cmd.methodName} expect=${cmd.expected}"
            }
            logUnconditional("write $label ret=$ret confirmed=$actual")
            return WriteOutcome.Confirmed
        }
        log("confirm mismatch ${cmd.methodName} read=$actual expect=${cmd.expected} attempt=$attempt")
        return null
    }

    private fun supersededOrFailed(write: PendingWrite, reason: String): WriteOutcome =
        if (isSuperseded(write.control, write.generation)) {
            WriteOutcome.Superseded
        } else {
            WriteOutcome.Failed(reason)
        }

    /**
     * 在锁外挂起等待 [CONFIRM_RETRY_MS]。
     * - 同控件新点击到达时仅取消子协程，方法正常返回并由外层判定 superseded；
     * - [stop] 取消写协程时父协程取消会抛出 [CancellationException]，直接退出而不触发失败回调。
     */
    private suspend fun awaitConfirmRetry(control: Control, generation: Long) {
        coroutineScope {
            val waitJob = launch { delayMs(CONFIRM_RETRY_MS) }
            synchronized(stateLock) {
                if (isSupersededLocked(control, generation)) {
                    waitJob.cancel()
                } else {
                    activeConfirmControl = control
                    activeConfirmJob = waitJob
                }
            }
            try {
                waitJob.join()
            } catch (e: CancellationException) {
                waitJob.cancel()
                throw e
            } finally {
                synchronized(stateLock) {
                    if (activeConfirmJob === waitJob) {
                        activeConfirmJob = null
                        activeConfirmControl = null
                    }
                }
            }
        }
    }

    private fun isUnconfirmedLocked(control: Control): Boolean =
        (generations[control] ?: 0L) != (confirmedGenerations[control] ?: 0L)

    private fun isSupersededLocked(control: Control, generation: Long): Boolean =
        (generations[control] ?: 0L) != generation

    private fun isSuperseded(control: Control, generation: Long): Boolean =
        synchronized(stateLock) { isSupersededLocked(control, generation) }

    private fun completeWaitersUpToLocked(control: Control, generation: Long) {
        val list = waiters[control] ?: return
        val iter = list.iterator()
        while (iter.hasNext()) {
            val (waiterGen, deferred) = iter.next()
            if (waiterGen <= generation) {
                deferred.complete(Unit)
                iter.remove()
            }
        }
        if (list.isEmpty()) waiters.remove(control)
    }

    private fun completeAllWaitersLocked() {
        waiters.values.forEach { list ->
            list.forEach { (_, deferred) -> deferred.complete(Unit) }
        }
        waiters.clear()
    }

    private fun applyField(state: AcUiState, control: Control, value: Any?): AcUiState = when (control) {
        Control.TEMP -> state.copy(temperatureC = value as Int)
        Control.WIND_LEVEL -> state.copy(windLevel = value as Int?)
        Control.WIND_MODE -> state.copy(windMode = value as Int?)
        Control.CYCLE_MODE -> state.copy(cycleMode = value as Int?)
        Control.VENTILATION -> state.copy(ventilation = value as Boolean?)
        Control.COMPRESSOR -> state.copy(compressor = value as Boolean?)
        Control.POWER -> state.copy(started = value as Boolean?)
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
        val boxed = Array<Any>(args.size) { args[it] }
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

    internal companion object {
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
