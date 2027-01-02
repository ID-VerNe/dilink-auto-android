package com.dilinkauto.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.apps.AppEntry
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 桌面端共享的小组件与空会话占位流（audit R3-SRP-14/15）。
 *
 * 四个无 material 依赖的原语此前锁在 `DisplaySettings.kt` 里且为 private，
 * 别的视图要用只能再写一份；占位流此前是 `DesktopWindow.kt` 的私有实现。
 * 二者都属于"桌面 UI 的公共面"，集中到这里后各视图直接复用。
 */

/**
 * 高对比度焦点环修饰符（2dp `#FFFFFF`，可选 1dp [Palette.Backdrop] 内间隔）。
 *
 * 必须在 `clickable` / `toggleable` / `selectable` / `BasicTextField` 之前调用，
 * 使 [onFocusChanged] 能捕获下游焦点目标的聚焦状态；绘制阶段在 `drawContent()` 之后
 * 内缩描边，不改变布局几何尺寸，也不被 `.clip(shape)` 裁切。
 */
internal fun Modifier.accessibleFocusRing(
    shape: Shape,
    showInnerGap: Boolean = false,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .drawWithContent {
            drawContent()
            if (!focused) return@drawWithContent
            val outerStrokePx = 2.dp.toPx()
            val halfOuter = outerStrokePx / 2f
            if (showInnerGap) {
                val gapStrokePx = 1.dp.toPx()
                val gapInset = outerStrokePx + gapStrokePx / 2f
                val gapWidth = (size.width - gapInset * 2f).coerceAtLeast(0f)
                val gapHeight = (size.height - gapInset * 2f).coerceAtLeast(0f)
                if (gapWidth > 0f && gapHeight > 0f) {
                    val gapOutline = shape.createOutline(Size(gapWidth, gapHeight), layoutDirection, this)
                    translate(left = gapInset, top = gapInset) {
                        drawOutline(
                            outline = gapOutline,
                            color = Palette.Backdrop,
                            style = Stroke(width = gapStrokePx),
                        )
                    }
                }
            }
            val outerWidth = (size.width - outerStrokePx).coerceAtLeast(0f)
            val outerHeight = (size.height - outerStrokePx).coerceAtLeast(0f)
            if (outerWidth > 0f && outerHeight > 0f) {
                val outerOutline = shape.createOutline(Size(outerWidth, outerHeight), layoutDirection, this)
                translate(left = halfOuter, top = halfOuter) {
                    drawOutline(
                        outline = outerOutline,
                        color = Palette.FocusRing,
                        style = Stroke(width = outerStrokePx),
                    )
                }
            }
        }
}

/**
 * 窗口级文本输入焦点追踪器：记录当前是否有单行输入框持有 Compose 焦点，
 * 供 [DesktopWindow] 在 `onPreviewKeyEvent` 中避免劫持输入框内的 `Esc` 或 `Alt+Home`。
 */
internal class TextInputFocusTracker {
    private val focusedTokens = mutableSetOf<Any>()

    val isTextInputFocused: Boolean
        get() = focusedTokens.isNotEmpty()

    fun setFocused(token: Any, focused: Boolean) {
        if (focused) {
            focusedTokens.add(token)
        } else {
            focusedTokens.remove(token)
        }
    }
}

/** 桌面窗口向共享输入原语提供的焦点追踪器（未提供时为 null）。 */
internal val LocalTextInputFocusTracker = compositionLocalOf<TextInputFocusTracker?> { null }

/** 将 6 位 SAS 验证码拆成逐位播报字符串（如 `"482910"` -> `"4 8 2 9 1 0"`），避免屏幕阅读器念成百位数。 */
internal fun formatSasForSpeech(sasCode: String): String =
    sasCode.filterNot(Char::isWhitespace).toCharArray().joinToString(" ")

/**
 * 单行输入框的 `Tab` / `Shift+Tab` 焦点移动处理（WCAG 2.2 SC 2.1.2 / Technique G21）。
 *
 * 仅在 `KeyEventType.KeyDown` 且按键为 `Key.Tab` 时移动焦点并消费事件，
 * 避免 `BasicTextField` 把 Tab 吃掉后被数字过滤器静默丢弃而形成键盘陷阱。
 */
