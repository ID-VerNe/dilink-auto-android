@file:Suppress("TooManyFunctions")

package com.dilinkauto.client

import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.service.AllowlistRepository
import com.dilinkauto.client.service.ConnectionService
import com.dilinkauto.client.service.LauncherApps
import com.dilinkauto.client.ui.LabeledRadioRow
import com.dilinkauto.client.ui.LabeledSwitchRow
import com.dilinkauto.client.ui.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 搜索无匹配播报防抖间隔，避免每敲一个字符都触发屏幕阅读器播报。 */
private const val SEARCH_EMPTY_DEBOUNCE_MS = 400L

/** 白名单列表项图标边长（dp / px 光栅化基准）。 */
private const val ALLOWLIST_ICON_SIZE_DP = 28

/** 排序按钮与默认启动选择行最小触控高度（dp），满足 WCAG 2.2 触控下限。 */
private const val MIN_TOUCH_TARGET_DP = 48

/** 序号徽章尺寸（dp）。 */
private const val ORDER_INDEX_BADGE_SIZE_DP = 24

/** 测试标签前缀：区分已加载应用图标与回退占位图标，不影响 TalkBack 语义。 */
internal const val ALLOWLIST_ICON_IMAGE_TAG_PREFIX = "allowlist_icon_image_"
internal const val ALLOWLIST_ICON_FALLBACK_TAG_PREFIX = "allowlist_icon_fallback_"

internal data class AllowRow(val pkg: String, val label: String)

/**
 * 按应用名或包名不区分大小写过滤白名单列表；空白查询返回全部应用。
 */
internal fun filterAllowlistRows(rows: List<AllowRow>, query: String): List<AllowRow> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return rows
    return rows.filter { row ->
        row.label.contains(trimmed, ignoreCase = true) ||
            row.pkg.contains(trimmed, ignoreCase = true)
    }
}

/**
 * 将已启用应用列表中的 [pkg] 按 [delta]（-1 上移 / +1 下移）调整位置；越界或不存在时原样返回。
 */
internal fun moveAllowlistItem(order: List<String>, pkg: String, delta: Int): List<String> {
    val idx = order.indexOf(pkg)
    val targetIdx = idx + delta
    if (idx < 0 || targetIdx !in order.indices) return order
    val next = order.toMutableList()
    next.removeAt(idx)
    next.add(targetIdx, pkg)
    return next
}

/**
 * 将应用分为「已启用（按手机端自定义顺序）」与「其他未启用（按字母序）」两组。
 */
internal fun partitionAllowlistRows(
    rows: List<AllowRow>,
    allowedOrder: List<String>,
): Pair<List<AllowRow>, List<AllowRow>> {
    val rowByPkg = rows.associateBy { it.pkg }
    val enabled = allowedOrder.mapNotNull { rowByPkg[it] }
    val enabledSet = enabled.mapTo(HashSet(enabled.size)) { it.pkg }
    val others = rows.filter { it.pkg !in enabledSet }
    return enabled to others
}

