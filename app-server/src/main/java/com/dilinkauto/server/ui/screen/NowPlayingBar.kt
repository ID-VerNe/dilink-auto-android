package com.dilinkauto.server.ui.screen

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.R
import com.dilinkauto.server.ui.AccessibleSurfaceButton
import com.dilinkauto.server.ui.adaptiveMinHeight
import com.dilinkauto.server.ui.theme.carColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 镜像页（[Screen.APP]）上迷你播放器的三种展示形态。
 */
enum class MiniPlayerMode {
    /** 收起为右下角边缘小标签，最大化释放地图视野。 */
    COLLAPSED,

    /** 紧凑浮条：曲名 + 播放/暂停 + 下一首 + 展开/收起按钮。 */
    COMPACT,

    /** 展开完整条：曲名/副标题 + 上一首/播放暂停/下一首 + 进度条与拖动跳转。 */
    EXPANDED,
}

internal fun collapseMiniPlayer(): MiniPlayerMode = MiniPlayerMode.COLLAPSED

internal fun expandMiniPlayer(): MiniPlayerMode = MiniPlayerMode.EXPANDED

internal fun restoreMiniPlayer(): MiniPlayerMode = MiniPlayerMode.COMPACT

/**
 * 仅在会话已连接且存在媒体元数据时展示媒体控制条。
 */
internal fun shouldShowNowPlaying(connected: Boolean, metadata: MediaMetadata?): Boolean =
    connected && metadata != null

/**
 * 格式化媒体副标题：只拼接非空（non-blank）的歌手与专辑，两者均非空时用 ` — `
 * 连接；仅一项非空时原样返回（去除首尾空白）；两者均为空白时返回 `null`（隐藏副标题行）。
 */
internal fun formatMediaSubtitle(artist: String, album: String): String? {
    val cleanArtist = artist.trim()
    val cleanAlbum = album.trim()
    return when {
        cleanArtist.isNotEmpty() && cleanAlbum.isNotEmpty() -> "$cleanArtist — $cleanAlbum"
        cleanArtist.isNotEmpty() -> cleanArtist
        cleanAlbum.isNotEmpty() -> cleanAlbum
        else -> null
    }
}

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
 * 将毫秒时长格式化为 `M:SS`（不足 1 小时）或 `H:MM:SS`（≥ 1 小时）。负数按 0 处理。
 */
internal fun formatMediaTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/**
 * 计算当前展示的播放位置（毫秒）：
 * - 仅在 [PlaybackState.PLAYING] 时在基准位置上叠加 [elapsedSinceUpdateMs]；
 * - 暂停、停止或无状态时保持基准位置不动；
 * - 当 `durationMs > 0` 时将结果钳位在 `0..durationMs`。
 */
internal fun interpolatePlaybackPositionMs(
    playbackState: PlaybackState?,
    elapsedSinceUpdateMs: Long,
    durationMs: Long,
): Long {
    val base = (playbackState?.positionMs ?: 0L).coerceAtLeast(0L)
    val raw = if (playbackState?.state == PlaybackState.PLAYING) {
        base + elapsedSinceUpdateMs.coerceAtLeast(0L)
    } else {
        base
    }
    return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw
}

/**
 * 在 Main 阶段（子控件处理之后）消费浮层自身范围内未被子按钮/滑块处理的触摸事件，
 * 防止点击或拖拽空白区域穿透到底层 [MirrorTouchProxy]。
 */
private fun Modifier.consumeOverlayPointers(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            event.changes.forEach { change ->
                if (!change.isConsumed) {
                    change.consume()
                }
            }
        }
    }
}

/**
 * 镜像页（[Screen.APP]）上的可折叠迷你播放器浮层。
 *
 * 作为 [CarContentArea] 内的 Compose 浮层渲染在 [MirrorContent] 之上，
 * 展开/收起/出现均不改变虚拟显示器尺寸，也不触发视口重握手。
 */
