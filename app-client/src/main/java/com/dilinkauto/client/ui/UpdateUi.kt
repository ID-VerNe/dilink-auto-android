package com.dilinkauto.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.R
import com.dilinkauto.client.service.UpdateManager
import com.dilinkauto.client.service.UpdateRetry
import com.dilinkauto.client.service.UpdateState

private val UPDATE_GREEN = Color(0xFF4CAF50)
internal val UPDATE_GREEN_BG = Color(0xFF1B3A2A)
private val UPDATE_ORANGE = Color(0xFFFFA726)
private val UPDATE_RED = Color(0xFFEF5350)
private val UPDATE_SUBTEXT = Color(0xFFB0BEC5)

@Suppress("MagicNumber")
private val UPDATE_AMBER = Color(0xFFFFB95F)

@Suppress("MagicNumber")
private val UPDATE_AMBER_BG = Color(0xFF2A1700)

@Suppress("MagicNumber")
private val UPDATE_AMBER_BORDER = Color(0x4DF1A02B)

@Suppress("MagicNumber")
private val UPDATE_AMBER_BTN = Color(0xFFEE9800)

@Suppress("MagicNumber")
private val UPDATE_ON_AMBER = Color(0xFF2A1700)

@Suppress("MagicNumber")
private val UPDATE_RED_BG = Color(0xFF33181A)

@Suppress("MagicNumber")
private val UPDATE_RED_BORDER = Color(0x4DEF5350)

/**
 * 统一分发更新失败后的「重试」动作，由 [MainUpdateBanner] 与 [AboutUpdateSection] 共用：
 * 本地已校验包仍在时走 [UpdateManager.installUpdate]，检查/下载失败走强制重查。
 */
internal fun dispatchUpdateRetry(retry: UpdateRetry) {
    when (retry) {
        UpdateRetry.REINSTALL -> UpdateManager.installUpdate()
        UpdateRetry.RECHECK -> UpdateManager.checkForUpdate(force = true)
    }
}

/**
 * 将下载进度折算为 25% 里程碑（0 / 25 / 50 / 75 / 100），用于屏幕阅读器节流播报，
 * 避免每 1% 变化触发一次 TalkBack 语音排队。
 */
internal fun downloadProgressMilestone(progress: Int): Int =
    (progress.coerceIn(0, 100) / 25) * 25

/**
 * 主界面顶部的更新横幅（issue #391）：只在发现新版本 / 下载中 / 待安装 /
 * 安装中时占位，不打扰日常连接流程。
 */
