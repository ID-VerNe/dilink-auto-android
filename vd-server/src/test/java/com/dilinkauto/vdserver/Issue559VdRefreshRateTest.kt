package com.dilinkauto.vdserver

import android.content.Context
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.projection.MediaProjection
import android.os.Handler
import android.view.Surface
import java.lang.reflect.Method
import java.util.concurrent.Executor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #559 红基线测试（纯 JVM）：VD 刷新率建屏 overload 选择与实测刷新率日志口径。
 *
 * 只引用基线（`cdf54151`）已存在的公开 JDK / mockable android.jar 类（`VirtualDisplayConfig`
 * 在公开 SDK jar 中已有），新增生产代码 `VdOverloadSelector` 与新签名 `requestLine` /
 * `parseDumpsysRefreshRate` 通过反射探测调用；在 pristine base 上退回基线旧逻辑复现，
 * 保证「基线可编译、运行期按断言红（expected/actual 明确），打补丁后全绿」。
 */
class Issue559VdRefreshRateTest {

    /** 模拟隐藏接口 `IVirtualDisplayCallback`（matcher 按名称匹配，不依赖 android.jar 隐藏类）。 */
    private interface IVirtualDisplayCallback

    @Suppress("UNUSED_PARAMETER", "LongParameterList")
    private class DmgFixtures {
        fun aospExecutor5(
            context: Context,
            projection: MediaProjection,
            cfg: VirtualDisplayConfig,
            callback: VirtualDisplay.Callback,
            executor: Executor,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun android13Window6(
            context: Context,
            projection: MediaProjection,
            cfg: VirtualDisplayConfig,
            callback: VirtualDisplay.Callback,
            executor: Executor,
            windowContext: Context,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun configHandler4(
            cfg: VirtualDisplayConfig,
            callback: IVirtualDisplayCallback,
            handler: Handler,
            packageName: String,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun configString3(
            cfg: VirtualDisplayConfig,
            callback: IVirtualDisplayCallback,
            packageName: String,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun configExecutor4(
            cfg: VirtualDisplayConfig,
            callback: IVirtualDisplayCallback,
            executor: Executor,
            packageName: String,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun dmConfigOnly(cfg: VirtualDisplayConfig): VirtualDisplay =
            throw UnsupportedOperationException()

        fun dmConfigHandlerCallback(
            cfg: VirtualDisplayConfig,
            handler: Handler,
            callback: VirtualDisplay.Callback,
        ): VirtualDisplay = throw UnsupportedOperationException()

        // 反例：IDisplayManager 的 int 返回、带原始类型参数、两个 String 无法区分 packageName/uniqueId
        fun idmReturnInt(
            cfg: VirtualDisplayConfig,
            callback: IVirtualDisplayCallback,
            packageName: String,
        ): Int = packageName.length

        fun configWithModeId(cfg: VirtualDisplayConfig, modeId: Int): VirtualDisplay =
            throw UnsupportedOperationException()

        fun configTwoStrings(
            cfg: VirtualDisplayConfig,
            packageName: String,
            uniqueId: String,
        ): VirtualDisplay = throw UnsupportedOperationException()

        fun stringCreate(
            name: String,
            width: Int,
            height: Int,
            dpi: Int,
            surface: Surface,
            flags: Int,
        ): VirtualDisplay = throw UnsupportedOperationException()
    }

    private fun methodOf(name: String): Method =
        DmgFixtures::class.java.declaredMethods.first { it.name == name }

    /** 基线 `VirtualDisplayCreator.kt` 写死的两种签名选择逻辑。 */
    private fun legacySelect(methods: List<Method>): Method? {
        val cfg = VirtualDisplayConfig::class.java
        val cb = IVirtualDisplayCallback::class.java
        val handlerTypes = arrayOf(cfg, cb, Handler::class.java, String::class.java)
        val threeTypes = arrayOf(cfg, cb, String::class.java)
        // 基线 invoke 后 `as? VirtualDisplay`：返回 int 的同名方法即使被 getDeclaredMethod 找到也会得到 null。
        return methods.firstOrNull {
            it.parameterTypes.contentEquals(handlerTypes) && it.returnType == VirtualDisplay::class.java
        } ?: methods.firstOrNull {
            it.parameterTypes.contentEquals(threeTypes) && it.returnType == VirtualDisplay::class.java
        }
    }

    private fun selectorInstance(): Any? = runCatching {
        val cls = Class.forName("com.dilinkauto.vdserver.VdOverloadSelector")
        cls.getField("INSTANCE").get(null)
    }.getOrNull()

    /** 调补丁后的 `VdOverloadSelector.select`；基线没有该类时退回旧写死签名逻辑。 */
    private fun selectOverload(methods: List<Method>): Method? {
        val instance = selectorInstance() ?: return legacySelect(methods)
        val cls = instance.javaClass
        val method = cls.declaredMethods.first { it.name == "select" }
        return runCatching {
            method.invoke(instance, methods) as? Method
        }.getOrNull() ?: legacySelect(methods)
    }

    /** 调补丁后的 `VdOverloadSelector.buildArgs`；基线退回旧 4 参 / 3 参实参拼装。 */
    @Suppress("UNCHECKED_CAST", "ReturnCount")
    private fun buildArgs(
        method: Method?,
        config: Any,
        context: Any?,
        packageName: String,
    ): Array<Any?>? {
        if (method == null) return null
        val instance = selectorInstance() ?: return legacyArgs(method, config, packageName)
        val m = instance.javaClass.declaredMethods.first { it.name == "buildArgs" }
        return runCatching {
            m.invoke(instance, method, config, context, packageName) as? Array<Any?>
        }.getOrNull() ?: legacyArgs(method, config, packageName)
    }

    private fun legacyArgs(method: Method, config: Any, packageName: String): Array<Any?>? =
        when (method.parameterCount) {
            4 -> arrayOf(config, null, null, packageName)
            3 -> arrayOf(config, null, packageName)
            else -> null
        }

    private fun enumOutcome(name: String): Any {
        val enumCls = Class.forName("com.dilinkauto.vdserver.RefreshRateDiagnostics\$Outcome")
        return enumCls.enumConstants.first { (it as Enum<*>).name == name }
    }

    /**
     * 调补丁后 5 参 `RefreshRateDiagnostics.requestLine(rate, outcome, sdk, actual, displayId)`；
     * 基线只有 3 参版本，直接调用基线真实 3 参方法以复现 `effective=unverified` 旧输出。
     */
    private fun requestLine(
        rate: Float,
        outcome: String,
        sdk: Int,
        actual: Float?,
        displayId: Int,
    ): String {
        val cls = Class.forName("com.dilinkauto.vdserver.RefreshRateDiagnostics")
        val instance = cls.getField("INSTANCE").get(null)
        val five = cls.declaredMethods.firstOrNull {
            it.name == "requestLine" && it.parameterCount == 5
        }
        if (five != null) {
            return five.invoke(instance, rate, enumOutcome(outcome), sdk, actual, displayId) as String
        }
        val three = cls.declaredMethods.first {
            it.name == "requestLine" && it.parameterCount == 3
        }
        return three.invoke(instance, rate, enumOutcome(outcome), sdk) as String
    }

    private fun parseDumpsys(dump: String?, displayId: Int): Float? {
        val cls = Class.forName("com.dilinkauto.vdserver.RefreshRateDiagnostics")
        val instance = cls.getField("INSTANCE").get(null)
        val m = cls.declaredMethods.firstOrNull {
            it.name == "parseDumpsysRefreshRate" && it.parameterCount == 2
        } ?: return null
        return m.invoke(instance, dump, displayId) as? Float
    }

    // ── overload 匹配器 ──

    @Test
    fun `MEIZU Android 15 without legacy signatures picks AOSP Context Executor overload`() {
        val target = methodOf("aospExecutor5")
        // MEIZU Flyme Android 15：旧代码写死的 4 参 Handler 与 3 参 config-first 签名都不存在。
        val candidates = listOf(
            target,
            methodOf("stringCreate"),
            methodOf("idmReturnInt"),
            methodOf("configWithModeId"),
        )
        assertNull("前置确认：基线写死的两种签名在本场景确实不存在", legacySelect(candidates))

        val selected = selectOverload(candidates)
        assertNotNull("新逻辑必须从候选中选出 Context+Executor 变体，而非掉到 DM 兜底", selected)
        assertEquals("aospExecutor5", selected?.name)

        val config = Object()
        val fakeContext = Object()
        val args = buildArgs(selected, config, fakeContext, "com.android.shell")
        assertNotNull("Context-first overload 必须能生成非空实参数组", args)
        assertEquals(5, args!!.size)
        assertTrue("第 1 参 Context 应填 FakeContext 实例", args[0] === fakeContext)
        assertNull("MediaProjection 位置应传 null", args[1])
        assertTrue("VirtualDisplayConfig 位置应填带刷新率的 config", args[2] === config)
        assertNull("VirtualDisplay.Callback 位置应传 null", args[3])
        assertNull("Executor 位置传 null（callback 为 null 时 AOSP 不使用 executor）", args[4])
    }

    @Test
    fun `config first 4 arg Handler overload is matched and filled`() {
        val target = methodOf("configHandler4")
        val selected = selectOverload(listOf(methodOf("configString3"), target))
        assertEquals(target, selected)
        val config = Object()
        val args = buildArgs(selected, config, context = null, packageName = "com.android.shell")
        assertArrayEquals(arrayOf(config, null, null, "com.android.shell"), args)
    }

    @Test
    fun `config first 3 arg overload is matched and filled`() {
        val target = methodOf("configString3")
        val selected = selectOverload(listOf(methodOf("stringCreate"), target))
        assertEquals(target, selected)
        val config = Object()
        assertArrayEquals(
            arrayOf(config, null, "com.android.shell"),
            buildArgs(selected, config, context = null, packageName = "com.android.shell"),
        )
    }

    @Test
    fun `config first Executor overload is matched and filled`() {
        val target = methodOf("configExecutor4")
        val selected = selectOverload(listOf(target, methodOf("configString3")))
        assertEquals(target, selected)
        val config = Object()
        assertArrayEquals(
            arrayOf(config, null, null, "com.android.shell"),
            buildArgs(selected, config, context = null, packageName = "com.android.shell"),
        )
    }

    @Test
    fun `Android 13 six arg overload passes FakeContext to first Context and null to windowContext`() {
        val target = methodOf("android13Window6")
        val selected = selectOverload(listOf(target))
        assertEquals(target, selected)
        val config = Object()
        val context = Object()
        val args = buildArgs(selected, config, context, "com.android.shell")
        assertArrayEquals(arrayOf(context, null, config, null, null, null), args)
    }

    @Test
    fun `multiple overloads coexist selection is deterministic and skips unsafe signatures`() {
        val candidates = listOf(
            methodOf("stringCreate"),
            methodOf("idmReturnInt"),
            methodOf("configWithModeId"),
            methodOf("configTwoStrings"),
            methodOf("dmConfigOnly"),
            methodOf("configString3"),
        )
        // configString3 带显式 packageName（score 100），优先于无 packageName 的 dmConfigOnly（score 0）。
        val expected = methodOf("configString3")
        assertEquals(expected, selectOverload(candidates))
        assertEquals(expected, selectOverload(candidates.shuffled()))
        assertEquals(expected, selectOverload(candidates.reversed()))
    }

    @Test
    fun `returns null when no compatible overload exists`() {
        val none = listOf(
            methodOf("stringCreate"),
            methodOf("idmReturnInt"),
            methodOf("configWithModeId"),
            methodOf("configTwoStrings"),
        )
        assertNull(selectOverload(none))
        assertNull(buildArgs(null, Object(), Object(), "com.android.shell"))
    }

    @Test
    fun `DisplayManager hidden config overloads can be ranked with handler variant first`() {
        val withHandler = methodOf("dmConfigHandlerCallback")
        val onlyConfig = methodOf("dmConfigOnly")
        assertEquals(withHandler, selectOverload(listOf(onlyConfig, withHandler)))
        val config = Object()
        assertArrayEquals(
            arrayOf(config, null, null),
            buildArgs(withHandler, config, context = null, packageName = "com.android.shell"),
        )
    }

    // ── 实测刷新率日志与解析 ──

    @Test
    fun `request line reports measured actual and effective values with displayId`() {
        val line = requestLine(20f, "BUILDER_ACCEPTED", 35, 20.0f, 25)
        assertTrue("保留请求刷新率：$line", line.contains("VD refreshRate=20.0"))
        assertTrue("保留 request 字段：$line", line.contains("request=sent"))
        assertTrue("保留 path 字段：$line", line.contains("path=builder"))
        assertTrue("输出建屏 displayId：$line", line.contains("displayId=25"))
        assertTrue("输出单次实测刷新率 actual：$line", line.contains("actual=20.0"))
        assertFalse("实测成功时不得再输出 effective=unverified：$line", line.contains("effective=unverified"))
        assertTrue("effective 填实测值：$line", line.contains("effective=20.0"))
    }

    @Test
    fun `request line honestly reports unverified when measurement fails`() {
        val line = requestLine(
            20f,
            "SURFACE_SENT",
            35,
            null,
            25,
        )
        assertTrue("标注 Surface 兜底路径：$line", line.contains("path=surface.setFrameRate(FIXED_SOURCE)"))
        assertTrue("查询失败时 actual=unknown：$line", line.contains("actual=unknown"))
        assertTrue("查询失败才允许 effective=unverified：$line", line.contains("effective=unverified"))
        assertTrue("displayId 始终可核对：$line", line.contains("displayId=25"))
    }

    @Test
    fun `dumpsys parser prefers override display info renderFrameRate for target display`() {
        val dump = """
              mBaseDisplayInfo=DisplayInfo{"DiLinkAutoVD", displayId 25, mode 26, renderFrameRate 60.0}
              mOverrideDisplayInfo=DisplayInfo{"DiLinkAutoVD", displayId 25, mode 26, renderFrameRate 20.0, refreshRateOverride 20.0}
              mOverrideDisplayInfo=DisplayInfo{"Other", displayId 0, mode 1, renderFrameRate 120.0}
        """.trimIndent()
        assertEquals(20.0f, parseDumpsys(dump, 25))
        assertEquals(120.0f, parseDumpsys(dump, 0))
        assertNull(parseDumpsys(dump, 99))
        assertNull(parseDumpsys(null, 25))
    }
}
