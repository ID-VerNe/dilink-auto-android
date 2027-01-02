@file:Suppress("TooManyFunctions")

package com.dilinkauto.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.apps.AppEntry
import com.dilinkauto.protocol.AppCategory

private const val DISABLED_TILE_ALPHA = 0.5f
private const val STATUS_BANNER_BG_ALPHA = 0.12f

/** 应用列表非空但输入通道尚未就绪时的内联恢复横幅文案与按钮。 */
internal data class AppGridStatusBanner(
    val title: String,
    val description: String,
    val actionLabel: String,
)

/** 根据当前连接状态推导缓存应用列表上方的内联恢复横幅（输入通道就绪时返回 null）。 */
internal fun resolveAppGridStatusBanner(connectionState: DesktopConnectionUiState): AppGridStatusBanner? {
    if (connectionState.phoneControlsEnabled) return null
    val host = connectionState.phoneHost.orEmpty()
    return when (connectionState.phase) {
        ConnectionPhase.UNCONFIGURED -> AppGridStatusBanner(
            title = "尚未配置手机主机",
            description = "当前仅可浏览已缓存应用，配置并连接手机后即可启动。",
            actionLabel = "连接设置",
        )
        ConnectionPhase.CONNECTING -> AppGridStatusBanner(
            title = "正在连接手机",
            description = "正在与 $host 建立输入通道，就绪后即可点击启动应用。",
            actionLabel = "查看连接进度",
        )
        ConnectionPhase.DISCONNECTED -> AppGridStatusBanner(
            title = "当前未连接到手机",
            description = "与 $host 的会话已断开，当前仅可浏览已缓存应用，重新连接后可启动。",
            actionLabel = "重新连接",
        )
        ConnectionPhase.CONNECTED -> AppGridStatusBanner(
            title = "输入通道尚未就绪",
            description = "正在等待 $host 的触控输入通道连接完成，就绪后即可启动应用。",
            actionLabel = "查看连接进度",
        )
    }
}

/** 应用启动器分类筛选芯片定义（与协议层 [AppCategory] 一一对应）。 */
internal enum class AppCategoryFilter(val label: String, val category: AppCategory?) {
    ALL("全部", null),
    NAVIGATION("导航", AppCategory.NAVIGATION),
    MUSIC("音乐", AppCategory.MUSIC),
    COMMUNICATION("通讯", AppCategory.COMMUNICATION),
    OTHER("其他", AppCategory.OTHER),
}

/** 空应用列表时的状态化文案与恢复操作描述。 */
internal data class AppGridEmptyState(
    val title: String,
    val description: String,
    val actionLabel: String,
)

/** 根据当前统一连接状态推导应用页空态文案与操作。 */
internal fun resolveAppGridEmptyState(connectionState: DesktopConnectionUiState): AppGridEmptyState {
    val host = connectionState.phoneHost.orEmpty()
    return when (connectionState.phase) {
        ConnectionPhase.UNCONFIGURED -> AppGridEmptyState(
            title = "尚未配置手机主机",
            description = "请先前往「连接设置」配置手机 IP 并建立连接，连接成功后将自动同步可启动应用。",
            actionLabel = "连接设置",
        )
        ConnectionPhase.CONNECTING -> AppGridEmptyState(
            title = "正在连接手机",
            description = "正在与 $host 建立镜像连接，连接就绪后将自动加载手机应用列表。",
            actionLabel = "查看连接进度",
        )
        ConnectionPhase.DISCONNECTED -> AppGridEmptyState(
            title = "当前未连接到手机",
            description = "与 $host 的会话已断开，重新连接后即可浏览并启动手机应用。",
            actionLabel = "重新连接",
        )
        ConnectionPhase.CONNECTED -> AppGridEmptyState(
            title = "手机上还没有可启动的应用",
            description = "已连接到 $host，请在手机端白名单中添加应用后再试。",
            actionLabel = "返回镜像",
        )
    }
}

