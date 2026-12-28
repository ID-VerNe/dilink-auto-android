package com.dilinkauto.vdserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files

/**
 * `DisplayControl` 能力探测缓存回归（issue #538 538-a）。
 *
 * 现场（`vd-server.log:101/829/938/…` 共 11 处）：该 ROM 的 `libandroid_servers` 没有
 * `nativeGetPhysicalDisplayIds` 符号，反射路径每次调用都重新探测并抛
 * `InvocationTargetException`（cause=`UnsatisfiedLinkError`），每次都刷一条 E 日志。
 *
 * 本测试钉住：
 *  1. 不可恢复的能力缺失（类 / 方法 / native 符号不存在）只探测一次，之后直接走既有 shell 降级，
 *     不再反射、不再刷 E 日志，只留一条一次性 debug 日志；
 *  2. 成功结论缓存为 USABLE，后续调用照常每次下发电源模式；
 *  3. 瞬态失败不缓存（issue #66：抛异常前可能已生效），保持每次重试与原有 `logErr`；
 *  4. 异常分类：`UnsatisfiedLinkError`（含被 `Method.invoke` 包成 `InvocationTargetException`）→ Unavailable。
 *
 * 基线红（未打补丁的 base）：`DisplayPowerControllerFallbackTest.unavailable reflection is probed once…`
 * 的 `reflectionCalls` 为 `[true, true]`（同一实例两次调用探测两次）；
 * `unavailable DisplayControl is probed once and stops logging errors` 没有任何一次性 debug
 * 提示（期望 1 条、实际 0 条）。
 */
class DisplayPowerControllerCapabilityCacheTest {

    /**
     * 假的框架 `DisplayControl`：静态方法签名与 `com.android.server.display.DisplayControl`
     * 一致，经 [DisplayPowerController] 的真实反射路径被调用，用来复现「ROM 缺 native 符号」。
     */
    private class FakeDisplayControl private constructor() {
        companion object {
            /** `getPhysicalDisplayIds()` 要抛的异常；null = 正常返回一个物理屏 id。 */
            var idsFailure: Throwable? = null

            /** `setDisplayPowerMode(...)` 要抛的异常；null = 正常返回（mode 记在 [powerModes]）。 */
            var powerFailure: Throwable? = null

            /** `getPhysicalDisplayToken(...)` 的返回值（生产是物理屏 token，单测不需要真实值）。 */
            var tokenValue: android.os.IBinder? = null

            /** `setDisplayPowerMode(...)` 实际收到的 mode 序列（2 = 点亮，0 = 熄屏）。 */
            val powerModes = mutableListOf<Int>()

            /** `getPhysicalDisplayIds()` 被反射调用的次数（成功与抛异常都算）。 */
            var idsCalls = 0

            fun reset() {
                idsFailure = null
                powerFailure = null
                tokenValue = null
                powerModes.clear()
                idsCalls = 0
            }

            @JvmStatic
            fun getPhysicalDisplayIds(): LongArray {
                idsCalls++
                idsFailure?.let { throw it }
                return longArrayOf(0L)
            }

            @JvmStatic
            @Suppress("UNUSED_PARAMETER")
            fun getPhysicalDisplayToken(displayId: Long): android.os.IBinder? = tokenValue

            @JvmStatic
            @Suppress("UNUSED_PARAMETER")
            fun setDisplayPowerMode(token: android.os.IBinder?, mode: Int) {
                powerModes += mode
                powerFailure?.let { throw it }
            }
        }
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

    private class Harness {
        val shell = CapturingShell()
        val errors = mutableListOf<String>()
        val outputQueries = mutableListOf<String>()

        /** 布尔注入口（`reflectionPowerOverride`）收到的调用序列。 */
        val reflectionCalls = mutableListOf<Boolean>()

        var help = "  power-reset DISPLAY_ID\n"
        var powerResetResult = "__DILINK_RC=0"

        /** 布尔注入口的返回值：false = 该 ROM 反射能力不可用（issue #538 起按进程缓存）。 */
        var reflectionUsable = false

        val powerResetCalls: Int get() = outputQueries.count { it.contains("power-reset") }

