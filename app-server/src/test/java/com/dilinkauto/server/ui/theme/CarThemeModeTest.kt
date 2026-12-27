package com.dilinkauto.server.ui.theme

import androidx.compose.ui.graphics.Color
import com.dilinkauto.protocol.UiPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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
        assertEquals(Color(0xFF0A0E14), CarDarkExtendedColors.navBarBackground)
        assertEquals(Color(0xFF21262D), CarDarkExtendedColors.chipUnselected)
        assertEquals(Color(0xFF1A2332), CarDarkExtendedColors.cardElevated)
        assertEquals(Color(0xFF2A2F3A), CarDarkExtendedColors.outlineBorder)
    }

    @Test
    fun lightPalette_meetsWcagAaContrastOnLightSurfaces() {
        assertContrastAtLeast(4.5, CarLight.onBackground, CarLight.background, "onBackground/background")
        assertContrastAtLeast(4.5, CarLight.onSurface, CarLight.surface, "onSurface/surface")
        assertContrastAtLeast(4.5, CarLight.onSurfaceVariant, CarLight.surface, "onSurfaceVariant/surface")
        assertContrastAtLeast(4.5, CarLight.onPrimary, CarLight.primary, "onPrimary/primary")
        assertContrastAtLeast(4.5, CarLight.onSurface, CarLightExtendedColors.navBarBackground, "onSurface/navBar")
        assertContrastAtLeast(
            4.5,
            CarLight.onSurfaceVariant,
            CarLightExtendedColors.navBarBackground,
            "onSurfaceVariant/navBar",
        )
        assertContrastAtLeast(
            4.5,
            CarLight.onSurface,
            CarLightExtendedColors.chipUnselected,
            "onSurface/chipUnselected",
        )
        assertContrastAtLeast(4.5, CarLight.onSurfaceVariant, CarLightExtendedColors.chipUnselected, "onSurfaceVariant/chipUnselected")
        assertContrastAtLeast(
            4.5,
            CarLight.onSurface,
            CarLightExtendedColors.cardElevated,
            "onSurface/cardElevated",
        )
        assertContrastAtLeast(
            4.5,
            CarLight.onSurfaceVariant,
            CarLightExtendedColors.cardElevated,
            "onSurfaceVariant/cardElevated",
        )
        assertContrastAtLeast(4.5, CarLightExtendedColors.warning, CarLight.surface, "warning/surface")
        assertContrastAtLeast(4.5, CarLightExtendedColors.success, CarLight.surface, "success/surface")
        assertContrastAtLeast(4.5, CarLightExtendedColors.info, CarLight.surface, "info/surface")
        assertContrastAtLeast(4.5, CarLight.onError, CarLight.error, "onError/error")
        assertContrastAtLeast(4.5, CarLight.error, CarLightExtendedColors.navBarBackground, "error/navBar")
        assertContrastAtLeast(
            3.0,
            CarLightExtendedColors.pinned,
            CarLightExtendedColors.navBarBackground,
            "pinned/navBar",
        )
    }

    @Test
    fun uiSources_doNotUseLegacyDarkConstantsOrHardcodedWhite() {
        val uiDir = resolveUiDir()
        val ktFiles = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()
        assertTrue("未找到任何 UI 源码文件：${uiDir.absolutePath}", ktFiles.isNotEmpty())

        val legacyConstants = listOf(
            "SuccessColor",
            "WarningColor",
            "InfoColor",
            "PinnedColor",
            "NavBarBackgroundColor",
            "ChipUnselectedColor",
            "CardElevatedColor",
            "OutlineBorderColor",
        )
        val legacyRegex = Regex("\\b(${legacyConstants.joinToString("|")})\\b")
        val whiteRegex = Regex("\\bColor\\.White\\b")

        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            val relative = file.relativeTo(uiDir).path.replace('\\', '/')
            val content = file.readText()
            legacyRegex.findAll(content).forEach { match ->
                violations += "$relative 引用了已废弃深色常量 ${match.value}"
            }
            if (file.name != "CarTheme.kt") {
                whiteRegex.findAll(content).forEach { _ ->
                    violations += "$relative 硬编码了 Color.White（请改用自适应语义色）"
                }
            }
        }
        assertTrue(
            "检测到日间浅色主题退化风险：\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun resolveUiDir(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app-server/src/main/java/com/dilinkauto/server/ui")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("找不到 app-server UI 源码目录 —— 测试工作目录：${File(".").absolutePath}")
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
            if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }
}
