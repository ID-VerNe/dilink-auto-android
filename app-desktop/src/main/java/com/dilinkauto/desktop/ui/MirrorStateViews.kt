package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.DesktopApp
import com.dilinkauto.desktop.SessionError
import com.dilinkauto.desktop.SessionState
import kotlinx.coroutines.delay
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

private const val COPY_FEEDBACK_DURATION_MS = 1_500L
private const val WARNING_BG_ALPHA = 0.15f
private const val WARNING_BORDER_ALPHA = 0.35f
private const val FAILED_STEP_BG_ALPHA = 0.2f
private const val FAILED_CONNECTOR_ALPHA = 0.6f
private const val ACTIVE_STEP_BG_ALPHA = 0.2f
private const val SAS_GROUP_SIZE = 3
internal const val PAIRING_COUNTDOWN_SECONDS = 60L

/** 镜像页当前应当呈现的表面模式（确保 SwingPanel 与 Compose 恢复/加载卡片严格互斥）。 */
internal enum class MirrorSurfaceMode {
    /** 启动/握手/等待 VD/等待首帧阶段：不挂载 SwingPanel，展示分阶段加载卡片。 */
    LOADING,

    /** 已进入 STREAMING 且已收到首帧、无自愈弹窗：挂载全屏无遮挡 SwingPanel。 */
    LIVE_VIDEO,

    /** 启动失败或推流中意外断开：卸载 SwingPanel，展示居中恢复卡片。 */
    RECOVERY,

    /** 黑屏/解码卡顿自动重连达到上限（2 次）：卸载 SwingPanel，展示自愈恢复提示。 */
    SELF_HEAL_ALERT,
}

/**
 * 纯状态推导函数：决定镜像页该挂载 [SwingPanel] 还是展示 Compose 卡片。
 *
 * 严格遵守 AWT z-order 约束（WIN-01）：只在 [MirrorSurfaceMode.LIVE_VIDEO] 时挂载
 * `SwingPanel`，其余状态完全不组合 `SwingPanel`。
 */
internal fun resolveMirrorSurfaceMode(
    hasSession: Boolean,
    state: SessionState,
    firstFrameReceived: Boolean,
    selfHealAlert: DesktopApp.SelfHealAlert?,
): MirrorSurfaceMode {
    if (!hasSession) return MirrorSurfaceMode.LOADING
    if (state == SessionState.DISCONNECTED) return MirrorSurfaceMode.RECOVERY
    if (selfHealAlert != null) return MirrorSurfaceMode.SELF_HEAL_ALERT
    if (state == SessionState.STREAMING && firstFrameReceived) return MirrorSurfaceMode.LIVE_VIDEO
    return MirrorSurfaceMode.LOADING
}

/** 连接建立的四个阶段，对应进度条上的四个节点。 */
internal enum class ConnectionStep(val label: String) {
    CONNECT("连接"),
    HANDSHAKE("握手"),
    VIRTUAL_DISPLAY("虚拟显示"),
    FIRST_FRAME("首帧画面"),
}

/**
 * 返回当前连接阶段在四步进度条中的下标（0..3），-1 表示尚未开始（IDLE / DISCONNECTED）。
 */
internal fun activeStepIndex(state: SessionState, firstFrameReceived: Boolean): Int = when (state) {
    SessionState.IDLE -> -1
    SessionState.CONNECTING -> 0
    SessionState.HANDSHAKING -> 1
    SessionState.WAITING_VD -> 2
    SessionState.STREAMING -> if (firstFrameReceived) 4 else 3
    SessionState.DISCONNECTED -> -1
}

/** 当前阶段的纯中文可读标签（供可见字幕与读屏实时区域共用）。 */
internal fun phaseLabel(
    state: SessionState,
    firstFrameReceived: Boolean,
    awaitingPairing: Boolean = false,
): String = when (state) {
    SessionState.IDLE -> "准备连接"
    SessionState.CONNECTING -> "正在建立控制连接"
    SessionState.HANDSHAKING -> if (awaitingPairing) "正在等待手机确认配对" else "正在协商连接参数"
    SessionState.WAITING_VD -> "正在等待手机虚拟显示就绪"
    SessionState.STREAMING -> if (firstFrameReceived) "正在投屏" else "正在等待首帧画面"
    SessionState.DISCONNECTED -> "连接已断开"
}

/** 把秒数格式化为简洁时长（如 `8s`、`14m 22s`）。 */
internal fun formatElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val mins = safe / 60L
    val secs = safe % 60L
    return if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
}

