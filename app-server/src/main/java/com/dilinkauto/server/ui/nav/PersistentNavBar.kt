package com.dilinkauto.server.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarViewport
import com.dilinkauto.server.ui.InfoChip
import com.dilinkauto.server.ui.InfoChipColumn
import com.dilinkauto.server.ui.theme.NavBarBackgroundColor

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
 * 左 rail 自上而下渲染 Home/Back/Recent/[Input] + 分割线 + Eject；底部 bar 取逆序
 * （Eject + 分割线 + [Input]/Recent/Back/Home），保证设备旋转后每个键仍落在同一物理侧，
 * 同时将破坏性的断开键视觉隔离在导航栏末端。
 * [modifier] 承担各布局的尺寸（rail 用纵向 padding，bar 用 `weight(1f)`），
 * 按键集合本身只在一处定义。
 *
 * [connected] 只闸住新增的最近键（见 [NavBarLayout.isEnabled]）；其余按键维持
 * #152 之前的行为。
 */
@Composable
private fun NavEjectDivider(vertical: Boolean) {
    val dividerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    Box(
        modifier = if (vertical) {
            Modifier
                .width(1.dp)
                .height(32.dp)
                .background(dividerColor)
        } else {
            Modifier
                .width(40.dp)
                .height(1.dp)
                .background(dividerColor)
        }
    )
}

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
    modifier: Modifier = Modifier
) {
    for (action in NavBarLayout.actions(reverse, inputAvailable)) {
        val enabled = NavBarLayout.isEnabled(action, connected, inputAvailable)
        if (!reverse && action == NavAction.Eject) {
            NavEjectDivider(vertical = false)
        }
        when (action) {
            NavAction.Home -> NavActionButton(
                icon = Icons.Default.Home,
                label = stringResource(R.string.nav_home),
                onClick = onHome,
                enabled = enabled,
                compact = compact,
                modifier = modifier
            )
            NavAction.Back -> NavActionButton(
                icon = Icons.Default.ArrowBack,
                label = stringResource(R.string.nav_back),
                onClick = onBack,
                enabled = enabled,
                compact = compact,
                modifier = modifier
            )
            NavAction.Recent -> NavActionButton(
                icon = Icons.Default.History,
                label = stringResource(R.string.nav_recent),
                onClick = onRecent,
                enabled = enabled,
                compact = compact,
                modifier = modifier
            )
            NavAction.Eject -> NavActionButton(
                icon = Icons.Default.LinkOff,
                label = stringResource(R.string.nav_eject),
                onClick = onDisconnect,
                enabled = enabled,
                tint = MaterialTheme.colorScheme.error,
                compact = compact,
                modifier = modifier
            )
            NavAction.Input -> NavActionButton(
                icon = Icons.Default.Keyboard,
                label = stringResource(R.string.ime_input_button),
                onClick = onInput,
                enabled = enabled,
                tint = if (inputActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                compact = compact,
                modifier = modifier
            )
        }
        if (reverse && action == NavAction.Eject) {
            NavEjectDivider(vertical = true)
        }
    }
}

/**
 * @param chips 常驻信息 chip（时间 / 海拔 / 天气）。issue #54 起横屏由 [CarShell] 传入，
 *   与导航键同栏渲染；因为它在导航栏里，镜像页（`Screen.APP`）也不会被裁掉。
 *   保持默认空列表可让其它调用点维持原样。
 * @param connected 真正连上手机（`STREAMING`/`CONNECTED`）时为 true，用于闸住「最近」键。
 */
@Composable
fun PersistentNavBar(
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRecent: () -> Unit,
    onDisconnect: () -> Unit,
    connected: Boolean,
    modifier: Modifier = Modifier,
    chips: List<InfoChip> = emptyList(),
    inputAvailable: Boolean = false,
    inputActive: Boolean = false,
    onInput: () -> Unit = {}
) {
    val navBarDp = rememberNavBarSize()
    val compact = NavBarLayout.useCompactRailButtons(
        screenHeightDp = LocalConfiguration.current.screenHeightDp,
        inputAvailable = inputAvailable,
        hasClickableChip = chips.any { it.onClick != null },
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        // 有 chip 时 chip 与按键作为一个居中的整组，避免按键位置被顶到栏底后跳变。
        // 5 键 + 44dp 空调 chip 同现于 1280x800@2.4（333dp 高）时走紧凑态（2dp 间距 + 44dp 键高），
        // 总高 332dp ≤ 333dp，防止底部输入键被挤出屏幕外；其余场景维持 3dp 间距 + 48dp 键高。
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp, Alignment.CenterVertically),
        modifier = modifier
            .width(navBarDp)
            .fillMaxHeight()
            .background(NavBarBackgroundColor)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 2.dp, horizontal = 4.dp)
    ) {
        InfoChipColumn(
            chips = chips,
            modifier = if (compact) Modifier else Modifier.padding(bottom = 2.dp),
        )
        NavActionButtons(
            onBack = onBack, onHome = onHome, onRecent = onRecent,
            onDisconnect = onDisconnect, connected = connected,
            inputAvailable = inputAvailable,
            inputActive = inputActive,
            onInput = onInput,
            compact = compact,
        )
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
    onInput: () -> Unit = {}
) {
    val navBarDp = rememberNavBarSize()

    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(navBarDp)
            .background(NavBarBackgroundColor)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        // 底栏取逆序（Eject | [Input], Recent, Back, Home），旋转后与 rail 自上而下的顺序互为镜像；
        // weight(1f) 均分各键槽位，分割线把 Eject 孤立在最左槽位。
        NavActionButtons(
            onBack = onBack, onHome = onHome, onRecent = onRecent,
            onDisconnect = onDisconnect, connected = connected,
            inputAvailable = inputAvailable,
            inputActive = inputActive,
            onInput = onInput,
            reverse = true,
            modifier = Modifier.weight(1f)
        )
    }
}
