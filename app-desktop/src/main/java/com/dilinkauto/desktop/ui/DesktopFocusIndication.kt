package com.dilinkauto.desktop.ui

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationInstance
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * 桌面端全局键盘焦点指示器（WCAG 2.2 SC 1.4.11 / Technique G195）。
 *
 * 桌面端未引入 material3，默认的 `DefaultDebugIndication` 仅绘制 10% 黑色蒙层
 * （在深色底上对比度仅 1.01:1–1.21:1）。此处通过 `LocalIndication` 注入纯
 * Compose Foundation 实现的 [Indication]：控件获得键盘焦点时绘制 2dp 白色
 * （[Palette.FocusRing]）高对比度外框（在所有控件底色上 >= 3.20:1）。
 */
internal object DesktopFocusIndication : Indication {
    @Composable
    override fun rememberUpdatedInstance(interactionSource: InteractionSource): IndicationInstance {
        val isFocused = interactionSource.collectIsFocusedAsState()
        return remember(interactionSource) {
            DesktopFocusIndicationInstance(isFocused)
        }
    }
}

private class DesktopFocusIndicationInstance(
    private val isFocused: State<Boolean>,
) : IndicationInstance {
    override fun ContentDrawScope.drawIndication() {
        drawContent()
        if (isFocused.value) {
            val strokePx = FOCUS_RING_WIDTH.toPx()
            val halfStroke = strokePx / 2f
            val cornerPx = FOCUS_RING_CORNER.toPx()
            drawRoundRect(
                color = Palette.FocusRing,
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(
                    width = (size.width - strokePx).coerceAtLeast(0f),
                    height = (size.height - strokePx).coerceAtLeast(0f),
                ),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
                style = Stroke(width = strokePx),
            )
        }
    }
}

private val FOCUS_RING_WIDTH = 2.dp
private val FOCUS_RING_CORNER = 6.dp
