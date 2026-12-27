package com.dilinkauto.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
            description = "请先前往「连接」页配置手机 IP 并建立连接，连接成功后将自动同步可启动应用。",
            actionLabel = "前往连接配置",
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
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun AppGridView(
    apps: List<AppEntry>,
    onLaunch: (packageName: String) -> Unit,
    modifier: Modifier = Modifier,
    connectionState: DesktopConnectionUiState = DesktopConnectionUiState.Unconfigured,
    onConfigureHost: () -> Unit = {},
    onInspectProgress: () -> Unit = {},
    onReconnect: () -> Unit = {},
) {
    if (apps.isEmpty()) {
        val emptyState = resolveAppGridEmptyState(connectionState)
        val onEmptyAction: () -> Unit = when (connectionState.phase) {
            ConnectionPhase.UNCONFIGURED -> onConfigureHost
            ConnectionPhase.CONNECTING -> onInspectProgress
            ConnectionPhase.DISCONNECTED -> onReconnect
            ConnectionPhase.CONNECTED -> onInspectProgress
        }
        AppGridEmptyStateCard(
            emptyState = emptyState,
            onAction = onEmptyAction,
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

    Column(modifier = modifier.fillMaxSize()) {
        AppGridToolbar(
            query = searchQuery,
            onQueryChange = { searchQuery = it },
            selectedCategory = selectedCategory,
            onSelectCategory = { selectedCategory = it },
        )

        if (filteredApps.isEmpty()) {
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
                items(filteredApps, key = { it.packageName }) { app ->
                    AppTile(app = app, onClick = { onLaunch(app.packageName) })
                }
            }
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
    Box(
        modifier = modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Card)
                .border(1.dp, Palette.Divider, RoundedCornerShape(12.dp))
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
@Composable
private fun AppGridToolbar(
    query: String,
    onQueryChange: (String) -> Unit,
    selectedCategory: AppCategoryFilter,
    onSelectCategory: (AppCategoryFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppSearchField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f, fill = false).widthIn(min = 180.dp, max = 300.dp),
        )
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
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
    val focusManager = LocalFocusManager.current
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .height(36.dp)
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(Palette.InputSurface)
            .border(1.dp, Palette.Divider, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            BasicText(
                text = "搜索应用",
                style = TextStyle(color = Palette.TextDim, fontSize = 13.sp),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp),
            cursorBrush = SolidColor(Palette.Accent),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "搜索应用" }
                .onPreviewKeyEvent { event ->
                    handleTabFocusTraversal(
                        key = event.key,
                        eventType = event.type,
                        isShiftPressed = event.isShiftPressed,
                        moveFocus = focusManager::moveFocus,
                    )
                },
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
    val shape = RoundedCornerShape(8.dp)
    val bgColor = if (selected) Palette.PrimaryContainer else Palette.Button
    val textColor = if (selected) Palette.OnPrimaryContainer else Palette.TextDim
    Box(
        modifier = Modifier
            .accessibleFocusRing(shape, showInnerGap = selected)
            .clip(shape)
            .background(bgColor)
            .then(if (selected) Modifier else Modifier.border(1.dp, Palette.Divider, shape))
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun AppTile(app: AppEntry, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = Modifier
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(Palette.Card)
            .border(1.dp, Palette.Divider, shape)
            .clickable(role = Role.Button, onClick = onClick)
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
