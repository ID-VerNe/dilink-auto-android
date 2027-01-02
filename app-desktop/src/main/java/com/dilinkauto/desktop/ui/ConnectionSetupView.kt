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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.config.HostValidation
import com.dilinkauto.desktop.config.HostValidator
import com.dilinkauto.desktop.config.PortReachabilityProbe
import com.dilinkauto.desktop.config.ProbeResult
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.TlsIdentity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** 连接向导内部的网络检测状态。 */
internal sealed class ConnectionProbeUiState {
    data object Idle : ConnectionProbeUiState()
    data class Testing(val host: String) : ConnectionProbeUiState()
    data class Done(val result: ProbeResult) : ConnectionProbeUiState()
}

/**
 * 首次启动与更换主机时的引导式连接设置页。
 *
 * 布局遵循已审定的深色桌面卡片设计：
 *  - 居中卡片（最大宽度 520dp），含手机 IP 输入与校验、端口 9637 实时连通性测试、
 *    最近连接列表一键回填、ADB 开发者模式显式同意开关，以及主操作「连接」和次级入口「打开显示设置」。
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun ConnectionSetupView(
    initialHost: String,
    initialDevMode: Boolean,
    recentHosts: List<String>,
    onConnect: (host: String, devMode: Boolean) -> Unit,
    onOpenDisplaySettings: () -> Unit,
    modifier: Modifier = Modifier,
    onDevModeChange: (Boolean) -> Unit = {},
    pairedDevices: List<PairedDevice> = emptyList(),
    onRevokePairedDevice: (fingerprintSha256: String) -> Unit = {},
    probeHost: suspend (String) -> ProbeResult = { PortReachabilityProbe.probe(it) },
    initialProbeState: ConnectionProbeUiState = ConnectionProbeUiState.Idle,
) {
    var hostInput by remember(initialHost) { mutableStateOf(initialHost) }
    var devMode by remember(initialDevMode) { mutableStateOf(initialDevMode) }
    var probeState by remember(initialHost, initialProbeState) { mutableStateOf(initialProbeState) }
    var showValidationError by remember { mutableStateOf(false) }
    var confirmingRevokeFp by remember(pairedDevices) { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    var probeJob by remember { mutableStateOf<Job?>(null) }

    val validation = HostValidator.validate(hostInput)
    val isValid = validation is HostValidation.Valid
    val validationError = (validation as? HostValidation.Invalid)?.reason
    val isTesting = probeState is ConnectionProbeUiState.Testing

    fun updateHost(next: String) {
        hostInput = next
        showValidationError = next.isNotBlank()
        probeJob?.cancel()
        probeJob = null
        probeState = ConnectionProbeUiState.Idle
    }

    fun runConnectivityTest() {
        val valid = validation as? HostValidation.Valid
        if (valid == null) {
            showValidationError = true
            return
        }
        probeJob?.cancel()
        probeState = ConnectionProbeUiState.Testing(valid.host)
        probeJob = coroutineScope.launch {
            val result = probeHost(valid.host)
            probeState = ConnectionProbeUiState.Done(result)
        }
    }

    fun submitConnection() {
        val valid = validation as? HostValidation.Valid
        if (valid != null) {
            onConnect(valid.host, devMode)
        } else {
            showValidationError = true
        }
    }

    ScrollableCardBackdrop(modifier = modifier) {
        val cardShape = RoundedCornerShape(12.dp)
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(cardShape)
                .background(Palette.CardSurface)
                .border(1.dp, Palette.Border, cardShape)
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 卡片标题与引导说明
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ScreenTitle(
                    text = "连接手机",
                    style = TextStyle(
                        color = Palette.Text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                BasicText(
                    text = "输入手机端 DiLink Auto 应用中显示的 IP 地址（确保手机与本机在同一局域网或手机热点下）。",
                    style = TextStyle(color = Palette.TextDim, fontSize = 13.sp, lineHeight = 19.sp),
                )
            }

            // 手机 IP 输入 + 测试连接 + 实时状态行
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val hostLabel = "手机 IP 地址"
                val activeValidationError = validationError.takeIf { showValidationError }
                BasicText(
                    text = hostLabel,
                    style = TextStyle(color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextInputField(
                        value = hostInput,
                        onValueChange = ::updateHost,
                        contentDescription = hostLabel,
                        placeholder = "例如 192.168.43.1",
                        isError = showValidationError && !isValid,
                        errorMessage = activeValidationError,
                        onSubmit = { submitConnection() },
                        modifier = Modifier.weight(1f),
                    )
                    ActionButton(
                        label = if (isTesting) "检测中…" else "测试连接",
                        onClick = ::runConnectivityTest,
                        enabled = !isTesting && hostInput.isNotBlank(),
                    )
                }

                // 校验错误或端口 9637 可达性状态反馈
                when {
                    activeValidationError != null -> {
                        LiveStatusText(
                            text = activeValidationError,
                            mode = LiveRegionMode.Assertive,
                            style = TextStyle(color = Palette.Error, fontSize = 12.sp),
                        )
                    }

                    probeState is ConnectionProbeUiState.Testing -> {
                        LiveStatusText(
                            text = "正在检测端口 ${Ports.DEFAULT_PORT} 连通性…",
                            mode = LiveRegionMode.Polite,
                            style = TextStyle(color = Palette.TextDim, fontSize = 12.sp),
                        )
                    }

                    probeState is ConnectionProbeUiState.Done -> {
                        when (val result = (probeState as ConnectionProbeUiState.Done).result) {
                            is ProbeResult.Reachable -> {
                                LiveStatusText(
                                    text = "✓ 端口 ${result.port} 可达（${result.latencyMs} ms）",
                                    mode = LiveRegionMode.Polite,
                                    style = TextStyle(color = Palette.AccentText, fontSize = 12.sp),
                                )
                            }

                            is ProbeResult.Unreachable -> {
                                LiveStatusText(
                                    text = "✕ 端口 ${result.port} 不可达：${result.reason}",
                                    mode = LiveRegionMode.Assertive,
                                    style = TextStyle(color = Palette.Error, fontSize = 12.sp, lineHeight = 17.sp),
                                )
                            }
                        }
                    }
                }
            }

            // 最近连接列表（仅在有历史主机时展示）
            if (recentHosts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(
                        text = "最近连接",
                        style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    )
                    val listShape = RoundedCornerShape(8.dp)
                    val rowShape = RoundedCornerShape(6.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(listShape)
                            .background(Palette.ListSurface)
                            .border(1.dp, Palette.Border, listShape),
                    ) {
                        recentHosts.forEachIndexed { index, host ->
                            if (index > 0) {
                                Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 24.dp)
                                    .accessibleFocusRing(rowShape)
                                    .clickable(role = Role.Button) { updateHost(host) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    text = host,
                                    style = TextStyle(color = Palette.Text, fontSize = 13.sp),
                                )
                                BasicText(
                                    text = "›",
                                    style = TextStyle(color = Palette.TextDim, fontSize = 16.sp),
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                }
            }

            // 已配对手机列表（支持查看指纹、配对日期及两步内联取消配对）
            if (pairedDevices.isNotEmpty()) {
                PairedPhonesSection(
                    pairedDevices = pairedDevices,
                    confirmingFingerprint = confirmingRevokeFp,
                    onRequestRevoke = { confirmingRevokeFp = it },
                    onCancelRevoke = { confirmingRevokeFp = null },
                    onConfirmRevoke = { fp ->
                        confirmingRevokeFp = null
                        onRevokePairedDevice(fp)
                    },
                )
            }

            // ADB 开发者模式显式同意开关（切换即刻落盘，避免切页丢失）
            LabeledToggleRow(
                title = "启用 ADB 开发者模式",
                description = "仅当手机未运行 Shizuku 时需要。开启后将调用电脑端调试工具部署服务。",
                checked = devMode,
                onCheckedChange = { enabled ->
                    devMode = enabled
                    onDevModeChange(enabled)
                },
            )

            // 底部主操作与次级入口
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ActionButton(
                    label = "连接",
                    primary = true,
                    enabled = isValid,
                    onClick = { submitConnection() },
                    modifier = Modifier.fillMaxWidth(),
                )
                val linkShape = RoundedCornerShape(6.dp)
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 24.dp)
                        .accessibleFocusRing(linkShape)
                        .clip(linkShape)
                        .clickable(role = Role.Button, onClick = onOpenDisplaySettings)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "打开显示设置",
                        style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }
        }
    }
}

/** 格式化已配对手机的短 SHA-256 指纹与配对日期（如 `A4:9F:2C:81 · 配对于 2026-12-28`）。 */
internal fun formatPairedDeviceMeta(device: PairedDevice): String {
    val shortFp = TlsIdentity.formatShortFingerprint(device.fingerprintSha256)
    if (device.pairedAtMs <= 0L) return shortFp
    val date = Instant.ofEpochMilli(device.pairedAtMs)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toString()
    return "$shortFp · 配对于 $date"
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun PairedPhonesSection(
    pairedDevices: List<PairedDevice>,
    confirmingFingerprint: String?,
    onRequestRevoke: (String) -> Unit,
    onCancelRevoke: () -> Unit,
    onConfirmRevoke: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(
            text = "已配对手机",
            style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium),
        )
        val listShape = RoundedCornerShape(8.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(listShape)
                .background(Palette.ListSurface)
                .border(1.dp, Palette.Border, listShape),
        ) {
            pairedDevices.forEachIndexed { index, device ->
                if (index > 0) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
                }
                PairedPhoneRow(
                    device = device,
                    isConfirming = confirmingFingerprint == device.fingerprintSha256,
                    onRequestRevoke = { onRequestRevoke(device.fingerprintSha256) },
                    onCancelRevoke = onCancelRevoke,
                    onConfirmRevoke = { onConfirmRevoke(device.fingerprintSha256) },
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PairedPhoneRow(
    device: PairedDevice,
    isConfirming: Boolean,
    onRequestRevoke: () -> Unit,
    onCancelRevoke: () -> Unit,
    onConfirmRevoke: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BasicText(
                text = device.deviceName,
                style = TextStyle(color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            )
            BasicText(
                text = formatPairedDeviceMeta(device),
                style = TextStyle(
                    color = Palette.TextDim,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                ),
            )
        }
        if (isConfirming) {
            WrappingActionRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                InlineRevokeConfirmButton(
                    label = "确认取消",
                    danger = true,
                    onClick = onConfirmRevoke,
                )
                InlineRevokeConfirmButton(
                    label = "取消",
                    danger = false,
                    onClick = onCancelRevoke,
                )
            }
        } else {
            InlineRevokeConfirmButton(
                label = "取消配对",
                danger = false,
                onClick = onRequestRevoke,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun InlineRevokeConfirmButton(
    label: String,
    danger: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val bgColor = if (danger) Palette.DangerContainer else Palette.Button
    val textColor = if (danger) Palette.OnDangerContainer else Palette.Text
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 32.dp)
            .accessibleFocusRing(shape, showInnerGap = danger)
            .clip(shape)
            .background(bgColor)
            .then(if (danger) Modifier else Modifier.border(1.dp, Palette.Border, shape))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}
