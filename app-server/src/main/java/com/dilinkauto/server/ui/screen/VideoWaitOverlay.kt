package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R
import com.dilinkauto.server.service.ConnectionFeedbackState
import com.dilinkauto.server.ui.AdaptiveScrollColumn
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.theme.carColors

/** 视频等待 / 投屏失败 / 黑屏手动恢复遮罩的无状态渲染体，便于单元测试直接验证交互与视觉分支。 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun VideoWaitOverlayContent(
    feedback: ConnectionFeedbackState,
    statusMessage: String,
    onRetry: () -> Unit,
    onHome: () -> Unit,
    showRecoveryCard: Boolean = false,
    recoveryMessage: String = "",
    onRefreshFrame: () -> Unit = {},
    onReconnect: () -> Unit = {},
    onContinueWatching: () -> Unit = {},
) {
    val backdropColor = if (showRecoveryCard) {
        MaterialTheme.colorScheme.background.copy(alpha = 0.88f)
    } else {
        MaterialTheme.colorScheme.background
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropColor),
        contentAlignment = Alignment.Center,
    ) {
        AdaptiveScrollColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                showRecoveryCard -> VideoBlackScreenRecoveryCard(
                    message = recoveryMessage.ifEmpty { stringResource(R.string.video_recovery_message_wait) },
                    onRefreshFrame = onRefreshFrame,
                    onReconnect = onReconnect,
                    onContinueWatching = onContinueWatching,
                )
                feedback is ConnectionFeedbackState.RecoverableFailure -> VideoWaitFailureCard(
                    message = feedback.message.ifEmpty { stringResource(R.string.status_vd_failed) },
                    onRetry = onRetry,
                    onHome = onHome,
                )
                else -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        statusMessage.ifEmpty { stringResource(R.string.status_starting_vd) },
                        color = MaterialTheme.colorScheme.onBackground,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Suppress("FunctionNaming")
@Composable
private fun VideoWaitFailureCard(
    message: String,
    onRetry: () -> Unit,
    onHome: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.widthIn(max = 520.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            tint = MaterialTheme.carColors.warning,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        ScreenTitle(
            text = stringResource(R.string.projection_failed_title),
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
        Spacer(Modifier.height(24.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.retry_projection_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            OutlinedButton(
                onClick = onHome,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.back_to_home_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/**
 * 车机黑屏 / 首帧等待超时后的高对比度手动恢复卡片。
 *
 * 仅将告警文案纳入 `LiveRegionMode.Assertive`，操作按钮留在实时区域外并均满足 48dp 最小触控高度。
 */
@OptIn(ExperimentalLayoutApi::class)
@Suppress("FunctionNaming")
@Composable
internal fun VideoBlackScreenRecoveryCard(
    message: String,
    onRefreshFrame: () -> Unit,
    onReconnect: () -> Unit,
    onContinueWatching: () -> Unit,
) {
    Card(
        modifier = Modifier.widthIn(max = 520.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.carColors.warning.copy(alpha = 0.55f)),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.carColors.warning,
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.height(12.dp))
            ScreenTitle(
                text = stringResource(R.string.video_recovery_title),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Assertive
                },
            )
            Spacer(Modifier.height(20.dp))
            VideoRecoveryActionButtons(
                onRefreshFrame = onRefreshFrame,
                onReconnect = onReconnect,
                onContinueWatching = onContinueWatching,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Suppress("FunctionNaming")
@Composable
private fun VideoRecoveryActionButtons(
    onRefreshFrame: () -> Unit,
    onReconnect: () -> Unit,
    onContinueWatching: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onRefreshFrame,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = stringResource(R.string.video_recovery_refresh_frame),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        OutlinedButton(
            onClick = onReconnect,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = stringResource(R.string.video_recovery_reconnect),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        TextButton(
            onClick = onContinueWatching,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = stringResource(R.string.video_recovery_continue_watching),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
