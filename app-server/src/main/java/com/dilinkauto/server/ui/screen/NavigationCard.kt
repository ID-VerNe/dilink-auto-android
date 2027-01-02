package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.ForkLeft
import androidx.compose.material.icons.filled.ForkRight
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.AccessibleSurfaceButton
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.theme.carColors

/**
 * 导航卡片叶子宿主：独立收集 `service.navigationState`，避免主页网格或壳层根部随导航刷新重组。
 */
@Suppress("FunctionNaming")
@Composable
internal fun HomeNavigationCardHost(
    service: CarConnectionService,
    onOpenNavigationApp: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val navState by service.navigationState.collectAsState()
    val active = navState?.takeIf { it.isActive } ?: return
    val onOpenApp = if (active.sourcePackage.isNotBlank()) {
        { onOpenNavigationApp(active.sourcePackage) }
    } else {
        null
    }
    NavigationGuidanceCard(
        state = active,
        compact = compact,
        onClick = onOpenApp,
        modifier = modifier,
    )
}

/**
 * 实时导航摘要卡片（用于主页顶部与仪表盘伴随栏）：
 * 展示转向图标、距离、道路名与预计到达时间，最小触控高度 ≥ 48dp。
 * 仅在存在来源包名（[onClick] 非空）时声明 `Role.Button`，否则渲染静态展示卡片（WCAG 2.2 SC 4.1.2）。
 */
@Suppress("FunctionNaming")
@Composable
internal fun NavigationGuidanceCard(
    state: NavigationState,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val accent = MaterialTheme.carColors.categoryNavigation
    val primaryLine = buildNavigationPrimaryLine(state)
    val secondaryLine = state.etaText.ifBlank { stringResource(R.string.nav_card_active_fallback) }
    val cardShape = RoundedCornerShape(14.dp)
    val cardModifier = modifier
        .fillMaxWidth()
        .adaptiveMinHeight(56.dp)

    val cardContent: @Composable () -> Unit = {
        NavigationGuidanceCardContent(
            maneuver = state.maneuver,
            primaryLine = primaryLine,
            secondaryLine = secondaryLine,
            accent = accent,
            compact = compact,
        )
    }

    if (onClick != null) {
        AccessibleSurfaceButton(
            onClick = onClick,
            modifier = cardModifier,
            shape = cardShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, accent),
            content = cardContent,
        )
    } else {
        Surface(
            modifier = cardModifier,
            shape = cardShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
            content = cardContent,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun NavigationGuidanceCardContent(
    maneuver: NavigationManeuver,
    primaryLine: String,
    secondaryLine: String,
    accent: androidx.compose.ui.graphics.Color,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 40.dp else 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = maneuverIcon(maneuver),
                contentDescription = stringResource(maneuverContentDescription(maneuver)),
                tint = accent,
                modifier = Modifier.size(if (compact) 24.dp else 26.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = primaryLine,
                style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = secondaryLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun buildNavigationPrimaryLine(state: NavigationState): String {
    val distance = state.distanceText.trim()
    val road = state.roadName.trim()
    return when {
        distance.isNotEmpty() && road.isNotEmpty() -> "$distance · $road"
        road.isNotEmpty() -> road
        distance.isNotEmpty() -> distance
        else -> ""
    }
}

/** 将 [NavigationManeuver] 映射为对应的本地化转向无障碍播报资源 ID（WCAG 2.2 SC 1.1.1）。 */
@Suppress("CyclomaticComplexMethod")
internal fun maneuverContentDescription(maneuver: NavigationManeuver): Int = when (maneuver) {
    NavigationManeuver.STRAIGHT -> R.string.nav_maneuver_straight
    NavigationManeuver.TURN_LEFT -> R.string.nav_maneuver_turn_left
    NavigationManeuver.TURN_RIGHT -> R.string.nav_maneuver_turn_right
    NavigationManeuver.SLIGHT_LEFT -> R.string.nav_maneuver_slight_left
    NavigationManeuver.SLIGHT_RIGHT -> R.string.nav_maneuver_slight_right
    NavigationManeuver.SHARP_LEFT -> R.string.nav_maneuver_sharp_left
    NavigationManeuver.SHARP_RIGHT -> R.string.nav_maneuver_sharp_right
    NavigationManeuver.UTURN -> R.string.nav_maneuver_uturn
    NavigationManeuver.ROUNDABOUT -> R.string.nav_maneuver_roundabout
    NavigationManeuver.ARRIVE -> R.string.nav_maneuver_arrive
    NavigationManeuver.MERGE -> R.string.nav_maneuver_merge
    NavigationManeuver.EXIT -> R.string.nav_maneuver_exit
    NavigationManeuver.KEEP_LEFT -> R.string.nav_maneuver_keep_left
    NavigationManeuver.KEEP_RIGHT -> R.string.nav_maneuver_keep_right
    NavigationManeuver.UNKNOWN -> R.string.nav_maneuver_unknown
}

@Suppress("CyclomaticComplexMethod")
internal fun maneuverIcon(maneuver: NavigationManeuver): ImageVector = when (maneuver) {
    NavigationManeuver.STRAIGHT -> Icons.Default.Straight
    NavigationManeuver.TURN_LEFT -> Icons.Default.TurnLeft
    NavigationManeuver.TURN_RIGHT -> Icons.Default.TurnRight
    NavigationManeuver.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
    NavigationManeuver.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
    NavigationManeuver.SHARP_LEFT -> Icons.Default.TurnSharpLeft
    NavigationManeuver.SHARP_RIGHT -> Icons.Default.TurnSharpRight
    NavigationManeuver.UTURN -> Icons.Default.UTurnLeft
    NavigationManeuver.ROUNDABOUT -> Icons.Default.RoundaboutRight
    NavigationManeuver.ARRIVE -> Icons.Default.Flag
    NavigationManeuver.MERGE -> Icons.Default.Merge
    NavigationManeuver.EXIT -> Icons.Default.ForkRight
    NavigationManeuver.KEEP_LEFT -> Icons.Default.ForkLeft
    NavigationManeuver.KEEP_RIGHT -> Icons.Default.ForkRight
    NavigationManeuver.UNKNOWN -> Icons.Default.Navigation
}