/**
 * Phone-side picker for which apps the car is allowed to show, their custom launcher
 * order, and the optional default startup app. Persists via [AllowlistRepository] and
 * notifies [ConnectionService.ACTION_ALLOWLIST_UPDATED] so the car updates live.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun AllowlistScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val pm = context.packageManager

    // Launcher apps are stable for the session — load once, off the main thread.
    var apps by remember { mutableStateOf<List<AllowRow>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        try {
            apps = withContext(Dispatchers.IO) {
                LauncherApps.queryResolveInfos(pm)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .distinctBy { it.first }
                    .map { AllowRow(it.first, it.second) }
                    .sortedBy { it.label.lowercase() }
            }
        } finally {
            isLoading = false
        }
    }

    val allowlistRepo = remember { AllowlistRepository(context) }
    val iconCache = remember { AllowlistIconCache<BitmapPainter>() }
    var allowedOrder by remember { mutableStateOf(allowlistRepo.getOrderedAllowedPackages().orEmpty()) }
    var defaultStartupPkg by remember { mutableStateOf(allowlistRepo.getDefaultStartupPackage()) }
    var showStartupPicker by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    fun persistOrder(next: List<String>) {
        allowedOrder = next
        allowlistRepo.saveOrderedAllowedPackages(next)
        if (defaultStartupPkg != null && defaultStartupPkg !in next) {
            defaultStartupPkg = null
        }
    }

    fun persistStartup(pkg: String?) {
        defaultStartupPkg = pkg
        allowlistRepo.saveDefaultStartupPackage(pkg)
    }

    val (allEnabledRows, _) = remember(apps, allowedOrder) {
        partitionAllowlistRows(apps, allowedOrder)
    }
    val filtered = remember(apps, query) {
        filterAllowlistRows(apps, query)
    }
    val (enabledFiltered, otherFiltered) = remember(filtered, allowedOrder) {
        partitionAllowlistRows(filtered, allowedOrder)
    }
    val startupLabel = remember(apps, defaultStartupPkg) {
        defaultStartupPkg?.let { pkg -> apps.firstOrNull { it.pkg == pkg }?.label ?: pkg }
    }
    val isNoMatch = filtered.isEmpty() && query.isNotBlank()
    var debouncedNoMatchQuery by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query, isNoMatch) {
        if (!isNoMatch) {
            debouncedNoMatchQuery = null
        } else {
            delay(SEARCH_EMPTY_DEBOUNCE_MS)
            debouncedNoMatchQuery = query
        }
    }

    if (showStartupPicker) {
        DefaultStartupPickerDialog(
            enabledRows = allEnabledRows,
            currentStartupPkg = defaultStartupPkg,
            onSelect = { selected ->
                persistStartup(selected)
                showStartupPicker = false
            },
            onDismiss = { showStartupPicker = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = Color.White)
            }
            ScreenTitle(stringResource(R.string.allowlist_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "desc") {
                Text(stringResource(R.string.allowlist_desc), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Spacer(Modifier.height(6.dp))
            }

            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.allowlist_search_hint)) },
                    placeholder = { Text(stringResource(R.string.allowlist_search_hint), color = Color.Gray) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color.Gray) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.clear_search),
                                    tint = Color.Gray,
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(4.dp))
            }

            item(key = "actions") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val existing = allowedOrder.toHashSet()
                            val appended = apps.map { it.pkg }.filter { it !in existing }
                            persistOrder(allowedOrder + appended)
                        },
                        enabled = !isLoading,
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(stringResource(R.string.allowlist_select_all)) }
                    OutlinedButton(
                        onClick = { persistOrder(emptyList()) },
                        enabled = !isLoading,
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(stringResource(R.string.allowlist_deselect_all)) }
                }
            }

            if (!isLoading) {
                item(key = "counters") {
                    Column(modifier = Modifier.padding(vertical = 2.dp)) {
                        Text(
                            "${allEnabledRows.size} / ${apps.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        if (allEnabledRows.isEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.allowlist_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFFFA726),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
                if (allEnabledRows.isNotEmpty()) {
                    item(key = "startup_card") {
                        DefaultStartupAppCard(
                            selectedLabel = startupLabel,
                            enabled = true,
                            onClick = { showStartupPicker = true },
                        )
                    }
                }
            }

            if (isLoading) {
                item(key = "loading") {
                    AllowlistLoadingIndicator()
                }
            } else if (isNoMatch) {
                item(key = "no_match") {
                    val announcedNoMatch = debouncedNoMatchQuery?.let {
                        stringResource(R.string.allowlist_no_match, it)
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            stringResource(R.string.allowlist_no_match, query),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.clearAndSetSemantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = announcedNoMatch ?: ""
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { query = "" }) {
                            Text(stringResource(R.string.clear_search))
                        }
                    }
                }
            } else {
                if (enabledFiltered.isNotEmpty()) {
                    item(key = "header_enabled") {
                        Text(
                            text = stringResource(R.string.allowlist_section_enabled, enabledFiltered.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    itemsIndexed(enabledFiltered, key = { _, row -> "enabled_${row.pkg}" }) { index, row ->
                        val orderIdx = allowedOrder.indexOf(row.pkg)
                        val canMoveUp = orderIdx > 0
                        val canMoveDown = orderIdx in 0 until (allowedOrder.size - 1)
                        EnabledAllowlistRowCard(
                            row = row,
                            positionOneBased = index + 1,
                            totalEnabled = enabledFiltered.size,
                            isStartup = row.pkg == defaultStartupPkg,
                            canMoveUp = canMoveUp,
                            canMoveDown = canMoveDown,
                            onMoveUp = { persistOrder(moveAllowlistItem(allowedOrder, row.pkg, -1)) },
                            onMoveDown = { persistOrder(moveAllowlistItem(allowedOrder, row.pkg, +1)) },
                            onDisable = { persistOrder(allowedOrder.filterNot { it == row.pkg }) },
                            iconCache = iconCache,
                            pm = pm,
                        )
                    }
                }

                if (otherFiltered.isNotEmpty()) {
                    if (enabledFiltered.isNotEmpty()) {
                        item(key = "header_other") {
                            Text(
                                text = stringResource(R.string.allowlist_section_other, otherFiltered.size),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.Gray,
                                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                            )
                        }
                    }
                    items(otherFiltered, key = { "other_${it.pkg}" }) { row ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            LabeledSwitchRow(
                                checked = false,
                                onCheckedChange = { enabled ->
                                    if (enabled) {
                                        persistOrder(allowedOrder + row.pkg)
                                    }
                                },
                                title = row.label,
                                description = row.pkg,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                titleFontWeight = FontWeight.Medium,
                                titleColor = Color.White,
                                descriptionColor = Color.Gray,
                                leadingContent = {
                                    AllowlistAppIcon(
                                        pkg = row.pkg,
                                        iconCache = iconCache,
                                        loadIcon = { loadAllowlistIconPainter(pm, it) },
                                    )
                                    Spacer(Modifier.width(12.dp))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 顶部默认启动应用高亮卡片：展示当前默认启动应用并打开选择器弹窗。 */
