package com.dilinkauto.server.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dilinkauto.protocol.UiPalette

/**
 * 车机界面主题模式。
 *
 * - [AUTO]：跟随车机系统夜间模式（`isSystemInDarkTheme()`）。
 * - [LIGHT]：强制浅色日间主题。
 * - [DARK]：强制深色夜间主题。
 */
enum class CarThemeMode {
    AUTO,
    LIGHT,
    DARK,
    ;

    companion object {
        /**
         * 将 SharedPreferences 中存储的原始字符串归一化为 [CarThemeMode]。
         * 缺失、空白或非法值一律回落 [AUTO]，避免脏配置导致崩溃或卡死在错误主题。
         */
        fun fromStored(raw: String?): CarThemeMode {
            val normalized = raw?.trim()?.uppercase() ?: return AUTO
            return entries.firstOrNull { it.name == normalized } ?: AUTO
        }
    }
}

/** 根据用户主题偏好与系统夜间模式标志，解析最终是否使用深色主题。 */
fun resolveDarkTheme(mode: CarThemeMode, systemInDarkTheme: Boolean): Boolean = when (mode) {
    CarThemeMode.AUTO -> systemInDarkTheme
    CarThemeMode.LIGHT -> false
    CarThemeMode.DARK -> true
}

/**
 * 车机优化的深色与浅色主题。
 * 大触控目标、高对比度、低干扰，日间强光与夜间暗光均可清晰辨识。
 */

/** WCAG 2.2 AA 深色主题错误色（在 surfaceVariant #1E2430 上对比度 5.30:1）。 */
private const val DARK_ERROR_HEX = 0xFFF46B68L
private const val DARK_PRIMARY_CONTAINER_HEX = 0xFF0E2A3AL
private const val DARK_ON_PRIMARY_CONTAINER_HEX = 0xFFE6F4FAL

/** WCAG 2.2 AA 浅色主题高对比度色值常量（仅文件内使用，不对外暴露）。 */
private const val LIGHT_PRIMARY_CONTAINER_HEX = 0xFFDCEEFFL
private const val LIGHT_ON_PRIMARY_CONTAINER_HEX = 0xFF001E30L
private const val LIGHT_OUTLINE_HEX = 0xFF64748BL
private const val LIGHT_WARNING_HEX = 0xFF92400EL
private const val LIGHT_CATEGORY_NAVIGATION_HEX = 0xFF1B6E35L
private const val LIGHT_CATEGORY_MUSIC_HEX = 0xFFAD1457L
private const val LIGHT_CATEGORY_COMMUNICATION_HEX = 0xFF1565C0L
private const val LIGHT_CATEGORY_OTHER_HEX = 0xFF4B5563L

val CarDark = darkColorScheme(
    primary = Color(UiPalette.PRIMARY),
    onPrimary = Color(UiPalette.ON_PRIMARY),
    primaryContainer = Color(DARK_PRIMARY_CONTAINER_HEX),
    onPrimaryContainer = Color(DARK_ON_PRIMARY_CONTAINER_HEX),
    secondary = Color(UiPalette.SECONDARY),
    onSecondary = Color(UiPalette.ON_SECONDARY),
    tertiary = Color(0xFF4CAF50),
    background = Color(UiPalette.BACKGROUND),
    surface = Color(UiPalette.SURFACE),
    surfaceVariant = Color(0xFF1E2430),
    onBackground = Color(UiPalette.ON_BACKGROUND),
    onSurface = Color(UiPalette.ON_SURFACE),
    onSurfaceVariant = Color(UiPalette.ON_SURFACE_VARIANT),
    outline = Color(UiPalette.OUTLINE),
    error = Color(DARK_ERROR_HEX),
    onError = Color(UiPalette.ON_PRIMARY),
)

val CarLight = lightColorScheme(
    primary = Color(UiPalette.LIGHT_PRIMARY),
    onPrimary = Color(UiPalette.LIGHT_ON_PRIMARY),
    primaryContainer = Color(LIGHT_PRIMARY_CONTAINER_HEX),
    onPrimaryContainer = Color(LIGHT_ON_PRIMARY_CONTAINER_HEX),
    secondary = Color(UiPalette.LIGHT_SECONDARY),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF2E7D32),
    background = Color(UiPalette.LIGHT_BACKGROUND),
    surface = Color(UiPalette.LIGHT_SURFACE),
    surfaceVariant = Color(0xFFE6ECF2),
    onBackground = Color(UiPalette.LIGHT_ON_BACKGROUND),
    onSurface = Color(UiPalette.LIGHT_ON_SURFACE),
    onSurfaceVariant = Color(0xFF4B5563),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
    outline = Color(LIGHT_OUTLINE_HEX),
)

