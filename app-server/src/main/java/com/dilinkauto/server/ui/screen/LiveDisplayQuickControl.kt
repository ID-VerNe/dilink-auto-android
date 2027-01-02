package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.DisplayWindowMode
import com.dilinkauto.protocol.LiveDisplayScalingMessage
import com.dilinkauto.protocol.SettingsFormat
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VideoConfig
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.AccessibleSurfaceButton
import com.dilinkauto.server.ui.theme.carColors
import kotlinx.coroutines.delay

/** 实时显示控制胶囊无交互后的自动收起延迟（ms）。 */
internal const val LIVE_DISPLAY_AUTO_COLLAPSE_MS = 5_000L

/** 单次 +/- 按钮调整 DPI 的步进值。 */
internal const val LIVE_DISPLAY_DPI_STEP = 20

/** 实时 DPI 调整安全下限。 */
internal const val LIVE_DISPLAY_DPI_MIN = VdDeployArgs.DPI_OVERRIDE_MIN

/** 实时 DPI 调整安全上限。 */
internal const val LIVE_DISPLAY_DPI_MAX = VdDeployArgs.DPI_OVERRIDE_MAX

/** 解析当前展示用的有效 DPI：优先采用会话实际生效值，其次用户启动设置，最后兜底默认值。 */
internal fun resolveDisplayDpi(
    effectiveVdDpi: Int,
    startupDpi: Int,
    fallbackDpi: Int = VideoConfig.VIRTUAL_DISPLAY_DPI,
): Int = when {
    effectiveVdDpi in LIVE_DISPLAY_DPI_MIN..LIVE_DISPLAY_DPI_MAX -> effectiveVdDpi
    startupDpi in LIVE_DISPLAY_DPI_MIN..LIVE_DISPLAY_DPI_MAX -> startupDpi
    else -> fallbackDpi.coerceIn(LIVE_DISPLAY_DPI_MIN, LIVE_DISPLAY_DPI_MAX)
}

/** 按步进增减 DPI 并夹紧至 `[120, min(480, maxSafeDpi)]` 安全区间。 */
internal fun stepLiveDpi(
    currentDpi: Int,
    delta: Int,
    maxSafeDpi: Int = LIVE_DISPLAY_DPI_MAX,
): Int {
    val upper = maxSafeDpi.takeIf { it in LIVE_DISPLAY_DPI_MIN..LIVE_DISPLAY_DPI_MAX }
        ?: LIVE_DISPLAY_DPI_MAX
    return (currentDpi + delta).coerceIn(LIVE_DISPLAY_DPI_MIN, upper)
}