/**
 * 分阶段启动加载视图：首帧视频到达前替代空白黑屏 SwingPanel。
 *
 * 显示当前连接阶段、目标手机主机、实时已耗时以及四步进度条。
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun StagedLoadingView(
    phoneHost: String,
    sessionState: SessionState,
    firstFrameReceived: Boolean,
    sessionGeneration: Int?,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit = {},
    onChangeHost: () -> Unit = {},
    pairingSasCode: String? = null,
) {
    var elapsedSeconds by remember(sessionGeneration) { mutableLongStateOf(0L) }
    LaunchedEffect(sessionGeneration) {
        elapsedSeconds = 0L
        while (true) {
            delay(1_000L)
            elapsedSeconds += 1L
        }
    }

    val awaitingPairing = !pairingSasCode.isNullOrBlank() && sessionState == SessionState.HANDSHAKING
    val currentStep = activeStepIndex(sessionState, firstFrameReceived)
    val currentPhaseLabel = phaseLabel(sessionState, firstFrameReceived, awaitingPairing = awaitingPairing)

    MirrorCardBackdrop(modifier = modifier) {
        MirrorCardContainer {
            // 仅按阶段变更以 Polite 播报，剥离每秒递增的已耗时计数，避免每秒打断屏幕阅读器（WCAG 4.1.3）。
            CardHeader(
                badgeGlyph = "◌",
                badgeAccent = Palette.Accent,
                dotColor = Palette.Accent,
                title = "正在建立镜像连接",
                subtitle = "目标主机 $phoneHost · $currentPhaseLabel · 已耗时 ${formatElapsed(elapsedSeconds)}",
                liveRegionMode = LiveRegionMode.Polite,
                liveRegionDescription = "正在建立镜像连接，目标主机 $phoneHost，$currentPhaseLabel",
            )
            ConnectionStepsStrip(
                activeStep = currentStep,
                isActiveLoading = true,
            )
            if (!pairingSasCode.isNullOrBlank() && sessionState == SessionState.HANDSHAKING) {
                PairingSasPanel(sasCode = pairingSasCode)
            }
            WrappingActionRow {
                ActionButton("取消连接", onClick = onCancel)
                ActionButton("连接设置", onClick = onChangeHost)
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun PairingSasPanel(sasCode: String) {
    val formatted = sasCode.chunked(SAS_GROUP_SIZE).joinToString(" ")
    var remainingSeconds by remember(sasCode) { mutableLongStateOf(PAIRING_COUNTDOWN_SECONDS) }
    LaunchedEffect(sasCode) {
        remainingSeconds = PAIRING_COUNTDOWN_SECONDS
        while (remainingSeconds > 0L) {
            delay(1_000L)
            remainingSeconds = (remainingSeconds - 1L).coerceAtLeast(0L)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Palette.Accent.copy(alpha = ACTIVE_STEP_BG_ALPHA))
            .border(1.dp, Palette.Accent, RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 断言级实时区域仅绑定稳定的配对提示与 6 位验证码，避免每秒倒计时反复打断读屏器（WCAG 4.1.3）。
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Assertive
                contentDescription = "请在手机上确认配对，验证码 $formatted"
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(
                text = "请在手机上确认配对",
                style = TextStyle(
                    color = Palette.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                ),
            )
            BasicText(
                text = formatted,
                style = TextStyle(
                    color = Palette.Accent,
                    fontSize = 24.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        }
        BasicText(
            text = "核对此 6 位验证码与手机端弹窗一致后点击信任",
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            ),
        )
        BasicText(
            text = "请在 60 秒内完成确认（剩余 ${remainingSeconds}s）",
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

/**
 * 断连 / 启动失败恢复卡片（对齐已批准的设计稿）。
 *
 * 推流中断或启动失败时保留窗口及所在显示器位置，根据 [SessionError] 呈现纯中文引导、
 * 标出失败阶段、提供场景匹配的恢复按钮，并将技术诊断信息收纳于默认折叠的「技术详情」面板中。
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun DisconnectRecoveryCard(
    phoneHost: String,
    reachedStreaming: Boolean,
    streamingDurationSeconds: Long?,
    error: SessionError?,
    logNotice: String?,
    onReconnect: () -> Unit,
    onOpenConnectionSetup: () -> Unit,
    onOpenLog: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    modifier: Modifier = Modifier,
    onCopyDetails: (String) -> Unit = ::copyToSystemClipboard,
    initialDetailsExpanded: Boolean = false,
) {
    val presented = remember(error, phoneHost, reachedStreaming, streamingDurationSeconds) {
        DesktopErrorPresenter.present(
            error = error,
            phoneHost = phoneHost,
            reachedStreaming = reachedStreaming,
            streamingDurationSeconds = streamingDurationSeconds,
        )
    }
    var detailsExpanded by remember(error, initialDetailsExpanded) { mutableStateOf(initialDetailsExpanded) }
    var copiedFeedback by remember(error) { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(COPY_FEEDBACK_DURATION_MS)
            copiedFeedback = false
        }
    }

    MirrorCardBackdrop(modifier = modifier) {
        MirrorCardContainer {
            // 仅将断连/失败标题与原因纳入 Assertive 实时区域，操作按钮留在实时区域外（WCAG ARIA19）。
            CardHeader(
                badgeGlyph = "!",
                badgeAccent = Palette.Warning,
                dotColor = Palette.Warning,
                title = presented.title,
                subtitle = presented.explanation,
                liveRegionMode = LiveRegionMode.Assertive,
            )
            ConnectionStepsStrip(
                activeStep = -1,
                isActiveLoading = false,
                failedStep = presented.failedStepIndex,
            )
            RecoveryActionsRow(
                presented = presented,
                onReconnect = onReconnect,
                onOpenConnectionSetup = onOpenConnectionSetup,
                onOpenDisplaySettings = onOpenDisplaySettings,
            )
            TechnicalDetailsSection(
                details = presented.technicalDetails,
                expanded = detailsExpanded,
                copied = copiedFeedback,
                onToggleExpanded = { detailsExpanded = !detailsExpanded },
                onCopy = {
                    onCopyDetails(presented.technicalDetails)
                    copiedFeedback = true
                },
                onOpenLog = onOpenLog,
            )
            if (!logNotice.isNullOrBlank()) {
                LogNoticeBanner(logNotice)
            }
        }
    }
}

/**
 * 自愈重连达到上限（2 次）时的可操作恢复卡片。
 *
 * 卸载 SwingPanel 后展示，提供「重新连接」「打开日志」「继续观看」。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun SelfHealRecoveryCard(
    alert: DesktopApp.SelfHealAlert,
    logNotice: String?,
    onReconnect: () -> Unit,
    onOpenLog: () -> Unit,
    onContinueWatching: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val causeText = when (alert.reason) {
        DesktopApp.SelfHealReason.SUSTAINED_BLACK_SCREEN ->
            "检测到持续黑屏，已完成 ${alert.attemptsExhausted} 次自动重连并停止自动重试。"
        DesktopApp.SelfHealReason.DECODE_STALLED ->
            "解码器反复重建仍无新画面，已完成 ${alert.attemptsExhausted} 次自动重连并停止自动重试。"
    }

    MirrorCardBackdrop(modifier = modifier) {
        MirrorCardContainer {
            // 仅将自愈上限告警标题与说明纳入 Assertive 实时区域，操作按钮留在实时区域外（WCAG ARIA19）。
            CardHeader(
                badgeGlyph = "!",
                badgeAccent = Palette.Warning,
                dotColor = Palette.Warning,
                title = "自动恢复已达上限",
                subtitle = "$causeText\n你可以发起新一轮重连、打开日志查看详情，或在手机确为暗色界面时选择继续观看。",
                liveRegionMode = LiveRegionMode.Assertive,
            )
            WrappingActionRow {
                ActionButton("重新连接", onClick = onReconnect, primary = true, usePrimaryContainer = true)
                ActionButton("打开日志", onClick = onOpenLog)
                ActionButton("继续观看", onClick = onContinueWatching)
            }
            if (!logNotice.isNullOrBlank()) {
                LogNoticeBanner(logNotice)
            }
        }
    }
}

/**
 * 主动断开后的中性空闲卡片：无告警徽标、无四步启动进度条、无技术详情折叠区，
 * 仅以 Polite 语义播报状态并提供「重新连接」「连接设置」「显示设置」三个操作按钮。
 */
