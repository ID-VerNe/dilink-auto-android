package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.config.HostValidation
import com.dilinkauto.desktop.config.HostValidator
import com.dilinkauto.desktop.display.DesktopScreen
import com.dilinkauto.protocol.VdDeployArgs

private const val MAX_DPI_DIGITS = 3
private const val BANNER_BG_ALPHA = 0.12f

/** 解码器显式状态：区分离线空闲、硬件加速生效、硬件回退软解与已配置软解。 */
enum class DecodeStatus {
    OFFLINE,
    HARDWARE_ACTIVE,
    SOFTWARE_FALLBACK,
    SOFTWARE_CONFIGURED,
}

/** 根据活动会话与硬解状态推导 [DecodeStatus]，避免离线时误报"硬解已回退为软解"。 */
internal fun resolveDecodeStatus(
    hasActiveSession: Boolean,
    sessionHwaccel: Boolean,
    hardwareInUse: Boolean,
): DecodeStatus = when {
    !hasActiveSession -> DecodeStatus.OFFLINE
    !sessionHwaccel -> DecodeStatus.SOFTWARE_CONFIGURED
    hardwareInUse -> DecodeStatus.HARDWARE_ACTIVE
    else -> DecodeStatus.SOFTWARE_FALLBACK
}

/** 生成面向用户的纯中文解码状态文案。 */
internal fun formatDecodeStatusText(status: DecodeStatus, savedHwaccel: Boolean): String = when (status) {
    DecodeStatus.OFFLINE ->
        if (savedHwaccel) "当前解码：未连接（已偏好硬件加速解码）" else "当前解码：未连接（已偏好软件解码）"
    DecodeStatus.HARDWARE_ACTIVE -> "当前解码：硬解"
    DecodeStatus.SOFTWARE_FALLBACK -> "当前解码：硬解已回退为软解"
    DecodeStatus.SOFTWARE_CONFIGURED -> "当前解码：软解"
}

/**
 * 显示面板要展示的全部状态。
 *
 * 收成一个数据类是为了让 [DesktopWindow] 的调用点保持可读——否则这个面板要
 * 传十来个零散参数（连接只读摘要 + Phase 5a 的全屏/多显示器 + DPI 覆盖，5b 的硬解，5d 的常亮）。
 */
data class DisplayPanelState(
    /** 当前配置的手机 IP / 主机名（未配置时为空串）。 */
    val phoneHost: String,
    /** 是否开启 ADB 开发者模式（无 Shizuku 时调用电脑端调试工具部署）。 */
    val devMode: Boolean,
    val screens: List<DesktopScreen>,
    val fullscreen: Boolean,
    /** 当前配置的 DPI 覆盖；0 = 手机自动标定。 */
    val dpi: Int,
    /** 当前配置是否启用硬件加速解码。 */
    val hwaccel: Boolean,
    /** 解码器实际在用硬解吗（回退软解后为 false；离线状态请以 [decodeStatus] 为准）。 */
    val hardwareInUse: Boolean,
    val keepAwake: Boolean,
    val keepAwakeSupported: Boolean,
    /** 手机屏幕的期望显示状态（连上后默认隐藏：全屏黑遮罩，不熄物理面板；这里是"显示/隐藏"的意图）。 */
    val phoneScreenOn: Boolean,
    /** 命令没进入输入通道时的提示（audit WIN-12）；null = 无需提示。 */
    val phoneScreenHint: String? = null,
    /** [phoneScreenHint] 是否为失败提示（失败使用 Assertive，成功反馈使用 Polite）。 */
    val phoneScreenHintIsError: Boolean = false,
    /** 是否有活动会话且输入通道就绪（未就绪时禁用开关）。 */
    val phoneScreenEnabled: Boolean,
    /** 显式解码状态（默认兼容按在线/硬件开关推导，离线场景由宿主传入 [DecodeStatus.OFFLINE]）。 */
    val decodeStatus: DecodeStatus = resolveDecodeStatus(
        hasActiveSession = true,
        sessionHwaccel = hwaccel,
        hardwareInUse = hardwareInUse,
    ),
    /** 活动会话的画质参数是否与当前已保存偏好存在差异（仅为 true 时展示内联重连横幅）。 */
    val hasPendingQualityReconnect: Boolean = false,
)