internal fun handleTabFocusTraversal(
    key: Key,
    eventType: KeyEventType,
    isShiftPressed: Boolean,
    moveFocus: (FocusDirection) -> Boolean,
): Boolean {
    if (key != Key.Tab || eventType != KeyEventType.KeyDown) return false
    val direction = if (isShiftPressed) FocusDirection.Previous else FocusDirection.Next
    moveFocus(direction)
    return true
}

/**
 * 单行输入框的回车提交处理：在 `KeyEventType.KeyDown` 且按键为 `Key.Enter` 或 `Key.NumPadEnter`
 * 时触发 [onSubmit] 并消费事件；未提供 [onSubmit] 时不拦截事件。
 */
internal fun handleSubmitKey(
    key: Key,
    eventType: KeyEventType,
    onSubmit: (() -> Unit)?,
): Boolean {
    val isSubmitKey = key == Key.Enter || key == Key.NumPadEnter
    return if (onSubmit != null && eventType == KeyEventType.KeyDown && isSubmitKey) {
        onSubmit()
        true
    } else {
        false
    }
}

/**
 * 可复用的单行数字输入框：自带高对比度焦点环、数字过滤、`Tab`/`Shift+Tab` 焦点穿越、
 * 可选回车提交，以及必填无障碍名称与可选错误语义。
 */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
internal fun NumericTextField(
    value: String,
    onValueChange: (String) -> Unit,
    contentDescription: String,
    maxDigits: Int = 3,
    errorMessage: String? = null,
    onSubmit: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusTracker = LocalTextInputFocusTracker.current
    val focusToken = remember { Any() }
    DisposableEffect(focusTracker, focusToken) {
        onDispose { focusTracker?.setFocused(focusToken, false) }
    }
    val shape = RoundedCornerShape(6.dp)
    val borderColor = if (errorMessage != null) Palette.Error else Palette.Border
    BasicTextField(
        value = value,
        onValueChange = { input -> onValueChange(input.filter(Char::isDigit).take(maxDigits)) },
        singleLine = true,
        textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp),
        cursorBrush = SolidColor(Palette.Accent),
        modifier = modifier
            .accessibleFocusRing(shape)
            .onFocusChanged { focusTracker?.setFocused(focusToken, it.isFocused || it.hasFocus) }
            .onPreviewKeyEvent { event ->
                handleTabFocusTraversal(
                    key = event.key,
                    eventType = event.type,
                    isShiftPressed = event.isShiftPressed,
                    moveFocus = focusManager::moveFocus,
                ) ||
                    handleSubmitKey(
                        key = event.key,
                        eventType = event.type,
                        onSubmit = onSubmit,
                    )
            }
            .semantics {
                this.contentDescription = contentDescription
                if (errorMessage != null) {
                    error(errorMessage)
                }
            }
            .clip(shape)
            .background(Palette.InputSurface)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

/** 页面或面板主标题：自动声明 `heading()` 无障碍语义。 */
@Suppress("FunctionNaming")
@Composable
internal fun ScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(color = Palette.Text, fontSize = 16.sp),
) {
    BasicText(
        text = text,
        style = style,
        modifier = modifier.semantics { heading() },
    )
}

/** 小节标题：自动声明 `heading()` 无障碍语义。 */
@Suppress("FunctionNaming")
@Composable
internal fun SectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(color = Palette.Text, fontSize = 14.sp),
) {
    BasicText(
        text = text,
        style = style,
        modifier = modifier.semantics { heading() },
    )
}

/** 动态状态/错误提示文本：自动附加 `liveRegion` 无障碍播报语义（WCAG 2.2 SC 4.1.3）。 */
@Suppress("FunctionNaming")
@Composable
internal fun LiveStatusText(
    text: String,
    mode: LiveRegionMode,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text = text,
        style = style,
        modifier = modifier.semantics { liveRegion = mode },
    )
}

/** 桌面卡片可滚动背景容器：保证窄视口与 200% 字体缩放下整卡可纵向滚动触达（WCAG 2.2 SC 1.4.4 / 1.4.10）。 */
@Suppress("FunctionNaming")
@Composable
internal fun ScrollableCardBackdrop(
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Palette.Backdrop)
            .verticalScroll(scrollState)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 桌面卡片操作按钮自动换行条：窄视口或 200% 字体缩放下自动折行，避免横向溢出裁切（WCAG 2.2 SC 1.4.10）。 */
@Suppress("FunctionNaming")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappingActionRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 12.dp,
    verticalSpacing: Dp = 10.dp,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        content()
    }
}