@Suppress("FunctionNaming")
@Composable
internal fun DisconnectedIdleCard(
    phoneHost: String,
    onReconnect: () -> Unit,
    onOpenConnectionSetup: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val presented = remember(phoneHost) {
        DesktopErrorPresenter.present(
            error = SessionError.UserDisconnected(),
            phoneHost = phoneHost,
            reachedStreaming = false,
            streamingDurationSeconds = null,
        )
    }

    MirrorCardBackdrop(modifier = modifier) {
        MirrorCardContainer {
            CardHeader(
                badgeGlyph = "◌",
                badgeAccent = Palette.TextDim,
                dotColor = Palette.TextDim,
                title = presented.title,
                subtitle = presented.explanation,
                liveRegionMode = LiveRegionMode.Polite,
            )
            WrappingActionRow {
                ActionButton(
                    label = "重新连接",
                    onClick = onReconnect,
                    primary = true,
                    usePrimaryContainer = true,
                )
                ActionButton(label = "连接设置", onClick = onOpenConnectionSetup)
                ActionButton(label = "显示设置", onClick = onOpenDisplaySettings)
            }
        }
    }
}

// ─── 共享卡片原语（与批准设计稿一致的深色高对比结构） ───

@Suppress("FunctionNaming")
@Composable
private fun MirrorCardBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    ScrollableCardBackdrop(modifier = modifier, content = content)
}

