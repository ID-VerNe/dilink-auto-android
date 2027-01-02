package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dilinkauto.server.R
import com.dilinkauto.server.service.AcControlState
import com.dilinkauto.server.service.AcUiState
import com.dilinkauto.server.service.AcWindMode
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.adaptiveMinSize
import com.dilinkauto.server.ui.theme.carColors
import kotlinx.coroutines.delay

/** 空调温度与风量播报防抖间隔，避免连按步进或高频轮询造成 TalkBack 语音排队。 */
private const val AC_READOUT_DEBOUNCE_MS = 400L

/**
 * 空调弹窗的胶囊按钮视觉态（供 JVM 单测直接钉死三种状态区分）。
 */
internal enum class AcActionVisualState {
    ACTIVE,
    INACTIVE,
    DISABLED,
}

/**
 * 空调弹窗的紧凑布局与状态映射纯函数（供 JVM 单测在无 Compose 运行时下验证）。
 */
internal object AcControlLayout {
    /** 横屏双列布局宽度阈值（dp）：1280×800@2.4 为 533dp ≥ 480dp，走双列。 */
    const val TWO_COLUMN_MIN_WIDTH_DP = 480

    /** 车机横屏目标视口宽度（dp）：1280×800@2.4 = 533dp。 */
    const val TARGET_LANDSCAPE_VIEWPORT_WIDTH_DP = 533

    /** 车机横屏目标视口高度（dp）：1280×800@2.4 = 333dp。 */
    const val TARGET_LANDSCAPE_VIEWPORT_HEIGHT_DP = 333

    const val DIALOG_WIDTH_FRACTION = 0.92f
    const val DIALOG_MAX_WIDTH_DP = 640
    const val DIALOG_HORIZONTAL_PADDING_DP = 16
    const val DIALOG_VERTICAL_PADDING_DP = 14
    const val TWO_COLUMN_GAP_DP = 16
    const val LEFT_COLUMN_WEIGHT = 0.46f
    const val RIGHT_COLUMN_WEIGHT = 0.54f
    const val HEADER_HEIGHT_DP = 48
    const val HEADER_DIVIDER_GAP_DP = 8
    const val DIVIDER_HEIGHT_DP = 1
    const val ACTION_BUTTON_HEIGHT_DP = 48
    const val ACTION_ROW_GAP_DP = 10
    const val CLOSE_BUTTON_SIZE_DP = 48
    const val STEP_BUTTON_SIZE_DP = 48
    const val STEP_CARD_HORIZONTAL_PADDING_DP = 10
    const val STEP_CARD_VERTICAL_PADDING_DP = 6
    const val STEP_COLUMN_GAP_DP = 12
    const val WIND_LABEL_HEIGHT_DP = 20
    const val WIND_LABEL_STEPPER_GAP_DP = 4
    const val WIND_READOUT_MIN_WIDTH_DP = 28
    const val WIND_STEPPER_GAP_DP = 8

    fun isTwoColumn(screenWidthDp: Int): Boolean = screenWidthDp >= TWO_COLUMN_MIN_WIDTH_DP

    /** 计算当前视口宽度下弹窗实际宽度（dp），与 `fillMaxWidth(0.92f).widthIn(max = 640.dp)` 对齐。 */
    fun dialogWidthDp(screenWidthDp: Int): Float =
        minOf(screenWidthDp * DIALOG_WIDTH_FRACTION, DIALOG_MAX_WIDTH_DP.toFloat())

    /** 计算双列模式下左列步进卡片的内部可用宽度（dp）。 */
    fun leftColumnInnerWidthDp(screenWidthDp: Int): Float {
        val bodyWidth = dialogWidthDp(screenWidthDp) -
            DIALOG_HORIZONTAL_PADDING_DP * 2 -
            TWO_COLUMN_GAP_DP
        return bodyWidth * LEFT_COLUMN_WEIGHT - STEP_CARD_HORIZONTAL_PADDING_DP * 2
    }

    /** 风量步进控件（− / 档位读数 / +）所需的最小水平宽度（dp）。 */
    fun minWindStepperWidthDp(): Int =
        STEP_BUTTON_SIZE_DP * 2 + WIND_READOUT_MIN_WIDTH_DP + WIND_STEPPER_GAP_DP * 2

    /** 验证双列模式下风量步进器在卡片内不发生水平裁切。 */
    fun windStepperFitsInTwoColumn(screenWidthDp: Int): Boolean =
        isTwoColumn(screenWidthDp) && leftColumnInnerWidthDp(screenWidthDp) >= minWindStepperWidthDp()

