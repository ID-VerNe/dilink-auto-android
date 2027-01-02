package com.dilinkauto.client.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.client.R
import com.dilinkauto.client.service.PairingOutcome
import com.dilinkauto.client.service.PairingPromptState
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.TlsIdentity
import kotlinx.coroutines.delay
import kotlin.math.ceil

private const val SAS_GROUP_SIZE = 3
private const val COUNTDOWN_TICK_MS = 1_000L
private const val MILLIS_PER_SECOND = 1_000.0

@Suppress("MagicNumber")
private val SAS_BOX_COLOR = Color(0xFF1E293B)

/** 将 6 位 SAS 码格式化为易核对的分组（如 `482 910`）。 */
internal fun formatSasForDisplay(sasCode: String): String =
    sasCode.chunked(SAS_GROUP_SIZE).joinToString(" ")

/**
 * 首次 TOFU 配对确认弹窗：展示对端设备名、双方证书派生的 6 位短认证码（SAS）、60 秒倒计时与证书指纹前缀，
 * 仅在用户显式点击「信任并连接」后才固定指纹并放行握手；拒绝或超时则明确反馈过期态。
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
fun PairingConfirmationDialog(
    state: PairingPromptState,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    onDismissExpired: () -> Unit,
    nowElapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
) {
    var remainingMs by remember(state.challenge.peerFingerprintSha256, state.deadlineElapsedMs, state.outcome) {
        mutableLongStateOf(
            if (state.outcome == PairingOutcome.EXPIRED) {
                0L
            } else {
                (state.deadlineElapsedMs - nowElapsedMsProvider()).coerceAtLeast(0L)
            },
        )
    }

    LaunchedEffect(state.challenge.peerFingerprintSha256, state.deadlineElapsedMs, state.outcome) {
        if (state.outcome != PairingOutcome.PENDING) {
            remainingMs = 0L
            return@LaunchedEffect
        }
        while (remainingMs > 0L) {
            delay(COUNTDOWN_TICK_MS)
            remainingMs = (state.deadlineElapsedMs - nowElapsedMsProvider()).coerceAtLeast(0L)
        }
    }

    val isExpired = state.outcome == PairingOutcome.EXPIRED || remainingMs <= 0L
    val remainingSeconds = ceil(remainingMs / MILLIS_PER_SECOND).toInt().coerceAtLeast(0)
    val progress = if (state.timeoutMs > 0L) {
        (remainingMs.toFloat() / state.timeoutMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    AlertDialog(
        onDismissRequest = if (isExpired) onDismissExpired else onDecline,
        icon = {
            Icon(
                Icons.Default.Security,
                contentDescription = null,
                tint = if (isExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        },
        title = {
            Text(
                stringResource(
                    if (isExpired) R.string.pairing_expired_title else R.string.pairing_dialog_title,
                ),
            )
        },
        text = {
            PairingDialogBody(
                state = state,
                isExpired = isExpired,
                remainingSeconds = remainingSeconds,
                progress = progress,
            )
        },
        confirmButton = {
            if (isExpired) {
                Button(onClick = onDismissExpired) {
                    Text(stringResource(R.string.action_dismiss))
                }
            } else {
                Button(onClick = onApprove) {
                    Text(stringResource(R.string.pairing_approve_btn))
                }
            }
        },
        dismissButton = if (isExpired) {
            null
        } else {
            {
                OutlinedButton(onClick = onDecline) {
                    Text(stringResource(R.string.pairing_decline_btn))
                }
            }
        },
    )
}

@Suppress("FunctionNaming")
@Composable
private fun PairingDialogBody(
    state: PairingPromptState,
    isExpired: Boolean,
    remainingSeconds: Int,
    progress: Float,
) {
    val challenge = state.challenge
    val spokenDigits = formatSasForSpeech(challenge.sasCode)
    val sasCodeCd = stringResource(R.string.pairing_sas_code_cd, spokenDigits)
    ScrollableDialogBody(horizontalAlignment = Alignment.CenterHorizontally) {
        if (isExpired) {
            LiveStatusText(
                text = stringResource(R.string.pairing_expired_message, challenge.deviceName),
                mode = LiveRegionMode.Polite,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = stringResource(R.string.pairing_dialog_desc, challenge.deviceName),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.pairing_sas_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = formatSasForDisplay(challenge.sasCode),
                fontFamily = FontFamily.Monospace,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SAS_BOX_COLOR, RoundedCornerShape(12.dp))
                    .padding(vertical = 12.dp, horizontal = 16.dp)
                    .semantics { contentDescription = sasCodeCd },
            )
            Spacer(Modifier.height(12.dp))
            PairingCountdownSection(progress = progress, remainingSeconds = remainingSeconds)
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(
                    R.string.pairing_fingerprint_label,
                    TlsIdentity.formatShortFingerprint(challenge.peerFingerprintSha256),
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PairingCountdownSection(
    progress: Float,
    remainingSeconds: Int,
) {
    // 倒计时条与剩余秒数仅作视觉提示，不挂 liveRegion，避免每秒打断 TalkBack 播报（WCAG 4.1.3）。
    LinearProgressIndicator(
        progress = progress,
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primary,
        trackColor = SAS_BOX_COLOR,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.pairing_countdown_remaining, remainingSeconds),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 撤销已配对设备的破坏性操作二次确认弹窗：明确展示设备名与证书前缀，若该设备正处于
 * 活跃会话则额外警示将立即断开当前投屏。
 */
@Suppress("FunctionNaming")
@Composable
fun RevokePairedDeviceDialog(
    device: PairedDevice,
    isActivelyConnected: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shortFingerprint = TlsIdentity.formatShortFingerprint(device.fingerprintSha256)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(28.dp),
            )
        },
        title = { Text(stringResource(R.string.paired_device_revoke_confirm_title)) },
        text = {
            ScrollableDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.paired_device_revoke_confirm_body,
                        device.deviceName,
                        shortFingerprint,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (isActivelyConnected) {
                    Text(
                        text = stringResource(R.string.paired_device_revoke_active_warning),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.paired_device_revoke))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * 设置页「已配对设备」区块：列出所有已固定指纹的接收端，支持撤销。
 */
@Suppress("FunctionNaming")
@Composable
fun PairedDevicesSection(
    devices: List<PairedDevice>,
    onRevoke: (PairedDevice) -> Unit,
) {
    SectionHeading(
        stringResource(R.string.settings_paired_devices),
        modifier = Modifier.padding(bottom = 12.dp),
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        if (devices.isEmpty()) {
            Text(
                text = stringResource(R.string.paired_devices_empty),
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                devices.forEach { device ->
                    PairedDeviceRow(device = device, onRevoke = { onRevoke(device) })
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun PairedDeviceRow(
    device: PairedDevice,
    onRevoke: () -> Unit,
) {
    val revokeCd = stringResource(R.string.paired_device_revoke_cd, device.deviceName)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.deviceName,
                fontWeight = FontWeight.Medium,
                color = Color.White,
            )
            Text(
                text = TlsIdentity.formatShortFingerprint(device.fingerprintSha256),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = Color.Gray,
            )
        }
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = onRevoke,
            modifier = Modifier.semantics { contentDescription = revokeCd },
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.paired_device_revoke))
        }
    }
}
