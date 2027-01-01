package com.dilinkauto.client.ui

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.client.R
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PairingChallenge
import com.dilinkauto.protocol.TlsIdentity

private const val SAS_GROUP_SIZE = 3

@Suppress("MagicNumber")
private val SAS_BOX_COLOR = Color(0xFF1E293B)

/** 将 6 位 SAS 码格式化为易核对的分组（如 `482 910`）。 */
internal fun formatSasForDisplay(sasCode: String): String =
    sasCode.chunked(SAS_GROUP_SIZE).joinToString(" ")

/**
 * 首次 TOFU 配对确认弹窗：展示对端设备名、双方证书派生的 6 位短认证码（SAS）与证书指纹前缀，
 * 仅在用户显式点击「信任并连接」后才固定指纹并放行握手；拒绝或关闭则立刻断开连接。
 */
@Suppress("FunctionNaming")
@Composable
fun PairingConfirmationDialog(
    challenge: PairingChallenge,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        icon = {
            Icon(
                Icons.Default.Security,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        },
        title = { Text(stringResource(R.string.pairing_dialog_title)) },
        text = { PairingDialogBody(challenge) },
        confirmButton = {
            Button(onClick = onApprove) {
                Text(stringResource(R.string.pairing_approve_btn))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDecline) {
                Text(stringResource(R.string.pairing_decline_btn))
            }
        },
    )
}

@Suppress("FunctionNaming")
@Composable
private fun PairingDialogBody(challenge: PairingChallenge) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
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
                .padding(vertical = 12.dp, horizontal = 16.dp),
        )
        Spacer(Modifier.height(10.dp))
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

/**
 * 设置页「已配对设备」区块：列出所有已固定指纹的接收端，支持一键撤销。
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
private fun PairedDeviceRow(
    device: PairedDevice,
    onRevoke: () -> Unit,
) {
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
        TextButton(onClick = onRevoke) {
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
