package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.SectionHeading
import com.dilinkauto.server.ui.formatSasForSpeech
import com.dilinkauto.server.ui.liveStatusRegion

private const val SAS_GROUP_SIZE = 3

/**
 * 首次 TOFU mTLS 配对期间在车机启动页展示的 6 位短验证码（SAS）卡片。
 *
 * 驾驶员核对车机与手机上显示的 6 位数字一致后，在两端显式确认即可完成证书固定与握手。
 */
@Suppress("FunctionNaming")
@Composable
internal fun PairingSasBanner(
    sasCode: String,
    modifier: Modifier = Modifier,
    awaitingConfirmation: Boolean = false,
    onConfirm: (() -> Unit)? = null,
    onDecline: (() -> Unit)? = null,
) {
    val formattedCode = sasCode.chunked(SAS_GROUP_SIZE).joinToString(" ")
    val spokenDigits = formatSasForSpeech(sasCode)
    val title = stringResource(R.string.pairing_sas_title)
    val hint = stringResource(R.string.pairing_sas_hint)
    val codeAnnouncement = stringResource(R.string.pairing_sas_code_cd, spokenDigits)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .liveStatusRegion(mode = LiveRegionMode.Polite),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SectionHeading(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                textAlign = TextAlign.Center,
            )
            Text(
                text = formattedCode,
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { contentDescription = codeAnnouncement },
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                textAlign = TextAlign.Center,
            )
            if (awaitingConfirmation && onConfirm != null && onDecline != null) {
                PairingSasActions(onConfirm = onConfirm, onDecline = onDecline)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PairingSasActions(
    onConfirm: () -> Unit,
    onDecline: () -> Unit,
) {
    Row(
        modifier = Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onClick = onDecline) {
            Text(stringResource(R.string.pairing_decline_btn))
        }
        Button(onClick = onConfirm) {
            Text(stringResource(R.string.pairing_confirm_btn))
        }
    }
}
