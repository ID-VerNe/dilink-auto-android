package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.desktop.config.HostValidation
import com.dilinkauto.desktop.config.HostValidator
import com.dilinkauto.desktop.config.PortReachabilityProbe
import com.dilinkauto.desktop.config.ProbeResult
import com.dilinkauto.protocol.Ports
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
@Composable
internal fun ConnectionSetupView(
    initialHost: String,
    initialDevMode: Boolean,
    recentHosts: List<String>,
    onConnect: (host: String, devMode: Boolean) -> Unit,
    onOpenDisplaySettings: () -> Unit,
    modifier: Modifier = Modifier,
    probeHost: suspend (String) -> ProbeResult = { PortReachabilityProbe.probe(it) },
    initialProbeState: ConnectionProbeUiState = ConnectionProbeUiState.Idle,
) {
    var hostInput by remember(initialHost) { mutableStateOf(initialHost) }
    var devMode by remember(initialDevMode) { mutableStateOf(initialDevMode) }
    var probeState by remember(initialHost, initialProbeState) { mutableStateOf(initialProbeState) }
    var showValidationError by remember { mutableStateOf(false) }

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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Palette.Backdrop)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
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
                BasicText(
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
                        modifier = Modifier.weight(1f),
                    )
                    ActionButton(
                        label = if (isTesting) "检测中…" else "测试连接",
                        onClick = ::runConnectivityTest,
                        enabled = !isTesting && hostInput.isNotBlank(),
                        modifier = Modifier.height(40.dp),
                    )
                }

                // 校验错误或端口 9637 可达性状态反馈
                when {
                    activeValidationError != null -> {
                        BasicText(
                            text = activeValidationError,
                            style = TextStyle(color = Palette.Error, fontSize = 12.sp),
                        )
                    }

                    probeState is ConnectionProbeUiState.Testing -> {
                        BasicText(
                            text = "正在检测端口 ${Ports.DEFAULT_PORT} 连通性…",
                            style = TextStyle(color = Palette.TextDim, fontSize = 12.sp),
                        )
                    }

                    probeState is ConnectionProbeUiState.Done -> {
                        when (val result = (probeState as ConnectionProbeUiState.Done).result) {
                            is ProbeResult.Reachable -> {
                                BasicText(
                                    text = "✓ 端口 ${result.port} 可达（${result.latencyMs} ms）",
                                    style = TextStyle(color = Palette.AccentText, fontSize = 12.sp),
                                )
                            }

                            is ProbeResult.Unreachable -> {
                                BasicText(
                                    text = "✕ 端口 ${result.port} 不可达：${result.reason}",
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
                    BasicText(
                        text = "最近连接",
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
                        recentHosts.forEachIndexed { index, host ->
                            if (index > 0) {
                                Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { updateHost(host) }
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
                                )
                            }
                        }
                    }
                }
            }

            // ADB 开发者模式显式同意开关
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { devMode = !devMode }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    BasicText(
                        text = "启用 ADB 开发者模式",
                        style = TextStyle(color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    )
                    BasicText(
                        text = "仅当手机未运行 Shizuku 时需要。开启后将调用本机 adb.exe 部署服务。",
                        style = TextStyle(color = Palette.TextDim, fontSize = 12.sp, lineHeight = 17.sp),
                    )
                }
                ToggleSwitch(
                    checked = devMode,
                    onCheckedChange = { devMode = it },
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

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
                    onClick = {
                        val valid = validation as? HostValidation.Valid
                        if (valid != null) {
                            onConnect(valid.host, devMode)
                        } else {
                            showValidationError = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenDisplaySettings)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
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
