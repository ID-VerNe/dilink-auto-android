package com.dilinkauto.server.ui.nav

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.ui.theme.CommunicationColor
import com.dilinkauto.server.ui.theme.MusicColor
import com.dilinkauto.server.ui.theme.NavigationColor
import com.dilinkauto.server.ui.theme.OtherColor

@Composable
fun NavActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    checked: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
    val resolvedTint = if (active) {
        if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.38f)
    } else {
        if (enabled) tint else tint.copy(alpha = 0.38f)
    }
    val shape = if (active) RoundedCornerShape(50) else RoundedCornerShape(8.dp)
    // 禁用态（issue #152-PA 的「最近」键在重握手窗口内）不响应点击，
    // 避免把 GO_RECENT 发进正在拆除的连接、刷 `dropped` 日志。
    // 带开关态的动作（如输入键）走 toggleable + Role.Switch，无状态动作走 Role.Button。
    val interactionModifier = if (checked != null) {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { onClick() },
        )
    } else {
        Modifier.clickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            // The icon is 40dp, so without a floor the touch target in the rail
            // was only 40dp wide — under the 44–48dp guidance, on a control that
            // is tapped blind while driving (audit UX-11). The rail has 68dp of
            // usable width, so a 48dp floor fits without clipping.
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(containerColor)
            .semantics { selected = active }
            .then(interactionModifier)
            // issue #341：输入键加入左栏后 1280x800@2.4（约 333dp 高）需要 5 键 + 信息 chip
            // 同栏不越界；默认 40 + 4*2 = 48dp，紧凑态（5 键 + 44dp 空调 chip）36 + 4*2 = 44dp。
            .padding(vertical = 4.dp),
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = resolvedTint,
            modifier = Modifier.size(
                if (compact) {
                    36.dp
                } else if (active) {
                    34.dp
                } else {
                    40.dp
                },
            ),
        )
        if (active) {
            // WCAG 2.2 SC 1.4.1：激活态除实心胶囊外增加 3dp 指示条，灰度下仍可分辨
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(20.dp)
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(1.5.dp)),
            )
        }
    }
}

/**
 * 导航栏应用快捷入口按钮。
 *
 * 复用 `ServerApp.iconCache` 的同步已解码位图，未解码完成时展示带分类色调的圆角徽章；
 * 触控区域与 [NavActionButton] 一致，严格守住 `48dp` 最小宽高下限。
 */
@Composable
fun DockShortcutButton(
    shortcut: DockAppShortcut,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val preparedVersion = ServerApp.iconCache.preparedVersion
    val iconBitmap = remember(preparedVersion, shortcut.packageName) {
        ServerApp.iconCache.getPrepared(shortcut.packageName)
    }

    val categoryIcon = when (shortcut.category) {
        AppCategory.NAVIGATION -> Icons.Default.Navigation
        AppCategory.MUSIC -> Icons.Default.MusicNote
        AppCategory.COMMUNICATION -> Icons.Default.Chat
        AppCategory.OTHER -> Icons.Default.Apps
    }
    val categoryColor = when (shortcut.category) {
        AppCategory.NAVIGATION -> NavigationColor
        AppCategory.MUSIC -> MusicColor
        AppCategory.COMMUNICATION -> CommunicationColor
        AppCategory.OTHER -> OtherColor
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap,
                contentDescription = shortcut.appName,
                alpha = if (enabled) 1f else 0.38f,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
        } else {
            val badgeShape = RoundedCornerShape(10.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(badgeShape)
                    .background(categoryColor.copy(alpha = if (enabled) 0.22f else 0.10f))
                    .border(
                        width = 1.dp,
                        color = categoryColor.copy(alpha = if (enabled) 0.55f else 0.22f),
                        shape = badgeShape,
                    ),
            ) {
                Icon(
                    imageVector = categoryIcon,
                    contentDescription = shortcut.appName,
                    tint = if (enabled) categoryColor else categoryColor.copy(alpha = 0.38f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}