@Suppress("FunctionNaming")
@Composable
private fun MirrorCardContainer(content: @Composable () -> Unit) {
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .clip(cardShape)
            .background(Palette.Card)
            .border(1.dp, Palette.Border, cardShape)
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        content()
    }
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun CardHeader(
    badgeGlyph: String,
    badgeAccent: Color,
    dotColor: Color,
    title: String,
    subtitle: String,
    liveRegionMode: LiveRegionMode? = null,
    liveRegionDescription: String? = null,
) {
    val subtitleStyle = TextStyle(
        color = Palette.TextDim,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val isWarningBadge = badgeAccent == Palette.Warning
    val badgeBg = if (isWarningBadge) Palette.Warning.copy(alpha = WARNING_BG_ALPHA) else Palette.Button
    val badgeBorder = if (isWarningBadge) Palette.Warning.copy(alpha = WARNING_BORDER_ALPHA) else Palette.Divider
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .clearAndSetSemantics {}
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(badgeBg)
                .border(1.dp, badgeBorder, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = badgeGlyph,
                style = TextStyle(
                    color = badgeAccent,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isWarningBadge) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
                ScreenTitle(
                    text = title,
                    style = TextStyle(
                        color = Palette.Text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            when {
                liveRegionMode != null && liveRegionDescription != null -> {
                    BasicText(
                        text = subtitle,
                        style = subtitleStyle,
                        modifier = Modifier.clearAndSetSemantics {
                            liveRegion = liveRegionMode
                            contentDescription = liveRegionDescription
                        },
                    )
                }

                liveRegionMode != null -> {
                    LiveStatusText(
                        text = subtitle,
                        mode = liveRegionMode,
                        style = subtitleStyle,
                    )
                }

                else -> {
                    BasicText(
                        text = subtitle,
                        style = subtitleStyle,
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "CyclomaticComplexMethod", "LongMethod")
@Composable
private fun ConnectionStepsStrip(
    activeStep: Int,
    isActiveLoading: Boolean,
    failedStep: Int? = null,
) {
    val steps = ConnectionStep.entries
    val stripShape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(stripShape)
            .background(Palette.SurfaceLow)
            .border(1.dp, Palette.Border, stripShape)
            .padding(horizontal = 12.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        steps.forEachIndexed { index, step ->
            val completed = when {
                failedStep != null -> index < failedStep
                isActiveLoading -> activeStep > index
                else -> false
            }
            val failed = failedStep != null && index == failedStep
            val current = failedStep == null && isActiveLoading && activeStep == index
            val stepStatus = when {
                completed -> "已完成"
                current -> "进行中"
                failed -> "已失败"
                else -> "待处理"
            }
            val leftConnectorColor = when {
                index == 0 -> Color.Transparent
                failed -> Palette.Warning.copy(alpha = FAILED_CONNECTOR_ALPHA)
                completed || current -> Palette.Accent
                else -> Palette.Border
            }
            val rightConnectorColor = when {
                index == steps.lastIndex -> Color.Transparent
                failedStep != null && index + 1 == failedStep -> Palette.Warning.copy(alpha = FAILED_CONNECTOR_ALPHA)
                completed -> Palette.Accent
                else -> Palette.Border
            }
            val labelColor = when {
                failed -> Palette.Warning
                completed || current -> Palette.Text
                else -> Palette.TextDim
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) { stateDescription = stepStatus },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.dp)
                            .background(leftConnectorColor),
                    )
                    StepMarker(completed = completed, current = current, failed = failed)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.dp)
                            .background(rightConnectorColor),
                    )
                }
                BasicText(
                    text = step.label,
                    style = TextStyle(
                        color = labelColor,
                        fontSize = 11.sp,
                        fontWeight = if (current || failed) FontWeight.SemiBold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
    }
}

/**
 * 步骤进度节点非颜色视觉标记（WCAG 2.2 SC 1.4.1 / SC 1.4.11）：
 * - 已完成：实心圆底 + 高对比度对勾「✓」；
 * - 进行中：强调色外环 + 居中实心圆点；
 * - 失败：警示色外环 + 居中警示圆点；
 * - 待处理：空心圆环 + `Palette.Border`（在 `SurfaceLow` 上 4.27:1）。
 */
@Suppress("FunctionNaming", "CyclomaticComplexMethod", "LongMethod")
@Composable
private fun StepMarker(
    completed: Boolean,
    current: Boolean,
    failed: Boolean = false,
) {
    when {
        completed -> {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                    .clip(CircleShape)
                    .background(Palette.PrimaryContainer)
                    .border(1.5.dp, Palette.Accent, CircleShape)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = "✓",
                    style = TextStyle(
                        color = Palette.OnPrimaryContainer,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }

        failed -> {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Palette.Warning.copy(alpha = FAILED_STEP_BG_ALPHA))
                    .border(2.dp, Palette.Warning, CircleShape)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Palette.Warning),
                )
            }
        }

        current -> {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Palette.Accent.copy(alpha = ACTIVE_STEP_BG_ALPHA))
                    .border(2.dp, Palette.Accent, CircleShape)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Palette.Accent),
                )
            }
        }

        else -> {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Palette.SurfaceLow)
                    .border(1.5.dp, Palette.Border, CircleShape)
                    .clearAndSetSemantics {},
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun RecoveryActionsRow(
    presented: PresentedSessionError,
    onReconnect: () -> Unit,
    onOpenConnectionSetup: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
) {
    WrappingActionRow {
        when (presented.primaryAction) {
            RecoveryAction.OPEN_SETUP -> {
                ActionButton(
                    label = presented.primaryActionLabel,
                    onClick = onOpenConnectionSetup,
                    primary = true,
                    usePrimaryContainer = true,
                )
                ActionButton(label = "重新连接", onClick = onReconnect)
                ActionButton(label = "显示设置", onClick = onOpenDisplaySettings)
            }

            RecoveryAction.RECONNECT -> {
                ActionButton(
                    label = presented.primaryActionLabel,
                    onClick = onReconnect,
                    primary = true,
                    usePrimaryContainer = true,
                )
                ActionButton(label = "连接设置", onClick = onOpenConnectionSetup)
                ActionButton(label = "显示设置", onClick = onOpenDisplaySettings)
            }
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun TechnicalDetailsSection(
    details: String,
    expanded: Boolean,
    copied: Boolean,
    onToggleExpanded: () -> Unit,
    onCopy: () -> Unit,
    onOpenLog: () -> Unit,
) {
    val buttonShape = RoundedCornerShape(6.dp)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
        TechnicalDetailsHeaderRow(
            expanded = expanded,
            copied = copied,
            buttonShape = buttonShape,
            onToggleExpanded = onToggleExpanded,
            onCopy = onCopy,
        )
        if (expanded) {
            TechnicalDetailsExpandedBody(
                details = details,
                buttonShape = buttonShape,
                onOpenLog = onOpenLog,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun TechnicalDetailsHeaderRow(
    expanded: Boolean,
    copied: Boolean,
    buttonShape: RoundedCornerShape,
    onToggleExpanded: () -> Unit,
    onCopy: () -> Unit,
) {
    val toggleLabel = if (expanded) "收起技术详情 ▾" else "展开技术详情 ▸"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .accessibleFocusRing(buttonShape)
                .clip(buttonShape)
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(role = Role.Button, onClick = onToggleExpanded)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            BasicText(
                text = toggleLabel,
                style = TextStyle(color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            )
        }
        if (expanded) {
            Box(
                modifier = Modifier
                    .accessibleFocusRing(buttonShape)
                    .clip(buttonShape)
                    .clickable(role = Role.Button, onClick = onCopy)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                BasicText(
                    text = if (copied) "已复制" else "复制详情",
                    style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun TechnicalDetailsExpandedBody(
    details: String,
    buttonShape: RoundedCornerShape,
    onOpenLog: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.Backdrop)
            .border(1.dp, Palette.Divider, RoundedCornerShape(8.dp))
            .padding(14.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        BasicText(
            text = details,
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                fontFamily = FontFamily.Monospace,
            ),
        )
    }
    Box(
        modifier = Modifier
            .accessibleFocusRing(buttonShape)
            .clip(buttonShape)
            .clickable(role = Role.Button, onClick = onOpenLog)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        BasicText(
            text = "打开日志文件",
            style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun LogNoticeBanner(notice: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.SurfaceLow)
            .border(1.dp, Palette.Border, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        BasicText(
            text = notice,
            style = TextStyle(
                color = Palette.TextDim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            ),
        )
    }
}

private fun copyToSystemClipboard(text: String) {
    runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.setContents(StringSelection(text), null)
    }
}