    /** 估算横屏双列模式下的弹窗总高度（dp），确保完整落在 333dp 视口内不裁切。 */
    fun estimatedLandscapeHeightDp(): Int {
        val tempCardHeight = STEP_BUTTON_SIZE_DP + STEP_CARD_VERTICAL_PADDING_DP * 2
        val windCardHeight = WIND_LABEL_HEIGHT_DP +
            WIND_LABEL_STEPPER_GAP_DP +
            STEP_BUTTON_SIZE_DP +
            STEP_CARD_VERTICAL_PADDING_DP * 2
        val leftColumnHeight = tempCardHeight + STEP_COLUMN_GAP_DP + windCardHeight
        val rightColumnHeight = ACTION_BUTTON_HEIGHT_DP * 3 + ACTION_ROW_GAP_DP * 2
        val bodyHeight = maxOf(leftColumnHeight, rightColumnHeight)
        return DIALOG_VERTICAL_PADDING_DP * 2 +
            HEADER_HEIGHT_DP +
            HEADER_DIVIDER_GAP_DP * 2 +
            DIVIDER_HEIGHT_DP +
            bodyHeight
    }

    /** 根据可用性与激活态判定胶囊按钮的视觉分支。 */
    fun actionVisualState(enabled: Boolean, active: Boolean): AcActionVisualState = when {
        !enabled -> AcActionVisualState.DISABLED
        active -> AcActionVisualState.ACTIVE
        else -> AcActionVisualState.INACTIVE
    }
}

/**
 * 空调就地设置块（issue #278-PA 温度档 + #278-PB 全量控制）。
 *
 * 盖在镜像画面上层的紧凑自定义 `Dialog`（`usePlatformDefaultWidth = false` +
 * `onDismissRequest` 点块外关闭，保留车机惯例路径）。
 *
 * PB 覆盖：开/关、温度 ±、风量 ±（0–7）、出风方向循环（7 种）、内外循环、通风、A/C。
 * 写链路全部是「乐观更新 → 写 → 回读确认 → 失败回滚 + toast」（见 AcSettingsProvider）。
 *
 * 布局：
 * - 顶栏：`AC 24° 开启` + 开/关按钮；
 * - 宽屏（≥480dp）双列：左列温度/风量步进，右列出风/循环/通风+A-C 胶囊，总高约 257dp，
 *   适配 1280×800@2.4（333dp 高）车机屏不裁切；
 * - 窄屏（<480dp）单列，外层 `verticalScroll` 兜底竖屏与大字号不裁切；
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
    val isTwoColumn = AcControlLayout.isTwoColumn(LocalConfiguration.current.screenWidthDp)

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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
            modifier = Modifier
                .fillMaxWidth(AcControlLayout.DIALOG_WIDTH_FRACTION)
                .widthIn(max = AcControlLayout.DIALOG_MAX_WIDTH_DP.dp)
                .padding(vertical = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = AcControlLayout.DIALOG_HORIZONTAL_PADDING_DP.dp,
                        vertical = AcControlLayout.DIALOG_VERTICAL_PADDING_DP.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(AcControlLayout.HEADER_DIVIDER_GAP_DP.dp),
            ) {
                // 顶栏：标题 + 温度状态 + 电源开关 + 关闭按钮。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ScreenTitle(
                            text = stringResource(R.string.ac_title),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        )
                        Text(
                            text = temperature?.let { AcControlState.formatChipTemp(it) } ?: "--",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        when (started) {
                            true -> Text(
                                text = stringResource(R.string.ac_state_on),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            false -> Text(
                                text = stringResource(R.string.ac_state_off),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            else -> {}
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AcActionButton(
                            label = stringResource(
                                if (started == true) R.string.ac_action_turn_off else R.string.ac_action_turn_on,
                            ),
                            enabled = started != null,
                            active = started == true,
                            onClick = onTogglePower,
                            checked = started,
                            modifier = Modifier.widthIn(min = 96.dp),
                        )
                        AcCloseButton(
                            description = stringResource(R.string.ac_action_close),
                            onClick = onDismiss,
                        )
                    }
                }

                Divider(color = MaterialTheme.carColors.divider)

                if (isTwoColumn) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AcControlLayout.TWO_COLUMN_GAP_DP.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AcSteppersColumn(
                            temperature = temperature,
                            wind = wind,
                            announcedTemp = announcedTemp,
                            announcedWind = announcedWind,
                            onStepTemp = onStepTemp,
                            onStepWind = onStepWind,
                            modifier = Modifier.weight(AcControlLayout.LEFT_COLUMN_WEIGHT),
                        )
                        AcModesColumn(
                            state = state,
                            onCycleWindMode = onCycleWindMode,
                            onToggleCycle = onToggleCycle,
                            onToggleVentilation = onToggleVentilation,
                            onToggleCompressor = onToggleCompressor,
                            modifier = Modifier.weight(AcControlLayout.RIGHT_COLUMN_WEIGHT),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        AcSteppersColumn(
                            temperature = temperature,
                            wind = wind,
                            announcedTemp = announcedTemp,
                            announcedWind = announcedWind,
                            onStepTemp = onStepTemp,
                            onStepWind = onStepWind,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AcModesColumn(
                            state = state,
                            onCycleWindMode = onCycleWindMode,
                            onToggleCycle = onToggleCycle,
                            onToggleVentilation = onToggleVentilation,
                            onToggleCompressor = onToggleCompressor,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/** 温度 + 风量步进区（横屏左列 / 竖屏上半区）。 */
