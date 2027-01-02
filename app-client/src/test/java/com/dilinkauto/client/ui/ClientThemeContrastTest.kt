package com.dilinkauto.client.ui

import androidx.compose.ui.graphics.toArgb
import com.dilinkauto.protocol.UiPalette
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 手机端深色主题非文本对比度回归测试（WCAG 2.2 SC 1.4.11 >= 3.0:1）。
 */
class ClientThemeContrastTest {

    @Test
    fun clientDarkThemeNonTextPairsMeetWcagAa30() {
        val pairs = listOf(
            "outline on surfaceVariant" to (UiPalette.OUTLINE to CLIENT_SURFACE_VARIANT_ARGB),
            "primary on surfaceVariant" to (UiPalette.PRIMARY to CLIENT_SURFACE_VARIANT_ARGB),
            "onSurfaceVariant on UPDATE_GREEN_BG" to (UiPalette.ON_SURFACE_VARIANT to UPDATE_GREEN_BG.toArgb()),
            "UPDATE_RED_BTN on UPDATE_RED_BG" to (UPDATE_RED_BTN.toArgb() to UPDATE_RED_BG.toArgb()),
            "outline on background" to (UiPalette.OUTLINE to UiPalette.BACKGROUND),
            "MASK_HINT on pure black" to (UiPalette.MASK_HINT to PURE_BLACK_ARGB),
            "ReadinessColors.AmberControlBorder on CardBackground" to (
                ReadinessColors.AmberControlBorder.toArgb() to ReadinessColors.CardBackground.toArgb()
                ),
            "ReadinessColors.AmberProgressFill on AmberControlBorder" to (
                ReadinessColors.AmberProgressFill.toArgb() to ReadinessColors.AmberControlBorder.toArgb()
                ),
            "ReadinessColors.AmberProgressFill on CardBackground" to (
                ReadinessColors.AmberProgressFill.toArgb() to ReadinessColors.CardBackground.toArgb()
                ),
        )

        for ((name, pair) in pairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name contrast ratio ${"%.2f".format(ratio)}:1 is below WCAG 2.2 SC 1.4.11 (3.0:1)",
                ratio >= MIN_NON_TEXT_CONTRAST,
            )
        }
    }

    @Test
    fun updateErrorRetryButtonMeetsWcagAa45TextContrast() {
        val ratio = contrastRatio(PURE_WHITE_ARGB, UPDATE_RED_BTN.toArgb())
        assertTrue(
            "White text on UPDATE_RED_BTN contrast ratio ${"%.2f".format(ratio)}:1 is below WCAG 2.2 SC 1.4.3 (4.5:1)",
            ratio >= MIN_NORMAL_TEXT_CONTRAST,
        )
    }

    private fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
        return (max(l1, l2) + LUMINANCE_OFFSET) / (min(l1, l2) + LUMINANCE_OFFSET)
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = linearize((argb ushr RED_SHIFT) and CHANNEL_MASK)
        val g = linearize((argb ushr GREEN_SHIFT) and CHANNEL_MASK)
        val b = linearize(argb and CHANNEL_MASK)
        return RED_COEFF * r + GREEN_COEFF * g + BLUE_COEFF * b
    }

    private fun linearize(channel: Int): Double {
        val s = channel / MAX_CHANNEL
        return if (s <= SRGB_THRESHOLD) {
            s / SRGB_LOW_DIVISOR
        } else {
            ((s + SRGB_OFFSET) / SRGB_HIGH_DIVISOR).pow(SRGB_GAMMA)
        }
    }

    private companion object {
        const val PURE_BLACK_ARGB: Int = 0xFF000000.toInt()
        const val PURE_WHITE_ARGB: Int = 0xFFFFFFFF.toInt()
        const val MIN_NON_TEXT_CONTRAST = 3.0
        const val MIN_NORMAL_TEXT_CONTRAST = 4.5
        const val LUMINANCE_OFFSET = 0.05
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val CHANNEL_MASK = 0xFF
        const val MAX_CHANNEL = 255.0
        const val RED_COEFF = 0.2126
        const val GREEN_COEFF = 0.7152
        const val BLUE_COEFF = 0.0722
        const val SRGB_THRESHOLD = 0.04045
        const val SRGB_LOW_DIVISOR = 12.92
        const val SRGB_OFFSET = 0.055
        const val SRGB_HIGH_DIVISOR = 1.055
        const val SRGB_GAMMA = 2.4
    }
}
