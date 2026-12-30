package com.dilinkauto.server.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarViewport
import com.dilinkauto.server.ui.InfoChipColumn
import com.dilinkauto.server.ui.InfoChipList
import com.dilinkauto.server.ui.InfoChipMetrics
import com.dilinkauto.server.ui.theme.carColors

/** 左侧导航栏紧凑态信号，由 [PersistentNavBar] 注入给 `infoContent` 叶子槽位。 */
internal val LocalRailCompact = compositionLocalOf { false }

/**
 * 常驻导航栏 —— 串流期间始终可见。
 *
 * 横屏为左侧 rail，竖屏为底部 bar；两种布局渲染同一组动作：主页、返回、
 * 最近应用（issue #152-PA）与断开（Eject）。栏宽按 H.264 编码器所需的
 * 均匀视口计算。
 *
 * [rememberNavBarSize] 与 [NavActionButtons] 在两种布局间复用，保证旋转时导航栏
 * 几何尺寸与按键集合保持同步；动作集合 / 顺序 / 可用性本身收在 [NavBarLayout]，
 * 以便脱离 Compose 在 JVM 单测里钉死。
 */

/** 按当前屏幕宽度计算导航栏尺寸（dp）。 */
@Composable
private fun rememberNavBarSize(): Dp {
    val density = LocalDensity.current
    val screenWidthPx = LocalConfiguration.current.screenWidthDp.let {
        (it * density.density).toInt()
    }
    val navBarPx = CarViewport.navBarWidthPx(density.density, screenWidthPx)
    return with(density) { navBarPx.toDp() }
}

/**
 * 两种布局共用的导航动作（审计 R3-DRY-16，issue #152-PA）。
 *
 * 左 rail 自上而下渲染 Home/Back/Recent/Eject；底部 bar 取逆序
 * （Eject/Recent/Back/Home），保证设备旋转后每个键仍落在同一物理侧。issue #341
 * 在 rail 顺序末尾追加可选的输入键：横屏位于左 rail 底部，竖屏位于底栏最左槽位。
 * [modifier] 承担各布局的尺寸（rail 用纵向 padding，bar 用 `weight(1f)`），
 * 按键集合本身只在一处定义。
 *
 * [connected] 只闸住新增的最近键（见 [NavBarLayout.isEnabled]）；其余按键维持
 * #152 之前的行为。
 */
