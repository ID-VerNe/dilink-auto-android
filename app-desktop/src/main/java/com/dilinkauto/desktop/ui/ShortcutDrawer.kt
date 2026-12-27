@file:Suppress("FunctionNaming")

package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 停靠在右侧的快捷键参考抽屉宽度（与 `SwingPanel` 并列排布，不叠加浮层，audit WIN-01）。 */
internal val SHORTCUT_DRAWER_WIDTH = 280.dp

internal data class ShortcutItem(
    val action: String,
    val binding: String,
)

internal data class ShortcutSection(
    val title: String,
    val items: List<ShortcutItem>,
)

/** 桌面端全部键鼠与窗口快捷键清单（单一数据源，供抽屉展示与单测核对）。 */
internal val DESKTOP_SHORTCUT_SECTIONS: List<ShortcutSection> = listOf(
    ShortcutSection(
        title = "鼠标操控",
        items = listOf(
            ShortcutItem(action = "滚轮滑动", binding = "滚轮"),
            ShortcutItem(action = "返回上一级", binding = "右键"),
            ShortcutItem(action = "回到主页", binding = "中键"),
            ShortcutItem(action = "点击与拖拽", binding = "左键"),
        ),
    ),
    ShortcutSection(
        title = "键盘导航",
        items = listOf(
            ShortcutItem(action = "移动准星", binding = "方向键"),
            ShortcutItem(action = "精细微调", binding = "Shift+方向"),
            ShortcutItem(action = "确认点击", binding = "Enter / Space"),
            ShortcutItem(action = "上下翻页", binding = "PgUp / PgDn"),
            ShortcutItem(action = "返回", binding = "Esc"),
            ShortcutItem(action = "主页", binding = "Alt+Home"),
        ),
    ),
    ShortcutSection(
        title = "窗口",
        items = listOf(
            ShortcutItem(action = "切换全屏", binding = "F11"),
            ShortcutItem(action = "快捷键面板", binding = "F1"),
        ),
    ),
)

/**
 * 右侧停靠式快捷键参考抽屉（`280.dp` 宽）。
 *
 * 放在 [DesktopWindow] 主 `Row` 中与 `SwingPanel` 并列，遵循 audit WIN-01 约束
 * （绝不在已挂载的 AWT `SwingPanel` 之上绘制 Compose 浮层），保持零 Material 3 依赖。
 */
@Composable
internal fun ShortcutDrawer(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxHeight()
            .background(Palette.SurfaceLow),
    ) {
        // 左侧 1dp 分隔线，与深黑视频区清晰区隔
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(Palette.Divider),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            ShortcutDrawerHeader(onClose = onClose)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Palette.Divider),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                DESKTOP_SHORTCUT_SECTIONS.forEachIndexed { index, section ->
                    if (index > 0) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Palette.Divider),
                        )
                    }
                    ShortcutSectionBlock(section = section)
                }
            }
        }
    }
}

@Composable
private fun ShortcutDrawerHeader(onClose: () -> Unit) {
    val closeShape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = "操控与快捷键",
            style = TextStyle(
                color = Palette.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            modifier = Modifier.semantics { heading() },
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .accessibleFocusRing(closeShape)
                .clip(closeShape)
                .background(Palette.Button)
                .border(1.dp, Palette.Divider, closeShape)
                .semantics { contentDescription = "关闭快捷键面板" }
                .clickable(role = Role.Button, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "✕",
                style = TextStyle(
                    color = Palette.Text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}

@Composable
private fun ShortcutSectionBlock(section: ShortcutSection) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = section.title,
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            modifier = Modifier.semantics { heading() },
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            section.items.forEach { item ->
                ShortcutRow(item = item)
            }
        }
    }
}

@Composable
private fun ShortcutRow(item: ShortcutItem) {
    val badgeShape = RoundedCornerShape(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = item.action,
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 12.sp,
            ),
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        Box(
            modifier = Modifier
                .clip(badgeShape)
                .background(Palette.Button)
                .border(1.dp, Palette.Divider, badgeShape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = item.binding,
                style = TextStyle(
                    color = Palette.Text,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                ),
            )
        }
    }
}