@Composable
fun NowPlayingOverlay(
    metadata: MediaMetadata,
    playbackState: PlaybackState?,
    mode: MiniPlayerMode,
    onModeChange: (MiniPlayerMode) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(2f),
    ) {
        when (mode) {
            MiniPlayerMode.COLLAPSED -> {
                CollapsedMiniPlayerTab(
                    isPlaying = playbackState?.state == PlaybackState.PLAYING,
                    onRestore = { onModeChange(restoreMiniPlayer()) },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = 12.dp),
                )
            }
            MiniPlayerMode.COMPACT -> {
                CompactMiniPlayer(
                    metadata = metadata,
                    playbackState = playbackState,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onExpand = { onModeChange(expandMiniPlayer()) },
                    onCollapse = { onModeChange(collapseMiniPlayer()) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            MiniPlayerMode.EXPANDED -> {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .consumeOverlayPointers(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.carColors.navBarBackground.copy(alpha = 0.95f),
                    shadowElevation = 6.dp,
                ) {
                    NowPlayingBar(
                        metadata = metadata,
                        playbackState = playbackState,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                        onPrevious = onPrevious,
                        onSeek = onSeek,
                        onCollapse = { onModeChange(collapseMiniPlayer()) },
                        backgroundColor = Color.Transparent,
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsedMiniPlayerTab(
    isPlaying: Boolean,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleSurfaceButton(
        onClick = onRestore,
        modifier = modifier
            .size(width = 56.dp, height = 48.dp)
            .consumeOverlayPointers(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.carColors.navBarBackground.copy(alpha = 0.92f),
        shadowElevation = 6.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = stringResource(R.string.now_playing_restore),
                tint = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun CompactMiniPlayer(
    metadata: MediaMetadata,
    playbackState: PlaybackState?,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPlaying = playbackState?.state == PlaybackState.PLAYING
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .consumeOverlayPointers(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.carColors.navBarBackground.copy(alpha = 0.94f),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.now_playing_expand),
                        onClick = onExpand,
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = metadata.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play,
                        ),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = stringResource(R.string.now_playing_next),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = onExpand, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.ExpandLess,
                        contentDescription = stringResource(R.string.now_playing_expand),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
                IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = stringResource(R.string.now_playing_collapse),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

/** 供单测统计 [NowPlayingBar] 头部与进度行重组次数的探针；生产环境恒为 null。 */
internal interface NowPlayingRecompositionProbe {
    fun onHeaderComposed()
    fun onProgressComposed()
}

internal val LocalNowPlayingRecompositionProbe =
    staticCompositionLocalOf<NowPlayingRecompositionProbe?> { null }

/**
 * 完整媒体控制条：主页（[Screen.HOME]）停靠在底部，镜像页展开态（[MiniPlayerMode.EXPANDED]）
 * 作为浮层呈现。展示曲目信息、大触控目标的播控按钮，以及在 `durationMs > 0` 时展示
 * 平滑插值的播放进度条与拖动跳转。
 */
@Composable
fun NowPlayingBar(
    metadata: MediaMetadata,
    playbackState: PlaybackState?,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit = {},
    onCollapse: (() -> Unit)? = null,
    showProgress: Boolean = true,
    backgroundColor: Color = MaterialTheme.carColors.navBarBackground,
    modifier: Modifier = Modifier,
) {
    if (!showProgress) {
        val isPlaying = playbackState?.state == PlaybackState.PLAYING
        val trackSummary = formatCompactTrackSummary(metadata.title, metadata.artist)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .adaptiveMinHeight(HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP.dp)
                .background(backgroundColor)
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = trackSummary,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPrevious, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        stringResource(R.string.now_playing_previous),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp),
                    )
                }
                IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        stringResource(if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Default.SkipNext,
                        stringResource(R.string.now_playing_next),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp),
                    )
                }
                if (onCollapse != null) {
                    IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.now_playing_collapse),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
        return
    }
    val subtitle = remember(metadata.artist, metadata.album) {
        formatMediaSubtitle(metadata.artist, metadata.album)
    }
    val hasDuration = metadata.durationMs > 0L

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.carColors.navBarBackground)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LocalNowPlayingRecompositionProbe.current?.onHeaderComposed()
            // Track info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = metadata.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Controls — large touch targets (>= 48dp) for car use
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Accessible names are state-aware and localised (audit UX-10).
                val isPlaying = playbackState?.state == PlaybackState.PLAYING
                IconButton(onClick = onPrevious, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = stringResource(R.string.now_playing_previous),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(32.dp),
                    )
                }
                IconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.now_playing_pause else R.string.now_playing_play,
                        ),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp),
                    )
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = stringResource(R.string.now_playing_next),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(32.dp),
                    )
                }
                if (onCollapse != null) {
                    IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = stringResource(R.string.now_playing_collapse),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
        }

        if (hasDuration) {
            Spacer(Modifier.height(4.dp))
            NowPlayingProgressRow(
                trackTitle = metadata.title,
                durationMs = metadata.durationMs,
                playbackState = playbackState,
                onSeek = onSeek,
            )
        }
    }
}