@Composable
fun MainUpdateBanner() {
    val state by UpdateManager.updateState.collectAsState()
    var dismissedVersion by remember { mutableStateOf<String?>(null) }

    when (val s = state) {
        is UpdateState.Available -> {
            if (dismissedVersion == s.version) return
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = UPDATE_GREEN_BG),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, tint = UPDATE_GREEN, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.updates_available_title), fontWeight = FontWeight.Medium, color = Color.White)
                            Text(stringResource(R.string.updates_available, s.version), style = MaterialTheme.typography.bodySmall, color = UPDATE_SUBTEXT)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { UpdateManager.downloadUpdate() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = UPDATE_GREEN),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.updates_update_btn))
                        }
                        OutlinedButton(
                            onClick = { dismissedVersion = s.version },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant),
                        ) {
                            Text(stringResource(R.string.updates_dismiss_btn), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        is UpdateState.Downloading -> {
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.updates_downloading_title, s.version), fontWeight = FontWeight.Medium, color = Color.White)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = s.progress / 100f,
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    val announcedProgress = stringResource(
                        R.string.updates_downloading,
                        downloadProgressMilestone(s.progress),
                    )
                    Text(
                        stringResource(R.string.updates_downloading, s.progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                        modifier = Modifier.clearAndSetSemantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcedProgress
                        },
                    )
                }
            }
        }
        is UpdateState.ReadyToInstall -> {
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = UPDATE_GREEN_BG),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = UPDATE_GREEN, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.updates_ready_title), fontWeight = FontWeight.Medium, color = Color.White)
                            Text(stringResource(R.string.updates_ready, s.version), style = MaterialTheme.typography.bodySmall, color = UPDATE_SUBTEXT)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { UpdateManager.installUpdate() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = UPDATE_GREEN),
                    ) {
                        Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.updates_install_btn))
                    }
                }
            }
        }
        is UpdateState.Installing -> {
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.updates_installing, s.version), style = MaterialTheme.typography.bodySmall, color = UPDATE_SUBTEXT)
                }
            }
        }
        is UpdateState.PermissionRequired -> {
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = UPDATE_AMBER_BG),
                border = BorderStroke(1.dp, UPDATE_AMBER_BORDER),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Assertive
                                },
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = UPDATE_AMBER,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.updates_permission_title),
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    stringResource(R.string.updates_permission_desc, s.version),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = UPDATE_SUBTEXT,
                                )
                            }
                        }
                        IconButton(
                            onClick = { UpdateManager.dismissError() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.updates_dismiss_btn),
                                tint = UPDATE_SUBTEXT,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { UpdateManager.openUnknownSourcesPermissionSettings() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UPDATE_AMBER_BTN,
                                contentColor = UPDATE_ON_AMBER,
                            ),
                        ) {
                            Text(stringResource(R.string.updates_open_settings_btn), fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            onClick = { UpdateManager.installUpdate() },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                stringResource(R.string.updates_retry),
                                color = UPDATE_AMBER,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
        is UpdateState.Error -> {
            if (s.silentOnMain) return
            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = UPDATE_RED_BG),
                border = BorderStroke(1.dp, UPDATE_RED_BORDER),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Assertive
                                },
                        ) {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = UPDATE_RED,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.updates_error_title),
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    s.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = UPDATE_SUBTEXT,
                                )
                            }
                        }
                        IconButton(
                            onClick = { UpdateManager.dismissError() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.updates_dismiss_btn),
                                tint = UPDATE_SUBTEXT,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { dispatchUpdateRetry(s.retry) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UPDATE_RED,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(stringResource(R.string.updates_retry))
                        }
                        OutlinedButton(
                            onClick = { UpdateManager.dismissError() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                stringResource(R.string.updates_dismiss_btn),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        else -> Unit
    }
}

/**
 * 设置页「关于」卡片内的更新区（issue #391）：状态 + 检查/下载/安装按钮 +
 * 自动检查/自动下载两个持久化开关。
 */
@Composable
fun AboutUpdateSection() {
    val state by UpdateManager.updateState.collectAsState()
    var autoCheck by remember { mutableStateOf(UpdateManager.isAutoCheckEnabled()) }
    var autoDownload by remember { mutableStateOf(UpdateManager.isAutoDownloadEnabled()) }

    Spacer(Modifier.height(16.dp))

    when (val s = state) {
        is UpdateState.Idle -> {
            TextButton(onClick = { UpdateManager.checkForUpdate(force = true) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.updates_check_phone), color = MaterialTheme.colorScheme.primary)
            }
        }
        is UpdateState.Checking -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.updates_checking), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        is UpdateState.UpToDate -> {
            Text(
                stringResource(R.string.updates_up_to_date, s.version),
                style = MaterialTheme.typography.bodySmall,
                color = UPDATE_GREEN,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = { UpdateManager.checkForUpdate(force = true) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.updates_check_phone), color = MaterialTheme.colorScheme.primary)
            }
        }
        is UpdateState.Available -> {
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                Text(stringResource(R.string.updates_available, s.version), style = MaterialTheme.typography.bodySmall, color = UPDATE_ORANGE)
                Text(
                    stringResource(R.string.updates_size_mb, s.sizeBytes / (1024.0 * 1024.0)),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { UpdateManager.downloadUpdate() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.updates_download_btn))
            }
        }
        is UpdateState.Downloading -> {
            LinearProgressIndicator(
                progress = s.progress / 100f,
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            val announcedProgress = stringResource(
                R.string.updates_downloading,
                downloadProgressMilestone(s.progress),
            )
            Text(
                stringResource(R.string.updates_downloading, s.progress),
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                modifier = Modifier.clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcedProgress
                },
            )
        }
        is UpdateState.ReadyToInstall -> {
            Text(
                stringResource(R.string.updates_ready, s.version),
                style = MaterialTheme.typography.bodySmall,
                color = UPDATE_GREEN,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { UpdateManager.installUpdate() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = UPDATE_GREEN),
            ) {
                Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.updates_install_btn))
            }
        }
        is UpdateState.Installing -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.updates_installing, s.version), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        is UpdateState.PermissionRequired -> {
            Text(
                s.message,
                style = MaterialTheme.typography.bodySmall,
                color = UPDATE_ORANGE,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(
                    onClick = { UpdateManager.openUnknownSourcesPermissionSettings() },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(
                        stringResource(R.string.updates_open_settings_btn),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                TextButton(
                    onClick = { UpdateManager.installUpdate() },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(stringResource(R.string.updates_retry), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        is UpdateState.Error -> {
            Text(
                s.message,
                style = MaterialTheme.typography.bodySmall,
                color = UPDATE_RED,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
            Spacer(Modifier.height(4.dp))
            // issue #396 OBS-2：安装失败且本地已校验包还在时，重试直接重走安装（不整轮重下）；
            // 检查/下载失败才重新检查。
            TextButton(
                onClick = { dispatchUpdateRetry(s.retry) },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(stringResource(R.string.updates_retry), color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    Spacer(Modifier.height(8.dp))

    LabeledSwitchRow(
        checked = autoCheck,
        onCheckedChange = { enabled ->
            autoCheck = enabled
            UpdateManager.setAutoCheckEnabled(enabled)
        },
        title = stringResource(R.string.updates_auto_check),
        description = stringResource(R.string.updates_auto_check_desc),
        contentPadding = PaddingValues(vertical = 4.dp),
        titleColor = Color.White,
        descriptionColor = Color.Gray,
    )

    LabeledSwitchRow(
        checked = autoDownload,
        onCheckedChange = { enabled ->
            autoDownload = enabled
            UpdateManager.setAutoDownloadEnabled(enabled)
        },
        title = stringResource(R.string.updates_auto_download),
        description = stringResource(R.string.updates_auto_download_desc),
        contentPadding = PaddingValues(vertical = 4.dp),
        titleColor = Color.White,
        descriptionColor = Color.Gray,
    )
}