/**
 * 镜像页右上角实时显示缩放/比例快捷控制宿主：
 * 独立收集手机能力位、有效 DPI、前台包名与竖屏包集合，避免污染 [CarShell] 根部重组；
 * 旧版手机未声明 `FEATURE_LIVE_DISPLAY_SCALING` 时自动隐藏，不留死入口。
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
internal fun LiveDisplayQuickControlHost(
    service: CarConnectionService,
    isConnected: Boolean,
    modifier: Modifier = Modifier,
) {
    val supported by service.phoneLiveDisplayScalingSupported.collectAsState()
    if (!isConnected || !supported) return

    val effectiveVdDpi by service.effectiveVdDpi.collectAsState()
    val effectiveVdSafeMaxDpi by service.effectiveVdSafeMaxDpi.collectAsState()
    val startupDpi by service.carPrefs.startupDpiFlow.collectAsState()
    val foregroundApp by service.foregroundApp.collectAsState()
    val portraitPackages by service.livePortraitPackages.collectAsState()

    var expanded by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(expanded, interactionTick) {
        if (expanded) {
            delay(LIVE_DISPLAY_AUTO_COLLAPSE_MS)
            expanded = false
        }
    }

    val currentDpi = resolveDisplayDpi(effectiveVdDpi, startupDpi)
    val upperDpi = effectiveVdSafeMaxDpi.takeIf { it in LIVE_DISPLAY_DPI_MIN..LIVE_DISPLAY_DPI_MAX }
        ?: LIVE_DISPLAY_DPI_MAX
    val isPortrait = foregroundApp != null && foregroundApp in portraitPackages
    val showAlert = LocalCarAlert.current
    val failedText = stringResource(R.string.live_display_update_failed)

    val applyScaling: (Int, DisplayWindowMode) -> Unit = { dpi, mode ->
        interactionTick += 1
        val delivered = service.applyLiveDisplayScaling(
            dpi = dpi,
            windowMode = mode,
            packageName = foregroundApp,
        )
        if (!delivered) {
            showAlert(failedText)
        }
    }

    LiveDisplayQuickControlPill(
        expanded = expanded,
        currentDpi = currentDpi,
        canDecreaseDpi = currentDpi > LIVE_DISPLAY_DPI_MIN,
        canIncreaseDpi = currentDpi < upperDpi,
        isPortrait = isPortrait,
        onExpand = {
            interactionTick += 1
            expanded = true
        },
        onCollapse = { expanded = false },
        onSelectFullscreen = {
            applyScaling(LiveDisplayScalingMessage.DPI_UNCHANGED, DisplayWindowMode.FULLSCREEN)
        },
        onSelectPortrait = {
            applyScaling(LiveDisplayScalingMessage.DPI_UNCHANGED, DisplayWindowMode.ADAPTIVE_PORTRAIT)
        },
        onDecreaseDpi = {
            val next = stepLiveDpi(currentDpi, -LIVE_DISPLAY_DPI_STEP, upperDpi)
            service.carPrefs.startupDpi = next
            applyScaling(next, DisplayWindowMode.UNCHANGED)
        },
        onIncreaseDpi = {
            val next = stepLiveDpi(currentDpi, LIVE_DISPLAY_DPI_STEP, upperDpi)
            service.carPrefs.startupDpi = next
            applyScaling(next, DisplayWindowMode.UNCHANGED)
        },
        onResetAutoDpi = {
            service.carPrefs.startupDpi = SettingsFormat.DPI_AUTO
            applyScaling(LiveDisplayScalingMessage.DPI_AUTO, DisplayWindowMode.UNCHANGED)
        },
        modifier = modifier,
    )
}

/**
 * 折叠/展开两态悬浮显示控制胶囊：
 * - 折叠态：图标 +「Display」紧凑胶囊（>=48dp 触控高度）；
 * - 展开态：左侧 Fullscreen / Portrait 分段切换 + 分隔线 + 右侧 `-` / `XXX DPI` / `+` / `Auto` / `X`。
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun LiveDisplayQuickControlPill(
    expanded: Boolean,
    currentDpi: Int,
    canDecreaseDpi: Boolean,
    canIncreaseDpi: Boolean,
    isPortrait: Boolean,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onSelectFullscreen: () -> Unit,
    onSelectPortrait: () -> Unit,
    onDecreaseDpi: () -> Unit,
    onIncreaseDpi: () -> Unit,
    onResetAutoDpi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(24.dp)
    val surfaceColor = MaterialTheme.carColors.navBarBackground.copy(alpha = 0.90f)
    val borderColor = MaterialTheme.carColors.outlineBorder

    if (!expanded) {
        val expandDesc = stringResource(R.string.live_display_pill_expand_desc)
        AccessibleSurfaceButton(
            onClick = onExpand,
            modifier = modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = expandDesc },
            shape = pillShape,
            color = surfaceColor,
            border = BorderStroke(1.dp, borderColor),
            shadowElevation = 4.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.live_display_pill_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
        return
    }

    val selectedDesc = stringResource(R.string.live_display_mode_selected)
    Surface(
        modifier = modifier.heightIn(min = 48.dp),
        shape = pillShape,
        color = surfaceColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 左侧分段切换：Fullscreen / Portrait
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AspectSegmentButton(
                    label = stringResource(R.string.live_display_mode_fullscreen),
                    selected = !isPortrait,
                    selectedStateDesc = selectedDesc,
                    onClick = onSelectFullscreen,
                )
                AspectSegmentButton(
                    label = stringResource(R.string.live_display_mode_portrait),
                    selected = isPortrait,
                    selectedStateDesc = selectedDesc,
                    onClick = onSelectPortrait,
                )
            }

            // 视觉分隔线
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(24.dp)
                    .background(borderColor),
            )

            // 右侧 DPI 步进与自动重置控件
            IconButton(
                onClick = onDecreaseDpi,
                enabled = canDecreaseDpi,
                modifier = Modifier.requiredSize(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = stringResource(R.string.live_display_dpi_decrease),
                    tint = if (canDecreaseDpi) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            Text(
                text = stringResource(R.string.live_display_dpi_value, currentDpi),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )

            IconButton(
                onClick = onIncreaseDpi,
                enabled = canIncreaseDpi,
                modifier = Modifier.requiredSize(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.live_display_dpi_increase),
                    tint = if (canIncreaseDpi) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            val autoDesc = stringResource(R.string.live_display_dpi_auto_desc)
            AccessibleSurfaceButton(
                onClick = onResetAutoDpi,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = autoDesc },
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.live_display_dpi_auto),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }

            IconButton(
                onClick = onCollapse,
                modifier = Modifier.requiredSize(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.live_display_pill_collapse_desc),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AspectSegmentButton(
    label: String,
    selected: Boolean,
    selectedStateDesc: String,
    onClick: () -> Unit,
) {
    AccessibleSurfaceButton(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics {
                if (selected) {
                    stateDescription = selectedStateDesc
                }
            },
        shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}
