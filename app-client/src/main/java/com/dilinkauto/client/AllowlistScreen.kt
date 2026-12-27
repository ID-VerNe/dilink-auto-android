package com.dilinkauto.client

import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.service.AllowlistRepository
import com.dilinkauto.client.service.ConnectionService
import com.dilinkauto.client.service.LauncherApps
import com.dilinkauto.client.ui.LabeledSwitchRow
import com.dilinkauto.client.ui.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 搜索无匹配播报防抖间隔，避免每敲一个字符都触发屏幕阅读器播报。 */
private const val SEARCH_EMPTY_DEBOUNCE_MS = 400L

/** 白名单列表项图标边长（dp / px 光栅化基准）。 */
private const val ALLOWLIST_ICON_SIZE_DP = 28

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
 * Phone-side picker for which apps the car is allowed to show. The selection lives
 * in SharedPreferences (`dilinkauto_allowlist` / `allowed_packages`) and is read by
 * [ConnectionService.sendAppList] to filter the wire payload before it reaches the car.
 *
 * Toggling a row writes the prefs and fires [ConnectionService.ACTION_ALLOWLIST_UPDATED]
 * so the running service re-sends the list immediately — the car grid updates live.
 */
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
    var allowed by remember { mutableStateOf(allowlistRepo.getAllowedPackages() ?: emptySet()) }
    var query by rememberSaveable { mutableStateOf("") }

    fun persist(next: Set<String>) {
        allowed = next
        allowlistRepo.saveAllowedPackages(next)
    }

    val filtered = remember(apps, query) {
        filterAllowlistRows(apps, query)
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
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "desc") {
                Text(stringResource(R.string.allowlist_desc), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Spacer(Modifier.height(8.dp))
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
                                // Without a name TalkBack announces only "button", leaving
                                // the purpose unreachable for screen-reader users (UX-04).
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
                Spacer(Modifier.height(8.dp))
            }

            item(key = "actions") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { persist(apps.map { it.pkg }.toSet()) },
                        enabled = !isLoading,
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(stringResource(R.string.allowlist_select_all)) }
                    OutlinedButton(
                        onClick = { persist(emptySet()) },
                        enabled = !isLoading,
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(stringResource(R.string.allowlist_deselect_all)) }
                }
            }

            if (!isLoading) {
                item(key = "counters") {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(
                            "${allowed.size} / ${apps.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        if (allowed.isEmpty()) {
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
            }

            if (isLoading) {
                item(key = "loading") {
                    AllowlistLoadingIndicator()
                }
            } else {
                if (filtered.isEmpty() && query.isNotBlank()) {
                    // Say why the list is empty and offer the way out (audit UX-09):
                    // a blank list reads as "still loading".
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
                }
                items(filtered, key = { it.pkg }) { row ->
                    val checked = row.pkg in allowed
                    Card(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        LabeledSwitchRow(
                            checked = checked,
                            onCheckedChange = {
                                val next = if (it) allowed + row.pkg else allowed - row.pkg
                                persist(next)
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
