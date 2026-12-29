package com.dilinkauto.server.ui.theme

import androidx.compose.ui.graphics.Color
import com.dilinkauto.protocol.UiPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * 车机昼夜主题模式解析、脏值归一化及日/夜对比度门禁测试。
 */
class CarThemeModeTest {

    @Test
    fun resolveDarkTheme_autoFollowsSystemFlag() {
        assertTrue(resolveDarkTheme(CarThemeMode.AUTO, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(CarThemeMode.AUTO, systemInDarkTheme = false))
    }

    @Test
    fun resolveDarkTheme_lightAlwaysForcesLight() {
        assertFalse(resolveDarkTheme(CarThemeMode.LIGHT, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(CarThemeMode.LIGHT, systemInDarkTheme = false))
    }

    @Test
    fun resolveDarkTheme_darkAlwaysForcesDark() {
        assertTrue(resolveDarkTheme(CarThemeMode.DARK, systemInDarkTheme = true))
        assertTrue(resolveDarkTheme(CarThemeMode.DARK, systemInDarkTheme = false))
    }

    @Test
    fun fromStored_parsesValidAndNormalizesInvalidToAuto() {
        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored("AUTO"))
        assertEquals(CarThemeMode.LIGHT, CarThemeMode.fromStored("LIGHT"))
        assertEquals(CarThemeMode.DARK, CarThemeMode.fromStored("DARK"))
        assertEquals(CarThemeMode.LIGHT, CarThemeMode.fromStored(" light "))
        assertEquals(CarThemeMode.DARK, CarThemeMode.fromStored("Dark"))

        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored(null))
        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored(""))
        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored("   "))
        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored("SEPIA"))
        assertEquals(CarThemeMode.AUTO, CarThemeMode.fromStored("2"))
    }

    @Test
    fun darkPalette_preservesOriginalNightColors() {
        assertEquals(Color(UiPalette.BACKGROUND), CarDark.background)
        assertEquals(Color(UiPalette.SURFACE), CarDark.surface)
        assertEquals(Color(UiPalette.PRIMARY), CarDark.primary)
        assertEquals(Color(UiPalette.ON_PRIMARY), CarDark.onPrimary)
        assertEquals(Color(0xFF000000), CarDark.onError)
        assertEquals(Color(0xFF0A0E14), CarDarkExtendedColors.navBarBackground)
        assertEquals(Color(0xFF21262D), CarDarkExtendedColors.chipUnselected)
        assertEquals(Color(0xFF1A2332), CarDarkExtendedColors.cardElevated)
        assertEquals(Color(UiPalette.OUTLINE), CarDarkExtendedColors.outlineBorder)
    }

    @Test
    fun lightPalette_meetsWcagAaContrastOnLightSurfaces() {
        assertPaletteTextContrast(CarLight, CarLightExtendedColors, "Light")
        assertPaletteNonTextContrast(CarLight, CarLightExtendedColors, "Light")
    }

    @Test
    fun darkPalette_meetsWcagAaContrastOnDarkSurfaces() {
        assertPaletteTextContrast(CarDark, CarDarkExtendedColors, "Dark")
        assertPaletteNonTextContrast(CarDark, CarDarkExtendedColors, "Dark")
    }

    @Test
    fun uiPaletteLightSecondary_meetsWcagAaContrast() {
        val secondary = Color(UiPalette.LIGHT_SECONDARY)
        val background = Color(UiPalette.LIGHT_BACKGROUND)
        val surface = Color(UiPalette.LIGHT_SURFACE)
        assertContrastAtLeast(4.5, secondary, background, "UiPalette.LIGHT_SECONDARY/LIGHT_BACKGROUND")
        assertContrastAtLeast(4.5, secondary, surface, "UiPalette.LIGHT_SECONDARY/LIGHT_SURFACE")
        assertContrastAtLeast(4.5, Color.White, secondary, "onSecondary/UiPalette.LIGHT_SECONDARY")
    }

    private fun assertPaletteTextContrast(
        scheme: androidx.compose.material3.ColorScheme,
        extended: CarExtendedColors,
        themeName: String,
    ) {
        assertContrastAtLeast(4.5, scheme.onBackground, scheme.background, "$themeName onBackground/background")
        assertContrastAtLeast(4.5, scheme.onSurface, scheme.surface, "$themeName onSurface/surface")
        assertContrastAtLeast(4.5, scheme.onSurfaceVariant, scheme.surface, "$themeName onSurfaceVariant/surface")
        assertContrastAtLeast(4.5, scheme.onSurface, extended.cardElevated, "$themeName onSurface/cardElevated")
        assertContrastAtLeast(
            4.5,
            scheme.onSurfaceVariant,
            extended.cardElevated,
            "$themeName onSurfaceVariant/cardElevated",
        )
        assertContrastAtLeast(4.5, scheme.onPrimary, scheme.primary, "$themeName onPrimary/primary")
        assertContrastAtLeast(4.5, scheme.onSecondary, scheme.secondary, "$themeName onSecondary/secondary")
        assertContrastAtLeast(4.5, scheme.secondary, scheme.background, "$themeName secondary/background")
        assertContrastAtLeast(4.5, scheme.secondary, scheme.surface, "$themeName secondary/surface")
        assertContrastAtLeast(4.5, scheme.onError, scheme.error, "$themeName onError/error")
        assertContrastAtLeast(4.5, scheme.error, scheme.surfaceVariant, "$themeName error/surfaceVariant")
        assertContrastAtLeast(4.5, scheme.error, scheme.surface, "$themeName error/surface")
        assertContrastAtLeast(4.5, scheme.error, extended.navBarBackground, "$themeName error/navBar")
        assertContrastAtLeast(4.5, scheme.onSurface, extended.navBarBackground, "$themeName onSurface/navBar")
        assertContrastAtLeast(
            4.5,
            scheme.onSurfaceVariant,
            extended.navBarBackground,
            "$themeName onSurfaceVariant/navBar",
        )
        assertContrastAtLeast(4.5, scheme.onSurface, extended.chipUnselected, "$themeName onSurface/chipUnselected")
        assertContrastAtLeast(
            4.5,
            scheme.onSurfaceVariant,
            extended.chipUnselected,
            "$themeName onSurfaceVariant/chipUnselected",
        )
        assertContrastAtLeast(4.5, extended.warning, scheme.surface, "$themeName warning/surface")
        assertContrastAtLeast(4.5, extended.warning, extended.cardElevated, "$themeName warning/cardElevated")
        val badgeBg = compositeOver(extended.warning.copy(alpha = 0.16f), scheme.surface)
        assertContrastAtLeast(4.5, extended.warning, badgeBg, "$themeName warning/wirelessBadgeBg")
        assertContrastAtLeast(4.5, extended.success, scheme.surface, "$themeName success/surface")
    }

    private fun assertPaletteNonTextContrast(
        scheme: androidx.compose.material3.ColorScheme,
        extended: CarExtendedColors,
        themeName: String,
    ) {
        // SC 1.4.11：输入框边框、芯片边框、滑块未播放轨道
        assertContrastAtLeast(3.0, scheme.outline, scheme.surface, "$themeName outline/surface")
        assertContrastAtLeast(3.0, scheme.outline, scheme.background, "$themeName outline/background")
        assertContrastAtLeast(3.0, scheme.outline, scheme.surfaceVariant, "$themeName outline/surfaceVariant")
        assertContrastAtLeast(3.0, scheme.outline, extended.navBarBackground, "$themeName outline/navBar")

        assertContrastAtLeast(3.0, extended.outlineBorder, scheme.surface, "$themeName outlineBorder/surface")
        assertContrastAtLeast(3.0, extended.outlineBorder, scheme.background, "$themeName outlineBorder/background")
        assertContrastAtLeast(3.0, extended.outlineBorder, extended.navBarBackground, "$themeName outlineBorder/navBar")
        assertContrastAtLeast(
            3.0,
            extended.outlineBorder,
            extended.chipUnselected,
            "$themeName outlineBorder/chipUnselected",
        )

        // 播控栏图标与浮层背景
        val compactOverlayBg = compositeOver(extended.navBarBackground.copy(alpha = 0.94f), scheme.background)
        val collapsedTabBg = compositeOver(extended.navBarBackground.copy(alpha = 0.92f), scheme.background)
        assertContrastAtLeast(3.0, scheme.primary, extended.navBarBackground, "$themeName primary/navBar")
        assertContrastAtLeast(3.0, scheme.primary, collapsedTabBg, "$themeName primary/collapsedTabBg")
        assertContrastAtLeast(3.0, scheme.onSurface, extended.navBarBackground, "$themeName onSurface/navBarIcon")
        assertContrastAtLeast(3.0, scheme.onSurface, compactOverlayBg, "$themeName onSurface/compactOverlayBg")
        assertContrastAtLeast(
            3.0,
            scheme.onSurfaceVariant,
            compactOverlayBg,
            "$themeName onSurfaceVariant/compactOverlayBg",
        )

        // 开关滑块与轨道、连接状态指示点
        assertContrastAtLeast(3.0, scheme.onPrimary, extended.warning, "$themeName switchThumb/warningTrack")
        assertContrastAtLeast(3.0, scheme.onPrimary, extended.success, "$themeName switchThumb/successTrack")
        assertContrastAtLeast(3.0, extended.warning, scheme.surface, "$themeName warningDot/surface")
        assertContrastAtLeast(3.0, extended.success, scheme.surface, "$themeName successDot/surface")

        // 空调步进按钮边框（启用态）对卡片底色与按钮浅填充色
        val stepCardBg = compositeOver(scheme.background.copy(alpha = 0.55f), scheme.surface)
        val stepButtonFill = compositeOver(scheme.primary.copy(alpha = 0.14f), stepCardBg)
        assertContrastAtLeast(3.0, scheme.onSurfaceVariant, stepCardBg, "$themeName acStepBorder/stepCardBg")
        assertContrastAtLeast(3.0, scheme.onSurfaceVariant, stepButtonFill, "$themeName acStepBorder/stepButtonFill")

        // 置顶角标图钉图标
        assertContrastAtLeast(3.0, extended.pinned, extended.navBarBackground, "$themeName pinned/navBar")

        // 导航栏 Dock 兜底分类图标（0.22 alpha 徽章底色叠加在 navBarBackground 上）与主页兜底图标
        val categories = listOf(
            "categoryNavigation" to extended.categoryNavigation,
            "categoryMusic" to extended.categoryMusic,
            "categoryCommunication" to extended.categoryCommunication,
            "categoryOther" to extended.categoryOther,
        )
        for ((name, color) in categories) {
            val dockBadgeBg = compositeOver(color.copy(alpha = 0.22f), extended.navBarBackground)
            assertContrastAtLeast(3.0, color, dockBadgeBg, "$themeName $name/dockBadgeBg")
            assertContrastAtLeast(3.0, color, scheme.background, "$themeName $name/background")
        }
    }

    private fun compositeOver(fg: Color, bg: Color): Color {
        val alpha = fg.alpha
        val inv = 1f - alpha
        return Color(
            red = fg.red * alpha + bg.red * inv,
            green = fg.green * alpha + bg.green * inv,
            blue = fg.blue * alpha + bg.blue * inv,
            alpha = 1f,
        )
    }

    private fun assertContrastAtLeast(minRatio: Double, fg: Color, bg: Color, label: String) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ratio was %.2f:1, expected >= %.1f:1".format(ratio, minRatio),
            ratio >= minRatio,
        )
    }

    private fun contrastRatio(c1: Color, c2: Color): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun linear(v: Float): Double =
            if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }
}
