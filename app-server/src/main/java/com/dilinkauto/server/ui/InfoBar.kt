package com.dilinkauto.server.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.server.ui.theme.carColors

/**
 * 顶部信息条（issue #39 落地脚手架）。
 *
 * 一条右对齐的横向信息容器，接 `List<InfoChip>`：#39 只放系统时间 chip，
 * #40（海拔）、#41（天气）后续直接往同一个 [InfoBar] 加 chip，不在各自 issue 里再造容器，
 * 避免三份重复布局（DRY）。
 *
 * - `chips` 为空时不渲染（也不占位）。镜像页不再传空：横屏走 [InfoChipColumn] 常驻左栏（issue #54）。
 * - 非交互：不抢焦点、不响应点击（issue #39 验收标准「非交互」）。
 * - 背景与导航条同色（`MaterialTheme.carColors.navBarBackground`），视觉上是顶部 chrome 的一部分。
 *
 * 落位见 `CarShell` / `CarLaunchScreen`：竖屏顶部；横屏自 issue #54 起移入左侧常驻栏
 *（[InfoChipColumn]），不再占内容区高度，镜像页也常驻。
 */
/**
 * 信息条的单个 chip。
 *
 * - [text]：纯文本（`86%` / `多云 22°`），长度受左栏 76dp 定宽约束保持 ≤4 字符（issue #189）。
 * - [onClick]：**issue #278-PA 首次引入可点 chip**（此前 #39 验收标准「非交互」对所有 chip 成立）。
 *   传 `null`（含默认值）时渲染与扩展前**逐字节一致**——老 chip（时间/天气/电量）的非交互
 *   契约继续成立；非 null 时加胶囊描边 + `clickable`（可点语义与展示 chip 视觉区分），
 *   点击由 CarShell 接弹出设置块（`AcControlSheet`）。
 * - [contentDescription]：可选无障碍播报名称（如空调 chip 补充「空调控制」上下文）；
 *   为 `null` 时回退使用 [text]，不改变左栏 76dp 视觉文本长度。
 */
/** 信息 chip 的语义色调：用于区分常规状态与温控告警（琥珀/红）。 */
enum class InfoChipTone {
    NORMAL,
    WARNING,
    CRITICAL,
}

private const val TONE_CHIP_BG_ALPHA = 0.16f
private const val TONE_CHIP_BORDER_ALPHA = 0.70f
private const val TONE_CHIP_CORNER_DP = 8

@Immutable
data class InfoChip(
    val text: String,
    val onClick: (() -> Unit)? = null,
    val contentDescription: String? = null,
    val icon: ImageVector? = null,
    val tone: InfoChipTone = InfoChipTone.NORMAL,
)

/**
 * 信息 chip 布局统计元数据：区分纯文本展示 chip 与可点 chip（44/48dp）数量，
 * 供左栏导航容器在无需订阅底层遥测流的前提下准确计算紧凑态与快捷入口槽位。
 */
@Immutable
data class InfoChipMetrics(
    val plainChipCount: Int = 0,
    val clickableChipCount: Int = 0,
) {
    val totalChipCount: Int get() = plainChipCount + clickableChipCount
    val hasClickableChip: Boolean get() = clickableChipCount > 0

    companion object {
        val Empty = InfoChipMetrics()

        fun from(chips: InfoChipList): InfoChipMetrics {
            val clickable = chips.items.count { it.onClick != null }
            return InfoChipMetrics(
                plainChipCount = chips.items.size - clickable,
                clickableChipCount = clickable,
            )
        }
    }
}

/**
 * [InfoChip] 列表的不可变包装容器，用于在 Compose Compiler 1.5.8（未开启 Strong Skipping）
 * 下为 [InfoChipColumn]、[InfoBar]、[com.dilinkauto.server.ui.nav.PersistentNavBar] 提供稳定参数。
 */
@Immutable
data class InfoChipList(val items: List<InfoChip> = emptyList()) {
    val isEmpty: Boolean get() = items.isEmpty()

    companion object {
        val Empty = InfoChipList()
    }
}

