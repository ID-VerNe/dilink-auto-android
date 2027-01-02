package com.dilinkauto.server.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.AppCategory
import com.dilinkauto.protocol.AppInfo
import com.dilinkauto.server.R
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.data.PinnedAppsRepository
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.LabeledSwitchRow
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.theme.carColors
import kotlinx.coroutines.delay
import kotlin.math.max

/** 搜索无匹配播报防抖间隔，避免连续输入时重复触发屏幕阅读器播报。 */
private const val HOME_SEARCH_EMPTY_DEBOUNCE_MS = 400L

/**
 * 车机主页纵向空间预算常量（面向 1280x800@2.4dpi ≈ 533x333dp 比亚迪 DiLink 横屏车机）。
 * 顶部单行工具栏 48dp + 底部精简媒体栏 52dp = 100dp，给应用网格留出 233dp（可完整展示两行应用磁贴）。
 */
internal object HomeLayoutBudget {
    const val UTILITY_HEADER_HEIGHT_DP = 48
    const val NOW_PLAYING_BAR_HEIGHT_DP = 52
    const val GRID_TOP_PADDING_DP = 8
    const val MIN_TOUCH_TARGET_DP = 48

    fun availableGridHeightDp(
        viewportHeightDp: Int,
        showUtilityHeader: Boolean,
        showExpandedMediaBar: Boolean,
    ): Int {
        val headerHeight = if (showUtilityHeader) UTILITY_HEADER_HEIGHT_DP else 0
        val mediaHeight = if (showExpandedMediaBar) NOW_PLAYING_BAR_HEIGHT_DP else 0
        return (viewportHeightDp - headerHeight - mediaHeight).coerceAtLeast(0)
    }
}

