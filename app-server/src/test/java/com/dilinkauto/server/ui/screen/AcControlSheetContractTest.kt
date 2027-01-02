package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 紧凑横屏空调弹窗（AcControlSheet）与信息条可点 chip（InfoBar）的布局和契约单测。
 *
 * app-server 无 Compose UI 测试依赖，结合纯函数布局计算（[AcControlLayout]）与
 * 源码契约断言（沿用 [AcChipSourceContractTest] / [CarLaunchScreenScrollTest] 范式）
 * 钉住以下关键不变量：
 * 1. 横屏双列弹窗高度完整落在 333dp 车机视口内，且外层带 verticalScroll 防竖屏/大字号裁切；
 * 2. AcActionButton 区分激活/未激活/禁用态，内置 12dp 水平内边距，电源/循环/通风/A-C 正确传 active；
 * 3. ClickableInfoChip 守住 48dp 最小宽与 minHeight（左栏 44dp、竖屏 48dp），竖屏字号对齐 titleMedium。
 */
class AcControlSheetContractTest {

    private val acSheetSrc = RepoSourceLoader.readText(
        "app-server/src/main/java/com/dilinkauto/server/ui/screen/AcControlSheet.kt",
    )
    private val infoBarSrc = RepoSourceLoader.readText("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")

    @Test
    fun `landscape AC dialog fits within 333dp head unit viewport`() {
        val estimatedHeight = AcControlLayout.estimatedLandscapeHeightDp()
        assertTrue(
            "横屏双列弹窗估算高度（${estimatedHeight}dp）必须严格小于 333dp 车机视口高度，留足上下安全边距",
            estimatedHeight < AcControlLayout.TARGET_LANDSCAPE_VIEWPORT_HEIGHT_DP,
        )
        assertTrue(
            "1280x800@2.4（533dp 宽）必须命中双列布局阈值（>=480dp）",
            AcControlLayout.isTwoColumn(533),
        )
        assertTrue(
            "480dp 边界应命中双列布局",
            AcControlLayout.isTwoColumn(480),
        )
        assertFalse(
            "窄屏（<480dp）必须走单列布局",
            AcControlLayout.isTwoColumn(479),
        )
        assertTrue(
            "533dp 横屏双列下左列内部宽度必须容纳 140dp 风量步进控件",
            AcControlLayout.windStepperFitsInTwoColumn(AcControlLayout.TARGET_LANDSCAPE_VIEWPORT_WIDTH_DP),
        )
        val innerWidth = AcControlLayout.leftColumnInnerWidthDp(533)
        val minStepperWidth = AcControlLayout.minWindStepperWidthDp()
        assertTrue(
            "左列内部宽度（${innerWidth}dp）必须 >= 最小步进宽度（${minStepperWidth}dp）",
            innerWidth >= minStepperWidth,
        )
        assertEquals(48, AcControlLayout.CLOSE_BUTTON_SIZE_DP)
    }

    @Test
    fun `AcControlSheet stacks fan label, adds close button, wraps 2 lines, and uses adaptive steppers`() {
        assertTrue(
            "顶栏必须包含绑定 ac_action_close 的关闭按钮",
            acSheetSrc.contains("R.string.ac_action_close") && acSheetSrc.contains("AcCloseButton("),
        )
        val steppersSrc = acSheetSrc.substringAfter("private fun AcSteppersColumn(")
            .substringBefore("private fun AcModesColumn(")
        assertTrue(
            "风量标签必须使用 titleSmall 叠放于步进条上方",
            steppersSrc.contains("R.string.ac_wind_level") &&
                steppersSrc.contains("MaterialTheme.typography.titleSmall"),
        )
        val stepBtnSrc = acSheetSrc.substringAfter("private fun AcStepButton(")
            .substringBefore("private fun AcActionButton(")
        assertTrue(
            "AcStepButton 必须使用 adaptiveMinSize 替代固定 size，避免 200% 字号下符号裁切",
            stepBtnSrc.contains(".adaptiveMinSize(") &&
                !stepBtnSrc.contains(".size(AcControlLayout.STEP_BUTTON_SIZE_DP.dp)"),
        )
        val actionBtnSrc = acSheetSrc.substringAfter("private fun AcActionButton(")
        assertTrue(
            "AcActionButton 文本必须允许最多 2 行折行并带省略号（WCAG 2.2 SC 1.4.4）",
            actionBtnSrc.contains("maxLines = 2") &&
                actionBtnSrc.contains("overflow = TextOverflow.Ellipsis"),
        )
    }

