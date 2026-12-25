package com.dilinkauto.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.dilinkauto.client.R
import kotlinx.coroutines.delay

/**
 * issue #338：投屏期间的全屏黑遮罩（不假装物理熄屏，面板保持唤醒以保留输入注入）。
 *
 * - 纯黑覆盖 + 消费单击/滑动；返回键由 MainActivity 的 BackHandler 消费。
 * - 双击 = 临时显示手机屏幕（不中断会话）；TalkBack 通过语义 onClick 同样可触发。
 * - 进入后显示约 2 秒低亮度提示，再淡出为纯黑，避免用户误以为死机。
 */
@Composable
fun PhoneScreenMask(onReveal: () -> Unit) {
    var showHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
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
            .pointerInput(Unit) {
                detectTapGestures(
                    // 单击只消费、不显示：防止误触把手机屏幕亮出来。
                    onTap = {},
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onReveal()
                    }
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
        contentAlignment = Alignment.Center
    ) {
        if (showHint) {
            Text(
                text = hint,
                color = Color(0xFF4A4A4A),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center
            )
        }
    }
}

private const val MASK_HINT_DURATION_MS = 2_000L