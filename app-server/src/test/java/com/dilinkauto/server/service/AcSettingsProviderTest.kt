package com.dilinkauto.server.service

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 空调反射读写层的回归网（issue #278-PA）。
 *
 * 仿 [com.dilinkauto.server.probe.BydVehicleProbeTest]：fake 设备类照抄 SDK 签名
 * （`static getInstance(Context)` / `getTemprature(int)` / `setAcTemperature(int,int,int,int)`），
 * 经 `classLookup` 接缝注入，让 JVM 上真实跑反射主路径——方法名/参数写错会立刻
 * 变 `NoSuchMethodException`。
 *
 * 不可接受行为 = 抛异常（车机进程崩溃）与**写失败静默**（UX 表 S4：乐观更新冒充成功）。
 */
class AcSettingsProviderTest {

    private class Harness(
        device: Class<*>? = FakeAcDevice::class.java,
        context: Context? = android.content.ContextWrapper(null),
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        delayMs: suspend (Long) -> Unit = { /* 单测默认不等待 */ },
    ) {
        val sink = MutableStateFlowHolder()
        val logs = mutableListOf<String>()
        val unconditionalLogs = mutableListOf<String>()
        var writeFailedCount = 0
        val provider = AcSettingsProvider(
            scope = scope,
            context = context,
            sink = sink.flow,
            onWriteFailed = { writeFailedCount++ },
            log = { logs += it },
            logUnconditional = { unconditionalLogs += it },
            classLookup = { name ->
                if (name.endsWith("BYDAutoAcDevice") && device != null) device else null
            },
            delayMs = delayMs,
            ioDispatcher = ioDispatcher,
        )
    }

    /** `MutableStateFlow<AcUiState?>` 的持有者（Kotlin 类型推断辅助）。 */
    private class MutableStateFlowHolder {
        val flow = kotlinx.coroutines.flow.MutableStateFlow<AcUiState?>(null)
        val value: AcUiState? get() = flow.value
    }

    private fun newHarness(device: Class<*>? = FakeAcDevice::class.java): Harness {
        AcSettingsProviderTestHarness.device = null
        return Harness(device = device)
    }

    @Test
    fun `read path fills state via reflection`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")

