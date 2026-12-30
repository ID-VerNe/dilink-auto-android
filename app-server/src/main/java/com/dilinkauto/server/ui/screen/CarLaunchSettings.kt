package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.SectionHeading
import com.dilinkauto.server.ui.adaptiveMinWidth
import com.dilinkauto.server.ui.theme.CarThemeMode
import com.dilinkauto.server.ui.theme.carColors

/**
 * Settings row + WiFi-ADB setup card from the car launch screen.
 *
 * Extracted from CarLaunchScreen (docs/audit-srp-dry.md SRP-9): these are a
 * different subject from the connection status card they were embedded in.
 * Note they were not standalone top-level composables — SettingSection was
 * invoked three times from inside ConnectionStatusCard, so moving them also
 * meant moving those call sites out.
 *
 * ## Manual-entry contract (audit UX-02)
 *
 * The field owns its own raw text while the user is editing and only reports a
 * value on **Done** or **focus loss**. It used to echo the *coerced persisted*
 * value back on every keystroke, so typing "160" collapsed to 120 on the first
 * digit and silently stored the wrong DPI. [coerceManualValue] receives the
 * finished digit string — never a partial one — and returns the value to store,
 * which is handed to [onValueChange] exactly like a chip tap is.
 *
 * @param manualSeed digits to prefill the field with, or `""` when
 *   [selectedPresetValue] is one of [presets] (a selected chip is the readout,
 *   so the field stays empty). Callers pass the raw stored number rather than
 *   stripping digits out of the display label — the label may be "2.5M", whose
 *   digits are not the value.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingSection(
    title: String,
    subtitle: String,
    hint: String,
    currentValueText: String,
    manualSeed: String,
    presets: List<Pair<String, Int>>,
    selectedPresetValue: Int,
    onValueChange: (Int) -> Unit,
    coerceManualValue: (String) -> Int,
    manualSuffix: String = "",
    /**
     * issue #202 评审第 2 条：输入框下方的"实际生效值 / 视口上限"提示。
     * null = 这一段不需要（比特率/帧率/档位只有 DPI 会被视口上限削减）。
     */
    note: String? = null,
) {
    val focusManager = LocalFocusManager.current

    // Raw text is seeded once per stored value, not re-derived on every
    // keystroke — that is the whole point of the fix above.
    var rawText by remember(manualSeed) { mutableStateOf(manualSeed) }
    // Guards against committing on the initial (unfocused) composition and
    // against double-committing when Done also clears focus.
    var hadFocus by remember { mutableStateOf(false) }

    val commit: () -> Unit = {
        hadFocus = false
        val digits = rawText.filter { it.isDigit() }
        if (digits.isNotEmpty()) onValueChange(coerceManualValue(digits))
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeading(
                        title,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        currentValueText,
                        color = MaterialTheme.carColors.warning,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // Manual Input field
            val compactLabel = if (manualSuffix.isNotEmpty()) manualSuffix else stringResource(R.string.manual_custom_hint)
            val inputA11yDescription = settingInputContentDescription(title, manualSuffix)
            OutlinedTextField(
                value = rawText,
                onValueChange = { input -> rawText = input.filter { it.isDigit() }.take(3) },
                singleLine = true,
                label = {
                    Text(
                        compactLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                placeholder = {
                    Text(
                        compactLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = {
                    commit()
                    focusManager.clearFocus()
                }),
                modifier = Modifier
                    .adaptiveMinWidth(96.dp, maxWidth = 148.dp)
                    .semantics { contentDescription = inputA11yDescription }
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            hadFocus = true
                        } else if (hadFocus) {
                            commit()
                        }
                    },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }

        Spacer(Modifier.height(8.dp))

        // Preset chips — FlowRow so a longer translation or a narrow viewport
        // wraps onto a second line instead of overflowing the card edge.
        SelectableRadioChipRow(
            options = presets,
            selectedValue = selectedPresetValue,
            onSelect = onValueChange,
        )

        Spacer(Modifier.height(4.dp))
        Text(
            hint,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 16.sp,
        )
        // issue #202：越界回落对用户不可见的问题在这里补齐 —— 用 WarningColor 与普通
        // hint 区分开，明确"填的不是实际生效的那个数"。
        if (note != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                note,
                color = MaterialTheme.carColors.warning,
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 16.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * 可选单选芯片组：统一提供 `selectableGroup()`、`Role.RadioButton`、`selected` 状态与
 * `48dp` 最小可扩展触控高度（WCAG 2.2 SC 4.1.2 / SC 1.4.4），供 [SettingSection] 与 [ThemeModeSection] 共用。
 */
@Suppress("FunctionNaming")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> SelectableRadioChipRow(
    options: List<Pair<String, T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (label, value) ->
            val isSelected = selectedValue == value
            Button(
                onClick = { onSelect(value) },
                shape = RoundedCornerShape(8.dp),
                border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.carColors.chipUnselected,
                    // 选中态严格使用 onPrimary，避免浅色主色按钮上出现低对比度文字（audit UX-03）。
                    contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                // 车机触控下限 48dp，使用 sizeIn/widthIn/heightIn 允许大字号缩放时自适应增高不裁字。
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .semantics {
                        selected = isSelected
                        role = Role.RadioButton
                    },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * 昼夜主题一键切换行（自动 / 浅色 / 深色）。
 *
 * 复用与 [SettingSection] 一致的 [SelectableRadioChipRow] 单选芯片语义、onPrimary 高对比度与 48dp 可扩展高度，
 * 选中后立即写入 [com.dilinkauto.server.service.CarPrefs.themeMode] 并触发全界面重组。
 */
@Suppress("FunctionNaming")
@Composable
internal fun ThemeModeSection(
    selectedMode: CarThemeMode,
    onModeChange: (CarThemeMode) -> Unit,
) {
    val options = listOf(
        stringResource(R.string.theme_mode_auto) to CarThemeMode.AUTO,
        stringResource(R.string.theme_mode_light) to CarThemeMode.LIGHT,
        stringResource(R.string.theme_mode_dark) to CarThemeMode.DARK,
    )
    val currentLabel = options.first { it.second == selectedMode }.first

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeading(
                stringResource(R.string.theme_mode_title),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                currentLabel,
                color = MaterialTheme.carColors.warning,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.theme_mode_desc),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        SelectableRadioChipRow(
            options = options,
            selectedValue = selectedMode,
            onSelect = onModeChange,
        )
    }
}

/**
 * 生成 [SettingSection] 手动输入框的无障碍名称：96dp 窄输入框的浮动标签只放单位或短提示，
 * 读屏器通过此组合串同时播报设置项标题与单位（WCAG 2.2 SC 4.1.2 / 3.3.2）。
 */
internal fun settingInputContentDescription(title: String, manualSuffix: String): String =
    if (manualSuffix.isNotEmpty()) "$title ($manualSuffix)" else title

@Composable
internal fun WifiAdbSetupCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.carColors.cardElevated),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            SectionHeading(
                stringResource(R.string.wifi_adb_setup_title),
                color = MaterialTheme.carColors.warning,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.wifi_adb_setup_desc),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 18.sp,
            )
        }
    }
}

/**
 * 横屏侧栏停靠位置切换行（左侧 / 右侧，即时生效，不触发重连）。
 */
@Suppress("FunctionNaming")
@Composable
internal fun DockPositionSection(
    selectedPosition: CarDockPosition,
    onPositionChange: (CarDockPosition) -> Unit,
) {
    val options = listOf(
        stringResource(R.string.dock_position_left) to CarDockPosition.LEFT,
        stringResource(R.string.dock_position_right) to CarDockPosition.RIGHT,
    )
    val currentLabel = options.first { it.second == selectedPosition }.first

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeading(
                stringResource(R.string.dock_position_title),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                currentLabel,
                color = MaterialTheme.carColors.warning,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.dock_position_desc),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        SelectableRadioChipRow(
            options = options,
            selectedValue = selectedPosition,
            onSelect = onPositionChange,
        )
    }
}