@Composable
private fun NavActionButtons(
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    connected: Boolean,
    inputAvailable: Boolean = false,
    inputActive: Boolean = false,
    onInput: () -> Unit = {},
    reverse: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    for (action in NavBarLayout.actions(reverse, inputAvailable)) {
        val enabled = NavBarLayout.isEnabled(action, connected, inputAvailable)
        when (action) {
            NavAction.Home -> NavActionButton(
                icon = Icons.Default.Home,
                label = stringResource(R.string.nav_home),
                onClick = onHome,
                enabled = enabled,
                compact = compact,
                modifier = modifier,
            )
            NavAction.Back -> NavActionButton(
                icon = Icons.Default.ArrowBack,
                label = stringResource(R.string.nav_back),
                onClick = onBack,
                enabled = enabled,
                compact = compact,
                modifier = modifier,
            )
            NavAction.Recent -> NavActionButton(
                icon = Icons.Default.History,
                label = stringResource(R.string.nav_recent),
                onClick = onRecent,
                enabled = enabled,
                compact = compact,
                modifier = modifier,
            )
            NavAction.Eject -> NavActionButton(
                icon = Icons.Default.LinkOff,
                label = stringResource(R.string.nav_eject),
                onClick = onDisconnect,
                enabled = enabled,
                tint = MaterialTheme.colorScheme.error,
                compact = compact,
                modifier = modifier,
            )
            NavAction.Input -> NavActionButton(
                icon = Icons.Default.Keyboard,
                label = stringResource(R.string.ime_input_button),
                onClick = onInput,
                enabled = enabled,
                checked = inputActive,
                active = inputActive,
                compact = compact,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun DockShortcutButtons(
    shortcuts: List<DockAppShortcut>,
    connected: Boolean,
    onAppShortcutClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = NavBarLayout.isShortcutEnabled(connected)
    for (shortcut in shortcuts) {
        DockShortcutButton(
            shortcut = shortcut,
            onClick = { onAppShortcutClick(shortcut.packageName) },
            enabled = enabled,
            modifier = modifier,
        )
    }
}

/**
 * @param chips 常驻信息 chip（时间 / 海拔 / 天气）。issue #54 起横屏由 [CarShell] 传入，
 *   与导航键同栏渲染；因为它在导航栏里，镜像页（`Screen.APP`）也不会被裁掉。
 *   保持默认空列表可让其它调用点维持原样。
 * @param connected 真正连上手机（`STREAMING`/`CONNECTED`）时为 true，用于闸住「最近」键与应用快捷入口。
 * @param appShortcuts 置顶与最近启动的应用快捷入口候选列表（最多 3 个），栏内按可用高度自适应裁剪。
 * @param onAppShortcutClick 点击应用快捷入口时的启动回调。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun PersistentNavBar(
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    connected: Boolean,
    modifier: Modifier = Modifier,
    chips: InfoChipList = InfoChipList.Empty,
    chipMetrics: InfoChipMetrics? = null,
    inputAvailable: Boolean = false,
    inputActive: Boolean = false,
    onInput: () -> Unit = {},
    appShortcuts: List<DockAppShortcut> = emptyList(),
    onAppShortcutClick: (String) -> Unit = {},
    infoContent: (@Composable () -> Unit)? = null,
) {
    val navBarDp = rememberNavBarSize()
    val effectiveChipMetrics = chipMetrics ?: InfoChipMetrics.from(chips)

    BoxWithConstraints(
        modifier = modifier
            .width(navBarDp)
            .fillMaxHeight()
            .background(MaterialTheme.carColors.navBarBackground)
            .padding(vertical = 2.dp, horizontal = 4.dp),
    ) {
        val availableHeightDp = maxHeight.value.toInt()
        val compact = NavBarLayout.useCompactRailButtons(
            screenHeightDp = availableHeightDp,
            inputAvailable = inputAvailable,
            clickableChipCount = effectiveChipMetrics.clickableChipCount,
        )
        val maxSlots = NavBarLayout.maxRailShortcutSlots(
            availableHeightDp = availableHeightDp,
            plainChipCount = effectiveChipMetrics.plainChipCount,
            clickableChipCount = effectiveChipMetrics.clickableChipCount,
            inputAvailable = inputAvailable,
        )
        val visibleShortcuts = appShortcuts.take(maxSlots)

        CompositionLocalProvider(LocalRailCompact provides compact) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                // 有 chip 时 chip 与按键作为一个居中的整组，避免按键位置被顶到栏底后跳变。
                // 外层 BoxWithConstraints 已提供上下 2dp（合计 4dp）内边距，内层不再重复叠加。
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp, Alignment.CenterVertically),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (infoContent != null) {
                    infoContent()
                } else {
                    InfoChipColumn(
                        chips = chips,
                        compact = compact,
                        modifier = if (compact) Modifier else Modifier.padding(bottom = 2.dp),
                    )
                }
                NavActionButtons(
                    onBack = onBack, onHome = onHome, onRecent = onRecent,
                    onDisconnect = onDisconnect, connected = connected,
                    inputAvailable = inputAvailable,
                    inputActive = inputActive,
                    onInput = onInput,
                    compact = compact,
                )
                DockShortcutButtons(
                    shortcuts = visibleShortcuts,
                    connected = connected,
                    onAppShortcutClick = onAppShortcutClick,
                )
            }
        }
    }
}

@Composable
fun PersistentBottomNavBar(
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    connected: Boolean,
    modifier: Modifier = Modifier,
    inputAvailable: Boolean = false,
    inputActive: Boolean = false,
    onInput: () -> Unit = {},
    appShortcuts: List<DockAppShortcut> = emptyList(),
    onAppShortcutClick: (String) -> Unit = {},
) {
    val navBarDp = rememberNavBarSize()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(navBarDp)
            .background(MaterialTheme.carColors.navBarBackground)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        val maxSlots = NavBarLayout.maxBottomBarShortcutSlots(
            availableWidthDp = maxWidth.value.toInt(),
            inputAvailable = inputAvailable,
        )
        // 与左栏旋转镜像约定一致：横屏位于栏底的快捷入口在竖屏底栏落于物理左侧并取逆序。
        val visibleShortcuts = appShortcuts.take(maxSlots).reversed()

        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            DockShortcutButtons(
                shortcuts = visibleShortcuts,
                connected = connected,
                onAppShortcutClick = onAppShortcutClick,
                modifier = Modifier.weight(1f),
            )
            // 底栏取逆序（Eject, Recent, Back, Home），旋转后与 rail 自上而下的顺序互为镜像；
            // weight(1f) 均分各键槽位。issue #341：输入键逆序后位于最左槽位（物理左侧）。
            NavActionButtons(
                onBack = onBack, onHome = onHome, onRecent = onRecent,
                onDisconnect = onDisconnect, connected = connected,
                inputAvailable = inputAvailable,
                inputActive = inputActive,
                onInput = onInput,
                reverse = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
