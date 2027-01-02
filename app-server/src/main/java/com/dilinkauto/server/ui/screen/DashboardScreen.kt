@file:Suppress("TooManyFunctions")

package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.AccessibleSurfaceButton
import com.dilinkauto.server.ui.SectionHeading
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.nav.DockAppShortcut
import com.dilinkauto.server.ui.nav.NavBarLayout
import com.dilinkauto.server.ui.theme.carColors

/** 仪表盘分屏主画面宽度占比（参考权重）。 */
internal const val DASHBOARD_MIRROR_WEIGHT = 0.62f

/** 仪表盘分屏右侧伴随栏宽度占比（参考权重，实际受最小/最大 dp 预算夹紧）。 */
internal const val DASHBOARD_COMPANION_WEIGHT = 0.38f

/** 伴随栏最小宽度（dp）：保证 8dp 外边距 + 10dp 卡片内边距后仍有 156dp，完整容纳三枚 48dp 媒体键与 2x2 快捷磁贴。 */
internal const val DASHBOARD_COMPANION_MIN_WIDTH_DP = 192f

/** 伴随栏最大宽度（dp）：宽屏车机上限制右侧伴随栏扩张，为主镜像画面留出充足视野。 */
internal const val DASHBOARD_COMPANION_MAX_WIDTH_DP = 240f

/** 伴随栏外层水平内边距（dp）。 */
internal const val DASHBOARD_COMPANION_HORIZONTAL_PADDING_DP = 8

/** 伴随栏卡片内边距（dp）。 */
internal const val DASHBOARD_CARD_PADDING_DP = 10

/** 快捷磁贴网格每行列数（2x2 布局）。 */
internal const val DASHBOARD_SHORTCUT_GRID_COLUMNS = 2

/** 快捷磁贴网格间距（dp）。 */
internal const val DASHBOARD_SHORTCUT_GRID_SPACING_DP = 8

/** 仪表盘快捷启动应用上限。 */
internal const val DASHBOARD_MAX_SHORTCUTS = 4

/**
 * 计算分屏伴随栏宽度（dp）：按 38% 参考比例计算并夹紧至 `[192dp, 240dp]`，
 * 在 1280x800@2.4（457.5dp 内容区）下保底 192dp，宽屏下上限 240dp。
 */
internal fun computeDashboardCompanionWidthDp(totalWidthDp: Float): Float {
    val target = totalWidthDp * DASHBOARD_COMPANION_WEIGHT
    return target.coerceIn(DASHBOARD_COMPANION_MIN_WIDTH_DP, DASHBOARD_COMPANION_MAX_WIDTH_DP)
}

/** 计算给定伴随栏宽度下的单枚 2x2 快捷磁贴可用宽度（dp）。 */
internal fun computeDashboardShortcutTileWidthDp(companionWidthDp: Float): Float {
    val cardInnerWidth = companionWidthDp -
        (DASHBOARD_COMPANION_HORIZONTAL_PADDING_DP * 2) -
        (DASHBOARD_CARD_PADDING_DP * 2)
    return (cardInnerWidth - DASHBOARD_SHORTCUT_GRID_SPACING_DP) / DASHBOARD_SHORTCUT_GRID_COLUMNS
}

/**
 * 竖屏视口自动退回：分屏仪表盘仅在横屏生效，竖屏时 [Screen.DASHBOARD] 回落为 [Screen.APP]。
 */
internal fun resolveEffectiveScreen(screen: Screen, isLandscape: Boolean): Screen =
    if (!isLandscape && screen == Screen.DASHBOARD) Screen.APP else screen

/**
 * 全屏镜像页（横屏）右上角的一键分屏入口胶囊（48dp 最小触控高度）。
 */
