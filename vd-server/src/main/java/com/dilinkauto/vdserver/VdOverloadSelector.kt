package com.dilinkauto.vdserver

import java.lang.reflect.Method

/**
 * `createVirtualDisplay` 隐藏 overload 的参数类型匹配与实参填充（issue #559）。
 *
 * AOSP `DisplayManagerGlobal.java`（android11–16 release）核对结论：DMG 上的真实方法名从来不是
 * 旧代码写死的 `(VirtualDisplayConfig, IVirtualDisplayCallback, Handler|String, …)`（那是 Binder
 * 接口 `IDisplayManager` 的签名），而是 Context-first：
 *  - Android 11/12：`(Context, MediaProjection, VirtualDisplayConfig, VirtualDisplay.Callback, Handler)`
 *  - Android 13：`(Context, MediaProjection, VirtualDisplayConfig, VirtualDisplay.Callback, Executor, Context)`
 *  - Android 14/15/16：`(Context, MediaProjection, VirtualDisplayConfig, VirtualDisplay.Callback, Executor)`
 * 部分 ROM 也可能保留 config-first 变体（`(VirtualDisplayConfig, IVirtualDisplayCallback, …, String)`），
 * `DisplayManager` 上另有 `(VirtualDisplayConfig[, Handler, VirtualDisplay.Callback])` 等隐藏 overload。
 *
 * 本对象不写死参数个数或下标，只按参数类型角色归类，并把「从候选列表挑选最佳 overload」与
 * 「参数填充映射」做成纯 JVM 可测函数，便于单测覆盖各 ROM 签名组合。
 */
internal object VdOverloadSelector {
    private const val CONFIG_NAME = "android.hardware.display.VirtualDisplayConfig"
    private const val CONTEXT_NAME = "android.content.Context"
    private const val CALLBACK_STUB_NAME = "android.hardware.display.IVirtualDisplayCallback"
    private const val CALLBACK_STUB_SIMPLE_NAME = "IVirtualDisplayCallback"
    private const val VD_CALLBACK_NAME = "android.hardware.display.VirtualDisplay\$Callback"
    private const val PROJECTION_NAME = "android.media.projection.MediaProjection"
    private const val HANDLER_NAME = "android.os.Handler"
    private const val EXECUTOR_NAME = "java.util.concurrent.Executor"
    private const val VD_RETURN_NAME = "android.hardware.display.VirtualDisplay"

    // 评分权重：显式 packageName 与 Context 决定 VD owner 包名，优先于附加 handler/executor 形参。
    private const val SCORE_PACKAGE_NAME = 100
    private const val SCORE_CONTEXT = 50
    private const val SCORE_HANDLER_OR_EXEC = 10

    private enum class Role { CONFIG, CONTEXT, CALLBACK_STUB, VD_CALLBACK, PROJECTION, HANDLER_OR_EXEC, PACKAGE_NAME }

    private data class Candidate(val method: Method, val roles: List<Role>, val score: Int)

    /** 从候选方法中选出最佳 `createVirtualDisplay` overload；无兼容签名时返回 null。 */
    fun select(methods: List<Method>): Method? = rank(methods).firstOrNull()

    /**
     * 返回按优先级从高到低排序的全部可用 overload（同分时与反射返回顺序无关，保证确定性）。
     * 调用方可在某个 overload 调用抛异常时继续尝试列表中的下一个候选。
     */
    fun rank(methods: List<Method>): List<Method> =
        methods.mapNotNull(::candidateOf)
            .sortedWith(
                compareByDescending<Candidate> { it.score }
                    .thenBy { it.roles.size }
                    .thenBy { it.method.toGenericString() },
            )
            .map { it.method }

    /**
     * 按目标 overload 的形参类型生成实参：
     *  - `VirtualDisplayConfig` → 调用方已设置 `setRequestedRefreshRate` 的 [config]；
     *  - 首个 `Context` → [context]（生产传 `FakeContext.get()`，其 `packageName` 为 `com.android.shell`），
     *    额外可空 `windowContext` → null（与 AOSP 13 `@Nullable Context windowContext` 一致）；
     *  - `String` → [packageName]；
     *  - `IVirtualDisplayCallback` / `VirtualDisplay.Callback` / `MediaProjection` / `Handler` / `Executor` → null
     *    （AOSP `VirtualDisplayCallback` 在 `callback == null` 时不使用 executor，也不校验非空）。
     *
     * 若形参不匹配（如 config 类型不符、Context 参数位置缺少 context）返回 null，调用方换下一个候选。
     */
    @Suppress("ReturnCount")
    fun buildArgs(
        method: Method,
        config: Any,
        context: Any?,
        packageName: String,
    ): Array<Any?>? {
        val roles = candidateOf(method)?.roles ?: return null
        if (roles.contains(Role.CONTEXT) && context == null) return null
        var contextFilled = false
        val args = arrayOfNulls<Any?>(roles.size)
        for ((index, role) in roles.withIndex()) {
            when (role) {
                Role.CONFIG -> args[index] = config
                Role.CONTEXT -> {
                    args[index] = if (contextFilled) null else context
                    contextFilled = true
                }
                Role.PACKAGE_NAME -> args[index] = packageName
                Role.CALLBACK_STUB,
                Role.VD_CALLBACK,
                Role.PROJECTION,
                Role.HANDLER_OR_EXEC,
                -> args[index] = null
            }
        }
        return args
    }

    @Suppress("ReturnCount")
    private fun candidateOf(method: Method): Candidate? {
        if (method.returnType.name != VD_RETURN_NAME || method.returnType.isPrimitive) return null
        val params = method.parameterTypes
        if (params.any { it.isPrimitive }) return null
        val roles = params.map { roleOf(it) ?: return null }
        if (roles.count { it == Role.CONFIG } != 1) return null
        // 两个 String 无法区分 packageName 与 uniqueId，宁可换 overload 也不误传。
        if (roles.count { it == Role.PACKAGE_NAME } > 1) return null
        return Candidate(method, roles, scoreOf(roles))
    }

    private fun roleOf(param: Class<*>): Role? = when {
        param.name == CONFIG_NAME -> Role.CONFIG
        param.name == CONTEXT_NAME -> Role.CONTEXT
        param.name == CALLBACK_STUB_NAME || param.simpleName == CALLBACK_STUB_SIMPLE_NAME -> Role.CALLBACK_STUB
        param.name == VD_CALLBACK_NAME -> Role.VD_CALLBACK
        param.name == PROJECTION_NAME -> Role.PROJECTION
        param.name == HANDLER_NAME || param.name == EXECUTOR_NAME -> Role.HANDLER_OR_EXEC
        param == String::class.java -> Role.PACKAGE_NAME
        else -> null
    }

    private fun scoreOf(roles: List<Role>): Int {
        var score = 0
        if (roles.contains(Role.PACKAGE_NAME)) score += SCORE_PACKAGE_NAME
        if (roles.contains(Role.CONTEXT)) score += SCORE_CONTEXT
        if (roles.contains(Role.HANDLER_OR_EXEC)) score += SCORE_HANDLER_OR_EXEC
        return score
    }
}
