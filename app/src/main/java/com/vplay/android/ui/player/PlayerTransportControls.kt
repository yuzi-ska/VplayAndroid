/*
 * 播放器统一纯 Compose 播控组件：
 * - PlayerPlaybackSnapshot + rememberPlayerPlaybackSnapshot：全屏与悬停态共用的单一播放状态采样器，
 *   事件驱动 + 仅活跃播放/缓冲且前台 STARTED 时 250ms 轮询，暂停、片尾和后台停止轮询。
 * - PlayerScrubBar / PlayerTransportRow：全屏与悬停态共用的带缓冲进度条与播控按键行。
 * - PlayerFullscreenControls：常规全屏纯 Compose 播控覆盖层（零淡入淡出动画，保 120Hz 掉帧预算；
 *   取代 Media3 原生 XML PlayerControlView 及其 exo_settings/旋转按钮注入黑盒）。
 */

package com.vplay.android.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.vplay.android.R
import com.vplay.android.ui.components.currentWindowWidthDp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToLong

internal const val PLAYER_SEEK_STEP_MS = 10_000L
internal const val DOUBLE_TAP_SEEK_EDGE_FRACTION = 0.20f
internal const val PLAYER_PROGRESS_POLL_MS = 250L
internal const val FULLSCREEN_CONTROLS_AUTO_HIDE_MS = 4_000L
internal const val PLAYER_FULLSCREEN_BOTTOM_BAR_TAG = "player_fullscreen_bottom_bar"
internal const val PLAYER_FULLSCREEN_PLAY_PAUSE_TAG = "player_fullscreen_play_pause"
internal const val PLAYER_LOCK_BUTTON_TAG = "player_lock_button"
internal const val PLAYER_UNLOCK_BUTTON_TAG = "player_unlock_button"

internal data class PlayerPlaybackSnapshot(
    val positionMs: Long,
    val bufferedMs: Long,
    val durationMs: Long,
    val playWhenReady: Boolean,
    val playbackState: Int,
    val isPlaying: Boolean,
    val seekable: Boolean,
    val mediaId: String? = null,
) {
    val shouldPoll: Boolean
        get() = playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
}

private fun readPlayerPlaybackSnapshot(
    controller: Player,
    positionMs: Long = controller.currentPosition,
): PlayerPlaybackSnapshot = PlayerPlaybackSnapshot(
    mediaId = controller.currentMediaItem?.mediaId,
    positionMs = positionMs.coerceAtLeast(0L),
    bufferedMs = controller.bufferedPosition.coerceAtLeast(0L),
    durationMs = controller.duration.takeIf { it > 0L } ?: 0L,
    playWhenReady = controller.playWhenReady,
    playbackState = controller.playbackState,
    isPlaying = controller.isPlaying,
    seekable = controller.isCurrentMediaItemSeekable &&
        controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
)

@Composable
internal fun rememberPlayerPlaybackSnapshot(
    controller: Player,
    isScrubbing: Boolean = false,
    onPosition: (String, Long, Boolean) -> Unit,
): PlayerPlaybackSnapshot {
    val lifecycleOwner = LocalLifecycleOwner.current
    var snapshot by remember(controller) { mutableStateOf(readPlayerPlaybackSnapshot(controller)) }
    val currentIsScrubbing by rememberUpdatedState(isScrubbing)

    val currentOnPosition by rememberUpdatedState(onPosition)
    fun syncSnapshot() {
        val position = controller.currentPosition
        val latest = readPlayerPlaybackSnapshot(controller, position)
        snapshot = latest
        latest.mediaId?.let { currentOnPosition(it, position, latest.playbackState == Player.STATE_READY) }
    }

    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED,
                    )
                ) syncSnapshot()
            }
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (!currentIsScrubbing) {
            syncSnapshot()
        }
    }

    LaunchedEffect(controller, lifecycleOwner, snapshot.shouldPoll) {
        if (!snapshot.shouldPoll) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(PLAYER_PROGRESS_POLL_MS)
                // 暂停事件可能先于下一帧重组，唤醒时读最新状态。
                if (snapshot.shouldPoll && !currentIsScrubbing) syncSnapshot()
            }
        }
    }

    return snapshot
}