        val state = h.sink.value
        assertTrue("读链路必须灌入温度：${h.unconditionalLogs}", state != null)
        assertEquals(22, state?.temperatureC)
        assertEquals(true, state?.started)
        assertTrue("读成功走常规日志：${h.logs}", h.logs.any { it.contains("read t=22 started=true") })
    }

    @Test
    fun `getInstance must receive the permission wrapper`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")

        assertTrue(
            "设备实例化必须经 BydPermissionContext（#188），fake 直接记录收到的类型",
            AcSettingsProviderTestHarness.device?.contextIsWrapper == true,
        )
    }

    @Test
    fun `missing class keeps chip hidden with one reason line`() {
        val h = newHarness(device = null)
        h.provider.readAllNow(reason = "test")

        assertNull("类缺失时 state 必须保持 null（chip 不渲染）", h.sink.value)
        assertTrue(
            "不留死入口但要留一行原因：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("class missing") },
        )
    }

    @Test
    fun `server-side denial is reported not thrown`() {
        val h = newHarness(device = ServerDeniedDevice::class.java)
        h.provider.readAllNow(reason = "test")

        assertNull("getInstance 抛 SecurityException（服务端校验）时不得崩溃", h.sink.value)
        assertTrue(
            "服务端拒绝必须留一行证据：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("init failed") && it.contains("SecurityException") },
        )
    }

    @Test
    fun `first read of sentinel keeps chip hidden`() {
        // fake 在首次 readAllNow 里才创建，改用「读数即哨兵」的设备类。
        val cold = newHarness(device = ColdSentinelDevice::class.java)
        cold.provider.readAllNow(reason = "test")

        assertNull("首次读就是哨兵 → state 保持 null（chip 不渲染，不留死入口）", cold.sink.value)
        assertTrue(
            "首次读失败必须留一行原因：${cold.unconditionalLogs}",
            cold.unconditionalLogs.any { it.contains("no valid temperature") },
        )
    }

    @Test
    fun `sentinel temperature keeps chip hidden`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // 先建立有效 state（fake 亦在此创建）
        assertEquals(22, h.sink.value?.temperatureC)
        AcSettingsProviderTestHarness.device?.temperature = 0 // 再把读数换回哨兵

        h.provider.readAllNow(reason = "test")

        assertEquals(
            "无效读数（AC_TEMP_INVALID=0）不得上屏，保留旧值不清屏",
            22,
            h.sink.value?.temperatureC,
        )
        assertTrue(
            "读数变无效留一行原因：${h.logs}",
            h.logs.any { it.contains("read invalid") },
        )
    }

    @Test
    fun `adjust writes area1 source0 unit1 and confirms by readback`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        runBlocking { h.provider.adjustTemperatureNow(+1) }

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals(
            "写调用必须逐参对齐 #277 §2 矩阵：area=1主驾, value=23, source=0 UI_KEY, unit=1℃",
            listOf(FakeAcDevice.AcWriteCall(type = 1, value = 23, source = 0, unit = 1)),
            fake.writes,
        )
        assertEquals(23, h.sink.value?.temperatureC)
        assertEquals("写成功必须确认 0 次 UI 失败提示", 0, h.writeFailedCount)
        assertTrue(
            "写成功确认行（实车验收 grep 目标）：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("write t=23 ret=0 confirmed=23") },
        )
    }

    @Test
    fun `rapid repeated steps coalesce and converge to 25C`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // t=22

        // 并发三次 +：立即累加乐观目标并合并写，最终收敛到 25℃，不丢步、不误报失败。
        runBlocking {
            coroutineScope {
                (1..3).map {
                    async(Dispatchers.Default) { h.provider.adjustTemperatureNow(+1) }
                }.awaitAll()
            }
        }

        val fake = AcSettingsProviderTestHarness.device!!
        assertTrue("至少应发出一次写且最终目标为 25：${fake.writes}", fake.writes.isNotEmpty())
        assertEquals("合并写最终值必须收敛到 25℃：${fake.writes}", 25, fake.writes.last().value)
        assertEquals(25, h.sink.value?.temperatureC)
        assertEquals(0, h.writeFailedCount)
    }

    @Test
    fun `nonzero return code rolls back and notifies`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        AcSettingsProviderTestHarness.device?.setTempResult = -2147482648 // AC_COMMAND_FAILED

        runBlocking { h.provider.adjustTemperatureNow(+1) }

        assertEquals(
            "乐观更新必须回滚到写前值（S4：写失败绝不静默）",
            22,
            h.sink.value?.temperatureC,
        )
        assertEquals("UI 必须收到失败事件（toast）", 1, h.writeFailedCount)
        assertTrue(
            "失败必须留 ret= 证据行：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("write FAILED") && it.contains("ret=-2147482648") },
        )
    }

    @Test
    fun `write exception rolls back and notifies`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        AcSettingsProviderTestHarness.device?.setTempThrows = RuntimeException("binder died")

        runBlocking { h.provider.adjustTemperatureNow(+1) }

        assertEquals(22, h.sink.value?.temperatureC)
        assertEquals(1, h.writeFailedCount)
        assertTrue(
            h.unconditionalLogs.any { it.contains("write FAILED") && it.contains("binder died") },
        )
    }

    @Test
    fun `readback mismatch then match within retry confirms`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        // fake：写入生效但不立即体现在回读上（第一次回读返回旧值，第二次返回新值）。
        AcSettingsProviderTestHarness.device?.readBackOverrides = mutableListOf(22)

        runBlocking { h.provider.adjustTemperatureNow(+1) }

        assertEquals(
            "回读重试内追上目标值 → 确认成功，不回滚",
            23,
            h.sink.value?.temperatureC,
        )
        assertEquals(0, h.writeFailedCount)
    }

    @Test
    fun `readback never matching rolls back and notifies`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        // 回读始终钉在旧值（写「成功」但车上没生效）。
        AcSettingsProviderTestHarness.device?.readBackPin = true

        runBlocking { h.provider.adjustTemperatureNow(+1) }

        assertEquals(22, h.sink.value?.temperatureC)
        assertEquals(1, h.writeFailedCount)
        assertTrue(
            "确认超时必须留原因行：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("write FAILED") && it.contains("confirm-timeout") },
        )
    }

    @Test
    fun `boundary step never sends an out-of-range write`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // 先建立 fake 与有效 state（t=22）
        AcSettingsProviderTestHarness.device?.temperature = 33
        h.provider.readAllNow(reason = "test") // 再读到上界
        assertEquals(33, h.sink.value?.temperatureC)

        runBlocking { h.provider.adjustTemperatureNow(+1) }

        val fake = AcSettingsProviderTestHarness.device!!
        assertTrue(
            "上界再 + 不得发写（UI 置灰兜底，越界写会得到 INVALID_VALUE）：${fake.writes}",
            fake.writes.isEmpty(),
        )
        assertEquals("state 也不得被乐观更新污染", 33, h.sink.value?.temperatureC)
    }

    @Test
    fun `adjust without state is a no-op`() {
        val h = newHarness(device = null) // 初始化失败 → state 为 null
        runBlocking { h.provider.adjustTemperatureNow(+1) }

        assertNull(h.sink.value)
        assertEquals(0, h.writeFailedCount)
        assertTrue("无数据时无写调用", AcSettingsProviderTestHarness.device?.writes.isNullOrEmpty())
    }

    @Test
    fun `started sentinel maps to unknown not off`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // 先建立 fake 与有效 state
        AcSettingsProviderTestHarness.device?.startState = 2 // 非 1/0 的哨兵

        h.provider.readAllNow(reason = "test")

        assertEquals(
            "getAcStartState 哨兵值 → started 未知（null），不得误判成「关」",
            null,
            h.sink.value?.started,
        )
        assertEquals(22, h.sink.value?.temperatureC)
    }

    // ---- issue #278-PB：全量控制写链路 ----

    @Test
    fun `wind step writes source0 and confirms by readback`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // wind=3
        runBlocking { h.provider.stepWindLevelNow(+1) }

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals("风量写必须 source=0：${fake.calls}", listOf("setAcWindLevel" to listOf(0, 4)), fake.calls)
        assertEquals(4, h.sink.value?.windLevel)
        assertTrue(
            "风量写确认行：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("write setAcWindLevel expect=4 ret=0 confirmed=4") },
        )
    }

    @Test
    fun `ventilation restores the wind level HAL pulls to 1`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // wind=3, vent=0
        runBlocking { h.provider.toggleVentilationNow() }

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals(
            "开通风后 HAL 把风量拉到 1，必须紧接着写回原风量 3",
            listOf(
                "setAcVentilationState" to listOf(0, 1),
                "setAcWindLevel" to listOf(0, 3),
            ),
            fake.calls,
        )
        assertEquals("显示必须是被恢复后的 3，不是 HAL 拉到的 1", 3, h.sink.value?.windLevel)
    }

    @Test
    fun `wind mode cycle cycle mode and compressor all write source0`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // mode=1, cycle=内, compressor=0
        runBlocking {
            h.provider.cycleWindModeNow()
            h.provider.toggleCycleModeNow()
            h.provider.toggleCompressorNow()
        }

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals(
            "出风 1→2、循环内→外(0)、A/C 0→1，source 恒 0",
            listOf(
                "setAcWindMode" to listOf(0, 2),
                "setAcCycleMode" to listOf(0, 0),
                "setAcCompressorMode" to listOf(0, 1),
            ),
            fake.calls,
        )
        assertEquals(2, h.sink.value?.windMode)
        assertEquals(0, h.sink.value?.cycleMode)
        assertEquals(true, h.sink.value?.compressor)
    }

    @Test
    fun `power toggle sends stop then start`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // startState=1
        runBlocking { h.provider.togglePowerNow() } // 关
        runBlocking { h.provider.togglePowerNow() } // 开

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals(
            "开→关→开：stop(0) 后 start(0)",
            listOf("stop" to listOf(0), "start" to listOf(0)),
            fake.calls,
        )
        assertEquals(true, h.sink.value?.started)
    }

    @Test
    fun `ventilation with wind 0 does not restore wind`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // 先建 fake
        AcSettingsProviderTestHarness.device!!.windLevel = 0
        h.provider.readAllNow(reason = "test") // wind=0
        runBlocking { h.provider.toggleVentilationNow() }

        val fake = AcSettingsProviderTestHarness.device!!
        assertEquals(
            "原风量 0（空调关）时只写通风，不得回写 0（否则通风没风）",
            listOf("setAcVentilationState" to listOf(0, 1)),
            fake.calls,
        )
        assertEquals("HAL 把风量设为 1，显示跟随真实值", 1, h.sink.value?.windLevel)
    }

    @Test
    fun `failed wind restore shows the real value and reports failure`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test") // wind=3
        AcSettingsProviderTestHarness.device!!.setWindResult = -1 // 恢复写失败
        runBlocking { h.provider.toggleVentilationNow() }

        val fake = AcSettingsProviderTestHarness.device!!
        assertTrue("必须尝试恢复风量：${fake.calls}", fake.calls.any { it.first == "setAcWindLevel" })
        assertEquals("恢复失败时显示 HAL 拉到的真实值 1，不显示旧值 3", 1, h.sink.value?.windLevel)
        assertEquals("恢复失败必须提示用户", 1, h.writeFailedCount)
        assertTrue(
            "失败必须留证据：${h.unconditionalLogs}",
            h.unconditionalLogs.any { it.contains("vent wind restore FAILED") },
        )
    }

    @Test
    fun `chip read keeps sub-fields and only updates temp and power`() {
        val h = newHarness()
        h.provider.readAllNow(reason = "test")
        val before = h.sink.value!!
        AcSettingsProviderTestHarness.device!!.temperature = 30
        h.provider.readChipNow()

        assertEquals(30, h.sink.value?.temperatureC)
        assertEquals("IDLE 档不得裁掉弹窗子项", before.windLevel, h.sink.value?.windLevel)
        assertEquals(before.windMode, h.sink.value?.windMode)
        assertEquals(before.ventilation, h.sink.value?.ventilation)
        assertEquals(before.compressor, h.sink.value?.compressor)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `five rapid temperature taps coalesce and converge within one retry window`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        AcSettingsProviderTestHarness.device = null
        val h = Harness(
            scope = this,
            ioDispatcher = dispatcher,
            delayMs = { delay(it) },
        )
        h.provider.readAllNow(reason = "test") // t=22
        val fake = AcSettingsProviderTestHarness.device!!
        // 模拟每次写的首次回读滞后，需要走一次 400ms 重试窗口
        fake.readBackOverrides = mutableListOf(22, 22)

        // 首击先发出并进入 400ms 回读重试，随后连续再点 4 次
        h.provider.adjustTemperature(+1) // 23
        assertEquals("首击应立即乐观更新到 23℃", 23, h.sink.value?.temperatureC)
        runCurrent()
        assertEquals("首击发出一次写后挂起等待回读重试", listOf(23), fake.writes.map { it.value })

        repeat(4) { h.provider.adjustTemperature(+1) } // 24 -> 25 -> 26 -> 27
        assertEquals("连点 5 次应立即乐观更新到 27℃", 27, h.sink.value?.temperatureC)

        // 新点击应立即打断 23℃ 的回读重试并合并写出 27℃（总写次数 ≤ 2）
        runCurrent()
        assertTrue(
            "五连点最多发出 2 次 HAL 写且最新目标为 27℃：${fake.writes}",
            fake.writes.size <= 2 && fake.writes.last().value == 27,
        )

        // 推进一个 CONFIRM_RETRY_MS 窗口即可完成 27℃ 的回读确认（而非 5 × 400ms）
        advanceTimeBy(AcSettingsProvider.CONFIRM_RETRY_MS)
        runCurrent()
        assertEquals("应在单次重试窗口内收敛", AcSettingsProvider.CONFIRM_RETRY_MS, currentTime)
        assertEquals(27, h.sink.value?.temperatureC)
        assertEquals(0, h.writeFailedCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `concurrent refresh during confirmation retry does not block or overwrite optimistic field`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        AcSettingsProviderTestHarness.device = null
        val h = Harness(
            scope = this,
            ioDispatcher = dispatcher,
            delayMs = { delay(it) },
        )
        h.provider.readAllNow(reason = "test") // t=22, wind=3
        val fake = AcSettingsProviderTestHarness.device!!
        // 首次回读返回旧值 22，触发 400ms 挂起重试
        fake.readBackOverrides = mutableListOf(22)

        h.provider.adjustTemperature(+1) // 乐观 23
        runCurrent()
        assertEquals(23, h.sink.value?.temperatureC)

        // 在 400ms 重试窗口内 HAL 侧风量变为 5、温度读数仍返回旧值 22
        fake.windLevel = 5
        fake.readBackOverrides = mutableListOf(22)
        h.provider.refresh()
        runCurrent()

        assertEquals("refresh 不得等待 400ms 重试延迟", 0L, currentTime)
        assertEquals("refresh 必须立刻同步已确认的其他字段（风量 5）", 5, h.sink.value?.windLevel)
        assertEquals("refresh 不得把未确认的乐观温度 23 覆写回旧值 22", 23, h.sink.value?.temperatureC)

        // 推进 400ms 后原温度写确认成功
        advanceTimeBy(AcSettingsProvider.CONFIRM_RETRY_MS)
        runCurrent()
        assertEquals(23, h.sink.value?.temperatureC)
        assertEquals(5, h.sink.value?.windLevel)
        assertEquals(0, h.writeFailedCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `stop cancels active confirmation retry cooperatively without reporting failure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        AcSettingsProviderTestHarness.device = null
        val h = Harness(
            scope = this,
            ioDispatcher = dispatcher,
            delayMs = { delay(it) },
        )
        h.provider.readAllNow(reason = "test") // t=22
        val fake = AcSettingsProviderTestHarness.device!!
        fake.readBackPin = true // 首次回读不匹配，进入 400ms 挂起重试

        h.provider.adjustTemperature(+1)
        runCurrent()
        assertEquals(1, fake.writes.size)

        // 在 400ms 重试尚未到期前调用 stop()
        h.provider.stop()
        advanceTimeBy(AcSettingsProvider.CONFIRM_RETRY_MS * 2)
        runCurrent()

        assertEquals("stop 协作取消不得触发 onWriteFailed", 0, h.writeFailedCount)
    }
}

/**
 * 假设备：签名照抄 SDK（`BYDAutoAcDevice.java:91-215`），让 JVM 真实跑反射。
 * [contextIsWrapper] 直接钉住「getInstance 必须收到 wrapper」这条写链路契约。
 */
internal class FakeAcDevice {
    var temperature: Int = 22
    var startState: Int = 1
    var setTempResult: Int = 0
    var setTempThrows: Throwable? = null

    /** 回读覆盖队列：非空时按序弹出，弹完走真实值（模拟回读延迟生效）。 */
    var readBackOverrides: MutableList<Int>? = null

    /** true = 回读永远钉在 [temperatureBeforeWrite]（写「成功」但车上没生效）。 */
    var readBackPin = false
    private var temperatureBeforeWrite = 22

    val writes = mutableListOf<AcWriteCall>()

    /** PB 非温度写的调用记录（method → 参数列表）。 */
    val calls = mutableListOf<Pair<String, List<Int>>>()
    var contextIsWrapper: Boolean = false

    // ---- issue #278-PB：全量控制的读写方法（签名照抄实车反射清单）----

    var windLevel: Int = 3
    var windMode: Int = 1
    var cycleMode: Int = AcControlState.CYCLE_IN
    var ventilation: Int = 0
    var compressor: Int = 0

    fun getAcWindLevel(): Int = windLevel
    fun getAcWindMode(): Int = windMode
    fun getAcCycleMode(): Int = cycleMode
    fun getAcVentilationState(): Int = ventilation
    fun getAcCompressorMode(): Int = compressor

    /** 风量写返回码（非 0 = 模拟恢复写失败，windLevel 不更新）。 */
    var setWindResult: Int = 0

    fun setAcWindLevel(source: Int, level: Int): Int {
        calls += "setAcWindLevel" to listOf(source, level)
        if (setWindResult == 0) windLevel = level
        return setWindResult
    }

    fun setAcWindMode(source: Int, mode: Int): Int {
        calls += "setAcWindMode" to listOf(source, mode)
        windMode = mode
        return 0
    }

    fun setAcCycleMode(source: Int, mode: Int): Int {
        calls += "setAcCycleMode" to listOf(source, mode)
        cycleMode = mode
        return 0
    }

    fun setAcVentilationState(source: Int, state: Int): Int {
        calls += "setAcVentilationState" to listOf(source, state)
        ventilation = state
        // 实车行为（2026-11-28）：开通风会被 HAL 顺手把风量拉到 1 档。
        if (state == AcControlState.SWITCH_ON) windLevel = 1
        return 0
    }

    fun setAcCompressorMode(source: Int, mode: Int): Int {
        calls += "setAcCompressorMode" to listOf(source, mode)
        compressor = mode
        return 0
    }

    fun start(source: Int): Int {
        calls += "start" to listOf(source)
        startState = AcControlState.AC_START_ON
        return 0
    }

    fun stop(source: Int): Int {
        calls += "stop" to listOf(source)
        startState = AcControlState.AC_START_OFF
        return 0
    }

    fun getTemprature(area: Int): Int {
        readBackOverrides?.let { q ->
            if (q.isNotEmpty()) return q.removeAt(0)
        }
        if (readBackPin) return temperatureBeforeWrite
        return temperature
    }

    fun getAcStartState(): Int = startState

    fun setAcTemperature(type: Int, value: Int, tempSource: Int, unit: Int): Int {
        // 逐参记录（area/source/unit 是 #277 §2 矩阵契约的一部分，测试直接断言四元组）。
        writes += AcWriteCall(type = type, value = value, source = tempSource, unit = unit)
        temperatureBeforeWrite = temperature
        setTempThrows?.let { throw it }
        if (setTempResult == 0) temperature = value
        return setTempResult
    }

    /** 一次 `setAcTemperature` 调用的完整参数（与 SDK 签名一一对应）。 */
    data class AcWriteCall(val type: Int, val value: Int, val source: Int, val unit: Int)

    companion object {
        @JvmStatic
        fun getInstance(context: Context): FakeAcDevice =
            FakeAcDevice().apply {
                contextIsWrapper = context is BydPermissionContext
            }.also { AcSettingsProviderTestHarness.device = it }
    }
}

/** 模拟「客户端权限被绕过、服务端仍然校验」的结局（#277 §4.1 的实测场景）。 */
internal class ServerDeniedDevice {
    companion object {
        @JvmStatic
        fun getInstance(context: Context): ServerDeniedDevice =
            throw SecurityException("server denied")
    }
}

/** 模拟「首次读就是哨兵」（读链路无有效值 → chip 不渲染，不留死入口）。 */
internal class ColdSentinelDevice {
    fun getTemprature(area: Int): Int = 0
    fun getAcStartState(): Int = 1

    companion object {
        @JvmStatic
        fun getInstance(context: Context): ColdSentinelDevice = ColdSentinelDevice()
    }
}

/** [FakeAcDevice.getInstance] 与测试用例之间的取货点（Kotlin companion 里不便静态持有）。 */
internal object AcSettingsProviderTestHarness {
    var device: FakeAcDevice? = null
}
