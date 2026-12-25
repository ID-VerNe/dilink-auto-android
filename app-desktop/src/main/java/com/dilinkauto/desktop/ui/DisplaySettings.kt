package com.dilinkauto.desktop.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.config.HostValidation
import com.dilinkauto.desktop.config.HostValidator
import com.dilinkauto.desktop.display.DesktopScreen
import com.dilinkauto.protocol.VdDeployArgs

/**
 * 显示面板要展示的全部状态。
 *
 * 收成一个数据类是为了让 [DesktopWindow] 的调用点保持可读——否则这个面板要
 * 传十来个零散参数（连接目标/dev_mode + Phase 5a 的全屏/多显示器 + DPI 覆盖，5b 的硬解，5d 的常亮）。
 */
data class DisplayPanelState(
    /** 当前配置的手机 IP / 主机名（未配置时为空串）。 */
    val phoneHost: String,
    /** 是否开启 ADB 开发者模式（无 Shizuku 时调用本机 adb.exe 部署）。 */
    val devMode: Boolean,
    val screens: List<DesktopScreen>,
    val fullscreen: Boolean,
    /** 当前配置的 DPI 覆盖；0 = 手机自动标定。 */
    val dpi: Int,
    /** 当前配置是否启用硬解。 */
    val hwaccel: Boolean,
    /** 解码器实际在用硬解吗（回退软解后为 false）。 */
    val hardwareInUse: Boolean,
    val keepAwake: Boolean,
    val keepAwakeSupported: Boolean,
    /** 手机屏幕的期望显示状态（连上后默认隐藏：全屏黑遮罩，不熄物理面板；这里是"显示/隐藏"的意图）。 */
    val phoneScreenOn: Boolean,
    /** 命令没进入输入通道时的提示（audit WIN-12）；null = 无需提示。 */
    val phoneScreenHint: String? = null,
    /** [phoneScreenHint] 是否为失败提示（失败使用 Assertive，成功反馈使用 Polite）。 */
    val phoneScreenHintIsError: Boolean = false,
    /** 是否有活动会话可以下达屏幕电源命令（无会话时禁用开关）。 */
    val phoneScreenEnabled: Boolean,
)

/**
 * 显示设置面板（左侧导航的第三页）。
 *
 * 交互约定：
 *  - **手机 IP / ADB 开发者模式 / DPI / 硬解改了必须重连**：统一通过「应用并重连」落盘到
 *    `config.json` 并重新握手，用户不再需要手改配置文件；
 *  - **全屏 / 换显示器是本机窗口行为**：不需要重连，点一下即可；
 *  - **常亮开关可以随时切**：由 `KeepAwake` 直接生效，与连接无关；
 *  - **手机屏幕显示/隐藏开关走协议**：发到输入口的 CONTROL 通道，由 vd-server 执行（Phase 5e）。
 */
@Composable
internal fun DisplaySettingsView(
    state: DisplayPanelState,
    onToggleFullscreen: (Boolean) -> Unit,
    onMoveToScreen: (DesktopScreen) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onTogglePhoneScreen: (Boolean) -> Unit,
    onOpenConnectionSetup: () -> Unit,
    onApplyAndReconnect: (phoneHost: String, devMode: Boolean, dpi: Int, hwaccel: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 面板自己的编辑态，初值来自当前配置；"应用并重连"后与配置同步。
    var hostText by remember(state.phoneHost) { mutableStateOf(state.phoneHost) }
    var devMode by remember(state.devMode) { mutableStateOf(state.devMode) }
    var hostError by remember(state.phoneHost) { mutableStateOf<String?>(null) }
    var dpiText by remember(state.dpi) { mutableStateOf(state.dpi.toString()) }
    var hwaccel by remember(state.hwaccel) { mutableStateOf(state.hwaccel) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Palette.Backdrop)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionTitle("连接（改动需重连）")
        Body("手机 IP 地址（与手机端 DiLink Auto 显示的地址一致）")
        Row(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextInputField(
                value = hostText,
                onValueChange = {
                    hostText = it
                    hostError = null
                },
                placeholder = "例如 192.168.43.1",
                isError = hostError != null,
                modifier = Modifier.weight(1f),
            )
            ActionButton(
                label = "打开连接向导",
                onClick = onOpenConnectionSetup,
                modifier = Modifier.height(40.dp),
            )
        }
        hostError?.let {
            BasicText(it, style = TextStyle(color = Palette.Error, fontSize = 12.sp))
        }
        CheckRow(
            label = "启用 ADB 开发者模式（手机无 Shizuku 时调用本机 adb.exe 部署服务）",
            checked = devMode,
            onCheckedChange = { devMode = it },
        )

        Spacer(Modifier.height(6.dp))
        SectionTitle("画质（改动需重连）")
        val dpiLabel = dpiOverrideLabel()
        Body(dpiLabel)
        BasicTextField(
            value = dpiText,
            onValueChange = { input -> dpiText = input.filter(Char::isDigit).take(3) },
            singleLine = true,
            textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp),
            cursorBrush = SolidColor(Palette.Accent),
            modifier = Modifier
                .widthIn(min = 72.dp, max = 140.dp)
                .semantics { contentDescription = dpiLabel }
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.InputSurface)
                .border(1.dp, Palette.Border, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        CheckRow(
            label = "D3D11VA 硬解（不支持时自动回退软解）",
            checked = hwaccel,
            onCheckedChange = { hwaccel = it },
        )
        ActionButton(
            label = "应用并重连",
            primary = true,
            onClick = {
                when (val result = HostValidator.validate(hostText)) {
                    is HostValidation.Valid -> {
                        hostError = null
                        onApplyAndReconnect(
                            result.host,
                            devMode,
                            dpiText.toIntOrNull() ?: 0,
                            hwaccel,
                        )
                    }

                    is HostValidation.Invalid -> {
                        hostError = result.reason
                    }
                }
            },
        )
        Body(
            if (state.hwaccel) {
                if (state.hardwareInUse) "当前解码：硬解" else "当前解码：硬解已回退为软解"
            } else {
                "当前解码：软解"
            },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )

        Spacer(Modifier.height(6.dp))
        SectionTitle("窗口")
        CheckRow(
            label = "全屏（F11）",
            checked = state.fullscreen,
            onCheckedChange = onToggleFullscreen,
        )
        if (state.screens.size > 1) {
            Body("显示器")
            state.screens.forEach { screen ->
                ActionButton(
                    label = screen.label,
                    onClick = { onMoveToScreen(screen) },
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        SectionTitle("本机")
        CheckRow(
            label = "会话期间保持本机屏幕常亮",
            checked = state.keepAwake,
            enabled = state.keepAwakeSupported,
            onCheckedChange = onToggleKeepAwake,
        )
        if (!state.keepAwakeSupported) {
            Body("本机不支持（仅 Windows 可用；需 JNA 能加载 kernel32）")
        }

        Spacer(Modifier.height(6.dp))
        SectionTitle("手机")
        CheckRow(
            label = "显示手机屏幕",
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
 * DPI 覆盖输入框的可见标签与无障碍名称（同一来源，保证读屏器与界面文案一致，WCAG 2.2 SC 1.3.1 / 4.1.2）。
 */
internal fun dpiOverrideLabel(): String =
    "DPI 覆盖（0 = 手机自动标定；有效范围 ${VdDeployArgs.DPI_OVERRIDE_MIN}–${VdDeployArgs.DPI_OVERRIDE_MAX}，越界会被夹紧）"
