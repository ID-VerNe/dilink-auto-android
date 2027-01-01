package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.AppInfoDataMessage
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.AdaptiveScrollColumn
import com.dilinkauto.server.ui.KeyValueInfoRow
import com.dilinkauto.server.ui.ScreenTitle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val INSTALL_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/**
 * App-info dialog (audit R3-SRP-19): package / version / install-time details
 * pushed from the phone via `AppInfoDataMessage`.
 *
 * Extracted from [CarShell], which keeps only screen routing; the date
 * formatting lives next to its only consumer.
 */
@Composable
internal fun AppInfoDialog(info: AppInfoDataMessage, onDismiss: () -> Unit) {
    val dateStr = remember(info.installTime) {
        INSTALL_TIME_FORMATTER
            .withLocale(Locale.getDefault())
            .format(Instant.ofEpochMilli(info.installTime).atZone(ZoneId.systemDefault()))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            ScreenTitle(
                text = info.appName,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            AdaptiveScrollColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyValueInfoRow(stringResource(R.string.app_info_package), info.packageName)
                KeyValueInfoRow(stringResource(R.string.app_info_version), info.versionName)
                KeyValueInfoRow(stringResource(R.string.app_info_version_code), info.versionCode.toString())
                KeyValueInfoRow(stringResource(R.string.app_info_target_sdk), info.targetSdk.toString())
                KeyValueInfoRow(stringResource(R.string.app_info_installed), dateStr)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_ok), style = MaterialTheme.typography.labelLarge)
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