/**
 * 车机主题扩展语义色板（替代原先顶层硬编码的深色 chrome 常量）。
 *
 * 通过 [LocalCarColors] 随 [CarTheme] 动态切换，确保导航栏、未选中芯片、
 * 抬升卡片、边框、分割线与状态色在日/夜模式下均保持高对比度。
 */
@Immutable
data class CarExtendedColors(
    /** 常驻导航栏 / 信息条 / 播放条背景色。 */
    val navBarBackground: Color,
    /** 未选中预设芯片容器色。 */
    val chipUnselected: Color,
    /** 设置页抬升卡片容器色（如 WiFi ADB 引导卡）。 */
    val cardElevated: Color,
    /** 未聚焦输入框边框色。 */
    val outlineBorder: Color,
    /** 卡片内细分割线颜色。 */
    val divider: Color,
    /** 串流中 / 成功语义色（绿）。 */
    val success: Color,
    /** 连接中 / 警告 / 当前值高亮语义色（琥珀）。 */
    val warning: Color,
    /** 信息图标语义色（蓝）。 */
    val info: Color,
    /** 置顶图标语义色（黄/琥珀）。 */
    val pinned: Color,
    /** 导航类应用占位图标色。 */
    val categoryNavigation: Color,
    /** 音乐类应用占位图标色。 */
    val categoryMusic: Color,
    /** 通讯类应用占位图标色。 */
    val categoryCommunication: Color,
    /** 其他类应用占位图标色。 */
    val categoryOther: Color,
)

val CarDarkExtendedColors = CarExtendedColors(
    navBarBackground = Color(0xFF0A0E14),
    chipUnselected = Color(0xFF21262D),
    cardElevated = Color(0xFF1A2332),
    outlineBorder = Color(UiPalette.OUTLINE),
    divider = Color(0xFFFFFFFF).copy(alpha = 0.1f),
    success = Color(0xFF4CAF50),
    warning = Color(0xFFFFA726),
    info = Color(0xFF64B5F6),
    pinned = Color(0xFFFFD54F),
    categoryNavigation = Color(0xFF4CAF50),
    categoryMusic = Color(0xFFE91E63),
    categoryCommunication = Color(0xFF2196F3),
    categoryOther = Color(0xFF9E9E9E),
)

val CarLightExtendedColors = CarExtendedColors(
    navBarBackground = Color(0xFFE4EAF1),
    chipUnselected = Color(0xFFE5EAF0),
    cardElevated = Color(0xFFEAF0F7),
    outlineBorder = Color(LIGHT_OUTLINE_HEX),
    divider = Color(0xFF111827).copy(alpha = 0.12f),
    success = Color(0xFF1B7A3D),
    warning = Color(LIGHT_WARNING_HEX),
    info = Color(0xFF0277BD),
    pinned = Color(LIGHT_WARNING_HEX),
    categoryNavigation = Color(LIGHT_CATEGORY_NAVIGATION_HEX),
    categoryMusic = Color(LIGHT_CATEGORY_MUSIC_HEX),
    categoryCommunication = Color(LIGHT_CATEGORY_COMMUNICATION_HEX),
    categoryOther = Color(LIGHT_CATEGORY_OTHER_HEX),
)

val LocalCarColors = staticCompositionLocalOf { CarDarkExtendedColors }

/** 在 Composable 中便捷读取当前主题扩展语义色。 */
val MaterialTheme.carColors: CarExtendedColors
    @Composable
    @ReadOnlyComposable
    get() = LocalCarColors.current

/**
 * Car type scale (audit UX-07). Screens used to hand-write their own sizes
 * (11–28sp), which let peer text drift apart and let two slots — `titleSmall`
 * and `bodySmall` — silently fall through to the Material defaults.
 *
 * Every size is deliberately large: this screen is read at arm's length in a
 * moving vehicle. Nothing here may go below 12sp.
 */
val CarTypography = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold), // launch branding
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold), // full-screen empty states
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold), // sub-screen title
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium), // dialog title
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium), // card / status title
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium), // section label
    bodyLarge = TextStyle(fontSize = 16.sp), // list / menu item
    bodyMedium = TextStyle(fontSize = 14.sp), // body copy
    bodySmall = TextStyle(fontSize = 12.sp), // captions and hints
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium), // buttons
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium), // inline value badge
    labelSmall = TextStyle(fontSize = 12.sp), // choice chips
)

@Composable
fun CarTheme(
    themeMode: CarThemeMode = CarThemeMode.AUTO,
    content: @Composable () -> Unit,
) {
    val darkTheme = resolveDarkTheme(themeMode, isSystemInDarkTheme())
    val colorScheme = if (darkTheme) CarDark else CarLight
    val extendedColors = if (darkTheme) CarDarkExtendedColors else CarLightExtendedColors

    CompositionLocalProvider(LocalCarColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CarTypography,
            content = content,
        )
    }
}