/**
 * 显示设置面板（左侧导航的第四页）。
 *
 * 交互约定：
 *  - **连接目标与 ADB 模式只在「连接设置」页编辑**：本页仅展示只读摘要并提供跳转入口；
 *  - **DPI / 硬件加速解码改了必须重连**：通过「应用并重连」落盘并重新握手，同时切回镜像页展示连接进度；
 *  - **全屏 / 换显示器是本机窗口行为**：不需要重连，点一下即可；
 *  - **常亮开关可以随时切**：由 `KeepAwake` 直接生效，与连接无关；
 *  - **手机屏幕显示/隐藏开关走协议**：发到输入口的 CONTROL 通道，由 vd-server 执行（Phase 5e）。
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun DisplaySettingsView(
    state: DisplayPanelState,
    onToggleFullscreen: (Boolean) -> Unit,
    onMoveToScreen: (DesktopScreen) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onTogglePhoneScreen: (Boolean) -> Unit,
    onOpenConnectionSetup: () -> Unit,
    onApplyAndReconnect: (dpi: Int, hwaccel: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onCommitDpi: (Int) -> Unit = {},
    onToggleHwaccel: (Boolean) -> Unit = {},
) {
    // 面板 DPI 文本编辑态，初值来自当前配置；提交或响应式流更新后同步。
    var dpiText by remember(state.dpi) { mutableStateOf(state.dpi.toString()) }
    var hwaccel by remember(state.hwaccel) { mutableStateOf(state.hwaccel) }

    ScrollableCardBackdrop(modifier = modifier) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ScreenTitle(
                text = "显示设置",
                style = TextStyle(
                    color = Palette.Text,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            ConnectionSummaryCard(
                phoneHost = state.phoneHost,
                devMode = state.devMode,
                onOpenConnectionSetup = onOpenConnectionSetup,
            )
            DisplayQualityCard(
                state = state,
                dpiText = dpiText,
                onDpiTextChange = { dpiText = it },
                onCommitDpi = onCommitDpi,
                hwaccel = hwaccel,
                onHwaccelChange = { enabled ->
                    hwaccel = enabled
                    onToggleHwaccel(enabled)
                },
                onApplyAndReconnect = onApplyAndReconnect,
            )
            WindowAndDeviceCard(
                state = state,
                onToggleFullscreen = onToggleFullscreen,
                onMoveToScreen = onMoveToScreen,
                onToggleKeepAwake = onToggleKeepAwake,
                onTogglePhoneScreen = onTogglePhoneScreen,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Palette.CardSurface)
            .border(1.dp, Palette.Border, cardShape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Suppress("FunctionNaming")
@Composable
private fun ConnectionSummaryCard(
    phoneHost: String,
    devMode: Boolean,
    onOpenConnectionSetup: () -> Unit,
) {
    val hostSummary = if (phoneHost.isBlank()) "当前主机：未配置" else "当前主机：$phoneHost"
    val adbSummary = if (devMode) "ADB 开发者模式：已开启" else "ADB 开发者模式：未开启"
    SettingsCard {
        SectionTitle("连接")
        WrappingActionRow(horizontalSpacing = 12.dp, verticalSpacing = 10.dp) {
            Column(
                modifier = Modifier.widthIn(min = 200.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(
                    text = hostSummary,
                    style = TextStyle(color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                )
                Body(adbSummary)
            }
            ActionButton(
                label = "连接设置",
                onClick = onOpenConnectionSetup,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun DisplayQualityCard(
    state: DisplayPanelState,
    dpiText: String,
    onDpiTextChange: (String) -> Unit,
    onCommitDpi: (Int) -> Unit,
    hwaccel: Boolean,
    onHwaccelChange: (Boolean) -> Unit,
    onApplyAndReconnect: (dpi: Int, hwaccel: Boolean) -> Unit,
) {
    val hasValidHost = HostValidator.validate(state.phoneHost) is HostValidation.Valid
    val dpiLabel = dpiOverrideLabel()
    val dpiClampNotice = resolveDpiClampNotice(dpiText)
    var dpiFieldHadFocus by remember { mutableStateOf(false) }

    fun commitDpi(): Int {
        val coerced = VdDeployArgs.coerceDpiOverride(dpiText.toIntOrNull() ?: 0)
        onDpiTextChange(coerced.toString())
        onCommitDpi(coerced)
        return coerced
    }

    fun triggerReconnectNow() {
        if (!hasValidHost) return
        val coerced = commitDpi()
        onApplyAndReconnect(coerced, hwaccel)
    }

    SettingsCard {
        SectionTitle("画质（改动已自动保存）")
        Body(dpiLabel)
        NumericTextField(
            value = dpiText,
            onValueChange = onDpiTextChange,
            contentDescription = dpiLabel,
            maxDigits = MAX_DPI_DIGITS,
            onSubmit = { commitDpi() },
            modifier = Modifier
                .widthIn(min = 72.dp, max = 140.dp)
                .onFocusChanged { focusState ->
                    if (focusState.isFocused || focusState.hasFocus) {
                        dpiFieldHadFocus = true
                    } else if (dpiFieldHadFocus) {
                        dpiFieldHadFocus = false
                        commitDpi()
                    }
                },
        )
        dpiClampNotice?.let { notice ->
            LiveStatusText(
                text = notice,
                mode = LiveRegionMode.Polite,
                style = TextStyle(color = Palette.Warning, fontSize = 12.sp, lineHeight = 17.sp),
            )
        }
        LabeledToggleRow(
            title = "硬件加速解码",
            description = "不支持时自动回退为软件解码。",
            checked = hwaccel,
            onCheckedChange = onHwaccelChange,
        )
        if (state.hasPendingQualityReconnect && hasValidHost) {
            PendingReconnectBanner(onReconnectNow = ::triggerReconnectNow)
        }
        if (!hasValidHost) {
            Body("已保存偏好将在前往「连接设置」配置手机 IP 并建立连接后生效。")
        }
        Body(
            formatDecodeStatusText(state.decodeStatus, savedHwaccel = hwaccel),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PendingReconnectBanner(onReconnectNow: () -> Unit) {
    val bannerShape = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(bannerShape)
            .background(Palette.Warning.copy(alpha = BANNER_BG_ALPHA))
            .border(1.dp, Palette.Warning, bannerShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            text = "画质设置已保存，重新连接后对当前会话生效。",
            style = TextStyle(
                color = Palette.Text,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        ActionButton(
            label = "立即重连",
            primary = true,
            onClick = onReconnectNow,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun WindowAndDeviceCard(
    state: DisplayPanelState,
    onToggleFullscreen: (Boolean) -> Unit,
    onMoveToScreen: (DesktopScreen) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onTogglePhoneScreen: (Boolean) -> Unit,
) {
    SettingsCard {
        SectionTitle("窗口")
        LabeledToggleRow(
            title = "全屏（F11）",
            checked = state.fullscreen,
            onCheckedChange = onToggleFullscreen,
        )
        if (state.screens.size > 1) {
            Body("显示器")
            WrappingActionRow(horizontalSpacing = 8.dp, verticalSpacing = 8.dp) {
                state.screens.forEach { screen ->
                    ActionButton(
                        label = screen.label,
                        onClick = { onMoveToScreen(screen) },
                    )
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
        SectionTitle("本机")
        LabeledToggleRow(
            title = "会话期间保持本机屏幕常亮",
            checked = state.keepAwake,
            enabled = state.keepAwakeSupported,
            onCheckedChange = onToggleKeepAwake,
        )
        if (!state.keepAwakeSupported) {
            Body("当前系统不支持保持常亮（仅 Windows 可用）")
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
        SectionTitle("手机")
        LabeledToggleRow(
            title = "显示手机屏幕",
            description = if (!state.phoneScreenEnabled) "需在已连接且输入通道就绪后可用。" else null,
            checked = state.phoneScreenOn,
            enabled = state.phoneScreenEnabled,
            onCheckedChange = onTogglePhoneScreen,
        )
        Body("连接后默认隐藏手机屏幕（全屏黑遮罩，不关物理面板）；打开可临时显示，下次连接恢复默认隐藏。")
        state.phoneScreenHint?.let {
            val mode = if (state.phoneScreenHintIsError) LiveRegionMode.Assertive else LiveRegionMode.Polite
            Body(it, modifier = Modifier.semantics { liveRegion = mode })
        }
    }
}

/**
 * 校验 DPI 文本输入并在超出有效范围时返回礼貌播报的调整提示（`0` 或 `120..480` 有效）。
 */
internal fun resolveDpiClampNotice(dpiText: String): String? {
    val parsed = dpiText.toIntOrNull()
    return if (
        parsed == null ||
        parsed == 0 ||
        parsed in VdDeployArgs.DPI_OVERRIDE_MIN..VdDeployArgs.DPI_OVERRIDE_MAX
    ) {
        null
    } else {
        val clamped = VdDeployArgs.coerceDpiOverride(parsed)
        "当前输入 $parsed 超出有效范围（${VdDeployArgs.DPI_OVERRIDE_MIN}–${VdDeployArgs.DPI_OVERRIDE_MAX}），" +
            "应用时将自动调整为 $clamped。"
    }
}

/**
 * DPI 覆盖输入框的可见标签与无障碍名称（同一来源，保证读屏器与界面文案一致，WCAG 2.2 SC 1.3.1 / 4.1.2）。
 */
internal fun dpiOverrideLabel(): String =
    "DPI 覆盖（0 = 手机自动标定；有效范围 ${VdDeployArgs.DPI_OVERRIDE_MIN}–${VdDeployArgs.DPI_OVERRIDE_MAX}，" +
        "超出范围将自动调整到边界值）"
