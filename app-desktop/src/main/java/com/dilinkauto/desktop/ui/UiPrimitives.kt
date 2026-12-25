package com.dilinkauto.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * 桌面端自定义 `LocalIndication`：替代 Compose Foundation 在无 MaterialTheme 时
 * 回落的 `DefaultDebugIndication`（深色表面上对比度仅 1.01:1–1.21:1）。
 *
 * 按下/悬停/聚焦使用浅色半透明叠层，与各控件外层的 [accessibleFocusRing] 配合呈现清晰反馈。
 */
internal object DesktopFocusIndication : Indication {
    @Composable
    override fun rememberUpdatedInstance(interactionSource: InteractionSource): IndicationInstance {
        val isPressed = interactionSource.collectIsPressedAsState()
        val isHovered = interactionSource.collectIsHoveredAsState()
        val isFocused = interactionSource.collectIsFocusedAsState()
        return remember(interactionSource) {
            DesktopFocusIndicationInstance(
                isPressed = isPressed,
                isHovered = isHovered,
                isFocused = isFocused,
            )
        }
    }

    private class DesktopFocusIndicationInstance(
        private val isPressed: State<Boolean>,
        private val isHovered: State<Boolean>,
        private val isFocused: State<Boolean>,
    ) : IndicationInstance {
        override fun ContentDrawScope.drawIndication() {
            drawContent()
            when {
                isPressed.value -> drawRect(color = Palette.FocusRing.copy(alpha = 0.16f), size = size)
                isHovered.value -> drawRect(color = Palette.FocusRing.copy(alpha = 0.08f), size = size)
                isFocused.value -> drawRect(color = Palette.FocusRing.copy(alpha = 0.10f), size = size)
            }
        }
    }
}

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
 * 可复用的单行数字输入框：自带高对比度焦点环、数字过滤与 `Tab`/`Shift+Tab` 焦点穿越。
 */
@Composable
internal fun NumericTextField(
    value: String,
    onValueChange: (String) -> Unit,
    maxDigits: Int = 3,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val shape = RoundedCornerShape(6.dp)
    BasicTextField(
        value = value,
        onValueChange = { input -> onValueChange(input.filter(Char::isDigit).take(maxDigits)) },
        singleLine = true,
        textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp),
        cursorBrush = SolidColor(Palette.Text),
        modifier = modifier
            .accessibleFocusRing(shape)
            .onPreviewKeyEvent { event ->
                handleTabFocusTraversal(
                    key = event.key,
                    eventType = event.type,
                    isShiftPressed = event.isShiftPressed,
                    moveFocus = focusManager::moveFocus,
                )
            }
            .clip(shape)
            .background(Palette.Button)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

/** 小节标题。 */
/** 页面或面板主标题：自动声明 `heading()` 无障碍语义。 */
@Composable
internal fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        style = TextStyle(color = Palette.Text, fontSize = 16.sp),
        modifier = modifier.semantics { heading() },
    )
}

/** 小节标题：自动声明 `heading()` 无障碍语义。 */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        style = TextStyle(color = Palette.Text, fontSize = 14.sp),
        modifier = modifier.semantics { heading() },
    )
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
        val boxShape = RoundedCornerShape(4.dp)
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (checked) Palette.Accent else Palette.Button)
                .border(1.dp, if (checked) Palette.Accent else Palette.Border, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            // 装饰性对勾符号不进入语义树，避免读屏器把勾选状态与原始字符重复播报。
            if (checked) {
                BasicText(
                    "✓",
                    modifier = Modifier.clearAndSetSemantics {},
                    style = TextStyle(color = Palette.Backdrop, fontSize = 11.sp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        BasicText(label, style = TextStyle(color = color, fontSize = 13.sp))
    }
}

/** 无 material 依赖的胶囊开关（用于连接向导与显示设置中的显式同意开关）。 */
@Composable
internal fun ToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val trackColor = if (checked) Palette.Accent else Palette.InputSurface
    val borderColor = if (checked) Palette.Accent else Palette.Border
    val knobColor = if (checked) Palette.OnAccent else Palette.TextDim

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.5f)
            .size(width = 38.dp, height = 22.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, borderColor, CircleShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(knobColor),
        )
    }
}

/** 无 material 依赖的单行输入框，带边框与占位提示。 */
@Composable
internal fun TextInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val borderColor = if (isError) Palette.Error else Palette.Border
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(Palette.InputSurface)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 12.dp),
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
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 无 material 依赖的按钮。[primary] = 强调色底 + 深色文字（如「连接」「重试连接」）。 */
@Composable
internal fun ActionButton(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val bgColor = if (primary) Palette.Accent else Palette.Button
    val textColor = if (primary) Palette.OnAccent else Palette.Text
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .accessibleFocusRing(shape, showInnerGap = primary)
            .clip(shape)
            .background(bgColor)
            .then(
                if (primary) Modifier else Modifier.border(1.dp, Palette.Border, shape),
            )
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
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

/** 空会话时给 `collectAsState` 用的占位流（避免条件式调用 composable）。 */
internal val NoSessionEnded = MutableStateFlow(false)
internal val NoHardwareDecode = MutableStateFlow(false)
internal val NoApps = MutableStateFlow(emptyList<AppEntry>())
internal val NoLastError = MutableStateFlow<String?>(null)
internal val NoState = MutableStateFlow(SessionState.IDLE)
internal val NoFirstFrameReceived = MutableStateFlow(false)
internal val NoReachedStreaming = MutableStateFlow(false)
internal val NoStreamingDuration = MutableStateFlow<Long?>(null)
