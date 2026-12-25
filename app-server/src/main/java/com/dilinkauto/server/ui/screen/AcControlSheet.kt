package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.server.R
import com.dilinkauto.server.service.AcControlState
import com.dilinkauto.server.service.AcUiState
import com.dilinkauto.server.service.AcWindMode
import kotlinx.coroutines.delay

/** 空调温度与风量播报防抖间隔，避免连按步进或高频轮询造成 TalkBack 语音排队。 */
private const val AC_READOUT_DEBOUNCE_MS = 400L

/**
 * 空调就地设置块（issue #278-PA 温度档 + #278-PB 全量控制）。
 *
 * 盖在镜像画面上层的弹出块，弹层模式沿用 [AppInfoDialog] 的 `AlertDialog` +
 * `onDismissRequest`（点块外任意处关闭，车机惯例路径，不做额外关闭按钮）。
 *
 * PB 覆盖：开/关、温度 ±、风量 ±（0–7）、出风方向循环（7 种）、内外循环、通风、A/C。
 * 写链路全部是「乐观更新 → 写 → 回读确认 → 失败回滚 + toast」（见 AcSettingsProvider）。
 *
 * 布局（Nielsen #5/#8）：
 * - 状态概览：`28℃ · 开启` + 开/关按钮；
 * - 温度行：`− 28° +`，到 33/17 置灰；
 * - 风量行：`风量 − 3 +`，到 7/0 置灰；
 * - 出风 / 循环、通风 / A-C 两行胶囊按钮，点一次切下一个状态；
 * - 小项读不到（null）时按钮置灰 + `--`，不留死入口。
 */
