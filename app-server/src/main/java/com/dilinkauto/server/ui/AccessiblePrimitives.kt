@file:Suppress("MatchingDeclarationName")

package com.dilinkauto.server.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * 车机端专用自适应尺寸修饰符（WCAG 2.2 SC 1.4.4 / 1.4.10）。
 *
 * 共享标题语义与纵向滚动容器已收拢至 `:ui-common`（`com.dilinkauto.ui.common`）；
 * 本文件仅保留车机端专用的最小尺寸修饰符集合，确保 200% 字体缩放和 333dp 车机屏下不裁切文字与操作。
 */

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