/** 竖向导航栏滚动容器：矮窗口或 200% 字体缩放下保持底部按钮可滚动触达。 */
@Composable
internal fun ScrollableNavColumn(
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .padding(contentPadding),
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

/** 正文说明。 */
@Composable
internal fun Body(text: String, modifier: Modifier = Modifier) {
    BasicText(text, style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, lineHeight = 18.sp), modifier = modifier)
}

/** 无 material 依赖的勾选行：左侧一个方块 + 标签，带复选框无障碍语义与焦点环。 */
@Composable
internal fun CheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val color = if (enabled) Palette.Text else Palette.TextMuted
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .accessibleFocusRing(shape)
            .clip(shape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (checked) Palette.Accent else Palette.Button)
                .border(1.dp, if (checked) Palette.Accent else Palette.Border, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            // 对勾符号保持可见语义节点，供无障碍自动化与缩放布局测试读取。
            if (checked) {
                BasicText(
                    "✓",
                    style = TextStyle(color = Palette.Backdrop, fontSize = 11.sp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        BasicText(label, style = TextStyle(color = color, fontSize = 13.sp))
    }
}

/**
 * 带标题与可选说明的开关行：整行作为单一 `Role.Switch` 焦点停靠点（WCAG 2.2 SC 2.4.3 / 2.5.8 / 4.1.2）。
 *
 * 右侧 [ToggleSwitch] 以纯视觉模式渲染并清除重复语义，避免键盘 Tab 重复停靠或读屏播报无名开关。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun LabeledToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val titleColor = if (enabled) Palette.Text else Palette.TextMuted
    val descriptionColor = if (enabled) Palette.TextDim else Palette.TextMuted
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 24.dp)
            .accessibleFocusRing(shape)
            .clip(shape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BasicText(
                text = title,
                style = TextStyle(color = titleColor, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            )
            if (!description.isNullOrBlank()) {
                BasicText(
                    text = description,
                    style = TextStyle(color = descriptionColor, fontSize = 12.sp, lineHeight = 17.sp),
                )
            }
        }
        ToggleSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 无 material 依赖的胶囊开关（最小触控尺寸 44×24dp，满足 WCAG 2.2 SC 2.5.8）。
 *
 * 当 [onCheckedChange] 为 `null` 时仅作为纯视觉指示器渲染并清除自身语义，供 [LabeledToggleRow] 托管。
 */
@Suppress("FunctionNaming")
@Composable
internal fun ToggleSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val trackColor = if (checked) Palette.Accent else Palette.InputSurface
    val borderColor = if (checked) Palette.Accent else Palette.Border
    val knobColor = if (checked) Palette.OnAccent else Palette.TextDim
    val interactionModifier = if (onCheckedChange != null) {
        Modifier
            .accessibleFocusRing(CircleShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
    } else {
        Modifier.clearAndSetSemantics {}
    }

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.5f)
            .defaultMinSize(minWidth = 44.dp, minHeight = 24.dp)
            .then(interactionModifier)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, borderColor, CircleShape)
            .padding(4.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .clearAndSetSemantics {}
                .size(16.dp)
                .clip(CircleShape)
                .background(knobColor),
        )
    }
}

/** 无 material 依赖的单行输入框，自带高对比度焦点环、`Tab`/`Shift+Tab` 焦点穿越、可选回车提交、边框、占位提示与无障碍语义；最小高度 40dp，随字体缩放自动增高。 */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
internal fun TextInputField(
    value: String,
    onValueChange: (String) -> Unit,
    contentDescription: String,
    placeholder: String = "",
    isError: Boolean = false,
    errorMessage: String? = null,
    onSubmit: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusTracker = LocalTextInputFocusTracker.current
    val focusToken = remember { Any() }
    DisposableEffect(focusTracker, focusToken) {
        onDispose { focusTracker?.setFocused(focusToken, false) }
    }
    val shape = RoundedCornerShape(8.dp)
    val borderColor = if (isError || errorMessage != null) Palette.Error else Palette.Border
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(Palette.InputSurface)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty() && placeholder.isNotEmpty()) {
            BasicText(
                text = placeholder,
                style = TextStyle(color = Palette.TextMuted, fontSize = 14.sp),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Palette.Text, fontSize = 14.sp),
            cursorBrush = SolidColor(Palette.Accent),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusTracker?.setFocused(focusToken, it.isFocused || it.hasFocus) }
                .onPreviewKeyEvent { event ->
                    handleTabFocusTraversal(
                        key = event.key,
                        eventType = event.type,
                        isShiftPressed = event.isShiftPressed,
                        moveFocus = focusManager::moveFocus,
                    ) ||
                        handleSubmitKey(
                            key = event.key,
                            eventType = event.type,
                            onSubmit = onSubmit,
                        )
                }
                .semantics {
                    this.contentDescription = contentDescription
                    if (errorMessage != null) {
                        error(errorMessage)
                    }
                },
        )
    }
}

