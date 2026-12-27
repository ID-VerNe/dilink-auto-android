package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R
import com.dilinkauto.server.data.ManualConnectState
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.AdaptiveScrollColumn
import com.dilinkauto.server.ui.ScreenTitle
import com.dilinkauto.server.ui.SectionHeading
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.theme.carColors

/**
 * Connection-status panel shown inside [HomeContent] when the link is not yet
 * streaming. Distinct from [CarLaunchScreen], which is the full pre-streaming
 * screen — this composable shares the [ManualConnectBox] with it.
 */
@Composable
fun ConnectionStatus(
    state: CarConnectionService.State,
    modifier: Modifier,
    onManualConnect: (String) -> Unit = {},
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        AdaptiveScrollColumn(
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(vertical = 16.dp),
            modifier = Modifier
                .widthIn(max = 500.dp)
                .imePadding(),
        ) {
            when (state) {
                CarConnectionService.State.IDLE -> {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(24.dp))
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        ScreenTitle(
                            stringResource(R.string.searching_for_phone),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.phone_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    // Manual connect option
                    Spacer(Modifier.height(32.dp))
                    ManualConnectBox(onConnect = onManualConnect)
                }
                CarConnectionService.State.CONNECTING -> {
                    CircularProgressIndicator(
                        color = MaterialTheme.carColors.warning,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(24.dp))
                    ScreenTitle(
                        stringResource(R.string.connecting),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                CarConnectionService.State.CONNECTED -> {
                    Icon(
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = MaterialTheme.carColors.success,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(24.dp))
                    ScreenTitle(
                        stringResource(R.string.connected_waiting_for_data),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                CarConnectionService.State.STREAMING -> {
                    // Won't reach here since HomeContent shows AppGrid when streaming
                }
            }
        }
    }
}

/**
 * Manual IP entry box. Shared by [ConnectionStatus] (inside HomeContent) and
 * [CarLaunchScreen]. Persists the last-used IP and pre-fills with the WiFi
 * gateway when no saved IP exists.
 */
@Composable
fun ManualConnectBox(onConnect: (String) -> Unit, compact: Boolean = false) {
    val context = LocalContext.current
    // Prefs + gateway probing live in the state holder (SRP-08); this box only
    // binds to its default and writes the last-used address back through it.
    val manualConnect = remember(context) { ManualConnectState(context) }
    var ipAddress by remember { mutableStateOf(manualConnect.defaultIp) }
    var ipError by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(if (compact) 12.dp else 20.dp)) {
            SectionHeading(
                stringResource(R.string.manual_connect_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            ) {
                OutlinedTextField(
                    value = ipAddress,
                    onValueChange = {
                        ipAddress = it
                        ipError = false
                    },
                    label = { Text(stringResource(R.string.manual_connect_ip_label)) },
                    isError = ipError,
                    supportingText = ipError.takeIf { it }?.let {
                        {
                            Text(
                                text = stringResource(R.string.status_blank_host),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = manualConnectTextFieldColors(),
                )
                Button(
                    onClick = {
                        val ip = ipAddress.trim()
                        ipError = ip.isBlank()
                        if (!ipError) {
                            manualConnect.remember(ip)
                            onConnect(ip)
                        }
                    },
                    modifier = Modifier.adaptiveMinHeight(if (compact) 48.dp else 56.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(stringResource(R.string.manual_connect_button))
                }
            }
        }
    }
}

@Composable
private fun manualConnectTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
)
