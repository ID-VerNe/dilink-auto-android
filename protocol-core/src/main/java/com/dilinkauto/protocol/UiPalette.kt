package com.dilinkauto.protocol

/**
 * Shared cross-app UI palette (ARGB color ints).
 *
 * The phone app and the car app are one product and must look like one system,
 * but they are separate APKs with no shared UI module — these values previously
 * lived (identically) in both `Theme.kt` and `CarTheme.kt` and could drift
 * silently. Kept as raw ARGB ints so :protocol-core stays free of Compose /
 * Android UI types; each theme wraps them in `Color(...)`.
 *
 * Car-only slots (tertiary, surfaceVariant, error, …) stay in CarTheme.
 */
object UiPalette {
    // 深色主题（夜间驾驶）共享色板
    val PRIMARY: Int = 0xFF4FC3F7.toInt()
    val ON_PRIMARY: Int = 0xFF000000.toInt()
    val SECONDARY: Int = 0xFF58A6FF.toInt()
    val ON_SECONDARY: Int = 0xFF000000.toInt()
    val BACKGROUND: Int = 0xFF0D1117.toInt()
    val SURFACE: Int = 0xFF161B22.toInt()
    val ON_BACKGROUND: Int = 0xFFFFFFFF.toInt()
    val ON_SURFACE: Int = 0xFFFFFFFF.toInt()
    val ON_SURFACE_VARIANT: Int = 0xFFB0BEC5.toInt()
    val OUTLINE: Int = 0xFF6E7681.toInt()
    val MASK_HINT: Int = 0xFF7A7A7A.toInt()

    // 浅色主题（日间强光驾驶）共享色板

    // 浅色主题（日间强光驾驶）共享色板：主色与文本对比度均满足 ≥ 4.5:1
    val LIGHT_PRIMARY: Int = 0xFF00639B.toInt()
    val LIGHT_ON_PRIMARY: Int = 0xFFFFFFFF.toInt()
    val LIGHT_SECONDARY: Int = 0xFF1A73E8.toInt()
    val LIGHT_BACKGROUND: Int = 0xFFF2F5F9.toInt()
    val LIGHT_SURFACE: Int = 0xFFFFFFFF.toInt()
    val LIGHT_ON_BACKGROUND: Int = 0xFF111827.toInt()
    val LIGHT_ON_SURFACE: Int = 0xFF111827.toInt()
}