        private val snapshot = File(
            Files.createTempDirectory("dpc-capability").toFile(),
            "screen-timeout.snapshot",
        ).absolutePath

        init {
            FakeDisplayControl.reset()
        }

        fun dpc(booleanOverride: Boolean = false, fakeClass: Boolean = false): DisplayPowerController {
            val override: ((Boolean) -> Boolean)? = if (booleanOverride) {
                val record = { on: Boolean ->
                    reflectionCalls += on
                    reflectionUsable
                }
                record
            } else {
                null
            }
            val provider: (() -> Class<*>?)? = if (fakeClass) {
                { FakeDisplayControl::class.java }
            } else {
                null
            }
            val controller = DisplayPowerController(
                shellProvider = { shell },
                execShellOutput = { cmd ->
                    outputQueries += cmd
                    when {
                        cmd.startsWith("cmd display help") -> help
                        cmd.contains("power-reset") -> powerResetResult
                        else -> null
                    }
                },
                logErr = { errors += it },
                reflectionPowerOverride = override,
                snapshotFile = TimeoutSnapshotFile(snapshot),
            )
            controller.displayControlClassProviderForTest = provider
            return controller
        }
    }

    /** PipeLog.log 走 stdout；捕获后用于断言一次性 debug 日志。 */
    private fun <T> captureStdout(block: () -> T): Pair<T, String> {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer, true, "UTF-8"))
        return try {
            block() to buffer.toString("UTF-8")
        } finally {
            System.setOut(original)
        }
    }

    @Test
    fun `unavailable DisplayControl is probed once and stops logging errors`() {
        // 不注入替身，走生产反射路径：JVM 单测类路径里没有隐藏类
        // com.android.server.display.DisplayControl（android.jar 只含公开 SDK），
        // 等价于「该 ROM 上 DisplayControl 不可用」。base 上每次 restorePanel 都会重新解析、
        // 且没有任何一次性 debug 提示；修复后只探测一次并降级为一条 debug 日志。
        val h = Harness()
        val dpc = h.dpc()
        val (_, stdout) = captureStdout {
            dpc.restorePanel()
            dpc.restorePanel()
        }

        assertTrue("不可恢复的能力缺失不得走 logErr 刷 E 日志：${h.errors}", h.errors.isEmpty())
        assertEquals(
            "能力缺失只提示一次（一次性 debug 日志）：$stdout",
            1,
            stdout.lines().count { it.contains("DisplayControl unavailable") },
        )
        assertEquals("降级路径照走：两次 restorePanel 都应执行 power-reset", 2, h.powerResetCalls)
    }

    @Test
    fun `unavailable native symbol is probed once and later calls degrade through the shell`() {
        // 真实反射路径 + 假 DisplayControl：等价于现场
        // `UnsatisfiedLinkError: No implementation found for long[] …nativeGetPhysicalDisplayIds()`。
        val h = Harness()
        FakeDisplayControl.idsFailure = UnsatisfiedLinkError(
            "No implementation found for long[] com.android.server.display.DisplayControl" +
                ".nativeGetPhysicalDisplayIds() (tried " +
                "Java_com_android_server_display_DisplayControl_nativeGetPhysicalDisplayIds)",
        )
        val dpc = h.dpc(fakeClass = true)
        val (_, stdout) = captureStdout { repeat(3) { dpc.restorePanel() } }

        assertEquals("不可恢复的能力缺失只能探测一次：${FakeDisplayControl.idsCalls}", 1, FakeDisplayControl.idsCalls)
        assertEquals(
            "拿不到物理屏 id 就不应调用 setDisplayPowerMode：${FakeDisplayControl.powerModes}",
            emptyList<Int>(),
            FakeDisplayControl.powerModes.toList(),
        )
        assertEquals("不再刷 E 日志：${h.errors}", emptyList<String>(), h.errors)
        val debug = stdout.lines().filter { it.contains("DisplayControl unavailable") }
        assertEquals("只落一条一次性 debug 日志：$stdout", 1, debug.size)
        assertTrue(
            "一次性日志必须保留异常类型与 native 符号供现场定位：$debug",
            debug.single().contains("UnsatisfiedLinkError") &&
                debug.single().contains("nativeGetPhysicalDisplayIds"),
        )
        assertEquals("缓存为 UNAVAILABLE", false, dpc.displayControlCapabilityForTest)
        assertEquals("降级路径照走：每次 restorePanel 都应执行 power-reset", 3, h.powerResetCalls)
    }

    @Test
    fun `transient power failure is not cached and keeps retrying with error logs`() {
        // issue #66：setDisplayPowerMode 抛异常前可能已经生效，这类异常不能当成「能力永久缺失」缓存。
        val h = Harness()
        FakeDisplayControl.powerFailure = NullPointerException("token is null")
        val dpc = h.dpc(fakeClass = true)
        dpc.restorePanel()
        dpc.restorePanel()

        assertEquals(
            "瞬态失败不得缓存，两次调用都要真的重试：${FakeDisplayControl.powerModes}",
            listOf(2, 2),
            FakeDisplayControl.powerModes.toList(),
        )
        assertNull("瞬态失败不得写能力结论", dpc.displayControlCapabilityForTest)
        assertEquals("保持原有 logErr 每次一条：${h.errors}", 2, h.errors.size)
        assertTrue(
            "logErr 保持原有格式并带 cause：${h.errors}",
            h.errors.all {
                it.startsWith("DisplayControl setDisplayPowerMode failed: InvocationTargetException: null") &&
                    it.contains("cause=NullPointerException: token is null")
            },
        )
        assertEquals("失败后照走既有 shell 兜底", 2, h.powerResetCalls)
    }

    @Test
    fun `successful reflection is cached as usable and applied on every call`() {
        val h = Harness()
        val dpc = h.dpc(fakeClass = true)
        dpc.powerOffPanel()
        dpc.restorePanel()

        assertEquals(
            "探测(true) → 熄屏(false) → 点亮(true) 每次都真的下发：${FakeDisplayControl.powerModes}",
            listOf(2, 0, 2),
            FakeDisplayControl.powerModes.toList(),
        )
        assertEquals("成功结论缓存为 USABLE", true, dpc.displayControlCapabilityForTest)
        assertTrue(
            "反射可用时不得走 shell 兜底：${h.shell.lines()}",
            h.shell.lines().none { it.contains("power-off") || it.contains("power-reset") },
        )
        assertTrue("成功路径不应有 E 日志：${h.errors}", h.errors.isEmpty())
    }

    @Test
    fun `missing class method or native symbol is classified as unrecoverable`() {
        val linkError = InvocationTargetException(
            UnsatisfiedLinkError(
                "No implementation found for long[] com.android.server.display.DisplayControl" +
                    ".nativeGetPhysicalDisplayIds()",
            ),
        )
        val cases = listOf(
            linkError,
            NoSuchMethodException("getPhysicalDisplayIds"),
            ClassNotFoundException("com.android.server.display.DisplayControl"),
        )
        cases.forEach { e ->
            val call = DisplayPowerController.classifyDisplayControlFailure(e)
            assertTrue(
                "类 / 方法 / native 符号不存在应归为 Unavailable：$e -> $call",
                call is DisplayControlCall.Unavailable,
            )
        }
        val call = DisplayPowerController.classifyDisplayControlFailure(linkError)
        val detail = (call as DisplayControlCall.Unavailable).detail
        assertTrue(
            "一次性日志必须保留异常类型、cause 与符号名：$detail",
            detail.contains("InvocationTargetException") &&
                detail.contains("UnsatisfiedLinkError") &&
                detail.contains("nativeGetPhysicalDisplayIds"),
        )
    }

    @Test
    fun `ordinary invocation failure is classified as transient`() {
        val call = DisplayPowerController.classifyDisplayControlFailure(
            InvocationTargetException(NullPointerException("token is null")),
        )
        assertTrue("非符号缺失的调用异常不得当成永久不可用：$call", call is DisplayControlCall.Failed)
        val detail = (call as DisplayControlCall.Failed).detail
        assertEquals(
            "保持原有日志格式并带 cause：$detail",
            "DisplayControl setDisplayPowerMode failed: InvocationTargetException: null " +
                "(cause=NullPointerException: token is null)",
            detail,
        )
    }
}
