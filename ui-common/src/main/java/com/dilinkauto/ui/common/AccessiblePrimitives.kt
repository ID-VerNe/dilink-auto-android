package com.dilinkauto.ui.common

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 手机端与车机端共享的无障碍与自适应布局原语。
 *
 * 统一封装标题语义（WCAG 2.2 SC 1.3.1 / 2.4.6）与纵向滚动容器
 * （WCAG 2.2 SC 1.4.4 / 1.4.10），确保 200% 字体缩放和横屏/矮屏下不裁切文字与操作。
 */

/** 页面或弹窗主标题：自动声明 TalkBack `heading()` 语义。 */
@Suppress("FunctionNaming", "LongParameterList")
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
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun SectionHeading(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleSmall,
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

/**
 * 自适应纵向滚动列：内容超过视口高度（横屏、矮屏或 200% 字体缩放）时可平滑滚动。
 * [contentPadding] 挂在 `verticalScroll` 之后，避免内边距裁切滚动视口。
 */
@Suppress("FunctionNaming", "LongParameterList")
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