/**
 * 展开态播放条的 4 Hz 进度行叶子组件：独立持有拖动状态与 250 ms 插值循环，
 * 避免每秒 4 次进度刷新连带重组曲目标题与四个播控按钮。
 */
@Suppress("FunctionNaming")
@Composable
private fun NowPlayingProgressRow(
    trackTitle: String,
    durationMs: Long,
    playbackState: PlaybackState?,
    onSeek: (Long) -> Unit,
) {
    var isScrubbing by remember(trackTitle, durationMs) { mutableStateOf(false) }
    var scrubPositionMs by remember(trackTitle, durationMs) { mutableLongStateOf(0L) }
    var displayedPositionMs by remember(trackTitle, durationMs) {
        mutableLongStateOf(interpolatePlaybackPositionMs(playbackState, 0L, durationMs))
    }

    LaunchedEffect(playbackState, durationMs, isScrubbing) {
        displayedPositionMs = interpolatePlaybackPositionMs(playbackState, 0L, durationMs)
        if (durationMs > 0L && playbackState?.state == PlaybackState.PLAYING && !isScrubbing) {
            val anchorElapsedMs = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(250L)
                val elapsed = SystemClock.elapsedRealtime() - anchorElapsedMs
                val next = interpolatePlaybackPositionMs(playbackState, elapsed, durationMs)
                displayedPositionMs = next
                if (next >= durationMs) break
            }
        }
    }

    val effectivePositionMs = (if (isScrubbing) scrubPositionMs else displayedPositionMs).coerceIn(0L, durationMs)
    val seekLabel = stringResource(R.string.now_playing_seek)
    val timeColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LocalNowPlayingRecompositionProbe.current?.onProgressComposed()
        Text(text = formatMediaTime(effectivePositionMs), style = MaterialTheme.typography.bodySmall, color = timeColor)
        Slider(
            value = effectivePositionMs.toFloat(),
            onValueChange = { newValue ->
                isScrubbing = true
                scrubPositionMs = newValue.toLong().coerceIn(0L, durationMs)
            },
            onValueChangeFinished = {
                val targetMs = scrubPositionMs.coerceIn(0L, durationMs)
                isScrubbing = false
                displayedPositionMs = targetMs
                onSeek(targetMs)
            },
            valueRange = 0f..durationMs.toFloat(),
            modifier = Modifier.weight(1f).semantics { contentDescription = seekLabel },
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outline,
            ),
        )
        Text(text = formatMediaTime(durationMs), style = MaterialTheme.typography.bodySmall, color = timeColor)
    }
}

/**
 * 媒体播放栏收起后的停靠胶囊：保持 48dp 最小触控高度，点击展开回 52dp [NowPlayingBar]。
 */
@Composable
fun NowPlayingCollapsedChip(
    metadata: MediaMetadata,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = metadata.title.trim().ifEmpty { metadata.artist.trim() }
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onExpand),
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.carColors.navBarBackground,
        border = BorderStroke(1.dp, MaterialTheme.carColors.outlineBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Album,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            if (label.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowUp,
                contentDescription = stringResource(R.string.now_playing_expand),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
