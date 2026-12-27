package com.dilinkauto.protocol

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 校验 [UiPalette] 共享配色令牌满足 WCAG 2.2 AA 对比度要求：
 * - SC 1.4.3 常规文本对比度 >= 4.5:1
 * - SC 1.4.11 非文本 UI 边界 / 状态指示对比度 >= 3.0:1
 */
class UiPaletteContrastTest {

    @Test
    fun textPairsMeetWcagAa45() {
        val pureBlack = 0xFF000000.toInt()
        val samsungWarningBg = 0xFF332211.toInt()
        val updateBannerBg = 0xFF1B3A2A.toInt()
        val stageCardBg = 0xFF1A2332.toInt()

        val textPairs = listOf(
            "ON_BACKGROUND on BACKGROUND" to (UiPalette.ON_BACKGROUND to UiPalette.BACKGROUND),
            "ON_SURFACE on SURFACE" to (UiPalette.ON_SURFACE to UiPalette.SURFACE),
            "ON_PRIMARY on PRIMARY" to (UiPalette.ON_PRIMARY to UiPalette.PRIMARY),
            "PRIMARY on BACKGROUND" to (UiPalette.PRIMARY to UiPalette.BACKGROUND),
            "PRIMARY on SURFACE" to (UiPalette.PRIMARY to UiPalette.SURFACE),
            "SECONDARY on BACKGROUND" to (UiPalette.SECONDARY to UiPalette.BACKGROUND),
            "SECONDARY on SURFACE" to (UiPalette.SECONDARY to UiPalette.SURFACE),
            "ON_SECONDARY on SECONDARY" to (UiPalette.ON_SECONDARY to UiPalette.SECONDARY),
            "ON_SURFACE_VARIANT on BACKGROUND" to (UiPalette.ON_SURFACE_VARIANT to UiPalette.BACKGROUND),
            "ON_SURFACE_VARIANT on SURFACE" to (UiPalette.ON_SURFACE_VARIANT to UiPalette.SURFACE),
            "ON_SURFACE_VARIANT on stage card (#1A2332)" to (UiPalette.ON_SURFACE_VARIANT to stageCardBg),
            "ON_SURFACE_VARIANT on Samsung warning (#332211)" to (UiPalette.ON_SURFACE_VARIANT to samsungWarningBg),
            "ON_SURFACE_VARIANT on update banner (#1B3A2A)" to (UiPalette.ON_SURFACE_VARIANT to updateBannerBg),
            "MASK_HINT on pure black (#000000)" to (UiPalette.MASK_HINT to pureBlack),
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
    fun nonTextPairsMeetWcagAa30() {
        val pureBlack = 0xFF000000.toInt()
        val surfaceVariant = 0xFF21262D.toInt()
        val updateBannerBg = 0xFF1B3A2A.toInt()
        val stageCardBg = 0xFF1A2332.toInt()
        val navBarBg = 0xFF0A0E14.toInt()

        val nonTextPairs = listOf(
            "OUTLINE on BACKGROUND" to (UiPalette.OUTLINE to UiPalette.BACKGROUND),
            "OUTLINE on SURFACE" to (UiPalette.OUTLINE to UiPalette.SURFACE),
            "OUTLINE on surfaceVariant (#21262D)" to (UiPalette.OUTLINE to surfaceVariant),
            "PRIMARY on surfaceVariant (#21262D)" to (UiPalette.PRIMARY to surfaceVariant),
            "ON_SURFACE_VARIANT on UPDATE_GREEN_BG (#1B3A2A)" to (UiPalette.ON_SURFACE_VARIANT to updateBannerBg),
            "MASK_HINT on pure black (#000000)" to (UiPalette.MASK_HINT to pureBlack),
            "OUTLINE on stage card (#1A2332)" to (UiPalette.OUTLINE to stageCardBg),
            "PRIMARY pill on NavBar (#0A0E14)" to (UiPalette.PRIMARY to navBarBg),
            "ON_PRIMARY icon/bar on PRIMARY pill" to (UiPalette.ON_PRIMARY to UiPalette.PRIMARY),
        )

        for ((name, pair) in nonTextPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name contrast ratio ${"%.2f".format(ratio)}:1 is below WCAG 2.2 SC 1.4.11 (3.0:1)",
                ratio >= 3.0,
            )
        }
    }

    private fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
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
