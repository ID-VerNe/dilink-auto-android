package com.dilinkauto.client.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus

/**
 * 车机安装步骤的实时安装状态展示区（audit R3-SRP-05）。
 *
 * 仅展示来自 [com.dilinkauto.client.service.ConnectionService.installStatusFlow]
 * 的进度/成功/授权提示/错误反馈，以及可展开的手动车机 IP 输入；主操作按钮
 * （安装/重试/继续）与次操作按钮（暂时跳过）统一由 [OnboardingScreen] 底部
 * 固定操作栏承载，避免出现重复按钮或小屏裁切。
 *
 * 状态色复用 [InstallStatusVisuals]（audit R3-DRY-10）。
 */
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
internal fun CarSetupInstallSection(
    installStatus: String,
    installStatusKind: InstallStatus?,
    manualIp: String = "",
    onManualIpChange: (String) -> Unit = {},
    showManualIp: Boolean = false,
    onToggleManualIp: () -> Unit = {},
    ipValidationError: String? = null,
    onDismissError: () -> Unit = {},
    onShareCarApk: () -> Unit = {},
    isSharingCarApk: Boolean = false,
) {
    // C-6：优先结构化枚举；无枚举信号时回落旧串 parse 兜底（兼容旧 producer / 历史串）。
    val status = installStatusKind ?: InstallStatus.parse(installStatus)

    when (status) {
        InstallStatus.DONE -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = InstallStatusVisuals.DoneColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.labelLarge,
                    color = InstallStatusVisuals.DoneColor,
                )
            }
        }
        InstallStatus.AUTH_NEEDED -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = InstallStatusVisuals.AttentionColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = InstallStatusVisuals.AttentionColor,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissError) {
                    Text(stringResource(R.string.updates_dismiss_btn))
                }
            }
        }
        InstallStatus.ERROR -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = InstallStatusVisuals.ErrorColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.bodyMedium,
                    color = InstallStatusVisuals.ErrorColor,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissError) {
                    Text(stringResource(R.string.updates_dismiss_btn))
                }
            }
        }
        else -> {
            if (status.isInProgress) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    InstallStageProgress(status = installStatus, statusKind = status)
                }
            }
        }
    }

    // 手动车机 IP：空闲 / 授权等待 / 错误态可编辑，进行中与完成态隐藏。
    if (!status.isInProgress && status != InstallStatus.DONE) {
        if (showManualIp) {
            Spacer(Modifier.height(12.dp))
            ManualCarIpField(
                value = manualIp,
                onValueChange = onManualIpChange,
                errorText = ipValidationError,
            )
            Spacer(Modifier.height(4.dp))
        }
        DisclosureTextButton(
            expanded = showManualIp,
            onClick = onToggleManualIp,
            label = stringResource(R.string.manual_ip),
        )
        // issue #525：ADB 安装不可用时，经系统分享菜单（LocalSend 等）把车机包发到车机。
        ShareCarApkButton(
            isSharing = isSharingCarApk,
            onClick = onShareCarApk,
        )
    }
}

/**
 * 分享车机 APK 按钮（主页与引导页共用）：准备期间禁用并展示内联进度圈，不改变卡片高度。
 */
@Suppress("FunctionNaming")
@Composable
internal fun ShareCarApkButton(
    isSharing: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = !isSharing,
        modifier = if (isSharing) {
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        } else {
            Modifier
        },
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
    ) {
        if (isSharing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.share_preparing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Icon(
                Icons.Default.Share,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.share_car_apk),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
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
    modifier: Modifier = Modifier,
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
                style = MaterialTheme.typography.bodySmall,
                modifier = if (errorText != null) {
                    Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                } else {
                    Modifier
                },
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = RoundedCornerShape(10.dp),
    )
}

/**
 * Stage checklist shown during install. Kept public because the in-card stage
 * progress visualization lives here (the legacy InstallStatusCard that shared
 * it has been removed); the onboarding step is the only current caller.
 */
@Composable
fun InstallStageProgress(
    status: String,
    statusKind: InstallStatus = InstallStatus.parse(status),
) {
    val stageIndex = statusKind.stageIndex()
    Column(modifier = Modifier.padding(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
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
                val stageStateDesc = stringResource(
                    when (stageState) {
                        "done" -> R.string.install_stage_done
                        "active" -> R.string.install_stage_active
                        else -> R.string.install_stage_pending
                    },
                )
                Row(
                    modifier = Modifier
                        .padding(vertical = 2.dp)
                        .semantics(mergeDescendants = true) {
                            stateDescription = stageStateDesc
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                        when (stageState) {
                            "done" -> Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = InstallStatusVisuals.DoneColor,
                                modifier = Modifier.size(12.dp),
                            )
                            "active" -> CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            "pending" -> Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp)),
                            )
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
                        },
                    )
                }
            }
        }
    }
}
