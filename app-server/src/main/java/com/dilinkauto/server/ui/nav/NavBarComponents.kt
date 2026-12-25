package com.dilinkauto.server.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R

@Composable
fun NavActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier
) {
    val containerColor = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
    val resolvedTint = if (active) {
        if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.38f)
    } else {
        if (enabled) tint else tint.copy(alpha = 0.38f)
    }
    val shape = if (active) RoundedCornerShape(50) else RoundedCornerShape(8.dp)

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
            // 禁用态（issue #152-PA 的「最近」键在重握手窗口内）不响应点击，
            // 避免把 GO_RECENT 发进正在拆除的连接、刷 `dropped` 日志。
            .clickable(enabled = enabled, onClick = onClick)
            // issue #341：输入键加入左栏后 1280x800@2.4（约 333dp 高）需要 5 键 + 3 chip
            // 同栏不越界；触控高度保持 48dp 无障碍下限。
            .padding(vertical = 4.dp)
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = resolvedTint,
            modifier = Modifier.size(if (active) 34.dp else 40.dp)
        )
        if (active) {
            // WCAG 2.2 SC 1.4.1：激活态除实心胶囊外增加 3dp 指示条，灰度下仍可分辨
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(20.dp)
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(1.5.dp))
            )
        }
    }
}
