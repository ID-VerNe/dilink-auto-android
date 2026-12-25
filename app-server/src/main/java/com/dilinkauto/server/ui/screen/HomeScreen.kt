package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.data.PinnedAppsRepository
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.theme.CommunicationColor
import com.dilinkauto.server.ui.theme.InfoColor
import com.dilinkauto.server.ui.theme.MusicColor
import com.dilinkauto.server.ui.theme.NavigationColor
import com.dilinkauto.server.ui.theme.OtherColor
import com.dilinkauto.server.ui.theme.OutlineBorderColor
import com.dilinkauto.server.ui.theme.PinnedColor
import kotlin.math.max

/**
 * Home screen content: app grid (or connection status) + now playing bar.
 * No navigation controls — those are in the persistent nav bar.
 */
@Composable
fun HomeContent(
    service: CarConnectionService,
    onAppClick: (String) -> Unit
) {
    val state by service.state.collectAsState()
    val appList by service.appList.collectAsState()
    val mediaMetadata by service.mediaMetadata.collectAsState()
    val playbackState by service.playbackState.collectAsState()

    Column(Modifier.fillMaxSize()) {
        // issue #198：应用磁贴不再以 `state == STREAMING` 为门禁。
        // STREAMING 的新前置条件是「解码器已绑定当前 Surface 且渲染过帧」，而第一帧必须
        // 先进入 APP 屏（SurfaceView 可见）才可能有 Surface；若这里仍要求 STREAMING，
        // 就会出现死锁：看不到磁贴 -> 点不了应用 -> 永远没有 Surface。连接就绪即可选应用，
        // 画面是否就绪由 CarContentArea 的 videoReady 遮罩控制。
        val sessionConnected = state == CarConnectionService.State.STREAMING ||
            state == CarConnectionService.State.CONNECTED
        // issue #338：手机屏幕黑遮罩控制（隐藏 / 显示手机屏幕），只在连接会话内出现。
        if (sessionConnected) {
            PhoneScreenControl(service)
        }
        // Main content
        if (sessionConnected && appList.isEmpty()) {
            // Connected but no apps in the allowlist — show an explanatory empty state
            // instead of the connection screen, which would imply the link is down.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(R.string.home_allowlist_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
            }
        } else if (sessionConnected && appList.isNotEmpty()) {
            AppGrid(
                apps = appList,
                onAppClick = onAppClick,
                onUninstall = { pkg -> service.requestUninstall(pkg) },
                onAppInfo = { pkg -> service.requestAppInfo(pkg) },
                modifier = Modifier.weight(1f)
            )
        } else {
            ConnectionStatus(
                state = state,
                modifier = Modifier.weight(1f),
                onManualConnect = { ip -> service.connectManual(ip) }
            )
        }

        // Now playing bar
        mediaMetadata?.let { metadata ->
            NowPlayingBar(
                metadata = metadata,
                playbackState = playbackState,
                onPlayPause = {
                    val action = if (playbackState?.state == PlaybackState.PLAYING)
                        MediaAction.PAUSE else MediaAction.PLAY
                    service.sendMediaAction(action)
                },
                onNext = { service.sendMediaAction(MediaAction.NEXT) },
                onPrevious = { service.sendMediaAction(MediaAction.PREVIOUS) }
            )
        }
    }
}

/**
 * issue #338：车机端「手机屏幕」控制条。
 * 开关 checked = 手机屏幕可见（撤罩）；关 = 全屏黑遮罩（投屏继续）。
 * 不放左栏导航区，避免挤占已经接近高度上限的 5 键 + 信息 chip 布局。
 */
@Composable
private fun PhoneScreenControl(service: CarConnectionService) {
    val hidden by service.phoneScreenHidden.collectAsState()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.phone_screen_title),
                    fontWeight = FontWeight.Medium,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    stringResource(
                        if (hidden) R.string.phone_screen_hidden_desc
                        else R.string.phone_screen_shown_desc
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = !hidden,
                onCheckedChange = { visible -> service.setPhoneScreenHidden(!visible) }
            )
        }
    }
}

