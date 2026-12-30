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
import com.dilinkauto.server.ui.nav.DockAppShortcut
import com.dilinkauto.server.ui.nav.NavBarLayout
import com.dilinkauto.server.ui.theme.carColors

/** 仪表盘分屏主画面宽度占比（约 62%）。 */
internal const val DASHBOARD_MIRROR_WEIGHT = 0.62f

/** 仪表盘分屏右侧伴随栏宽度占比（约 38%）。 */
internal const val DASHBOARD_COMPANION_WEIGHT = 0.38f

/** 仪表盘快捷启动应用上限。 */
internal const val DASHBOARD_MAX_SHORTCUTS = 4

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
) {
    val shortcuts = remember(apps, pinnedApps, recentApps) {
        NavBarLayout.selectShortcuts(
            apps = apps,
            pinnedPackages = pinnedApps,
            recentPackages = recentApps,
            maxSlots = DASHBOARD_MAX_SHORTCUTS,
            foregroundPackage = null,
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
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
        Column(modifier = Modifier.padding(12.dp)) {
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
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeading(
                text = stringResource(R.string.dashboard_shortcuts_title),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                shortcuts.forEach { shortcut ->
                    val bitmap = remember(preparedVersion, shortcut.packageName) {
                        ServerApp.iconCache.getPrepared(shortcut.packageName)
                    }
                    AccessibleSurfaceButton(
                        onClick = { onLaunchApp(shortcut.packageName) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.carColors.cardElevated,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 6.dp),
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
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
