package com.dilinkauto.server.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.theme.NavBarBackgroundColor
import com.dilinkauto.server.ui.theme.OutlineBorderColor

/**
 * 将曲目标题与歌手拼接为单行紧凑摘要，供 52dp 播放栏和收起态浮动胶囊共用。
 */
internal fun formatCompactTrackSummary(title: String, artist: String): String {
    val cleanTitle = title.trim()
    val cleanArtist = artist.trim()
    return when {
        cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() -> "$cleanTitle · $cleanArtist"
        cleanTitle.isNotEmpty() -> cleanTitle
        else -> cleanArtist
    }
}

/**
 * 底部精简媒体播放栏（52dp 高度）：单行曲目摘要 + 48dp 触控区播控键 + 可选收起开关。
 * 仅在 [HomeContent] 存在 [MediaMetadata] 且未收起时渲染。
 */
@Composable
fun NowPlayingBar(
    metadata: MediaMetadata,
    playbackState: PlaybackState?,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onCollapse: (() -> Unit)? = null
) {
    val isPlaying = playbackState?.state == PlaybackState.PLAYING
    val trackSummary = formatCompactTrackSummary(metadata.title, metadata.artist)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP.dp)
            .background(NavBarBackgroundColor)
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 单行曲目摘要
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Album,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = trackSummary,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(8.dp))

        // 48dp 车载触控区播控按钮
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onPrevious, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.SkipPrevious,
                    stringResource(R.string.now_playing_previous),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp)
                )
            }
            // 播放/暂停：48dp 触控区，内部 44x36dp 高对比主色胶囊
            IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                Box(
                    modifier = Modifier
                        .size(width = 44.dp, height = 36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        stringResource(if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.SkipNext,
                    stringResource(R.string.now_playing_next),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        if (onCollapse != null) {
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.now_playing_collapse),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

/**
 * 媒体播放栏收起后的停靠胶囊：保持 48dp 最小触控高度，点击展开回 52dp [NowPlayingBar]。
 */
@Composable
fun NowPlayingCollapsedChip(
    metadata: MediaMetadata,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = metadata.title.trim().ifEmpty { metadata.artist.trim() }
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(999.dp),
        color = NavBarBackgroundColor,
        border = BorderStroke(1.dp, OutlineBorderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Album,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            if (label.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowUp,
                contentDescription = stringResource(R.string.now_playing_expand),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