@Composable
private fun AcSteppersColumn(
    temperature: Int?,
    wind: Int?,
    announcedTemp: Int?,
    announcedWind: Int?,
    onStepTemp: (Int) -> Unit,
    onStepWind: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(AcControlLayout.STEP_COLUMN_GAP_DP.dp),
    ) {
        // 温度行：− / 当前值 / +（边界置灰：约束优于报错）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f))
                .border(1.dp, MaterialTheme.carColors.outlineBorder, cardShape)
                .padding(horizontal = 10.dp, vertical = AcControlLayout.STEP_CARD_VERTICAL_PADDING_DP.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AcStepButton(
                label = "−",
                description = stringResource(R.string.ac_temp_down),
                enabled = temperature != null && AcControlState.canStepDown(temperature),
                onClick = { onStepTemp(-1) },
            )
            val announcedTempText = announcedTemp?.let { AcControlState.formatChipTemp(it) } ?: "--"
            Text(
                text = temperature?.let { AcControlState.formatChipTemp(it) } ?: "--",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontFeatureSettings = "tnum",
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier.clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcedTempText
                },
            )
            AcStepButton(
                label = "+",
                description = stringResource(R.string.ac_temp_up),
                enabled = temperature != null && AcControlState.canStepUp(temperature),
                onClick = { onStepTemp(+1) },
            )
        }

        // 风量卡片：标签置顶，下方铺满 − / 档位 / +（0–7），避免多语言长标签挤出 + 按钮。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f))
                .border(1.dp, MaterialTheme.carColors.outlineBorder, cardShape)
                .padding(
                    horizontal = AcControlLayout.STEP_CARD_HORIZONTAL_PADDING_DP.dp,
                    vertical = AcControlLayout.STEP_CARD_VERTICAL_PADDING_DP.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(AcControlLayout.WIND_LABEL_STEPPER_GAP_DP.dp),
        ) {
            Text(
                text = stringResource(R.string.ac_wind_level),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AcStepButton(
                    label = "−",
                    description = stringResource(R.string.ac_wind_down),
                    enabled = wind != null && AcControlState.canWindDown(wind),
                    onClick = { onStepWind(-1) },
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.widthIn(min = AcControlLayout.WIND_READOUT_MIN_WIDTH_DP.dp),
                ) {
                    val windLabel = stringResource(R.string.ac_wind_level)
                    val announcedWindText = "$windLabel ${announcedWind?.toString() ?: "--"}"
                    Text(
                        text = wind?.toString() ?: "--",
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.clearAndSetSemantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcedWindText
                        },
                    )
                }
                AcStepButton(
                    label = "+",
                    description = stringResource(R.string.ac_wind_up),
                    enabled = wind != null && AcControlState.canWindUp(wind),
                    onClick = { onStepWind(+1) },
                )
            }
        }
    }
}

