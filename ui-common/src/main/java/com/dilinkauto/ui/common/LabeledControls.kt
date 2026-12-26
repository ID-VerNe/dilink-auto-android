package com.dilinkauto.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 合并无障碍语义的开关行：整行通过 [Modifier.toggleable] 暴露 [Role.Switch] 与开关状态，
 * 内部 [Switch] 传 `onCheckedChange = null` 避免拆成两个独立焦点节点（WCAG 2.2 SC 4.1.2 / 1.3.1）。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun LabeledSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    titleStyle: TextStyle = LocalTextStyle.current,
    titleColor: Color = Color.Unspecified,
    titleFontWeight: FontWeight? = null,
    titleMaxLines: Int = Int.MAX_VALUE,
    descriptionStyle: TextStyle = MaterialTheme.typography.bodySmall,
    descriptionColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    descriptionMaxLines: Int = Int.MAX_VALUE,
    switchColors: SwitchColors = SwitchDefaults.colors(),
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            leadingContent()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                color = titleColor,
                fontWeight = titleFontWeight,
                maxLines = titleMaxLines,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = descriptionStyle,
                    color = descriptionColor,
                    maxLines = descriptionMaxLines,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = switchColors,
        )
    }
}

/**
 * 合并无障碍语义的单选行：整行通过 [Modifier.selectable] 暴露 [Role.RadioButton] 与选中状态，
 * 内部 [RadioButton] 传 `onClick = null` 避免读屏器播报未命名的独立单选框（WCAG 2.2 SC 4.1.2 / 1.3.1）。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun LabeledRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(vertical = 8.dp),
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Spacer(Modifier.width(8.dp))
        Text(text = label)
    }
}