/**
 * Stable wrapper for [AppTile] inputs. [AppInfo] carries an unstable [ByteArray]
 * (iconPng), which makes AppTile non-skippable and forces full-grid recomposition
 * on any appList reassignment. This wrapper excludes the byte array — AppTile
 * reads the prepared icon from the cache by packageName, so the wrapper's identity
 * is the only input that matters for recomposition.
 */
@Immutable
data class AppTileData(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val isPinned: Boolean
)

@Composable
fun AppGrid(
    apps: List<AppInfo>,
    onAppClick: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onAppInfo: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }

    // Uninstall is destructive and runs on the *phone* (the car only sends the
    // request), so it is confirmed here before anything leaves the device
    // (audit UX-01). Holds the tile whose menu entry was tapped.
    var pendingUninstall by remember { mutableStateOf<AppTileData?>(null) }
    val gridState = rememberLazyGridState()

    val context = LocalContext.current
    val pinnedRepo = remember(context) { PinnedAppsRepository(context) }
    // Local observable copy — this state only drives recomposition; the
    // persistence itself is the repository's job (SRP-07).
    var pinnedApps by remember { mutableStateOf(pinnedRepo.load()) }

    val togglePin: (String) -> Unit = { pkg ->
        pinnedApps = pinnedRepo.toggle(pkg)
    }

    val filteredApps = remember(apps, searchQuery, pinnedApps) {
        val distinct = apps.distinctBy { it.packageName }
        // Pre-compute the lowercase sort key once per app rather than on every
        // comparison during the sort.
        val withSortKey = distinct.map { it to it.appName.lowercase() }
        val sorted = withSortKey.sortedWith(
            compareByDescending<Pair<AppInfo, String>> { pinnedApps.contains(it.first.packageName) }
                .thenBy { it.second }
        ).map { it.first }
        if (searchQuery.isBlank()) sorted
        else sorted.filter { it.appName.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = modifier) {
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Fixed columns calculated from available width — same density as
                // Adaptive(100.dp) but without the runtime measurement crash risk
                val gridColumns = max(3, (maxWidth / 100.dp).toInt().coerceAtMost(12))

                if (filteredApps.isEmpty() && searchQuery.isNotBlank()) {
                    // Nothing matched: say so and offer the way out. A blank grid
                    // reads as "loading failed" (audit UX-09).
                    Box(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                stringResource(R.string.no_apps_match, searchQuery),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { searchQuery = "" }) {
                                Text(stringResource(R.string.clear_search))
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(gridColumns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 24.dp, top = 24.dp, end = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }, contentType = { "app_tile" }) { app ->
                            val tile = AppTileData(
                                packageName = app.packageName,
                                appName = app.appName,
                                category = app.category,
                                isPinned = pinnedApps.contains(app.packageName)
                            )
                            AppTile(
                                data = tile,
                                onClick = { onAppClick(app.packageName) },
                                onUninstall = { pendingUninstall = tile },
                                onAppInfo = { onAppInfo(app.packageName) },
                                onTogglePin = { togglePin(app.packageName) }
                            )
                        }
                    }
                }
            }

        // Management actions (pin / uninstall / info) live in the tile's
        // long-press menu, which a car touchscreen gives no clue about — say it
        // out loud (audit UX-08).
        Text(
            stringResource(R.string.app_manage_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp)
        )

        // Search bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { newValue ->
                searchQuery = newValue
            },
            placeholder = { Text(stringResource(R.string.search_apps)) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.clear_search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .imePadding(),
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = OutlineBorderColor,
                cursorColor = MaterialTheme.colorScheme.primary
            )
        )
    }

    // Confirmation for the destructive menu action (audit UX-01). The request
    // only leaves for the phone after this dialog is accepted.
    pendingUninstall?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = {
                Text(
                    stringResource(R.string.action_uninstall_confirm_title, target.appName),
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    stringResource(R.string.action_uninstall_confirm_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingUninstall = null
                    onUninstall(target.packageName)
                }) {
                    Text(
                        stringResource(R.string.action_uninstall),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) {
                    Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.labelLarge)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = Color.White,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(
    data: AppTileData,
    onClick: () -> Unit,
    onUninstall: () -> Unit,
    onAppInfo: () -> Unit,
    onTogglePin: () -> Unit = {}
) {
    val categoryIcon = when (data.category) {
        AppCategory.NAVIGATION -> Icons.Default.Navigation
        AppCategory.MUSIC -> Icons.Default.MusicNote
        AppCategory.COMMUNICATION -> Icons.Default.Chat
        AppCategory.OTHER -> Icons.Default.Apps
    }

    val categoryColor = when (data.category) {
        AppCategory.NAVIGATION -> NavigationColor
        AppCategory.MUSIC -> MusicColor
        AppCategory.COMMUNICATION -> CommunicationColor
        AppCategory.OTHER -> OtherColor
    }

    // O(1) HashMap lookup — bitmap prepared by prepareAll() before grid renders.
    // Re-keyed on preparedVersion so a fresh prepareAll() pass (e.g. after icon
    // updates) triggers recomposition and the new bitmap is picked up.
    val preparedVersion = ServerApp.iconCache.preparedVersion
    val iconBitmap = remember(preparedVersion, data.packageName) {
        ServerApp.iconCache.getPrepared(data.packageName)
    }

    var menuExpanded by remember { mutableStateOf(false) }
    val pinnedStateLabel = stringResource(R.string.app_state_pinned)
    val pinActionLabel = stringResource(
        if (data.isPinned) R.string.unpin_from_top else R.string.pin_to_top
    )
    val uninstallActionLabel = stringResource(R.string.action_uninstall)
    val appInfoActionLabel = stringResource(R.string.action_app_info)

    Column(
        modifier = Modifier
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = { menuExpanded = true }
            )
            .semantics {
                // 置顶状态通过 stateDescription 播报；管理操作通过 customActions 暴露，
                // 让 TalkBack / 开关控制用户无需长按即可触发置顶、卸载与应用信息。
                if (data.isPinned) {
                    stateDescription = pinnedStateLabel
                }
                customActions = listOf(
                    CustomAccessibilityAction(label = pinActionLabel) {
                        onTogglePin()
                        true
                    },
                    CustomAccessibilityAction(label = uninstallActionLabel) {
                        onUninstall()
                        true
                    },
                    CustomAccessibilityAction(label = appInfoActionLabel) {
                        onAppInfo()
                        true
                    }
                )
            }
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (iconBitmap != null) {
            // 下方已有应用名 Text，图标设 contentDescription = null 避免读屏重复播报。
            Image(
                bitmap = iconBitmap,
                contentDescription = null,
                modifier = Modifier
                    .size(64.dp)
            )
        } else {
            Icon(
                categoryIcon,
                contentDescription = null,
                tint = categoryColor,
                modifier = Modifier.size(64.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = data.appName,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    // Dropdown created lazily — only composed when a long-click opens it
    if (menuExpanded) {
        DropdownMenu(
            expanded = true,
            onDismissRequest = { menuExpanded = false },
            offset = DpOffset(8.dp, 0.dp),
            modifier = Modifier
                .widthIn(min = 220.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            DropdownMenuItem(
                text = {
                    Text(if (data.isPinned) stringResource(R.string.unpin_from_top) else stringResource(R.string.pin_to_top), color = Color.White, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onTogglePin()
                },
                leadingIcon = {
                    Icon(
                        if (data.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                        null,
                        tint = PinnedColor,
                        modifier = Modifier.size(28.dp)
                    )
                },
                modifier = Modifier.padding(vertical = 4.dp)
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(R.string.action_uninstall), color = Color.White, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onUninstall()
                },
                leadingIcon = {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
                },
                modifier = Modifier.padding(vertical = 4.dp)
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(R.string.action_app_info), color = Color.White, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onAppInfo()
                },
                leadingIcon = {
                    Icon(Icons.Default.Info, null, tint = InfoColor, modifier = Modifier.size(28.dp))
                },
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }
    }
}