/** 出风 / 循环 / 通风 + A/C 胶囊按钮区（横屏右列 / 竖屏下半区）。 */
@Composable
private fun AcModesColumn(
    state: AcUiState?,
    onCycleWindMode: () -> Unit,
    onToggleCycle: () -> Unit,
    onToggleVentilation: () -> Unit,
    onToggleCompressor: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val windMode = AcWindMode.from(state?.windMode)
    val cycleMode = state?.cycleMode
    val ventilation = state?.ventilation
    val compressor = state?.compressor
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(AcControlLayout.ACTION_ROW_GAP_DP.dp),
    ) {
        AcActionButton(
            label = stringResource(R.string.ac_wind_mode) + " · " + windModeText(windMode),
            enabled = windMode != null,
            onClick = onCycleWindMode,
            modifier = Modifier.fillMaxWidth(),
        )
        AcActionButton(
            label = stringResource(R.string.ac_cycle) + " · " + cycleText(cycleMode),
            enabled = cycleMode != null,
            active = cycleMode == AcControlState.CYCLE_IN,
            checked = cycleMode?.let { it == AcControlState.CYCLE_IN },
            stateDescription = cycleMode?.let { cycleText(it) },
            onClick = onToggleCycle,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AcActionButton(
                label = stringResource(R.string.ac_ventilation) + " · " + onOffText(state?.ventilation),
                enabled = state?.ventilation != null,
                active = ventilation == true,
                checked = state?.ventilation,
                onClick = onToggleVentilation,
                modifier = Modifier.weight(1f),
            )
            AcActionButton(
                label = stringResource(R.string.ac_compressor) + " · " + onOffText(state?.compressor),
                enabled = state?.compressor != null,
                active = compressor == true,
                checked = state?.compressor,
                onClick = onToggleCompressor,
                modifier = Modifier.weight(1f),
            )
        }
    }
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
 * 顶栏关闭按钮：48dp 圆形触控目标，便于驾驶时一键关闭空调弹窗，无需摸索窄遮罩边距。
 */
@Suppress("FunctionNaming")
@Composable
private fun AcCloseButton(
    description: String,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(AcControlLayout.CLOSE_BUTTON_SIZE_DP.dp)
            .clip(CircleShape)
            .background(MaterialTheme.carColors.chipUnselected)
            .border(1.dp, MaterialTheme.carColors.outlineBorder, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * 步进按钮：48dp 圆形触控目标（满足 ≥48dp 无障碍下限，驾驶场景盲操作），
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
            .adaptiveMinSize(
                minWidth = AcControlLayout.STEP_BUTTON_SIZE_DP.dp,
                minHeight = AcControlLayout.STEP_BUTTON_SIZE_DP.dp,
            )
            .clip(CircleShape)
            .background(
                if (enabled) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                } else {
                    Color.Transparent
                },
            )
            .border(
                1.dp,
                if (enabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                },
                CircleShape,
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(4.dp),
    ) {
        Text(
            label,
            // 视觉符号“−”/“+”不进入语义树，避免与描述性 contentDescription 重复播报。
            modifier = Modifier.clearAndSetSemantics {},
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            fontSize = 24.sp,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 胶囊动作按钮（开/关、出风、循环、通风、A/C）：48dp 高，
 * 区分激活态（primary 背景 + onPrimary 文案）、未激活可用态（carColors.chipUnselected + carColors.outlineBorder）
 * 与禁用态（透明背景 + 置灰文案），内置 12dp 水平内边距防止文字贴边。
 */
@Composable
private fun AcActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    checked: Boolean? = null,
    stateDescription: String? = null,
) {
    val visualState = AcControlLayout.actionVisualState(enabled = enabled, active = active)
    val backgroundColor = when (visualState) {
        AcActionVisualState.ACTIVE -> MaterialTheme.colorScheme.primary
        AcActionVisualState.INACTIVE -> MaterialTheme.carColors.chipUnselected
        AcActionVisualState.DISABLED -> Color.Transparent
    }
    val borderColor = when (visualState) {
        AcActionVisualState.ACTIVE -> Color.Transparent
        AcActionVisualState.INACTIVE -> MaterialTheme.carColors.outlineBorder
        AcActionVisualState.DISABLED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
    }
    val textColor = when (visualState) {
        AcActionVisualState.ACTIVE -> MaterialTheme.colorScheme.onPrimary
        AcActionVisualState.INACTIVE -> MaterialTheme.colorScheme.onSurface
        AcActionVisualState.DISABLED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val shape = RoundedCornerShape(24.dp)
    // 二元开关项（电源、内外循环、通风、A/C）使用 toggleable + Role.Switch，
    // 多态循环项（出风方向）保持 Role.Button。
    val interactionModifier = if (checked != null) {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { onClick() },
        )
    } else {
        Modifier.clickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .adaptiveMinHeight(AcControlLayout.ACTION_BUTTON_HEIGHT_DP.dp)
            .clip(shape)
            .background(backgroundColor)
            .border(1.dp, borderColor, shape)
            .then(interactionModifier)
            .then(
                if (stateDescription != null) {
                    Modifier.semantics { this.stateDescription = stateDescription }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp)
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = textColor,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (visualState == AcActionVisualState.ACTIVE) FontWeight.SemiBold else FontWeight.Medium,
            ),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
