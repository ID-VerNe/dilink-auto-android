package com.dilinkauto.server.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.server.ui.screen.maneuverContentDescription
import com.dilinkauto.server.ui.theme.CarDark
import com.dilinkauto.server.ui.theme.CarDarkExtendedColors
import com.dilinkauto.server.ui.theme.CarExtendedColors
import com.dilinkauto.server.ui.theme.CarLight
import com.dilinkauto.server.ui.theme.CarLightExtendedColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * WCAG 2.2 AA 非文本边界对比度（SC 1.4.11）、导航转向播报完整度（SC 1.1.1）与
 * 车机 UI 组件语义/布局契约回归测试。
 */
class CarUiWcagContrastAndSemanticsTest {

    @Test
    fun auditedNonTextBoundaries_meetWcagSc1411InDarkAndLightThemes() {
        assertAuditedPairs(CarDark, CarDarkExtendedColors, "Dark")
        assertAuditedPairs(CarLight, CarLightExtendedColors, "Light")
    }

    @Test
    fun maneuverContentDescription_mapsAll15ManeuversToDistinctStringResources() {
        val entries = NavigationManeuver.entries
        assertEquals(15, entries.size)
        val resIds = entries.map { maneuverContentDescription(it) }
        assertEquals(
            "每个 NavigationManeuver 必须映射到独立的本地化无障碍字符串资源",
            entries.size,
            resIds.toSet().size,
        )
    }

    @Test
    fun navigationCard_conditionallyUsesAccessibleSurfaceButtonAndMaxLinesTwo() {
        val src = readSource("app-server/src/main/java/com/dilinkauto/server/ui/screen/NavigationCard.kt")
        assertTrue(
            "NavigationGuidanceCard 应在 onClick != null 时使用 AccessibleSurfaceButton",
            src.contains("if (onClick != null)") && src.contains("AccessibleSurfaceButton("),
        )
        assertTrue(
            "NavigationGuidanceCard 应在 onClick == null 时渲染静态 Surface 与 outlineBorder",
            src.contains("Surface(") && src.contains("MaterialTheme.carColors.outlineBorder"),
        )
        assertTrue(
            "NavigationGuidanceCard 应使用 adaptiveMinHeight(56.dp)",
            src.contains(".adaptiveMinHeight(56.dp)"),
        )
        val maxLinesTwoCount = Regex("maxLines\\s*=\\s*2").findAll(src).count()
        assertTrue(
            "NavigationGuidanceCard 主副文本行均应设置 maxLines = 2（实际 $maxLinesTwoCount 处）",
            maxLinesTwoCount >= 2,
        )
    }

    @Test
    fun dashboardShortcutsCard_usesTwoByTwoGridOutlineBorderAndAdaptiveMinHeight() {
        val src = readSource("app-server/src/main/java/com/dilinkauto/server/ui/screen/DashboardScreen.kt")
        assertTrue(
            "DashboardShortcutsCard 应按 2x2 网格分组（chunked(DASHBOARD_SHORTCUT_GRID_COLUMNS)）",
            src.contains(".chunked(DASHBOARD_SHORTCUT_GRID_COLUMNS)"),
        )
        assertTrue(
            "DashboardShortcutsCard 边框应使用语义化 MaterialTheme.carColors.outlineBorder",
            src.contains("BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder)"),
        )
        assertTrue(
            "DashboardShortcutsCard 瓦片应使用 adaptiveMinHeight(56.dp)",
            src.contains(".adaptiveMinHeight(56.dp)"),
        )
        assertTrue(
            "DashboardShortcutsCard 标签应允许 maxLines = 2",
            src.contains("maxLines = 2"),
        )
    }

    @Test
    fun persistentBottomNavBar_doesNotDuplicateInnerPadding() {
        val src = readSource("app-server/src/main/java/com/dilinkauto/server/ui/nav/PersistentNavBar.kt")
        val idx = src.indexOf("fun PersistentBottomNavBar")
        assertTrue("未找到 PersistentBottomNavBar", idx >= 0)
        val body = src.substring(idx)
        val paddingOccurrences = Regex("padding\\(horizontal\\s*=\\s*12\\.dp,\\s*vertical\\s*=\\s*4\\.dp\\)")
            .findAll(body)
            .count()
        assertEquals(
            "PersistentBottomNavBar 的 horizontal=12.dp, vertical=4.dp 内边距应仅保留一处，避免叠加裁切 52dp 按钮",
            1,
            paddingOccurrences,
        )
    }

    @Test
    fun dockShortcutButton_usesFullOpacityCategoryBorderWhenEnabled() {
        val src = readSource("app-server/src/main/java/com/dilinkauto/server/ui/nav/NavBarComponents.kt")
        assertTrue(
            "DockShortcutButton 启用态回落徽标边框应使用不透明 categoryColor",
            src.contains("if (enabled) categoryColor else categoryColor.copy(alpha = 0.22f)"),
        )
    }

    private fun assertAuditedPairs(
        scheme: ColorScheme,
        extended: CarExtendedColors,
        themeName: String,
    ) {
        // DashboardShortcutsCard 边框
        assertContrastAtLeast(3.0, extended.outlineBorder, scheme.surface, "$themeName outlineBorder/surface")
        assertContrastAtLeast(
            3.0,
            extended.outlineBorder,
            extended.cardElevated,
            "$themeName outlineBorder/cardElevated",
        )
        // NavigationGuidanceCard 边框
        assertContrastAtLeast(
            3.0,
            extended.categoryNavigation,
            scheme.surface,
            "$themeName categoryNavigation/surface",
        )
        // DockShortcutButton 4 类启用态回落徽标边框（对比 navBarBackground）
        assertContrastAtLeast(
            3.0,
            extended.categoryNavigation,
            extended.navBarBackground,
            "$themeName categoryNavigation/navBar",
        )
        assertContrastAtLeast(
            3.0,
            extended.categoryMusic,
            extended.navBarBackground,
            "$themeName categoryMusic/navBar",
        )
        assertContrastAtLeast(
            3.0,
            extended.categoryCommunication,
            extended.navBarBackground,
            "$themeName categoryCommunication/navBar",
        )
        assertContrastAtLeast(
            3.0,
            extended.categoryOther,
            extended.navBarBackground,
            "$themeName categoryOther/navBar",
        )
    }

    private fun assertContrastAtLeast(minRatio: Double, fg: Color, bg: Color, label: String) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label 对比度 ${"%.2f".format(ratio)}:1 低于 WCAG SC 1.4.11 下限 $minRatio:1",
            ratio >= minRatio,
        )
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun linearize(channel: Float): Double =
            if (channel <= 0.03928f) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linearize(c.red) + 0.7152 * linearize(c.green) + 0.0722 * linearize(c.blue)
    }

    private fun readSource(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到源文件: $relativePath (cwd=${File(".").absolutePath})")
        return file.readText()
    }
}