@Composable
internal fun AcControlSheet(
    state: AcUiState?,
    onStepTemp: (Int) -> Unit,
    onStepWind: (Int) -> Unit,
    onCycleWindMode: () -> Unit,
    onToggleCycle: () -> Unit,
    onToggleVentilation: () -> Unit,
    onToggleCompressor: () -> Unit,
    onTogglePower: () -> Unit,
    onDismiss: () -> Unit,
) {
    val temperature = state?.temperatureC
    val started = state?.started
    val wind = state?.windLevel
    val windMode = AcWindMode.from(state?.windMode)
    val cycleMode = state?.cycleMode

    var announcedTemp by remember { mutableStateOf(temperature) }
    LaunchedEffect(temperature) {
        delay(AC_READOUT_DEBOUNCE_MS)
        announcedTemp = temperature
    }

    var announcedWind by remember { mutableStateOf(wind) }
    LaunchedEffect(wind) {
        delay(AC_READOUT_DEBOUNCE_MS)
        announcedWind = wind
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.ac_title),
                color = Color.White,
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // 状态概览 + 开/关。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            temperature?.let { AcControlState.formatChipTemp(it) } ?: "--",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineMedium
                        )
                        when (started) {
                            true -> Text(
                                stringResource(R.string.ac_state_on),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            false -> Text(
                                stringResource(R.string.ac_state_off),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            else -> {}
                        }
                    }
                    AcActionButton(
                        label = stringResource(
                            if (started == true) R.string.ac_action_turn_off else R.string.ac_action_turn_on
                        ),
                        enabled = started != null,
                        onClick = onTogglePower,
                        modifier = Modifier.width(96.dp),
                    )
                }

                // 温度行：− / 当前值 / +（边界置灰：约束优于报错）。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AcStepButton(
                        label = "−",
                        description = stringResource(R.string.ac_temp_down),
                        enabled = temperature != null && AcControlState.canStepDown(temperature),
                        onClick = { onStepTemp(-1) }
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(width = 96.dp, height = 56.dp)
                    ) {
                        val announcedTempText = announcedTemp?.let { AcControlState.formatChipTemp(it) } ?: "--"
                        Text(
                            text = temperature?.let { AcControlState.formatChipTemp(it) } ?: "--",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontFeatureSettings = "tnum"
                            ),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.clearAndSetSemantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = announcedTempText
                            }
                        )
                    }
                    AcStepButton(
                        label = "+",
                        description = stringResource(R.string.ac_temp_up),
                        enabled = temperature != null && AcControlState.canStepUp(temperature),
                        onClick = { onStepTemp(+1) }
                    )
                }

                // 风量行：− / 档位 / +（0–7）。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.ac_wind_level),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    AcStepButton(
                        label = "−",
                        description = stringResource(R.string.ac_wind_down),
                        enabled = wind != null && AcControlState.canWindDown(wind),
                        onClick = { onStepWind(-1) }
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(width = 56.dp, height = 56.dp)
                    ) {
                        val windLabel = stringResource(R.string.ac_wind_level)
                        val announcedWindText = "$windLabel ${announcedWind?.toString() ?: "--"}"
                        Text(
                            text = wind?.toString() ?: "--",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFeatureSettings = "tnum"
                            ),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.clearAndSetSemantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = announcedWindText
                            }
                        )
                    }
                    AcStepButton(
                        label = "+",
                        description = stringResource(R.string.ac_wind_up),
                        enabled = wind != null && AcControlState.canWindUp(wind),
                        onClick = { onStepWind(+1) }
                    )
                }

                // 出风方向 / 内外循环。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AcActionButton(
                        label = stringResource(R.string.ac_wind_mode) + " · " + windModeText(windMode),
                        enabled = windMode != null,
                        onClick = onCycleWindMode,
                        modifier = Modifier.weight(1f)
                    )
                    AcActionButton(
                        label = stringResource(R.string.ac_cycle) + " · " + cycleText(cycleMode),
                        enabled = cycleMode != null,
                        onClick = onToggleCycle,
                        modifier = Modifier.weight(1f)
                    )
                }

                // 通风 / A-C 压缩机。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AcActionButton(
                        label = stringResource(R.string.ac_ventilation) + " · " + onOffText(state?.ventilation),
                        enabled = state?.ventilation != null,
                        onClick = onToggleVentilation,
                        modifier = Modifier.weight(1f)
                    )
                    AcActionButton(
                        label = stringResource(R.string.ac_compressor) + " · " + onOffText(state?.compressor),
                        enabled = state?.compressor != null,
                        onClick = onToggleCompressor,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {},
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = Color.White,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 出风方向本地化文本（7 种标准模式，见 [AcWindMode]）。 */
@Composable
private fun windModeText(mode: AcWindMode?): String = when (mode) {
    AcWindMode.FACE -> stringResource(R.string.ac_wind_mode_face)
    AcWindMode.FACE_FOOT -> stringResource(R.string.ac_wind_mode_face_foot)
    AcWindMode.FOOT -> stringResource(R.string.ac_wind_mode_foot)
    AcWindMode.FOOT_DEFROST -> stringResource(R.string.ac_wind_mode_foot_defrost)
    AcWindMode.DEFROST -> stringResource(R.string.ac_wind_mode_defrost)
    AcWindMode.FACE_FOOT_DEFROST -> stringResource(R.string.ac_wind_mode_face_foot_defrost)
    AcWindMode.FACE_DEFROST -> stringResource(R.string.ac_wind_mode_face_defrost)
    null -> "--"
}

/** 内外循环本地化文本。 */
@Composable
private fun cycleText(cycleMode: Int?): String = when (cycleMode) {
    AcControlState.CYCLE_IN -> stringResource(R.string.ac_cycle_inner)
    AcControlState.CYCLE_OUT -> stringResource(R.string.ac_cycle_outer)
    else -> "--"
}

/** 开关类子项的统一文本。 */
@Composable
private fun onOffText(value: Boolean?): String = when (value) {
    true -> stringResource(R.string.ac_state_on)
    false -> stringResource(R.string.ac_state_off)
    null -> "--"
}

/**
 * 步进按钮：56dp 圆形触控目标（≥48dp 无障碍下限，驾驶场景盲操作），
 * 边界置灰不响应点击。
 */
@Composable
private fun AcStepButton(
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                else Color.Transparent
            )
            .border(
                1.dp,
                Color.White.copy(alpha = if (enabled) 0.5f else 0.2f),
                CircleShape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description }
    ) {
        Text(
            label,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.38f),
            fontSize = 28.sp,
            textAlign = TextAlign.Center
        )
    }
}

/** 胶囊动作按钮（开/关、出风、循环、通风、A/C）：48dp 高，禁用时置灰。 */
@Composable
private fun AcActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(
                if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                else Color.Transparent
            )
            .border(
                1.dp,
                Color.White.copy(alpha = if (enabled) 0.5f else 0.2f),
                RoundedCornerShape(24.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(
            label,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.38f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