    @Test
    fun `AcActionButton visual state distinguishes active, inactive, and disabled`() {
        assertEquals(
            AcActionVisualState.ACTIVE,
            AcControlLayout.actionVisualState(enabled = true, active = true),
        )
        assertEquals(
            AcActionVisualState.INACTIVE,
            AcControlLayout.actionVisualState(enabled = true, active = false),
        )
        assertEquals(
            "禁用态（如子项为 null）必须始终走 DISABLED，即使 active 为 true",
            AcActionVisualState.DISABLED,
            AcControlLayout.actionVisualState(enabled = false, active = true),
        )
        assertEquals(
            AcActionVisualState.DISABLED,
            AcControlLayout.actionVisualState(enabled = false, active = false),
        )
    }

    @Test
    fun `AcControlSheet replaces AlertDialog with compact scrollable Dialog`() {
        assertFalse(
            "AcControlSheet 不得继续使用不可滚动的 AlertDialog",
            acSheetSrc.contains("AlertDialog("),
        )
        assertTrue(
            "AcControlSheet 必须使用 Dialog 并关闭平台默认宽度限制",
            acSheetSrc.contains("Dialog(") && acSheetSrc.contains("usePlatformDefaultWidth = false"),
        )
        assertTrue(
            "AcControlSheet 内容必须包裹 verticalScroll(rememberScrollState()) 防止竖屏或大字号裁切",
            acSheetSrc.contains(".verticalScroll(rememberScrollState())"),
        )
    }

    @Test
    fun `AcActionButton defines active styling, horizontal padding, and wires all toggle call sites`() {
        assertTrue(
            "AcActionButton 必须提供 active: Boolean = false 参数",
            acSheetSrc.contains("active: Boolean = false"),
        )
        assertTrue(
            "AcActionButton 必须设置 padding(horizontal = 12.dp) 防止文本贴边",
            acSheetSrc.contains(".padding(horizontal = 12.dp)"),
        )
        assertTrue(
            "激活态必须使用 MaterialTheme.colorScheme.primary 背景与 onPrimary 文本",
            acSheetSrc.contains("MaterialTheme.colorScheme.primary") &&
                acSheetSrc.contains("MaterialTheme.colorScheme.onPrimary"),
        )
        assertTrue(
            "未激活可用态必须使用 MaterialTheme.carColors 的 chipUnselected 与 outlineBorder",
            acSheetSrc.contains("MaterialTheme.carColors.chipUnselected") &&
                acSheetSrc.contains("MaterialTheme.carColors.outlineBorder"),
        )
        assertTrue(
            "电源按钮必须传入 active = started == true",
            acSheetSrc.contains("active = started == true"),
        )
        assertTrue(
            "内外循环按钮必须传入 active = cycleMode == AcControlState.CYCLE_IN",
            acSheetSrc.contains("active = cycleMode == AcControlState.CYCLE_IN"),
        )
        assertTrue(
            "通风按钮必须传入 active = ventilation == true",
            acSheetSrc.contains("active = ventilation == true"),
        )
        assertTrue(
            "A/C 压缩机按钮必须传入 active = compressor == true",
            acSheetSrc.contains("active = compressor == true"),
        )
    }

    @Test
    fun `ClickableInfoChip enforces 44dp rail floor, 48dp portrait floor, and titleMedium typography`() {
        assertTrue(
            "ClickableInfoChip 必须接受 textStyle 与 minHeight 参数",
            infoBarSrc.contains("textStyle: TextStyle") && infoBarSrc.contains("minHeight: Dp"),
        )
        assertTrue(
            "ClickableInfoChip 必须施加 widthIn(min = 48.dp) 与 heightIn(min = minHeight)",
            infoBarSrc.contains(".widthIn(min = 48.dp)") && infoBarSrc.contains(".heightIn(min = minHeight)"),
        )
        val infoChipColumnSrc = infoBarSrc.substringAfter("fun InfoChipColumn(")
            .substringBefore("private fun ClickableInfoChip(")
        assertTrue(
            "左栏 InfoChipColumn 必须给 ClickableInfoChip 传入 minHeight = 44.dp",
            infoChipColumnSrc.contains("minHeight = 44.dp"),
        )
        val portraitInfoBarSrc = infoBarSrc.substringAfter("fun InfoBar(")
        assertTrue(
            "竖屏 InfoBar 必须给 ClickableInfoChip 传入 MaterialTheme.typography.titleMedium 与 minHeight = 48.dp",
            portraitInfoBarSrc.contains("textStyle = MaterialTheme.typography.titleMedium") &&
                portraitInfoBarSrc.contains("minHeight = 48.dp"),
        )
    }
}
