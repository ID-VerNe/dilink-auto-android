package com.dilinkauto.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 手机端专用自适应布局原语。
 *
 * 共享标题语义与纵向滚动容器已收拢至 `:ui-common`（`com.dilinkauto.ui.common`）；
 * 本文件仅保留手机端专用的最小高度按钮（WCAG 2.2 SC 1.4.4 / 1.4.10）。
 */

/**
 * 最小高度自适应按钮：使用 `heightIn(min = minHeight)` 替代固定 `.height(...)`，
 * 100% 缩放下维持原视觉高度，200% 字体换行时自动增高不裁切文案。
 */
@Composable
fun AdaptiveActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 56.dp,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(16.dp),
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = minHeight),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        content = content,
    )
}
