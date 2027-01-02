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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dilinkauto.server.R
import com.dilinkauto.server.data.ManualConnectState
import com.dilinkauto.server.data.ManualEndpointError
import com.dilinkauto.server.data.ManualEndpointResult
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
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
fun ConnectionStatus(
    state: CarConnectionService.State,
    modifier: Modifier,
    disconnectedByUser: Boolean = false,
    onManualConnect: (String, Int) -> Unit = { _, _ -> },
    onReconnect: () -> Unit = {},
    onCancelConnect: () -> Unit = {},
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
                    Icon(
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        ScreenTitle(
                            stringResource(
                                if (disconnectedByUser) {
                                    R.string.status_disconnected_by_user
                                } else {
                                    R.string.searching_for_phone
                                },
                            ),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (!disconnectedByUser) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.phone_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onReconnect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(
                            stringResource(
                                if (disconnectedByUser) {
                                    R.string.reconnect_button_after_disconnect
                                } else {
                                    R.string.reconnect_button
                                },
                            ),
                        )
                    }

                    // Manual connect option
                    Spacer(Modifier.height(20.dp))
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
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = onCancelConnect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(stringResource(R.string.cancel_connect_button))
                    }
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
@Suppress("FunctionNaming", "LongMethod")
@Composable
fun ManualConnectBox(onConnect: (String, Int) -> Unit, compact: Boolean = false) {
    val context = LocalContext.current
    // Prefs + gateway probing live in the state holder (SRP-08); persistence
    // happens in CarSessionCoordinator only after HANDSHAKE_RESPONSE succeeds.
    val manualConnect = remember(context) { ManualConnectState(context) }
    var ipAddress by remember { mutableStateOf(manualConnect.defaultIp) }
    var validationError by remember { mutableStateOf<ManualEndpointError?>(null) }

    val submit: () -> Unit = {
        when (val result = ManualConnectState.parseEndpoint(ipAddress)) {
            is ManualEndpointResult.Valid -> {
                validationError = null
                onConnect(result.endpoint.host, result.endpoint.port)
            }
            is ManualEndpointResult.Error -> {
                validationError = result.reason
            }
        }
    }

    val errorResId = when (validationError) {
        ManualEndpointError.BLANK -> R.string.status_blank_host
        ManualEndpointError.INVALID_HOST -> R.string.status_invalid_host
        ManualEndpointError.INVALID_PORT -> R.string.status_bad_port
        null -> null
    }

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
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.manual_connect_ip_label)) },
                    isError = errorResId != null,
                    trailingIcon = if (errorResId != null) {
                        {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    } else {
                        null
                    },
                    supportingText = if (errorResId != null) {
                        {
                            Text(
                                text = stringResource(errorResId),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    modifier = Modifier.weight(1f),
                    colors = manualConnectTextFieldColors(),
                )
                Button(
                    onClick = submit,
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
