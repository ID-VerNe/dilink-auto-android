package com.dilinkauto.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dilinkauto.client.service.InstallStatus

/**
 * 车机安装步骤的实时安装状态展示区（audit R3-SRP-05）。
 *
 * 仅展示来自 [com.dilinkauto.client.service.ConnectionService.installStatusFlow]
 * 的进度/成功/授权提示/错误反馈；主操作按钮（安装/重试/继续）与次操作按钮（暂时跳过）
 * 统一由 [OnboardingScreen] 底部固定操作栏承载，避免出现重复按钮或小屏裁切。
 *
 * 状态色复用 [InstallStatusVisuals]（audit R3-DRY-10）。
 */
@Composable
internal fun CarSetupInstallSection(
    installStatus: String,
    installStatusKind: InstallStatus?
) {
    // C-6：优先结构化枚举；无枚举信号时回落旧串 parse 兜底（兼容旧 producer / 历史串）。
    val status = installStatusKind ?: InstallStatus.parse(installStatus)
    val stageIndex = InstallStatus.stageIndex(installStatus)

    when (status) {
        InstallStatus.DONE -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = InstallStatusVisuals.DoneColor,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.labelLarge,
                    color = InstallStatusVisuals.DoneColor
                )
            }
        }
        InstallStatus.AUTH_NEEDED -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = InstallStatusVisuals.AttentionColor,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = InstallStatusVisuals.AttentionColor
                )
            }
        }
        InstallStatus.ERROR -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = InstallStatusVisuals.ErrorColor,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    installStatus,
                    style = MaterialTheme.typography.bodyMedium,
                    color = InstallStatusVisuals.ErrorColor
                )
            }
        }
        else -> {
            if (status.isInProgress) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    InstallStageProgress(installStatus, stageIndex)
                }
            }
        }
    }
}

/**
 * Stage checklist shown during install. Kept public because the in-card stage
 * progress visualization lives here (the legacy InstallStatusCard that shared
 * it has been removed); the onboarding step is the only current caller.
 */
@Composable
fun InstallStageProgress(status: String, stageIndex: Int = InstallStatus.stageIndex(status)) {
    Column(modifier = Modifier.padding(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            }
        ) {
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