@Suppress("FunctionNaming")
@Composable
internal fun DashboardToggleButton(
    onEnterDashboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleSurfaceButton(
        onClick = onEnterDashboard,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.carColors.navBarBackground.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ViewSidebar,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.dashboard_split_button),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

/**
 * 横屏分屏仪表盘右侧原生 Compose 伴随栏：
 * - 顶部一键切回全屏镜像按钮；
 * - 实时导航卡片（有活动导航时展示）；
 * - 原生媒体控制卡片（复用 [CarConnectionService.mediaMetadata] / [PlaybackState] / [MediaAction]）；
 * - 常用与最近应用快捷入口。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun DashboardCompanionColumn(
    service: CarConnectionService,
    isConnected: Boolean,
    apps: List<AppInfo>,
    pinnedApps: Set<String>,
    recentApps: List<String>,
    onExitDashboard: () -> Unit,
    onLaunchApp: (String) -> Unit,
    modifier: Modifier = Modifier,
    syncedOrder: List<String> = emptyList(),
) {
    val shortcuts = remember(apps, pinnedApps, recentApps, syncedOrder) {
        NavBarLayout.selectShortcuts(
            apps = apps,
            pinnedPackages = pinnedApps,
            recentPackages = recentApps,
            maxSlots = DASHBOARD_MAX_SHORTCUTS,
            foregroundPackage = null,
            syncedOrder = syncedOrder,
        )
    }

    Surface(
        modifier = modifier.fillMaxHeight(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DASHBOARD_COMPANION_HORIZONTAL_PADDING_DP.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DashboardCompanionHeader(onExitDashboard = onExitDashboard)

            HomeNavigationCardHost(
                service = service,
                onOpenNavigationApp = onLaunchApp,
                compact = true,
            )

            DashboardMediaCardHost(
                service = service,
                isConnected = isConnected,
            )

            if (shortcuts.isNotEmpty()) {
                DashboardShortcutsCard(
                    shortcuts = shortcuts,
                    onLaunchApp = onLaunchApp,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DashboardCompanionHeader(onExitDashboard: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SectionHeading(
            text = stringResource(R.string.dashboard_title),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        AccessibleSurfaceButton(
            onClick = onExitDashboard,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Fullscreen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.dashboard_fullscreen_button),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 伴随栏媒体卡片叶子宿主：独立收集 `mediaMetadata` / `playbackState`，避免伴随栏其余卡片无效重组。
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun DashboardMediaCardHost(
    service: CarConnectionService,
    isConnected: Boolean,
) {
    val metadata by service.mediaMetadata.collectAsState()
    val playbackState by service.playbackState.collectAsState()
    val isPlaying = playbackState?.state == PlaybackState.PLAYING

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
    ) {
        Column(modifier = Modifier.padding(DASHBOARD_CARD_PADDING_DP.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = metadata?.title?.ifBlank { null }
                            ?: stringResource(R.string.dashboard_media_idle),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = metadata?.let { formatMediaSubtitle(it.artist, it.album) }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (isConnected) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { service.sendMediaAction(MediaAction.PREVIOUS) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = stringResource(R.string.now_playing_previous),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(
                        onClick = {
                            service.sendMediaAction(if (isPlaying) MediaAction.PAUSE else MediaAction.PLAY)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play,
                            ),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    IconButton(
                        onClick = { service.sendMediaAction(MediaAction.NEXT) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = stringResource(R.string.now_playing_next),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun DashboardShortcutsCard(
    shortcuts: List<DockAppShortcut>,
    onLaunchApp: (String) -> Unit,
) {
    val preparedVersion = ServerApp.iconCache.preparedVersion
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
    ) {
        Column(
            modifier = Modifier.padding(DASHBOARD_CARD_PADDING_DP.dp),
            verticalArrangement = Arrangement.spacedBy(DASHBOARD_SHORTCUT_GRID_SPACING_DP.dp),
        ) {
            SectionHeading(
                text = stringResource(R.string.dashboard_shortcuts_title),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
            shortcuts.chunked(DASHBOARD_SHORTCUT_GRID_COLUMNS).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DASHBOARD_SHORTCUT_GRID_SPACING_DP.dp),
                ) {
                    rowItems.forEach { shortcut ->
                        val bitmap = remember(preparedVersion, shortcut.packageName) {
                            ServerApp.iconCache.getPrepared(shortcut.packageName)
                        }
                        AccessibleSurfaceButton(
                            onClick = { onLaunchApp(shortcut.packageName) },
                            modifier = Modifier
                                .weight(1f)
                                .adaptiveMinHeight(56.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.carColors.cardElevated,
                            border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap,
                                        contentDescription = null,
                                        modifier = Modifier.size(28.dp),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Apps,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                                Text(
                                    text = shortcut.appName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (rowItems.size < DASHBOARD_SHORTCUT_GRID_COLUMNS) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
