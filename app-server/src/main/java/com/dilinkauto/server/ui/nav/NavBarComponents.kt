package com.dilinkauto.server.ui.nav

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
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R

@Composable
fun NavActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            // The icon is 40dp, so without a floor the touch target in the rail
            // was only 40dp wide — under the 44–48dp guidance, on a control that
            // is tapped blind while driving (audit UX-11). The rail has 68dp of
            // usable width, so a 48dp floor fits without clipping.
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            // 禁用态（issue #152-PA 的「最近」键在重握手窗口内）不响应点击，
            // 避免把 GO_RECENT 发进正在拆除的连接、刷 `dropped` 日志。
            .clickable(enabled = enabled, onClick = onClick)
            // issue #341：输入键加入左栏后 1280x800@2.4（约 333dp 高）需要 5 键 + 信息 chip
            // 同栏不越界；默认 40 + 4*2 = 48dp，紧凑态（5 键 + 44dp 空调 chip）36 + 4*2 = 44dp。
            .padding(vertical = 4.dp)
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
            modifier = Modifier.size(if (compact) 36.dp else 40.dp)
        )
    }
}