/**
 * 左栏竖排信息 chip（issue #54）。
 *
 * 用户要求时间 / 海拔 / 天气固定在左侧那一栏、与三个导航键同栏，进入镜像页也不能消失。
 * 栏宽只有 76dp（`CarViewport.navBarWidthPx` 与编码视口偶数对齐强相关，不能改宽），
 * 因此这里用 12sp 等宽数字、单行省略，避免文本撑破栏宽反过来触发视口重握手。
 *
 * issue #278-PA：`onClick != null` 的 chip（空调）加胶囊描边 + 可点；
 * `onClick == null` 的 chip 走原有纯 `Text` 渲染分支，形态不变。
 */
@Suppress("FunctionNaming")
@Composable
fun InfoChipColumn(chips: InfoChipList, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (chips.isEmpty) return
    val railTextStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 12.sp,
        lineHeight = if (compact) 14.sp else 16.sp,
        fontFeatureSettings = "tnum",
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp),
    ) {
        chips.items.forEach { chip ->
            if (chip.onClick == null) {
                PlainInfoChip(
                    chip = chip,
                    textStyle = railTextStyle,
                    textAlign = TextAlign.Center,
                    iconSize = 14.dp,
                    iconSpacing = 2.dp,
                )
            } else if (compact) {
                ClickableInfoChip(
                    chip = chip,
                    textStyle = railTextStyle,
                    minHeight = 44.dp,
                )
            } else {
                ClickableInfoChip(
                    chip = chip,
                    textStyle = railTextStyle,
                    minHeight = 48.dp,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PlainInfoChip(
    chip: InfoChip,
    textStyle: TextStyle,
    textAlign: TextAlign,
    iconSize: Dp,
    iconSpacing: Dp,
) {
    val contentColor = when (chip.tone) {
        InfoChipTone.NORMAL -> MaterialTheme.colorScheme.onSurface
        InfoChipTone.WARNING -> MaterialTheme.carColors.warning
        InfoChipTone.CRITICAL -> MaterialTheme.colorScheme.error
    }
    val toneModifier = if (chip.tone != InfoChipTone.NORMAL) {
        val shape = RoundedCornerShape(TONE_CHIP_CORNER_DP.dp)
        Modifier
            .clip(shape)
            .background(contentColor.copy(alpha = TONE_CHIP_BG_ALPHA))
            .border(1.dp, contentColor.copy(alpha = TONE_CHIP_BORDER_ALPHA), shape)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    } else {
        Modifier
    }
    val semanticModifier = if (chip.contentDescription != null) {
        toneModifier.semantics(mergeDescendants = true) {
            contentDescription = chip.contentDescription
        }
    } else {
        toneModifier
    }
    if (chip.icon != null) {
        Row(
            modifier = semanticModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(iconSpacing),
        ) {
            Icon(
                imageVector = chip.icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
            Text(
                text = chip.text,
                color = contentColor,
                style = textStyle,
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Text(
            text = chip.text,
            color = contentColor,
            style = textStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = semanticModifier,
        )
    }
}

/**
 * 可点 chip 的统一形态（issue #278-PA + #447）：默认 48dp 触控容器（Role.Button），
 * 333dp 五键紧凑左栏下允许收缩至 44dp；内层胶囊描边保留紧凑视觉以适配左栏宽度。
 */
@Suppress("FunctionNaming")
@Composable
private fun ClickableInfoChip(
    chip: InfoChip,
    textStyle: TextStyle,
    minHeight: Dp = 48.dp,
) {
    val shape = RoundedCornerShape(50)
    val a11yDescription = chip.contentDescription ?: chip.text
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .semantics(mergeDescendants = true) {
                contentDescription = a11yDescription
            }
            .widthIn(min = 48.dp)
            .heightIn(min = minHeight)
            .clickable(role = Role.Button, onClickLabel = chip.text) { chip.onClick?.invoke() },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.primary, shape)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Text(
                text = chip.text,
                color = MaterialTheme.colorScheme.onSurface,
                style = textStyle,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun InfoBar(chips: InfoChipList, modifier: Modifier = Modifier) {
    if (chips.isEmpty) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.carColors.navBarBackground)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.items.forEachIndexed { index, chip ->
            if (index > 0) Spacer(Modifier.width(16.dp))
            if (chip.onClick == null) {
                PlainInfoChip(
                    chip = chip,
                    textStyle = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.End,
                    iconSize = 18.dp,
                    iconSpacing = 4.dp,
                )
            } else {
                ClickableInfoChip(
                    chip = chip,
                    textStyle = MaterialTheme.typography.titleMedium,
                    minHeight = 48.dp,
                )
            }
        }
    }
}