/**
 * Home screen content: compact top utility header + app grid (or connection status) + slim now playing bar.
 * No navigation controls — those are in the persistent nav bar.
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
fun HomeContent(
    service: CarConnectionService,
    onAppClick: (String) -> Unit,
    pinnedApps: Set<String> = emptySet(),
    onTogglePin: (String) -> Unit = {},
    pinnedRepo: PinnedAppsRepository? = null,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by service.state.collectAsState()
    val appList by service.appList.collectAsState()
    val syncedLauncherOrder by service.syncedLauncherOrder.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }

    val onUninstall = remember(service) { { pkg: String -> service.requestUninstall(pkg) } }
    val onAppInfo = remember(service) { { pkg: String -> service.requestAppInfo(pkg) } }
    val onManualConnect = remember(service) { { host: String, port: Int -> service.connectManual(host, port) } }
    val onReconnect = remember(service) { { service.reconnect() } }
    val onCancelConnect = remember(service) { { service.cancelConnect() } }
    val disconnectedByUser = service.carPrefs.userDisconnected
    val togglePin = remember(pinnedRepo) { { pkg: String -> onTogglePin(pkg) } }
    val onExpandSearch = remember { { searchExpanded = true } }
    val onSearchQueryChange = remember { { query: String -> searchQuery = query } }
    val onCloseSearch = remember {
        {
            searchQuery = ""
            searchExpanded = false
        }
    }
    BackHandler(enabled = searchExpanded, onBack = onCloseSearch)

    // issue #198：应用磁贴不再以 `state == STREAMING` 为门禁。
    // STREAMING 的新前置条件是「解码器已绑定当前 Surface 且渲染过帧」，而第一帧必须
    // 先进入 APP 屏（SurfaceView 可见）才可能有 Surface；若这里仍要求 STREAMING，
    // 就会出现死锁：看不到磁贴 -> 点不了应用 -> 永远没有 Surface。连接就绪即可选应用，
    // 画面是否就绪由 CarContentArea 的 videoReady 遮罩控制。
    val sessionConnected = state == CarConnectionService.State.STREAMING ||
        state == CarConnectionService.State.CONNECTED

    // 断连或白名单清空时自动收起搜索并清掉查询串，避免残留过滤条件。
    LaunchedEffect(sessionConnected, appList.isEmpty()) {
        if (!sessionConnected || appList.isEmpty()) {
            searchQuery = ""
            searchExpanded = false
        }
    }

    Column(modifier.fillMaxSize()) {
        // 顶部单行 48dp 工具栏：整合手机屏幕遮罩开关、可展开搜索与连接态设置入口，只在连接会话内出现。
        if (sessionConnected) {
            HomeUtilityHeader(
                service = service,
                showSearch = appList.isNotEmpty(),
                searchExpanded = searchExpanded,
                searchQuery = searchQuery,
                onExpandSearch = onExpandSearch,
                onSearchQueryChange = onSearchQueryChange,
                onCloseSearch = onCloseSearch,
                onOpenSettings = onOpenSettings,
            )
            HomeNavigationCardHost(
                service = service,
                onOpenNavigationApp = onAppClick,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        // 主内容区（承载应用网格 / 空态 / 连接状态；媒体栏收起时浮动停靠胶囊盖在右下角，归还全部 52dp 高度）
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (sessionConnected && appList.isEmpty()) {
                // Connected but no apps in the allowlist — show an explanatory empty state
                // instead of the connection screen, which would imply the link is down.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.home_allowlist_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            } else if (sessionConnected && appList.isNotEmpty()) {
                AppGrid(
                    apps = appList,
                    pinnedApps = pinnedApps,
                    syncedAppOrder = syncedLauncherOrder,
                    onTogglePin = togglePin,
                    searchQuery = searchQuery,
                    onClearSearch = onCloseSearch,
                    onAppClick = onAppClick,
                    onUninstall = onUninstall,
                    onAppInfo = onAppInfo,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ConnectionStatus(
                    state = state,
                    modifier = Modifier.fillMaxSize(),
                    disconnectedByUser = disconnectedByUser,
                    onManualConnect = onManualConnect,
                    onReconnect = onReconnect,
                    onCancelConnect = onCancelConnect,
                )
            }
        }
    }
}

/**
 * 顶部单行 48dp 工具栏：
 * - 常态：左侧为手机屏幕遮罩开关（图标 + 简短状态文案 + Switch），右侧为圆形搜索按钮；
 * - 搜索展开态：单行紧凑 [BasicTextField] 置于 48dp 圆角容器内，右侧 48dp 关闭按钮清除查询并收起，不发生纵向裁切。
 * 所有可点控件均满足车载 48dp 最小触控热区。
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
private fun HomeUtilityHeader(
    service: CarConnectionService,
    showSearch: Boolean,
    searchExpanded: Boolean,
    searchQuery: String,
    onExpandSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val hidden by service.phoneScreenHidden.collectAsState()
    val onCheckedChange = remember(service) {
        { visible: Boolean -> service.setPhoneScreenHidden(!visible) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .adaptiveMinHeight(HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searchExpanded) {
            val focusRequester = remember { FocusRequester() }
            val searchLabel = stringResource(R.string.search_apps)
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = searchLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = searchLabel },
                    )
                }
                IconButton(
                    onClick = onCloseSearch,
                    modifier = Modifier.requiredSize(HomeLayoutBudget.MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.clear_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            LabeledSwitchRow(
                checked = !hidden,
                onCheckedChange = onCheckedChange,
                title = stringResource(
                    if (hidden) {
                        R.string.phone_screen_status_hidden
                    } else {
                        R.string.phone_screen_status_shown
                    },
                ),
                modifier = Modifier.weight(1f, fill = false),
                titleStyle = MaterialTheme.typography.labelLarge,
                titleColor = MaterialTheme.colorScheme.onSurface,
                leadingContent = {
                    Icon(
                        imageVector = if (hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                },
            )

            Spacer(Modifier.width(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showSearch) {
                    // 圆形搜索入口按钮（48dp 触控热区，内部 40dp 圆形底色）
                    IconButton(
                        onClick = onExpandSearch,
                        modifier = Modifier.requiredSize(HomeLayoutBudget.MIN_TOUCH_TARGET_DP.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = stringResource(R.string.search_apps),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
                // 连接态设置入口按钮（即使白名单为空也保留，48dp 触控热区，内部 40dp 圆形底色）
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.requiredSize(HomeLayoutBudget.MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.home_settings_button),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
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
    val isPinned: Boolean,
)

/**
 * 按手机端同步的启动器顺序排列主页应用；未同步（旧手机/空列表）时回落到车机本地置顶 + 名称升序。
 */
