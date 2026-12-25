package com.dilinkauto.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus
import com.dilinkauto.protocol.Ipv4Validator

/**
 * The car-setup step's install-status section, extracted from OnboardingScreen
 * (audit R3-SRP-05). Shows the live install status from
 * [com.dilinkauto.client.service.ConnectionService.installStatusFlow] with the
 * appropriate action button (install / retry on auth / retry on error / skip
 * while installing) and an expandable inline manual car IP field.
 *
 * Status colors come from [InstallStatusVisuals] — shared with the main
 * screen's install card (audit R3-DRY-10).
 */
@Composable
internal fun CarSetupInstallSection(
    installStatus: String,
    installStatusKind: InstallStatus?,
    onInstallOnCar: (String?) -> Unit,
    onSkip: () -> Unit,
    carInstallBtn: String,
    carSkipBtn: String,
    onDismissError: () -> Unit = {}
) {
    val context = LocalContext.current
    // C-6：优先结构化枚举；无枚举信号时回落旧串 parse 兜底（兼容旧 producer / 历史串）。
    val status = installStatusKind ?: InstallStatus.parse(installStatus)

    var manualIp by rememberSaveable { mutableStateOf("") }
    var showManualIp by rememberSaveable { mutableStateOf(false) }
    var ipValidationError by remember { mutableStateOf<String?>(null) }

    // 失败时自动展开手动 IP 输入框，空闲态默认折叠以保持页面简洁。
    LaunchedEffect(status) {
        if (status == InstallStatus.ERROR) {
            showManualIp = true
        }
    }

    fun submitInstall() {
        val trimmed = if (showManualIp) manualIp.trim().takeIf { it.isNotEmpty() } else null
        if (trimmed != null && !Ipv4Validator.isStrict(trimmed)) {
            ipValidationError = context.getString(R.string.car_install_status_invalid_ip, trimmed)
            return
        }
        ipValidationError = null
        onInstallOnCar(trimmed)
    }

    when (status) {
        InstallStatus.DONE -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = InstallStatusVisuals.DoneColor, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(installStatus, style = MaterialTheme.typography.labelLarge, color = InstallStatusVisuals.DoneColor)
            }
            Spacer(Modifier.height(8.dp))
        }
        InstallStatus.AUTH_NEEDED -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1D2026)),
                border = BorderStroke(1.dp, Color(0xFF414753).copy(alpha = 0.4f))
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF332211))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = InstallStatusVisuals.AttentionColor, modifier = Modifier.size(20.dp))
                        Text(
                            installStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = InstallStatusVisuals.AttentionColor,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                ipValidationError = null
                                onDismissError()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                stringResource(R.string.updates_dismiss_btn),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFFFE0B2)
                            )
                        }
                    }
                    Divider(color = Color(0xFF414753).copy(alpha = 0.3f))
                    Column(modifier = Modifier.padding(16.dp)) {
                        if (showManualIp) {
                            ManualCarIpField(
                                value = manualIp,
                                onValueChange = {
                                    manualIp = it
                                    ipValidationError = null
                                },
                                errorText = ipValidationError
                            )
                            Spacer(Modifier.height(12.dp))
                        } else {
                            TextButton(
                                onClick = { showManualIp = true },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                            ) {
                                Text(stringResource(R.string.manual_ip), style = MaterialTheme.typography.bodySmall)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        InstallRetryButton(onClick = ::submitInstall, label = stringResource(R.string.car_app_retry))
                    }
                }
            }
        }
        InstallStatus.ERROR -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1D2026)),
                border = BorderStroke(1.dp, Color(0xFF414753).copy(alpha = 0.4f))
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF93000A).copy(alpha = 0.35f))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = InstallStatusVisuals.ErrorColor,
                            modifier = Modifier.padding(top = 2.dp).size(20.dp)
                        )
                        Text(
                            installStatus,
                            style = MaterialTheme.typography.bodyMedium,
                            color = InstallStatusVisuals.ErrorColor,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                ipValidationError = null
                                onDismissError()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                stringResource(R.string.updates_dismiss_btn),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFFFDAD6)
                            )
                        }
                    }
                    Divider(color = Color(0xFF414753).copy(alpha = 0.3f))
                    Column(modifier = Modifier.padding(16.dp)) {
                        ManualCarIpField(
                            value = manualIp,
                            onValueChange = {
                                manualIp = it
                                ipValidationError = null
                            },
                            errorText = ipValidationError
                        )
                        Spacer(Modifier.height(12.dp))
                        InstallRetryButton(onClick = ::submitInstall, label = stringResource(R.string.car_app_retry))
                    }
                }
            }
        }
        else -> {
            // In-progress (searching/connecting/checking/pushing/installing/launching) or idle.
            if (status.isInProgress) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2332))
                ) {
                    InstallStageProgress(status = installStatus, statusKind = status)
                }
            } else {
                // Idle — offer the initial install button and collapsible manual IP option.
                if (showManualIp) {
                    ManualCarIpField(
                        value = manualIp,
                        onValueChange = {
                            manualIp = it
                            ipValidationError = null
                        },
                        errorText = ipValidationError
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Button(
                    onClick = ::submitInstall,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A73E8))
                ) {
                    Icon(Icons.Default.DirectionsCar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(carInstallBtn, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = {
                    showManualIp = !showManualIp
                    if (!showManualIp) ipValidationError = null
                }) {
                    Text(stringResource(R.string.manual_ip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    // 安装进行中也保持「暂时跳过」可点击，避免安装卡住时阻断引导。
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onSkip) {
        Text(carSkipBtn, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * 可复用的内联车机 IP 输入框（引导页与主页车机安装卡片共用）。
 */
@Composable
internal fun ManualCarIpField(
    value: String,
    onValueChange: (String) -> Unit,
    errorText: String?,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        isError = errorText != null,
        label = { Text(stringResource(R.string.car_install_ip_label)) },
        placeholder = { Text(stringResource(R.string.car_ip_hint), color = Color.Gray) },
        supportingText = {
            Text(
                text = errorText ?: stringResource(R.string.car_install_ip_hint),
                color = if (errorText != null) InstallStatusVisuals.ErrorColor else Color.Gray,
                style = MaterialTheme.typography.bodySmall
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = RoundedCornerShape(10.dp)
    )
}

@Composable
private fun InstallRetryButton(onClick: () -> Unit, label: String) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A73E8))
    ) {
        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Stage checklist shown during install. Kept public because the in-card stage
 * progress visualization lives here (the legacy InstallStatusCard that shared
 * it has been removed); the onboarding step is the only current caller.
 */
@Composable
fun InstallStageProgress(
    status: String,
    statusKind: InstallStatus = InstallStatus.parse(status)
) {
    val stageIndex = statusKind.stageIndex()
    Column(modifier = Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp), strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White, fontWeight = FontWeight.Medium)
        }
        if (stageIndex >= 0) {
            Spacer(Modifier.height(10.dp))
            InstallStatus.stageKeywords.forEachIndexed { index, (_, labelRes) ->
                val stageState = when {
                    index < stageIndex -> "done"
                    index == stageIndex -> "active"
                    else -> "pending"
                }
                Row(
                    modifier = Modifier.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                        when (stageState) {
                            "done" -> Icon(Icons.Default.CheckCircle, contentDescription = null,
                                tint = InstallStatusVisuals.DoneColor, modifier = Modifier.size(12.dp))
                            "active" -> CircularProgressIndicator(
                                modifier = Modifier.size(12.dp), strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary)
                            "pending" -> Box(modifier = Modifier
                                .size(6.dp)
                                .background(Color(0xFF30363D), RoundedCornerShape(3.dp)))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(labelRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = when (stageState) {
                            "done" -> InstallStatusVisuals.DoneColor
                            "active" -> Color.White
                            // #757575 on the #1A2332 stage card measured 3.43:1 at
                            // 12sp; onSurfaceVariant measures 7.45:1 (audit UX-05).
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}
