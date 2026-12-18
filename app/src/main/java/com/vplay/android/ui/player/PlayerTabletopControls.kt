/*
 * 创建时间：2026-11-25 13:35:00
 *
 * 折叠屏悬停态（Tabletop）下半屏常驻深色控制台：
 * - 主视图：返回/标题/切回全屏 + 动态下沉区（错误卡片/跳过片头片尾/轻提示）+ 统一纯 Compose 进度条与
 *   大触控播控键 + 功能入口行（播放列表/章节/音轨/字幕/弹幕/设置）。
 * - 面板视图：点击任一功能入口后直接内嵌替换下半屏，上半屏保持 100% 零遮挡实时预览。
 */

package com.vplay.android.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.vplay.android.R
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.playback.SkipAction

private val TabletopConsoleBackground = Color(0xFF0E0E10)

@Composable
internal fun PlayerTabletopControls(
    controller: Player,
    snapshot: PlayerPlaybackSnapshot,
    uiState: PlayerUiState,
    currentTracks: Tracks?,
    chapterTimesMs: List<Long>,
    activeSheet: PlayerSheet?,
    activeSkipAction: SkipAction?,
    hasPreviousInQueue: Boolean,
    hasNextInQueue: Boolean,
    onFinish: () -> Unit,
    onExitTabletopToFullscreen: () -> Unit,
    onSkipAction: (SkipAction) -> Unit,
    onDismissPlaylistNotice: () -> Unit,
    onRetryError: () -> Unit,
    onShowErrorDetail: () -> Unit,
    onOpenSheet: (PlayerSheet) -> Unit,
    onDismissSheet: () -> Unit,
    onPickItem: (BaseItem) -> Unit,
    onPlayPrevious: () -> Unit,
    onPlayNext: () -> Unit,
    onSelectAudioTrack: (PlayerTrackOption) -> Unit,
    onSelectSubtitleTrack: (PlayerTrackOption) -> Unit,
    onAutoPlayNextChanged: (Boolean) -> Unit,
    onDisplayAspectModeChanged: (DisplayAspectMode) -> Unit,
    onDanmakuEnabledChanged: (Boolean) -> Unit,
    onDanmakuPreview: (DanmakuPreferences) -> Unit,
    onDanmakuCommit: () -> Unit,
    onDanmakuAddKeyword: (String) -> Unit,
    onDanmakuRemoveKeyword: (String) -> Unit,
    onCancelPendingAutoNext: () -> Unit,
    onScrubPreviewChanged: (ScrubPreview?) -> Unit,
    modifier: Modifier = Modifier,
    onRecoverPlayback: () -> Unit = {},
    onPlayPendingLaunch: () -> Boolean = { false },
) {
    BackHandler(enabled = activeSheet != null) {
        onDismissSheet()
    }
    Surface(
        color = TabletopConsoleBackground,
        contentColor = Color.White,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(
                thickness = 1.dp,
                color = Color.White.copy(alpha = 0.08f),
            )
            if (activeSheet != null) {
                PlayerOptionSheetLayer(
                    sheet = activeSheet,
                    uiState = uiState,
                    tracks = currentTracks,
                    player = controller,
                    chapterTimesMs = chapterTimesMs,
                    onDismiss = onDismissSheet,
                    onPickItem = onPickItem,
                    onSelectAudioTrack = onSelectAudioTrack,
                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                    onAutoPlayNextChanged = onAutoPlayNextChanged,
                    onDisplayAspectModeChanged = onDisplayAspectModeChanged,
                    onDanmakuEnabledChanged = onDanmakuEnabledChanged,
                    onDanmakuPreview = onDanmakuPreview,
                    onDanmakuCommit = onDanmakuCommit,
                    onDanmakuAddKeyword = onDanmakuAddKeyword,
                    onDanmakuRemoveKeyword = onDanmakuRemoveKeyword,
                    presentation = PlayerOptionSheetPresentation.Embedded,
                    modifier = Modifier.weight(1f),
                )
            } else {
                PlayerTabletopMainConsole(
                    controller = controller,
                    snapshot = snapshot,
                    uiState = uiState,
                    currentTracks = currentTracks,
                    chapterCount = chapterTimesMs.size,
                    activeSkipAction = activeSkipAction,
                    hasPreviousInQueue = hasPreviousInQueue,
                    hasNextInQueue = hasNextInQueue,
                    onFinish = onFinish,
                    onExitTabletopToFullscreen = onExitTabletopToFullscreen,
                    onSkipAction = onSkipAction,
                    onDismissPlaylistNotice = onDismissPlaylistNotice,
                    onRetryError = onRetryError,
                    onShowErrorDetail = onShowErrorDetail,
                    onOpenSheet = onOpenSheet,
                    onPlayPrevious = onPlayPrevious,
                    onPlayNext = onPlayNext,
                    onCancelPendingAutoNext = onCancelPendingAutoNext,
                    onScrubPreviewChanged = onScrubPreviewChanged,
                    onRecoverPlayback = onRecoverPlayback,
                    onPlayPendingLaunch = onPlayPendingLaunch,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PlayerTabletopMainConsole(
    controller: Player,
    snapshot: PlayerPlaybackSnapshot,
    uiState: PlayerUiState,
    currentTracks: Tracks?,
    chapterCount: Int,
    activeSkipAction: SkipAction?,
    hasPreviousInQueue: Boolean,
    hasNextInQueue: Boolean,
    onFinish: () -> Unit,
    onExitTabletopToFullscreen: () -> Unit,
    onSkipAction: (SkipAction) -> Unit,
    onDismissPlaylistNotice: () -> Unit,
    onRetryError: () -> Unit,
    onShowErrorDetail: () -> Unit,
    onOpenSheet: (PlayerSheet) -> Unit,
    onPlayPrevious: () -> Unit,
    onPlayNext: () -> Unit,
    onCancelPendingAutoNext: () -> Unit,
    onScrubPreviewChanged: (ScrubPreview?) -> Unit,
    modifier: Modifier = Modifier,
    onRecoverPlayback: () -> Unit = {},
    onPlayPendingLaunch: () -> Boolean,
) {
    var scrubbingPositionMs by remember(controller) { mutableStateOf<Long?>(null) }

    DisposableEffect(controller) {
        onDispose {
            if (scrubbingPositionMs != null) {
                scrubbingPositionMs = null
                onScrubPreviewChanged(null)
            }
        }
    }

    val displayedPositionMs = scrubbingPositionMs ?: snapshot.positionMs
    val audioOptionCount = countTrackOptions(currentTracks, C.TRACK_TYPE_AUDIO)
    val subtitleOptionCount = countTrackOptions(currentTracks, C.TRACK_TYPE_TEXT)
    val hasPlaylist = (uiState.randomQueueItemIds?.size ?: 0) > 1 ||
        (uiState.playlistSeed?.episodes?.size ?: 0) > 1

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 顶行：返回 + 片名/剧集信息 + 切回全屏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onFinish) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.player_tabletop_back),
                        tint = Color.White,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                ) {
                    if (uiState.currentItemName.isNotEmpty()) {
                        Text(
                            text = uiState.currentItemName,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (uiState.currentItemSubtitle.isNotEmpty()) {
                        Text(
                            text = uiState.currentItemSubtitle,
                            color = Color.White.copy(alpha = 0.65f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onExitTabletopToFullscreen) {
                    Icon(
                        imageVector = Icons.Filled.Fullscreen,
                        contentDescription = stringResource(R.string.player_tabletop_exit_split),
                        tint = Color.White,
                    )
                }
            }

            // 动态下沉区：错误卡片 > 跳过按钮 / 轻提示（均在下半屏完成点击，不碰立着的上半屏）
            val error = uiState.error
            if (error != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerErrorCard(
                        error = error,
                        onRetry = onRetryError,
                        onDetails = onShowErrorDetail,
                        onBack = onFinish,
                    )
                }
            } else {
                if (activeSkipAction != null || uiState.playlistNoticeRes != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (uiState.playlistNoticeRes != null) {
                            PlaylistErrorMessage(
                                messageRes = uiState.playlistNoticeRes,
                                onDismiss = onDismissPlaylistNotice,
                            )
                        } else if (activeSkipAction != null) {
                            SkipActionButton(
                                action = activeSkipAction,
                                onClick = { onSkipAction(activeSkipAction) },
                            )
                        }
                    }
                }

                // 中区：统一进度条与时间 + 大触控播控键
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    PlayerScrubBar(
                        positionMs = displayedPositionMs,
                        bufferedMs = snapshot.bufferedMs,
                        durationMs = snapshot.durationMs,
                        enabled = snapshot.seekable && snapshot.durationMs > 0L,
                        onScrubStartOrMove = { targetMs ->
                            scrubbingPositionMs = targetMs
                            onScrubPreviewChanged(
                                ScrubPreview(basePositionMs = snapshot.positionMs, targetPositionMs = targetMs),
                            )
                        },
                        onScrubCommit = { targetMs ->
                            scrubbingPositionMs = null
                            onScrubPreviewChanged(null)
                            onCancelPendingAutoNext()
                            controller.seekTo(targetMs)
                        },
                        onScrubCancel = {
                            scrubbingPositionMs = null
                            onScrubPreviewChanged(null)
                        },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = formatPlayerTimestamp(displayedPositionMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                        Text(
                            text = formatPlayerTimestamp(snapshot.durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.55f),
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    PlayerTransportRow(
                        playWhenReady = snapshot.playWhenReady,
                        playbackState = snapshot.playbackState,
                        seekable = snapshot.seekable,
                        durationMs = snapshot.durationMs,
                        hasPreviousInQueue = hasPreviousInQueue,
                        hasNextInQueue = hasNextInQueue,
                        onPlayPrevious = onPlayPrevious,
                        onRewind = {
                            onCancelPendingAutoNext()
                            val target = (controller.currentPosition - PLAYER_SEEK_STEP_MS).coerceAtLeast(0L)
                            controller.seekTo(target)
                        },
                        onTogglePlayPause = {
                            toggleOrRecoverPlayback(
                                controller = controller,
                                onCancelPendingAutoNext = onCancelPendingAutoNext,
                                onRecoverPlayback = onRecoverPlayback,
                                onPlayPendingLaunch = onPlayPendingLaunch,
                            )
                        },
                        onForward = {
                            onCancelPendingAutoNext()
                            val effectiveDuration = controller.duration.takeIf { it > 0L } ?: snapshot.durationMs
                            val target = (controller.currentPosition + PLAYER_SEEK_STEP_MS)
                                .coerceAtMost(effectiveDuration)
                            controller.seekTo(target)
                        },
                        onPlayNext = onPlayNext,
                        centerButtonSolid = true,
                        useOverlayBackdrop = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 底行：功能入口（横滑容错，兼顾大折宽屏与竖折 Flip 窄屏）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasPlaylist) {
                    TabletopActionChip(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        label = "选集",
                        onClick = { onOpenSheet(PlayerSheet.Playlist) },
                    )
                }
                if (chapterCount > 0) {
                    TabletopActionChip(
                        icon = Icons.Filled.Bookmarks,
                        label = stringResource(R.string.player_chapters),
                        onClick = { onOpenSheet(PlayerSheet.Chapters) },
                    )
                }
                if (audioOptionCount >= 2) {
                    TabletopActionChip(
                        icon = Icons.Filled.Audiotrack,
                        label = "音轨",
                        onClick = { onOpenSheet(PlayerSheet.Audio) },
                    )
                }
                if (subtitleOptionCount >= 1) {
                    TabletopActionChip(
                        icon = Icons.Filled.Subtitles,
                        label = "字幕",
                        onClick = { onOpenSheet(PlayerSheet.Subtitle) },
                    )
                }
                TabletopActionChip(
                    icon = Icons.AutoMirrored.Filled.Comment,
                    label = stringResource(R.string.danmaku_title),
                    highlighted = uiState.danmakuPreferences.enabled,
                    onClick = { onOpenSheet(PlayerSheet.Danmaku) },
                )
                TabletopActionChip(
                    icon = Icons.Filled.Settings,
                    label = stringResource(R.string.player_tabletop_settings),
                    onClick = { onOpenSheet(PlayerSheet.Settings) },
                )
            }
        }
    }
}

@Composable
private fun TabletopActionChip(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (highlighted) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.08f),
        contentColor = Color.White,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) Color.White else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}