@Suppress("FunctionNaming")
@Composable
private fun DefaultStartupAppCard(
    selectedLabel: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val valueText = selectedLabel ?: stringResource(R.string.allowlist_startup_none)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MIN_TOUCH_TARGET_DP.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.allowlist_startup_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (enabled) {
                    Text(
                        text = stringResource(R.string.allowlist_startup_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.allowlist_startup_change),
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) MaterialTheme.colorScheme.primary else Color.Gray,
            )
        }
    }
}

/** 默认启动应用选择器弹窗：列出「无」与当前全部已启用应用。 */
@Suppress("FunctionNaming")
@Composable
private fun DefaultStartupPickerDialog(
    enabledRows: List<AllowRow>,
    currentStartupPkg: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.allowlist_startup_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                LabeledRadioRow(
                    selected = currentStartupPkg == null,
                    onClick = { onSelect(null) },
                    label = stringResource(R.string.allowlist_startup_none),
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET_DP.dp),
                )
                for (row in enabledRows) {
                    LabeledRadioRow(
                        selected = currentStartupPkg == row.pkg,
                        onClick = { onSelect(row.pkg) },
                        label = row.label,
                        modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET_DP.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** 已启用应用行卡片：带序号、默认启动徽章、上/下移排序按钮（>=48dp 与 TalkBack 播报）及合并语义开关。 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun EnabledAllowlistRowCard(
    row: AllowRow,
    positionOneBased: Int,
    totalEnabled: Int,
    isStartup: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDisable: () -> Unit,
    iconCache: AllowlistIconCache<BitmapPainter>,
    pm: PackageManager,
) {
    val positionState = stringResource(R.string.allowlist_position_state_a11y, positionOneBased, totalEnabled)
    val moveUpDesc = stringResource(R.string.allowlist_move_up_a11y, row.label)
    val moveDownDesc = stringResource(R.string.allowlist_move_down_a11y, row.label)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .semantics { stateDescription = positionState },
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LabeledSwitchRow(
                checked = true,
                onCheckedChange = { checked ->
                    if (!checked) onDisable()
                },
                title = row.label,
                description = row.pkg,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
                titleFontWeight = FontWeight.Medium,
                titleColor = Color.White,
                descriptionColor = Color.Gray,
                leadingContent = {
                    Box(
                        modifier = Modifier
                            .size(ORDER_INDEX_BADGE_SIZE_DP.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = positionOneBased.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    AllowlistAppIcon(
                        pkg = row.pkg,
                        iconCache = iconCache,
                        loadIcon = { loadAllowlistIconPainter(pm, it) },
                    )
                    Spacer(Modifier.width(12.dp))
                },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isStartup) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.allowlist_startup_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else {
                    Text(
                        text = positionState,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray,
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = onMoveUp,
                    enabled = canMoveUp,
                    modifier = Modifier.size(MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = moveUpDesc,
                        tint = if (canMoveUp) Color.White else Color.DarkGray,
                    )
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = canMoveDown,
                    modifier = Modifier.size(MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = moveDownDesc,
                        tint = if (canMoveDown) Color.White else Color.DarkGray,
                    )
                }
            }
        }
    }
}

/** 白名单应用加载指示器：向屏幕阅读器声明本地化加载说明与 Polite 实时播报（WCAG 2.2 SC 1.1.1 / 4.1.3）。 */
@Suppress("FunctionNaming")
@Composable
internal fun AllowlistLoadingIndicator(modifier: Modifier = Modifier) {
    val loadingDesc = stringResource(R.string.allowlist_loading)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.semantics {
                contentDescription = loadingDesc
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

/**
 * 异步加载并渲染白名单应用图标。
 *
 * 首次组合同步读取 [iconCache]：命中缓存时首帧直接绘制，避免滚动回看时闪烁；
 * 未加载条目通过 [LaunchedEffect] 委托给 [AllowlistIconCache.getOrLoad] 在后台线程加载，
 * 离屏销毁时协程自动取消且不写入缺失哨兵。
 */
@Composable
@Suppress("FunctionNaming")
internal fun <T : Painter> AllowlistAppIcon(
    pkg: String,
    iconCache: AllowlistIconCache<T>,
    loadIcon: (String) -> T?,
) {
    val currentLoadIcon by rememberUpdatedState(loadIcon)
    val cachedLookup = remember(pkg, iconCache) { iconCache.lookup(pkg) }
    var painter by remember(pkg, iconCache) {
        mutableStateOf((cachedLookup as? AllowlistIconCache.LookupResult.Present)?.value)
    }

    LaunchedEffect(pkg, iconCache) {
        if (cachedLookup is AllowlistIconCache.LookupResult.NotLoaded) {
            painter = iconCache.getOrLoad(pkg) { currentLoadIcon(pkg) }
        }
    }

    val resolvedPainter = painter
    if (resolvedPainter != null) {
        // 使用 Image 保留原始彩色图标，避免 Material 3 Icon 默认单色着色
        Image(
            painter = resolvedPainter,
            contentDescription = null,
            modifier = Modifier
                .size(ALLOWLIST_ICON_SIZE_DP.dp)
                .testTag("$ALLOWLIST_ICON_IMAGE_TAG_PREFIX$pkg"),
        )
    } else {
        Icon(
            Icons.Default.Apps,
            contentDescription = null,
            tint = Color.Gray,
            modifier = Modifier
                .size(ALLOWLIST_ICON_SIZE_DP.dp)
                .testTag("$ALLOWLIST_ICON_FALLBACK_TAG_PREFIX$pkg"),
        )
    }
}

/** 在后台线程查询应用图标并光栅化为可复用的 [BitmapPainter]；包缺失或无图标时返回 null。 */
private fun loadAllowlistIconPainter(pm: PackageManager, pkg: String): BitmapPainter? {
    val icon = try {
        pm.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
    return icon?.let { drawable ->
        val bmp = IconRenderer.toBitmap(drawable, ALLOWLIST_ICON_SIZE_DP, rescale = false)
        BitmapPainter(bmp.asImageBitmap())
    }
}