/**
 * 无 material 依赖的共享按钮原语：始终暴露 `Role.Button` 与禁用态，最小高度 40dp 并支持随字体缩放扩展。
 *
 * - [primary] = `false`：次级按钮，采用 `Palette.Button` 底色与 3:1 以上对比度的 `Palette.Border` 描边。
 * - [primary] = `true` 且 [usePrimaryContainer] = `false`：`Palette.Accent` 底 + `Palette.OnAccent` 文字。
 * - [primary] = `true` 且 [usePrimaryContainer] = `true`：`Palette.PrimaryContainer` 底 + `Palette.OnPrimaryContainer` 文字。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun ActionButton(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    usePrimaryContainer: Boolean = false,
) {
    val shape = RoundedCornerShape(8.dp)
    val bgColor = when {
        primary && usePrimaryContainer -> Palette.PrimaryContainer
        primary -> Palette.Accent
        else -> Palette.Button
    }
    val textColor = when {
        primary && usePrimaryContainer -> Palette.OnPrimaryContainer
        primary -> Palette.OnAccent
        else -> Palette.Text
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .accessibleFocusRing(shape, showInnerGap = primary)
            .clip(shape)
            .background(bgColor)
            .then(
                if (primary) Modifier else Modifier.border(1.dp, Palette.Border, shape),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = textColor,
                fontSize = 13.sp,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}

/**
 * 无 material 依赖的可选筛选芯片原语：未选态采用 `Palette.Border`（在 `Backdrop` 上 4.65:1），
 * 选中态采用 `Palette.PrimaryContainer` / `Palette.OnPrimaryContainer`，带焦点环、
 * `Role.Tab` 语义与 `defaultMinSize` 以支持 200% 字体缩放（WCAG 2.2 SC 1.4.11 / SC 1.4.4）。
 */
@Suppress("FunctionNaming")
@Composable
internal fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val bgColor = if (selected) Palette.PrimaryContainer else Palette.Button
    val textColor = if (selected) Palette.OnPrimaryContainer else Palette.TextDim
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .accessibleFocusRing(shape, showInnerGap = selected)
            .clip(shape)
            .background(bgColor)
            .then(if (selected) Modifier else Modifier.border(1.dp, Palette.Border, shape))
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

/**
 * 无 material 依赖的图标操作按钮原语：采用 `Palette.Border`（在 `SurfaceLow` 上 4.27:1）、
 * 焦点环、必填 `contentDescription`、`Role.Button` 语义，并使用 `defaultMinSize(28.dp, 28.dp)`
 * 配合内边距替代固定 `.size(28.dp)`，防止 200% 字体缩放裁切（WCAG 2.2 SC 1.4.11 / SC 1.4.4）。
 */
@Suppress("FunctionNaming")
@Composable
internal fun IconActionButton(
    glyph: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)
            .accessibleFocusRing(shape)
            .clip(shape)
            .background(Palette.Button)
            .border(1.dp, Palette.Border, shape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = glyph,
            style = TextStyle(
                color = Palette.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}

/** 空会话时给 `collectAsState` 用的占位流（避免条件式调用 composable）。 */
internal val NoSessionEnded = MutableStateFlow(false)
internal val NoHardwareDecode = MutableStateFlow(false)
internal val NoApps = MutableStateFlow(emptyList<AppEntry>())
internal val NoLastError = MutableStateFlow<SessionError?>(null)
internal val NoState = MutableStateFlow(SessionState.IDLE)
internal val NoFirstFrameReceived = MutableStateFlow(false)
internal val NoReachedStreaming = MutableStateFlow(false)
internal val NoStreamingDuration = MutableStateFlow<Long?>(null)
internal val NoInputConnected = MutableStateFlow(false)
