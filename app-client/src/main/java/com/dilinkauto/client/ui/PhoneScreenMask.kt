package com.dilinkauto.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.R
import com.dilinkauto.protocol.UiPalette
import kotlinx.coroutines.delay

/**
 * issue #338：投屏期间的全屏黑遮罩（不假装物理熄屏，面板保持唤醒以保留输入注入）。
 *
 * - 纯黑覆盖 + 消费单击/滑动；返回键由 MainActivity 的 BackHandler 消费。
 * - 双击、键盘确认键（Enter / NumPadEnter / Space / D-pad Center）或 TalkBack 语义 onClick 均可临时显示手机屏幕（不中断会话）。
 * - 进入、单击或获得焦点后显示约 2 秒可读提示（#7A7A7A / 4.89:1 对比度），再淡出为纯黑，避免用户误以为死机。
 */
@Composable
fun PhoneScreenMask(onReveal: () -> Unit) {
    var showHint by remember { mutableStateOf(true) }
    var hintTrigger by remember { mutableIntStateOf(0) }
    var wasFocused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        // 快速切换遮罩或配置变更时，节点可能尚未挂载或已卸载，吞掉焦点请求异常避免崩溃。
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(hintTrigger) {
        showHint = true
        delay(MASK_HINT_DURATION_MS)
        showHint = false
    }

    val haptic = LocalHapticFeedback.current
    val hint = stringResource(R.string.phone_screen_mask_hint)
    val revealA11y = stringResource(R.string.phone_screen_mask_reveal_a11y)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                if (state.isFocused && !wasFocused) {
                    hintTrigger++
                }
                wasFocused = state.isFocused
            }
            .onKeyEvent { event ->
                if (isPhoneScreenMaskRevealKey(event.key, event.type)) {
                    onReveal()
                    true
                } else {
                    false
                }
            }
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures(
                    // 单击只重新提示退出方式、不直接亮屏：防止误触把手机屏幕亮出来。
                    onTap = { hintTrigger++ },
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onReveal()
                    },
                )
            }
            .semantics {
                role = Role.Button
                contentDescription = revealA11y
                onClick(label = revealA11y) {
                    onReveal()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (wasFocused) {
            // 夜间防眩光持久焦点框（#7A7A7A 对纯黑 4.89:1），提示文 2 秒淡出后仍保持可见（WCAG 2.2 SC 2.4.7 / 1.4.11）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(width = MASK_FOCUS_BORDER_WIDTH, color = Color(UiPalette.MASK_HINT))
                    .testTag(PHONE_SCREEN_MASK_FOCUS_BORDER_TAG),
            )
        }
        if (showHint) {
            Text(
                text = hint,
                color = Color(UiPalette.MASK_HINT),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 黑遮罩下方的底层页面容器：遮罩开启时保留子树挂载（不丢失搜索词、滚动位置与弹窗状态），
 * 同时阻断底层指针事件、键盘焦点进入与 TalkBack 无障碍遍历，避免隐藏层被误操作或误朗读。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("FunctionNaming")
@Composable
internal fun MaskedUnderlyingLayer(
    masked: Boolean,
    content: @Composable () -> Unit,
) {
    val isolationModifier = if (masked) {
        Modifier
            .fillMaxSize()
            .focusProperties {
                canFocus = false
                enter = { FocusRequester.Cancel }
            }
            .clearAndSetSemantics {
                invisibleToUser()
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    } else {
        Modifier.fillMaxSize()
    }
    Box(modifier = isolationModifier) {
        content()
    }
}

/**
 * 判断键盘 / 方向键事件是否应触发退出黑遮罩。
 * 仅响应 KeyUp（避免长按连发导致重复触发），支持 Enter / NumPadEnter / Spacebar / DirectionCenter。
 */
internal fun isPhoneScreenMaskRevealKey(key: Key, type: KeyEventType): Boolean {
    if (type != KeyEventType.KeyUp) return false
    return key == Key.Enter ||
        key == Key.NumPadEnter ||
        key == Key.Spacebar ||
        key == Key.DirectionCenter
}

internal val MASK_HINT_COLOR = Color(0xFF8E8E8E)

internal const val PHONE_SCREEN_MASK_FOCUS_BORDER_TAG = "phone_screen_mask_focus_border"

private val MASK_FOCUS_BORDER_WIDTH = 2.dp

private const val MASK_HINT_DURATION_MS = 2_000L
