package com.dilinkauto.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 校验桌面端 [Palette] 配色令牌满足 WCAG 2.2 AA 对比度要求：
 * - SC 1.4.3 常规文本对比度 >= 4.5:1
 * - SC 1.4.11 非文本 UI 边界 / 状态指示 / 焦点框对比度 >= 3.0:1
 */
class PaletteContrastTest {

    @Test
    fun textPairsMeetWcagAa45() {
        val textPairs = listOf(
            "Text on Backdrop" to (Palette.Text to Palette.Backdrop),
            "Text on Rail" to (Palette.Text to Palette.Rail),
            "Text on Button" to (Palette.Text to Palette.Button),
            "Text on ButtonActive" to (Palette.Text to Palette.ButtonActive),
            "TextDim on Backdrop" to (Palette.TextDim to Palette.Backdrop),
            "TextDim on Rail" to (Palette.TextDim to Palette.Rail),
            "Backdrop text on Accent primary button" to (Palette.Backdrop to Palette.Accent),
            "OnPrimaryContainer on PrimaryContainer" to (Palette.OnPrimaryContainer to Palette.PrimaryContainer),
            "OnDangerContainer on DangerContainer" to (Palette.OnDangerContainer to Palette.DangerContainer),
        )

        for ((name, pair) in textPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name contrast ratio ${"%.2f".format(ratio)}:1 is below WCAG 2.2 SC 1.4.3 (4.5:1)",
                ratio >= 4.5,
            )
        }
    }

    @Test
    fun nonTextAndFocusPairsMeetWcagAa30() {
        val nonTextPairs = listOf(
            "Border on Backdrop" to (Palette.Border to Palette.Backdrop),
            "Border on Rail" to (Palette.Border to Palette.Rail),
            "Border on Card" to (Palette.Border to Palette.Card),
            "Border on Button" to (Palette.Border to Palette.Button),
            "Border on SurfaceLow" to (Palette.Border to Palette.SurfaceLow),
            "FocusRing on Backdrop" to (Palette.FocusRing to Palette.Backdrop),
            "FocusRing on Rail" to (Palette.FocusRing to Palette.Rail),
            "FocusRing on Button" to (Palette.FocusRing to Palette.Button),
            "FocusRing on ButtonActive" to (Palette.FocusRing to Palette.ButtonActive),
            "FocusRing on Accent" to (Palette.FocusRing to Palette.Accent),
            "Accent on Backdrop" to (Palette.Accent to Palette.Backdrop),
            "Accent on Rail" to (Palette.Accent to Palette.Rail),
            "Accent on SurfaceLow" to (Palette.Accent to Palette.SurfaceLow),
            "Accent on Button" to (Palette.Accent to Palette.Button),
            "Accent on ButtonActive" to (Palette.Accent to Palette.ButtonActive),
        )

        for ((name, pair) in nonTextPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name contrast ratio ${"%.2f".format(ratio)}:1 is below WCAG 2.2 SC 1.4.11 (3.0:1)",
                ratio >= 3.0,
            )
        }
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg.toArgb())
        val l2 = relativeLuminance(bg.toArgb())
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = linearize((argb ushr 16) and 0xFF)
        val g = linearize((argb ushr 8) and 0xFF)
        val b = linearize(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearize(channel: Int): Double {
        val s = channel / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}
