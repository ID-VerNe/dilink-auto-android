package com.dilinkauto.server.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 车机端无障碍与自适应布局原语：统一封装标题语义（WCAG 2.2 SC 1.3.1 / 2.4.6）、
 * 纵向滚动容器与最小尺寸修饰符（WCAG 2.2 SC 1.4.4 / 1.4.10），确保 200% 字体缩放
 * 和 333dp 车机屏下不裁切文字与操作。
 *
 * 页面或弹窗主标题：自动声明 TalkBack `heading()` 语义。
 */
@Composable
fun ScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
) {
    Text(
        text = text,
        style = style,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        modifier = modifier.semantics { heading() },
    )
}

/** 分组小节标题：自动声明 TalkBack `heading()` 语义。 */
@Composable
fun SectionHeading(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleSmall,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
) {
    Text(
        text = text,
        style = style,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * 带显式 `Role.Button` 语义的 Material3 `Surface` 按钮：
 * Material3 1.1.2 的 `Surface(onClick)` 未默认声明按钮角色，统一通过本原语补齐（WCAG 2.2 SC 4.1.2）。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun AccessibleSurfaceButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = MaterialTheme.colorScheme.surface,
    border: BorderStroke? = null,
    shadowElevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.semantics { role = Role.Button },
        shape = shape,
        color = color,
        border = border,
        shadowElevation = shadowElevation,
        content = content,
    )
}

/**
 * 自适应纵向滚动列：内容超过视口高度时可平滑滚动。
 * [contentPadding] 挂在 `verticalScroll` 之后，保证背景铺满整栏且滚动不被内边距裁切。
 */
@Composable
fun AdaptiveScrollColumn(
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .padding(contentPadding),
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

/** 最小尺寸修饰符集合：用下界替代固定宽高，允许控件在大字号下自然扩展。 */
object AdaptiveMinSize {
    fun Modifier.minHeight(minHeight: Dp): Modifier = this.heightIn(min = minHeight)
    fun Modifier.minWidth(minWidth: Dp, maxWidth: Dp = Dp.Unspecified): Modifier =
        this.widthIn(min = minWidth, max = maxWidth)
    fun Modifier.minSize(minWidth: Dp = Dp.Unspecified, minHeight: Dp = Dp.Unspecified): Modifier =
        this.sizeIn(minWidth = minWidth, minHeight = minHeight)
}

/** 仅约束最小高度，允许内容在 200% 缩放下向下扩展。 */
fun Modifier.adaptiveMinHeight(minHeight: Dp): Modifier = heightIn(min = minHeight)

/** 仅约束最小宽度（可选上限），允许输入框或按钮在大字号下水平扩展。 */
fun Modifier.adaptiveMinWidth(minWidth: Dp, maxWidth: Dp = Dp.Unspecified): Modifier =
    widthIn(min = minWidth, max = maxWidth)

/** 同时约束最小宽高，替代固定 `.size(...)` 以免大字号数字被裁切。 */
fun Modifier.adaptiveMinSize(minWidth: Dp = Dp.Unspecified, minHeight: Dp = Dp.Unspecified): Modifier =
    sizeIn(minWidth = minWidth, minHeight = minHeight)