/**
 * 常规全屏纯 Compose 播控覆盖层（现代流媒体左下角布局）：
 * - 画面中央零大图标遮挡，全部播控收敛至底部精简双行（上方带缓冲进度条，左下角播放/暂停/上下集/快进退/时间，
 *   右下角锁屏/旋转/设置）；
 * - 零淡入淡出动画（直接显隐，保 120Hz 掉帧预算）；
 * - 外层 Box 不拦截触摸，空白区点击仍由底层 PlayerVideoSurface 接收以切换显隐、双击或长按 2x 倍速。
 */
@Composable
internal fun PlayerFullscreenControls(
    controller: Player,
    snapshot: PlayerPlaybackSnapshot,
    hasPreviousInQueue: Boolean,
    hasNextInQueue: Boolean,
    landscapeFullscreen: Boolean,
    rotationButtonContentDescription: String,
    isInMultiWindowMode: Boolean = false,
    onLockScreen: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlayPrevious: () -> Unit,
    onPlayNext: () -> Unit,
    onCancelPendingAutoNext: () -> Unit,
    onScrubPreviewChanged: (ScrubPreview?) -> Unit,
    onUserInteraction: () -> Unit,
    modifier: Modifier = Modifier,
    onRecoverPlayback: () -> Unit = {},
    onPlayPendingLaunch: () -> Boolean = { false },
) {
    var scrubbingPositionMs by remember(controller) { mutableStateOf<Long?>(null) }
    val displayedPositionMs = scrubbingPositionMs ?: snapshot.positionMs
    val windowWidthDp = currentWindowWidthDp()
    val showingPause = snapshot.playWhenReady && snapshot.playbackState != Player.STATE_ENDED
    val showingReplay = snapshot.playbackState == Player.STATE_ENDED
    val isCompactWidth = windowWidthDp < 500
    val showSecondarySeek = windowWidthDp >= 560
    val horizontalBarPadding = if (isCompactWidth) 12.dp else 16.dp
    val groupSpacing = if (isCompactWidth) 0.dp else 2.dp
    val toolButtonSize = if (isCompactWidth) 36.dp else 40.dp

    DisposableEffect(controller) {
        onDispose {
            if (scrubbingPositionMs != null) {
                scrubbingPositionMs = null
                onScrubPreviewChanged(null)
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 现代流媒体底栏：渐变衬底 + 进度条 + 左下角播控/时间 + 右下角锁屏/旋转/设置
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.80f)),
                    ),
                )
                .testTag(PLAYER_FULLSCREEN_BOTTOM_BAR_TAG)
                .pointerInput(Unit) {
                    detectTapGestures { onUserInteraction() }
                }
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(start = horizontalBarPadding, end = horizontalBarPadding, top = 20.dp, bottom = 8.dp),
        ) {
            PlayerScrubBar(
                positionMs = displayedPositionMs,
                bufferedMs = snapshot.bufferedMs,
                durationMs = snapshot.durationMs,
                enabled = snapshot.seekable && snapshot.durationMs > 0L,
                onScrubStartOrMove = { targetMs ->
                    scrubbingPositionMs = targetMs
                    onUserInteraction()
                    onScrubPreviewChanged(
                        ScrubPreview(basePositionMs = snapshot.positionMs, targetPositionMs = targetMs),
                    )
                },
                onScrubCommit = { targetMs ->
                    scrubbingPositionMs = null
                    onScrubPreviewChanged(null)
                    onUserInteraction()
                    onCancelPendingAutoNext()
                    controller.seekTo(targetMs)
                },
                onScrubCancel = {
                    scrubbingPositionMs = null
                    onScrubPreviewChanged(null)
                    onUserInteraction()
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左下角核心播控区：上一集 + 播放/暂停 + 下一集（首尾/无队列置灰不隐藏，保按键落点稳定）+ 宽屏快退快进 + 时间戳
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(groupSpacing),
                ) {
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            onPlayPrevious()
                        },
                        enabled = hasPreviousInQueue,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipPrevious,
                            contentDescription = stringResource(R.string.player_tabletop_previous),
                            tint = if (hasPreviousInQueue) Color.White else Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            toggleOrRecoverPlayback(
                                controller = controller,
                                onCancelPendingAutoNext = onCancelPendingAutoNext,
                                onRecoverPlayback = onRecoverPlayback,
                                onPlayPendingLaunch = onPlayPendingLaunch,
                            )
                        },
                        modifier = Modifier
                            .size(40.dp)
                            .testTag(PLAYER_FULLSCREEN_PLAY_PAUSE_TAG),
                    ) {
                        Icon(
                            imageVector = when {
                                showingReplay -> Icons.Filled.Replay
                                showingPause -> Icons.Filled.Pause
                                else -> Icons.Filled.PlayArrow
                            },
                            contentDescription = stringResource(
                                if (showingPause) R.string.player_tabletop_pause else R.string.player_tabletop_play,
                            ),
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            onPlayNext()
                        },
                        enabled = hasNextInQueue,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = stringResource(R.string.player_tabletop_next),
                            tint = if (hasNextInQueue) Color.White else Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    if (showSecondarySeek) {
                        val seekEnabled = snapshot.seekable && snapshot.durationMs > 0L
                        IconButton(
                            onClick = {
                                onUserInteraction()
                                onCancelPendingAutoNext()
                                val target = (controller.currentPosition - PLAYER_SEEK_STEP_MS).coerceAtLeast(0L)
                                controller.seekTo(target)
                            },
                            enabled = seekEnabled,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Replay10,
                                contentDescription = stringResource(R.string.player_tabletop_rewind),
                                tint = if (seekEnabled) Color.White else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                onUserInteraction()
                                onCancelPendingAutoNext()
                                val effectiveDuration = controller.duration.takeIf { it > 0L } ?: snapshot.durationMs
                                val target = (controller.currentPosition + PLAYER_SEEK_STEP_MS)
                                    .coerceAtMost(effectiveDuration)
                                controller.seekTo(target)
                            },
                            enabled = seekEnabled,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Forward10,
                                contentDescription = stringResource(R.string.player_tabletop_forward),
                                tint = if (seekEnabled) Color.White else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(if (isCompactWidth) 4.dp else 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatPlayerTimestamp(displayedPositionMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = " / ${formatPlayerTimestamp(snapshot.durationMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                // 右下角工具区：防误触与方向锁 + 横竖屏旋转 + 播放设置
                Row(
                    horizontalArrangement = Arrangement.spacedBy(groupSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!showingReplay) {
                        IconButton(
                            onClick = {
                                onUserInteraction()
                                onLockScreen()
                            },
                            modifier = Modifier
                                .size(toolButtonSize)
                                .testTag(PLAYER_LOCK_BUTTON_TAG),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.LockOpen,
                                contentDescription = stringResource(
                                    if (isInMultiWindowMode) R.string.player_lock_controls else R.string.player_lock_screen,
                                ),
                                tint = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                    if (!showingReplay && !isInMultiWindowMode) {
                        IconButton(
                            onClick = {
                                onUserInteraction()
                                onToggleLandscape()
                            },
                            modifier = Modifier.size(toolButtonSize),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_screen_rotation),
                                contentDescription = rotationButtonContentDescription,
                                tint = if (landscapeFullscreen) Color.White else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            onOpenSettings()
                        },
                        modifier = Modifier.size(toolButtonSize),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.player_tabletop_settings),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 屏幕锁定态覆盖层：仅保留左侧居中单枚半透明解锁键，防误触又不遮挡中心画面与字幕。 */
@Composable
internal fun PlayerScreenLockedOverlay(
    onUnlock: () -> Unit,
    isInMultiWindowMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Surface(
            onClick = onUnlock,
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.64f),
            contentColor = Color.White,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .displayCutoutPadding()
                .padding(start = 20.dp)
                .size(48.dp)
                .testTag(PLAYER_UNLOCK_BUTTON_TAG),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(
                        if (isInMultiWindowMode) R.string.player_unlock_controls else R.string.player_unlock_screen,
                    ),
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
internal fun PlayerTransportRow(
    playWhenReady: Boolean,
    playbackState: Int,
    seekable: Boolean,
    durationMs: Long,
    hasPreviousInQueue: Boolean,
    hasNextInQueue: Boolean,
    onPlayPrevious: () -> Unit,
    onRewind: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onForward: () -> Unit,
    onPlayNext: () -> Unit,
    centerButtonSolid: Boolean,
    useOverlayBackdrop: Boolean,
    modifier: Modifier = Modifier,
    centerButtonSize: Dp = 56.dp,
) {
    val showingPause = playWhenReady && playbackState != Player.STATE_ENDED
    val showingReplay = playbackState == Player.STATE_ENDED
    Row(
        modifier = modifier,
        horizontalArrangement = if (useOverlayBackdrop) Arrangement.spacedBy(12.dp) else Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportIconButton(
            icon = Icons.Filled.SkipPrevious,
            contentDescription = stringResource(R.string.player_tabletop_previous),
            enabled = hasPreviousInQueue,
            useBackdrop = useOverlayBackdrop,
            onClick = onPlayPrevious,
        )
        TransportIconButton(
            icon = Icons.Filled.Replay10,
            contentDescription = stringResource(R.string.player_tabletop_rewind),
            enabled = seekable && durationMs > 0L,
            useBackdrop = useOverlayBackdrop,
            onClick = onRewind,
        )
        Surface(
            onClick = onTogglePlayPause,
            shape = CircleShape,
            color = if (centerButtonSolid) Color.White else Color.Black.copy(alpha = 0.62f),
            contentColor = if (centerButtonSolid) Color.Black else Color.White,
            modifier = Modifier.size(centerButtonSize),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when {
                        showingReplay -> Icons.Filled.Replay
                        showingPause -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    },
                    contentDescription = stringResource(
                        if (showingPause) R.string.player_tabletop_pause else R.string.player_tabletop_play,
                    ),
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        TransportIconButton(
            icon = Icons.Filled.Forward10,
            contentDescription = stringResource(R.string.player_tabletop_forward),
            enabled = seekable && durationMs > 0L,
            useBackdrop = useOverlayBackdrop,
            onClick = onForward,
        )
        TransportIconButton(
            icon = Icons.Filled.SkipNext,
            contentDescription = stringResource(R.string.player_tabletop_next),
            enabled = hasNextInQueue,
            useBackdrop = useOverlayBackdrop,
            onClick = onPlayNext,
        )
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    useBackdrop: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (useBackdrop) Color.Black.copy(alpha = 0.45f) else Color.Transparent
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = Modifier.size(48.dp),
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxSize(),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) Color.White else Color.White.copy(alpha = 0.28f),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * 统一播放器进度条：同时绘制总轨、缓冲进度与已播进度，支持点按跳播与横向拖动实时预览。
 * 全屏底栏与折叠屏悬停控制台共用。
 */
@Composable
internal fun PlayerScrubBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onScrubStartOrMove: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onScrubCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val horizontalInsetPx = with(LocalDensity.current) { 8.dp.toPx() }
    var widthPx by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val currentDuration by rememberUpdatedState(durationMs)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnMove by rememberUpdatedState(onScrubStartOrMove)
    val currentOnCommit by rememberUpdatedState(onScrubCommit)
    val currentOnCancel by rememberUpdatedState(onScrubCancel)

    // 拖动中途被禁用（如切集瞬间时长归零）或切后台时立即清理，防止预览浮层与进度条状态卡死
    LaunchedEffect(enabled) {
        if (!enabled && isDragging) {
            isDragging = false
            currentOnCancel()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (isDragging) {
            isDragging = false
            currentOnCancel()
        }
    }

    fun xToTargetMs(x: Float): Long {
        val trackStart = horizontalInsetPx
        val trackEnd = (widthPx - horizontalInsetPx).coerceAtLeast(trackStart)
        val trackSpan = trackEnd - trackStart
        if (trackSpan <= 0f || currentDuration <= 0L) return 0L
        val fraction = ((x - trackStart) / trackSpan).coerceIn(0f, 1f)
        return (fraction * currentDuration).roundToLong().coerceIn(0L, currentDuration)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    if (!currentEnabled || currentDuration <= 0L) return@detectTapGestures
                    currentOnCommit(xToTargetMs(offset.x))
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var lastTarget = 0L
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (!currentEnabled || currentDuration <= 0L) return@detectHorizontalDragGestures
                        isDragging = true
                        lastTarget = xToTargetMs(offset.x)
                        currentOnMove(lastTarget)
                    },
                    onHorizontalDrag = { change, _ ->
                        if (!isDragging) return@detectHorizontalDragGestures
                        change.consume()
                        lastTarget = xToTargetMs(change.position.x)
                        currentOnMove(lastTarget)
                    },
                    onDragEnd = {
                        if (isDragging) {
                            isDragging = false
                            currentOnCommit(lastTarget)
                        }
                    },
                    onDragCancel = {
                        if (isDragging) {
                            isDragging = false
                            currentOnCancel()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val playedFraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp),
        ) {
            val centerY = size.height / 2f
            val horizontalInset = 8.dp.toPx()
            val trackStart = horizontalInset
            val trackEnd = (size.width - horizontalInset).coerceAtLeast(trackStart)
            val trackSpan = (trackEnd - trackStart).coerceAtLeast(1f)
            val trackStroke = (if (isDragging) 5.dp else 3.5.dp).toPx()

            drawLine(
                color = Color.White.copy(alpha = 0.22f),
                start = Offset(trackStart, centerY),
                end = Offset(trackEnd, centerY),
                strokeWidth = trackStroke,
                cap = StrokeCap.Round,
            )
            if (bufferedFraction > 0f) {
                drawLine(
                    color = Color.White.copy(alpha = 0.42f),
                    start = Offset(trackStart, centerY),
                    end = Offset(trackStart + trackSpan * bufferedFraction, centerY),
                    strokeWidth = trackStroke,
                    cap = StrokeCap.Round,
                )
            }
            val thumbX = trackStart + trackSpan * playedFraction
            if (playedFraction > 0f) {
                drawLine(
                    color = Color.White,
                    start = Offset(trackStart, centerY),
                    end = Offset(thumbX, centerY),
                    strokeWidth = trackStroke,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(
                color = if (enabled) Color.White else Color.White.copy(alpha = 0.4f),
                radius = (if (isDragging) 8.dp else 6.dp).toPx(),
                center = Offset(thumbX, centerY),
            )
        }
    }
}

/**
 * 全屏控制栏是否应启动 4 秒自动隐藏倒计时（纯函数，JVM 可测）。
 * 暂停、片尾、拖动中、面板打开、出错或非常规全屏态均不自动隐藏。
 */
internal fun shouldAutoHideFullscreenControls(
    controlsVisible: Boolean,
    isTabletopMode: Boolean,
    isInPictureInPictureMode: Boolean,
    isPlaying: Boolean,
    isEnded: Boolean,
    isScrubbing: Boolean,
    hasActiveSheet: Boolean,
    hasError: Boolean,
): Boolean = controlsVisible &&
    !isTabletopMode &&
    !isInPictureInPictureMode &&
    isPlaying &&
    !isEnded &&
    !isScrubbing &&
    !hasActiveSheet &&
    !hasError

/**
 * 双击视频画面后的控制栏可见性决策：
 * 配合 onSingleTapUp 零延迟响应——暂停时固定常显控制栏，恢复播放时立即隐藏控制栏回到纯净画面，
 * 避免双击暂停/恢复与首击瞬时切换产生闪烁。
 */
internal fun nextControlsVisibilityAfterDoubleTap(
    currentVisible: Boolean,
    nextPlayWhenReady: Boolean,
): Boolean = !nextPlayWhenReady

internal enum class PlayerDoubleTapZone {
    REWIND,
    PLAY_PAUSE,
    FORWARD,
}

/**
 * 画面双击分区判定：左右各留较窄的 20% 边缘热区用于快退/快进 10 秒，
 * 中央 60% 区域保持双击暂停/继续，贴合主流流媒体播放器手感。
 */
internal fun resolveDoubleTapZone(
    tapX: Float,
    containerWidth: Float,
): PlayerDoubleTapZone {
    if (containerWidth <= 0f) return PlayerDoubleTapZone.PLAY_PAUSE
    val fraction = (tapX / containerWidth).coerceIn(0f, 1f)
    return when {
        fraction < DOUBLE_TAP_SEEK_EDGE_FRACTION -> PlayerDoubleTapZone.REWIND
        fraction > 1f - DOUBLE_TAP_SEEK_EDGE_FRACTION -> PlayerDoubleTapZone.FORWARD
        else -> PlayerDoubleTapZone.PLAY_PAUSE
    }
}

/** 双击快进/快退目标位置计算：钳位在 `[0, durationMs]`。 */
internal fun computeDoubleTapSeekTargetMs(
    currentPositionMs: Long,
    durationMs: Long,
    deltaMs: Long,
): Long {
    val safeDuration = durationMs.coerceAtLeast(0L)
    return (currentPositionMs + deltaMs).coerceIn(0L, safeDuration)
}

/**
 * 长按画面临时倍速目标：当前倍速小于 2x 时临时提升至 2x；若用户本就已开到 ≥ 2x 则不降速也不弹提示。
 */
internal fun resolveLongPressBoostSpeed(currentSpeed: Float): Float? =
    if (currentSpeed < 2f) 2f else null

/** 将毫秒格式化为播放器标准时间戳：`mm:ss` 或 `H:mm:ss`（负数钳位为 `00:00`）。 */
internal fun formatPlayerTimestamp(positionMs: Long): String {
    val totalSeconds = (positionMs.coerceAtLeast(0L)) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}