/** 按关键词（应用名或包名，忽略大小写）与 [AppCategoryFilter] 实时筛选应用列表。 */
internal fun filterApps(
    apps: List<AppEntry>,
    query: String,
    categoryFilter: AppCategoryFilter,
): List<AppEntry> {
    val trimmed = query.trim()
    return apps.filter { app ->
        val matchesCategory = categoryFilter.category == null || app.category == categoryFilter.category
        val matchesQuery = trimmed.isEmpty() ||
            app.appName.contains(trimmed, ignoreCase = true) ||
            app.packageName.contains(trimmed, ignoreCase = true)
        matchesCategory && matchesQuery
    }
}

/**
 * 应用启动器网格：点图标 → 通过输入口发 `LAUNCH_APP` 让手机启动该应用。
 *
 * 图标是手机下发的 PNG，解码后是 AWT [java.awt.image.BufferedImage]，
 * 这里用 `toComposeImageBitmap()` 转成 Compose 位图。转换按 [AppEntry.icon]
 * 的实例缓存（`remember`）——手机抑制重复图标时图标实例不变，不会反复转换。
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
fun AppGridView(
    apps: List<AppEntry>,
    onLaunch: (packageName: String) -> Unit,
    modifier: Modifier = Modifier,
    connectionState: DesktopConnectionUiState = DesktopConnectionUiState.Unconfigured,
    onConfigureHost: () -> Unit = {},
    onInspectProgress: () -> Unit = {},
    onReconnect: () -> Unit = {},
    launchHint: String? = null,
) {
    val onRecoveryAction: () -> Unit = when (connectionState.phase) {
        ConnectionPhase.UNCONFIGURED -> onConfigureHost
        ConnectionPhase.CONNECTING -> onInspectProgress
        ConnectionPhase.DISCONNECTED -> onReconnect
        ConnectionPhase.CONNECTED -> onInspectProgress
    }

    if (apps.isEmpty()) {
        val emptyState = resolveAppGridEmptyState(connectionState)
        AppGridEmptyStateCard(
            emptyState = emptyState,
            onAction = onRecoveryAction,
            statusLiveRegionModifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
            modifier = modifier,
        )
        return
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(AppCategoryFilter.ALL) }
    val filteredApps = remember(apps, searchQuery, selectedCategory) {
        filterApps(apps, searchQuery, selectedCategory)
    }
    val statusBanner = resolveAppGridStatusBanner(connectionState)
    val tilesEnabled = connectionState.phoneControlsEnabled

    Column(modifier = modifier.fillMaxSize()) {
        AppGridToolbar(
            query = searchQuery,
            onQueryChange = { searchQuery = it },
            selectedCategory = selectedCategory,
            onSelectCategory = { selectedCategory = it },
        )

        if (filteredApps.isEmpty()) {
            if (statusBanner != null) {
                AppGridConnectionBanner(
                    banner = statusBanner,
                    onAction = onRecoveryAction,
                )
            }
            if (!launchHint.isNullOrBlank()) {
                AppLaunchHintBanner(hint = launchHint)
            }
            AppGridNoMatchesState(
                onClearFilters = {
                    searchQuery = ""
                    selectedCategory = AppCategoryFilter.ALL
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (statusBanner != null) {
                    item(key = "__connection_banner__", span = { GridItemSpan(maxLineSpan) }) {
                        AppGridConnectionBanner(
                            banner = statusBanner,
                            onAction = onRecoveryAction,
                            insetPadding = false,
                        )
                    }
                }
                if (!launchHint.isNullOrBlank()) {
                    item(key = "__launch_hint__", span = { GridItemSpan(maxLineSpan) }) {
                        AppLaunchHintBanner(hint = launchHint, insetPadding = false)
                    }
                }
                items(filteredApps, key = { it.packageName }) { app ->
                    AppTile(
                        app = app,
                        enabled = tilesEnabled,
                        onClick = { onLaunch(app.packageName) },
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AppGridConnectionBanner(
    banner: AppGridStatusBanner,
    onAction: () -> Unit,
    insetPadding: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (insetPadding) {
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)
                } else {
                    Modifier
                },
            ),
    ) {
        WrappingActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Palette.Warning.copy(alpha = STATUS_BANNER_BG_ALPHA))
                .border(1.dp, Palette.Warning, shape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalSpacing = 12.dp,
            verticalSpacing = 10.dp,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 200.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(
                    text = banner.title,
                    style = TextStyle(
                        color = Palette.Text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                BasicText(
                    text = banner.description,
                    style = TextStyle(
                        color = Palette.TextDim,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    ),
                )
            }
            ActionButton(
                label = banner.actionLabel,
                onClick = onAction,
                primary = true,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AppLaunchHintBanner(
    hint: String,
    insetPadding: Boolean = true,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (insetPadding) {
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Palette.SurfaceLow)
                .border(1.dp, Palette.Warning, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
        ) {
            BasicText(
                text = hint,
                style = TextStyle(
                    color = Palette.Warning,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                ),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AppGridEmptyStateCard(
    emptyState: AppGridEmptyState,
    onAction: () -> Unit,
    statusLiveRegionModifier: Modifier,
    modifier: Modifier = Modifier,
) {
    ScrollableCardBackdrop(modifier = modifier) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Card)
                .border(1.dp, Palette.Border, RoundedCornerShape(12.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = statusLiveRegionModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScreenTitle(emptyState.title)
                BasicText(
                    text = emptyState.description,
                    style = TextStyle(
                        color = Palette.TextDim,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            ActionButton(
                label = emptyState.actionLabel,
                onClick = onAction,
                primary = true,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AppGridNoMatchesState(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "没有匹配的应用",
                style = TextStyle(
                    color = Palette.TextDim,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            ActionButton(
                label = "清除筛选",
                onClick = onClearFilters,
            )
        }
    }
}

@Suppress("FunctionNaming")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppGridToolbar(
    query: String,
    onQueryChange: (String) -> Unit,
    selectedCategory: AppCategoryFilter,
    onSelectCategory: (AppCategoryFilter) -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppSearchField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .widthIn(min = 180.dp, max = 300.dp)
                .fillMaxWidth(),
        )
        WrappingActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            AppCategoryFilter.entries.forEach { filter ->
                CategoryFilterChip(
                    label = filter.label,
                    selected = selectedCategory == filter,
                    onClick = { onSelectCategory(filter) },
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AppSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(
            text = "搜索应用",
            style = TextStyle(
                color = Palette.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
        TextInputField(
            value = value,
            onValueChange = onValueChange,
            contentDescription = "搜索应用",
            placeholder = "输入应用名筛选",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun CategoryFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SelectableChip(
        label = label,
        selected = selected,
        onClick = onClick,
    )
}

@Suppress("FunctionNaming")
@Composable
private fun AppTile(
    app: AppEntry,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = Modifier
            .alpha(if (enabled) 1f else DISABLED_TILE_ALPHA)
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(Palette.Card)
            .border(1.dp, Palette.Border, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIcon(app)
        BasicText(
            app.appName,
            modifier = Modifier.fillMaxWidth(),
            style = TextStyle(
                color = Palette.Text,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 图标本体；手机没给图标时退化成首字母占位块。 */
@Composable
private fun AppIcon(app: AppEntry) {
    val bitmap = remember(app.icon) { app.icon?.toComposeImageBitmap() }
    if (bitmap != null) {
        // 下方已有应用名文本，图标作为装饰元素避免读屏器重复播报应用名。
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier.size(ICON_SIZE),
        )
    } else {
        Box(
            modifier = Modifier
                .size(ICON_SIZE)
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Button)
                .border(1.dp, Palette.Divider, RoundedCornerShape(12.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                app.appName.take(1),
                style = TextStyle(color = Palette.Text, fontSize = 20.sp),
            )
        }
    }
}

private val ICON_SIZE = 48.dp