internal fun orderAppsForHome(
    apps: List<AppInfo>,
    pinnedApps: Set<String>,
    syncedOrder: List<String>,
): List<AppInfo> {
    val distinct = apps.distinctBy { it.packageName }
    if (syncedOrder.isNotEmpty()) {
        val rank = HashMap<String, Int>(syncedOrder.size)
        syncedOrder.forEachIndexed { index, pkg -> rank.putIfAbsent(pkg, index) }
        return distinct.sortedWith(
            compareBy<AppInfo> { rank[it.packageName] ?: Int.MAX_VALUE }
                .thenBy { it.appName.lowercase() }
                .thenBy { it.packageName },
        )
    }
    val withSortKey = distinct.map { it to it.appName.lowercase() }
    return withSortKey.sortedWith(
        compareByDescending<Pair<AppInfo, String>> { pinnedApps.contains(it.first.packageName) }
            .thenBy { it.second },
    ).map { it.first }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
fun AppGrid(
    apps: List<AppInfo>,
    pinnedApps: Set<String>,
    onTogglePin: (String) -> Unit,
    onAppClick: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onAppInfo: (String) -> Unit,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    onClearSearch: () -> Unit = {},
    syncedAppOrder: List<String> = emptyList(),
) {
    // Uninstall is destructive and runs on the *phone* (the car only sends the
    // request), so it is confirmed here before anything leaves the device
    // (audit UX-01). Holds the tile whose menu entry was tapped.
    var pendingUninstall by remember { mutableStateOf<AppTileData?>(null) }
    val gridState = rememberLazyGridState()

    val handleClick = remember(onAppClick) { { pkg: String -> onAppClick(pkg) } }
    val handleUninstall = remember { { tile: AppTileData -> pendingUninstall = tile } }
    val handleAppInfo = remember(onAppInfo) { { pkg: String -> onAppInfo(pkg) } }
    val handleTogglePin = remember(onTogglePin) { { pkg: String -> onTogglePin(pkg) } }

    val filteredApps = remember(apps, searchQuery, pinnedApps, syncedAppOrder) {
        val sorted = orderAppsForHome(apps, pinnedApps, syncedAppOrder)
        if (searchQuery.isBlank()) {
            sorted
        } else {
            sorted.filter { it.appName.contains(searchQuery, ignoreCase = true) }
        }
    }
    val isNoMatch = filteredApps.isEmpty() && searchQuery.isNotBlank()
    var debouncedNoMatchQuery by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(searchQuery, isNoMatch) {
        if (!isNoMatch) {
            debouncedNoMatchQuery = null
        } else {
            delay(HOME_SEARCH_EMPTY_DEBOUNCE_MS)
            debouncedNoMatchQuery = searchQuery
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Fixed columns calculated from available width — same density as
        // Adaptive(100.dp) but without the runtime measurement crash risk
        val gridColumns = max(3, (maxWidth / 100.dp).toInt().coerceAtMost(12))

        if (isNoMatch) {
            // Nothing matched: say so and offer the way out. A blank grid
            // reads as "loading failed" (audit UX-09).
            val announcedNoMatch = debouncedNoMatchQuery?.let {
                stringResource(R.string.no_apps_match, it)
            }
            Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.no_apps_match, searchQuery),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.clearAndSetSemantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcedNoMatch ?: ""
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onClearSearch) {
                        Text(stringResource(R.string.clear_search))
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(gridColumns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = HomeLayoutBudget.GRID_TOP_PADDING_DP.dp,
                    end = 16.dp,
                    bottom = 8.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredApps, key = { it.packageName }, contentType = { "app_tile" }) { app ->
                    val tile = AppTileData(
                        packageName = app.packageName,
                        appName = app.appName,
                        category = app.category,
                        isPinned = pinnedApps.contains(app.packageName),
                    )
                    AppTile(
                        data = tile,
                        onClick = handleClick,
                        onUninstall = handleUninstall,
                        onAppInfo = handleAppInfo,
                        onTogglePin = handleTogglePin,
                    )
                }
            }
        }
    }

    // Confirmation for the destructive menu action (audit UX-01). The request
    // only leaves for the phone after this dialog is accepted.
    pendingUninstall?.let { target ->
        BackHandler(enabled = true) { pendingUninstall = null }
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = {
                ScreenTitle(
                    stringResource(R.string.action_uninstall_confirm_title, target.appName),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    stringResource(R.string.action_uninstall_confirm_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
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
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) {
                    Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.labelLarge)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(
    data: AppTileData,
    onClick: (String) -> Unit,
    onUninstall: (AppTileData) -> Unit,
    onAppInfo: (String) -> Unit,
    onTogglePin: (String) -> Unit = {},
) {
    val categoryIcon = when (data.category) {
        AppCategory.NAVIGATION -> Icons.Default.Navigation
        AppCategory.MUSIC -> Icons.Default.MusicNote
        AppCategory.COMMUNICATION -> Icons.Default.Chat
        AppCategory.OTHER -> Icons.Default.Apps
    }

    val carColors = MaterialTheme.carColors
    val categoryColor = when (data.category) {
        AppCategory.NAVIGATION -> carColors.categoryNavigation
        AppCategory.MUSIC -> carColors.categoryMusic
        AppCategory.COMMUNICATION -> carColors.categoryCommunication
        AppCategory.OTHER -> carColors.categoryOther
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
        if (data.isPinned) R.string.unpin_from_top else R.string.pin_to_top,
    )
    val uninstallActionLabel = stringResource(R.string.action_uninstall)
    val appInfoActionLabel = stringResource(R.string.action_app_info)
    val handleClick = remember(onClick, data.packageName) { { onClick(data.packageName) } }
    val handleLongClick = remember { { menuExpanded = true } }

    Column(
        modifier = Modifier
            .combinedClickable(
                role = Role.Button,
                onClick = handleClick,
                onLongClick = handleLongClick,
            )
            .semantics {
                // 置顶状态通过 stateDescription 播报；管理操作通过 customActions 暴露，
                // 让 TalkBack / 开关控制用户无需长按即可触发置顶、卸载与应用信息。
                if (data.isPinned) {
                    stateDescription = pinnedStateLabel
                }
                customActions = listOf(
                    CustomAccessibilityAction(label = pinActionLabel) {
                        onTogglePin(data.packageName)
                        true
                    },
                    CustomAccessibilityAction(label = uninstallActionLabel) {
                        onUninstall(data)
                        true
                    },
                    CustomAccessibilityAction(label = appInfoActionLabel) {
                        onAppInfo(data.packageName)
                        true
                    },
                )
            }
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(modifier = Modifier.size(64.dp)) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    categoryIcon,
                    contentDescription = null,
                    tint = categoryColor,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // 置顶角标：深色圆底 + 琥珀色图钉，无需长按即可一眼识别置顶应用
            if (data.isPinned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-4).dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.carColors.navBarBackground)
                        .border(1.dp, MaterialTheme.carColors.outlineBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = stringResource(R.string.pinned_badge_desc),
                        tint = MaterialTheme.carColors.pinned,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = data.appName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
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
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            DropdownMenuItem(
                text = {
                    Text(if (data.isPinned) stringResource(R.string.unpin_from_top) else stringResource(R.string.pin_to_top), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onTogglePin(data.packageName)
                },
                leadingIcon = {
                    Icon(
                        if (data.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                        null,
                        tint = MaterialTheme.carColors.pinned,
                        modifier = Modifier.size(28.dp),
                    )
                },
                modifier = Modifier.padding(vertical = 4.dp),
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(R.string.action_uninstall), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onUninstall(data)
                },
                leadingIcon = {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
                },
                modifier = Modifier.padding(vertical = 4.dp),
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(R.string.action_app_info), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                },
                onClick = {
                    menuExpanded = false
                    onAppInfo(data.packageName)
                },
                leadingIcon = {
                    Icon(Icons.Default.Info, null, tint = MaterialTheme.carColors.info, modifier = Modifier.size(28.dp))
                },
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}
