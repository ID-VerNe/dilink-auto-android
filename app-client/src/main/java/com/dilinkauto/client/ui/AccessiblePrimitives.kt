package com.dilinkauto.client.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 手机端无障碍与自适应布局原语。
 *
 * 统一封装标题语义（WCAG 2.2 SC 1.3.1 / 2.4.6）、纵向滚动容器与最小高度按钮
 * （WCAG 2.2 SC 1.4.4 / 1.4.10），避免 200% 字体缩放或横屏下裁切文字与主按钮。
 */

/** 页面主标题：自动声明 TalkBack `heading()` 语义。 */
@Composable
fun ScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineMedium,
    color: Color = Color.White,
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
    style: TextStyle = MaterialTheme.typography.labelLarge,
    color: Color = Color.Gray,
    fontWeight: FontWeight? = FontWeight.Bold,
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
 * 自适应纵向滚动列：内容超过视口高度（横屏或 200% 字体缩放）时可平滑滚动。
 * [contentPadding] 挂在 `verticalScroll` 之后，避免内边距裁切滚动视口。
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

/** 将 6 位 SAS 验证码拆成逐位播报字符串（如 `"482910"` -> `"4 8 2 9 1 0"`），避免 TalkBack 念成百位数。 */
fun formatSasForSpeech(sasCode: String): String =
    sasCode.filterNot(Char::isWhitespace).toCharArray().joinToString(" ")

/** 挂载 `LiveRegionMode.Polite` 的状态文案（不抢占焦点，满足 WCAG 2.2 SC 4.1.3）。 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun LiveStatusText(
    text: String,
    modifier: Modifier = Modifier,
    mode: LiveRegionMode = LiveRegionMode.Polite,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    textAlign: TextAlign? = null,
    contentDescription: String? = null,
) {
    Text(
        text = text,
        style = style,
        color = color,
        textAlign = textAlign,
        modifier = modifier.semantics {
            liveRegion = mode
            if (contentDescription != null) {
                this.contentDescription = contentDescription
            }
        },
    )
}

/**
 * 可纵向滚动的弹窗正文容器：基于 [AdaptiveScrollColumn] 构建，确保在 200% 字体缩放
 * 或横屏矮视口下不裁切内容且底部按钮始终可达（WCAG 2.2 SC 1.4.4 / 1.4.10）。
 */
@Suppress("FunctionNaming")
@Composable
fun ScrollableDialogBody(
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    AdaptiveScrollColumn(
        modifier = modifier.fillMaxWidth(),
        scrollState = scrollState,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}
