/*
 * 创建时间：2026-09-19 13:05:00
 *
 * 播放器画面宿主：Media3 PlayerView 的 AndroidView 绑定，只承担视频 SurfaceView、比例窗口、
 * 字幕渲染与 PiP 缓冲指示；全屏与悬停播控均已统一为纯 Compose（useController 恒为 false）。
 * 同时承接画面层的单击显隐控条、双击暂停/继续与横向拖动 seek 手势。
 */

package com.vplay.android.ui.player

import android.content.res.Configuration
import android.graphics.Typeface
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.SeekThumbnails
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.R as Media3UiR
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.R
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DOUBLE_TAP_SEEK_CHAIN_WINDOW_MS = 700L
private const val DOUBLE_TAP_SEEK_FEEDBACK_HOLD_MS = 800L

private data class DoubleTapSeekFeedback(
    val zone: PlayerDoubleTapZone,
    val accumulatedSeconds: Int,
    val token: Int,
)

@Composable
internal fun PlayerVideoSurface(
    controller: Player,
    queueCommandsPlayer: Player?,
    playerViewRef: MutableState<PlayerView?>,
    controlsVisible: MutableState<Boolean>,
    isInPictureInPictureMode: Boolean,
    displayAspectMode: DisplayAspectMode,
    session: EmbySession?,
    loadSeekThumbnails: suspend (String) -> SeekThumbnails?,
    onControlsInteraction: () -> Unit,
    onCancelPendingAutoNext: () -> Unit,
    /** `playerView.player = ...` 之后回调：把归一化监听器重新置尾（见 PlayerScreen 注册处注释） */
    onPlayerAssigned: () -> Unit,
    modifier: Modifier = Modifier,
    isTabletopMode: Boolean = false,
    isScreenLocked: Boolean = false,
    externalScrubPreview: ScrubPreview? = null,
    onVideoBoundsChanged: (android.graphics.Rect) -> Unit = {},
    onRecoverPlayback: () -> Unit = {},
    onPlayPendingLaunch: () -> Boolean = { false },
) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var controlsVisibleBeforeScrub by remember { mutableStateOf<Boolean?>(null) }
    var isLongPressSpeedBoost by remember { mutableStateOf(false) }
    var speedBeforeBoost by remember { mutableStateOf<Float?>(null) }
    var doubleTapSeekFeedback by remember { mutableStateOf<DoubleTapSeekFeedback?>(null) }
    var mediaId by remember(controller) { mutableStateOf(controller.currentMediaItem?.mediaId.orEmpty()) }
    val currentController by rememberUpdatedState(controller)
    val restoreSpeedBoost: () -> Unit = {
        val saved = speedBeforeBoost
        if (saved != null) {
            speedBeforeBoost = null
            isLongPressSpeedBoost = false
            currentController.setPlaybackSpeed(saved)
        } else if (isLongPressSpeedBoost) {
            isLongPressSpeedBoost = false
        }
    }
    LaunchedEffect(doubleTapSeekFeedback?.token) {
        if (doubleTapSeekFeedback == null) return@LaunchedEffect
        delay(DOUBLE_TAP_SEEK_FEEDBACK_HOLD_MS)
        doubleTapSeekFeedback = null
    }
    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val nextMediaId = mediaItem?.mediaId.orEmpty()
                if (nextMediaId == mediaId) return
                mediaId = nextMediaId
                doubleTapSeekFeedback = null
                restoreSpeedBoost()
            }
        }
        controller.addListener(listener)
        onDispose {
            restoreSpeedBoost()
            controller.removeListener(listener)
        }
    }
    val gesture = remember(controller, mediaId, session, configuration.orientation, isInPictureInPictureMode, isTabletopMode) {
        PlayerScrubGesture(with(density) { 24.dp.toPx() }, with(density) { 2.dp.toPx() })
    }
    val preview = remember(gesture) { mutableStateOf<ScrubPreview?>(null) }
    val activeScrubPreview = externalScrubPreview ?: preview.value
    val currentGesture by rememberUpdatedState(gesture)
    val currentPreview by rememberUpdatedState(preview)
    val currentControlsInteraction by rememberUpdatedState(onControlsInteraction)
    val currentCancelAutoNext by rememberUpdatedState(onCancelPendingAutoNext)
    val currentPip by rememberUpdatedState(isInPictureInPictureMode)
    val currentTabletop by rememberUpdatedState(isTabletopMode)
    val currentScreenLocked by rememberUpdatedState(isScreenLocked)
    val currentRestoreSpeedBoost by rememberUpdatedState(restoreSpeedBoost)
    val currentRecoverPlayback by rememberUpdatedState(onRecoverPlayback)
    val currentPlayPendingLaunch by rememberUpdatedState(onPlayPendingLaunch)
    LaunchedEffect(isScreenLocked, isTabletopMode, isInPictureInPictureMode) {
        if (isScreenLocked || isTabletopMode || isInPictureInPictureMode) {
            restoreSpeedBoost()
            doubleTapSeekFeedback = null
            gesture.cancel()
            preview.value = null
            controlsVisibleBeforeScrub = null
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        restoreSpeedBoost()
        doubleTapSeekFeedback = null
        gesture.cancel()
        preview.value = null
        controlsVisibleBeforeScrub = null
    }
    val seekIndex = rememberSeekThumbnails(
        mediaId, session, activeScrubPreview?.isCancelPending == false, loadSeekThumbnails,
    )
    // 无索引/加载中/失败都只显示秒数：缩略图是增强项，不是阻塞项
    val previewThumbnails = seekIndexThumbnails(seekIndex)
    val effectiveAspectMode = effectiveAspectMode(
        requested = displayAspectMode,
        isPortrait = isPortraitContainer(
            containerWidthPx = containerSize.width,
            containerHeightPx = containerSize.height,
            fallbackOrientation = configuration.orientation,
        ),
        isInPictureInPictureMode = isInPictureInPictureMode,
    )
    // 布局监听器在非重组上下文里跑，用独立持有器读最近一次生效模式（闭包捕获初次值会过期）
    val aspectModeState = remember { mutableStateOf(effectiveAspectMode) }

    // 报错态不再移出本层（错误只叠覆盖卡片），所以引用只能靠离开组合自己清：
    // 播放器被释放后，晚到的状态回调不能再把一个已废弃的 view 当活动画面去设控制器行为
    DisposableEffect(Unit) {
        onDispose { playerViewRef.value = null }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .onGloballyPositioned { coords ->
                val bounds = coords.boundsInWindow()
                val width = bounds.width.roundToInt()
                val height = bounds.height.roundToInt()
                if (width > 0 && height > 0) {
                    onVideoBoundsChanged(
                        android.graphics.Rect(
                            bounds.left.roundToInt(),
                            bounds.top.roundToInt(),
                            bounds.right.roundToInt(),
                            bounds.bottom.roundToInt(),
                        ),
                    )
                }
            },
    ) {
        // SurfaceView 更利于 HDR/杜比直连上屏；TextureView 在部分机型上会 EGL_BAD_MATCH 黑屏
        AndroidView(
            factory = { ctx ->
                val view = PlayerView(ctx)
                view.setResizeMode(effectiveAspectMode.toResizeMode())
                // 内建 buffering spinner 关闭：与全屏 LoadingDisplay 在缓冲期会叠成两个加载框，
                // 加载状态统一由 uiState.isLoading 承载
                view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                // 原生 XML PlayerControlView 永久关闭：全屏与悬停均走纯 Compose 播控，
                // 彻底消除 exo_settings 劫持与 120Hz 淡入淡出掉帧
                view.useController = false
                view.setKeepContentOnPlayerReset(true)
                // ASS 中相邻定位的双语 Cue 依赖各自字号避免重叠，不能让 SubtitleView
                // 全量清除嵌入字号。Cue 进入视图前会剥离颜色、字体族和局部字号 Span，
                // 因此这里保留作者字号，并用白字黑描边统一可读性。字体交给 Android
                // 系统与 Media3 正常回退，不按语言、码点或服务端附件改写字幕字体链。
                view.subtitleView?.apply {
                    setApplyEmbeddedStyles(true)
                    setApplyEmbeddedFontSizes(true)
                    setStyle(createSubtitleCaptionStyle(Typeface.create("sans-serif", Typeface.NORMAL)))
                }
                queueCommandsPlayer?.let {
                    view.player = it
                    onPlayerAssigned()
                }
                renderSubtitleCues(
                    view.subtitleView,
                    controller.currentCues.cues,
                )
                playerViewRef.value = view
                controlsVisible.value = !isInPictureInPictureMode &&
                    !isTabletopMode &&
                    controller.playbackState == Player.STATE_ENDED

                // 在 PlayerView 上挂 GestureDetector：单击在抬手瞬间（onSingleTapUp，零 300ms 双击等待延迟）
                // 立即切换纯 Compose 控条（锁屏态唤出解锁键）；双击按横向分区处理：左右 20% 窄边缘快退/快进 10s
                // （支持同侧连点累加且恢复双点前的控条显隐态），中央 60% 暂停/继续；同时支持长按 2x 临时倍速与横滑 seek。
                var swallowUpAfterDoubleTap = false
                var swallowAfterLongPress = false
                var swallowGestureUp = false
                var controlsVisibleBeforeFirstTap: Boolean? = null
                var lastEdgeSeekZone: PlayerDoubleTapZone? = null
                var lastEdgeSeekAtMs = 0L
                var doubleTapSeekToken = 0
                fun triggerEdgeSeek(zone: PlayerDoubleTapZone): Boolean {
                    val player = currentController
                    val duration = player.duration.takeIf { it > 0L } ?: return false
                    val seekable = player.isCurrentMediaItemSeekable &&
                        player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    if (!seekable) return false
                    currentCancelAutoNext()
                    val deltaMs = if (zone == PlayerDoubleTapZone.REWIND) -PLAYER_SEEK_STEP_MS else PLAYER_SEEK_STEP_MS
                    val targetMs = computeDoubleTapSeekTargetMs(
                        currentPositionMs = player.currentPosition,
                        durationMs = duration,
                        deltaMs = deltaMs,
                    )
                    player.seekTo(targetMs)
                    val now = SystemClock.uptimeMillis()
                    val previous = doubleTapSeekFeedback
                    val accumulatedSeconds = if (
                        previous != null &&
                        previous.zone == zone &&
                        lastEdgeSeekZone == zone &&
                        now - lastEdgeSeekAtMs <= DOUBLE_TAP_SEEK_CHAIN_WINDOW_MS
                    ) {
                        previous.accumulatedSeconds + (PLAYER_SEEK_STEP_MS / 1_000L).toInt()
                    } else {
                        (PLAYER_SEEK_STEP_MS / 1_000L).toInt()
                    }
                    doubleTapSeekToken += 1
                    lastEdgeSeekZone = zone
                    lastEdgeSeekAtMs = now
                    doubleTapSeekFeedback = DoubleTapSeekFeedback(
                        zone = zone,
                        accumulatedSeconds = accumulatedSeconds,
                        token = doubleTapSeekToken,
                    )
                    return true
                }
                val gestureDetector = GestureDetector(
                    ctx,
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDown(e: MotionEvent): Boolean = true

                        override fun onSingleTapUp(e: MotionEvent): Boolean {
                            if (
                                currentPip ||
                                currentTabletop ||
                                currentGesture.isDragging ||
                                swallowGestureUp ||
                                swallowAfterLongPress ||
                                swallowUpAfterDoubleTap
                            ) {
                                return false
                            }
                            val now = SystemClock.uptimeMillis()
                            val activeChainZone = lastEdgeSeekZone
                            if (
                                !currentScreenLocked &&
                                activeChainZone != null &&
                                doubleTapSeekFeedback?.zone == activeChainZone &&
                                now - lastEdgeSeekAtMs <= DOUBLE_TAP_SEEK_CHAIN_WINDOW_MS &&
                                resolveDoubleTapZone(e.x, view.width.toFloat()) == activeChainZone &&
                                triggerEdgeSeek(activeChainZone)
                            ) {
                                return true
                            }
                            controlsVisibleBeforeFirstTap = controlsVisible.value
                            controlsVisible.value = !controlsVisible.value
                            currentControlsInteraction()
                            return true
                        }

                        override fun onDoubleTap(e: MotionEvent): Boolean {
                            if (currentPip || currentTabletop || currentScreenLocked) return false
                            val zone = resolveDoubleTapZone(e.x, view.width.toFloat())
                            val priorControlsVisible = controlsVisibleBeforeFirstTap
                            controlsVisibleBeforeFirstTap = null
                            if (zone == PlayerDoubleTapZone.REWIND || zone == PlayerDoubleTapZone.FORWARD) {
                                priorControlsVisible?.let { controlsVisible.value = it }
                                if (triggerEdgeSeek(zone) && controlsVisible.value) {
                                    currentControlsInteraction()
                                }
                                currentGesture.cancel()
                                currentPreview.value = null
                                controlsVisibleBeforeScrub = null
                                swallowUpAfterDoubleTap = true
                                return true
                            }
                            lastEdgeSeekZone = null
                            doubleTapSeekFeedback = null
                            val player = currentController
                            val wasEnded = player.playbackState == Player.STATE_ENDED
                            val nextPlayWhenReady = toggleOrRecoverPlayback(
                                controller = player,
                                onCancelPendingAutoNext = currentCancelAutoNext,
                                onRecoverPlayback = currentRecoverPlayback,
                                onPlayPendingLaunch = currentPlayPendingLaunch,
                            )
                            controlsVisible.value = if (wasEnded) {
                                false
                            } else {
                                nextControlsVisibilityAfterDoubleTap(
                                    currentVisible = controlsVisible.value,
                                    nextPlayWhenReady = nextPlayWhenReady,
                                )
                            }
                            currentControlsInteraction()
                            currentGesture.cancel()
                            currentPreview.value = null
                            controlsVisibleBeforeScrub = null
                            swallowUpAfterDoubleTap = true
                            return true
                        }

                        override fun onLongPress(e: MotionEvent) {
                            if (currentPip || currentTabletop || currentScreenLocked || currentGesture.isDragging) return
                            val player = currentController
                            if (!player.isPlaying) return
                            val currentSpeed = player.playbackParameters.speed
                            val boostSpeed = resolveLongPressBoostSpeed(currentSpeed) ?: return
                            speedBeforeBoost = currentSpeed
                            isLongPressSpeedBoost = true
                            player.setPlaybackSpeed(boostSpeed)
                            currentGesture.cancel()
                            currentPreview.value = null
                            controlsVisibleBeforeScrub = null
                            swallowAfterLongPress = true
                        }
                    },
                )
                var touchedMediaId: String? = null
                var touchedPlayer: Player? = null
                view.setOnTouchListener { _, event ->
                    // 悬停态上半屏 100% 零控制遮挡：吞掉画面点击与滑动，防平放桌面触碰立屏误操作
                    if (currentTabletop || currentPip) {
                        currentRestoreSpeedBoost()
                        currentGesture.cancel()
                        currentPreview.value = null
                        controlsVisibleBeforeScrub = null
                        swallowUpAfterDoubleTap = false
                        swallowAfterLongPress = false
                        swallowGestureUp = false
                        return@setOnTouchListener currentTabletop
                    }
                    gestureDetector.onTouchEvent(event)
                    val drag = currentGesture
                    val player = currentController
                    if (event.actionMasked != MotionEvent.ACTION_DOWN &&
                        (touchedPlayer !== player || touchedMediaId != player.currentMediaItem?.mediaId)
                    ) {
                        currentRestoreSpeedBoost()
                        drag.cancel()
                        currentPreview.value = null
                        controlsVisibleBeforeScrub?.let { controlsVisible.value = it }
                        controlsVisibleBeforeScrub = null
                        swallowAfterLongPress = false
                        return@setOnTouchListener true
                    }
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            swallowGestureUp = false
                            swallowAfterLongPress = false
                            touchedMediaId = player.currentMediaItem?.mediaId
                            touchedPlayer = player
                            currentPreview.value = null
                            if (!swallowUpAfterDoubleTap && !currentScreenLocked) {
                                drag.begin(
                                    event.x, event.y, player.currentPosition, player.duration,
                                    player.isCurrentMediaItemSeekable &&
                                        player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
                                    view.height.toFloat(),
                                )
                            }
                            // useController=false 时 PlayerView 不消费 ACTION_DOWN，这里必须返回 true 以持续接收 MOVE/UP/双击/长按
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (swallowAfterLongPress || currentScreenLocked) {
                                return@setOnTouchListener true
                            }
                            val wasDragging = drag.isDragging
                            val next = drag.move(event.x, event.y)
                            if (next != null) {
                                swallowGestureUp = true
                                if (!wasDragging) {
                                    controlsVisibleBeforeScrub = controlsVisible.value
                                    controlsVisible.value = false
                                    currentCancelAutoNext()
                                }
                                currentPreview.value = next
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val wasLongPressing = swallowAfterLongPress
                            if (wasLongPressing) {
                                currentRestoreSpeedBoost()
                            }
                            val wasScrubbing = !wasLongPressing && (drag.isDragging || swallowGestureUp)
                            // 上滑取消与系统取消均不 seek；只由 UP 的最终坐标决定是否提交。
                            if (!wasLongPressing && event.actionMasked == MotionEvent.ACTION_UP) {
                                drag.finish(event.x, event.y)?.let { player.seekTo(it) }
                            } else {
                                drag.cancel()
                            }
                            currentPreview.value = null
                            if (wasScrubbing) {
                                controlsVisibleBeforeScrub?.let { controlsVisible.value = it }
                                controlsVisibleBeforeScrub = null
                                currentControlsInteraction()
                            }
                            swallowUpAfterDoubleTap = false
                            swallowAfterLongPress = false
                            swallowGestureUp = false
                            true
                        }
                        MotionEvent.ACTION_POINTER_DOWN -> {
                            currentRestoreSpeedBoost()
                            val wasScrubbing = drag.isDragging || swallowGestureUp
                            drag.cancel()
                            currentPreview.value = null
                            if (wasScrubbing) {
                                controlsVisibleBeforeScrub?.let { controlsVisible.value = it }
                                controlsVisibleBeforeScrub = null
                            }
                            swallowAfterLongPress = false
                            true
                        }
                        else -> true
                    }
                }
                // 旋转/PiP 切换都会改变 PlayerView 尺寸，固定比例窗口必须按新尺寸重算
                view.addOnLayoutChangeListener { changedView, _, _, _, _, _, _, _, _ ->
                    applyAspectWindow(changedView as PlayerView, aspectModeState.value)
                }
                view
            },
            modifier = Modifier.fillMaxSize(),
            update = { playerView ->
                if (queueCommandsPlayer != null && playerView.player !== queueCommandsPlayer) {
                    playerView.player = queueCommandsPlayer
                    // 重绑后 PlayerView 自己的监听器移到了末尾，归一化监听器必须跟着重新置尾
                    onPlayerAssigned()
                    // setPlayer 会同步写入原始 Cue（含先清空）：重绑后必须立即用归一化版本覆盖，
                    // 否则双语 Cue 以原始坐标叠放到下一个 Cue 事件（与 factory 路径保持一致）
                    renderSubtitleCues(playerView.subtitleView, controller.currentCues.cues)
                }
                // 画面比例：自适应/固定比例走 FIT，拉伸铺满走 FILL，裁剪铺满走 ZOOM
                val wantResizeMode = effectiveAspectMode.toResizeMode()
                if (playerView.resizeMode != wantResizeMode) {
                    playerView.setResizeMode(wantResizeMode)
                }
                aspectModeState.value = effectiveAspectMode
                applyAspectWindow(playerView, effectiveAspectMode)
                if (playerView.useController) {
                    playerView.useController = false
                }
                // 缓冲指示随 PiP 切换：全屏用 LoadingDisplay（内建 spinner 已关），
                // PiP 中 LoadingDisplay 被抑制、无 Compose 遮罩，恢复内建 spinner 否则缓冲时画面冻结无提示
                val wantBuffering = if (isInPictureInPictureMode) {
                    PlayerView.SHOW_BUFFERING_WHEN_PLAYING
                } else {
                    PlayerView.SHOW_BUFFERING_NEVER
                }
                playerView.setShowBuffering(wantBuffering)
            }
        )

        // 长按 2x 临时倍速提示胶囊：贴近顶部居中，松手即恢复原倍速
        if (isLongPressSpeedBoost && !isInPictureInPictureMode && !isTabletopMode) {
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .displayCutoutPadding()
                    .padding(top = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.FastForward,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.player_speed_boost_2x),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 左右边缘双击快退/快进 10 秒提示胶囊：贴近对应边缘居中，不遮挡中心画面
        val edgeSeek = doubleTapSeekFeedback
        if (edgeSeek != null && !isInPictureInPictureMode && !isTabletopMode && activeScrubPreview == null) {
            val isRewind = edgeSeek.zone == PlayerDoubleTapZone.REWIND
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(if (isRewind) Alignment.CenterStart else Alignment.CenterEnd)
                    .displayCutoutPadding()
                    .padding(horizontal = 28.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    if (isRewind) {
                        Icon(
                            imageVector = Icons.Filled.FastRewind,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = stringResource(
                            if (isRewind) R.string.player_double_tap_rewind else R.string.player_double_tap_forward,
                            edgeSeek.accumulatedSeconds,
                        ),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (!isRewind) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.FastForward,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // seek 拖动提示（全屏手势与悬停下半屏进度条共用同一上半屏居中浮层）
        val scrub = activeScrubPreview
        if (scrub != null && (externalScrubPreview != null || scrub.isCancelPending || abs(scrub.deltaMs) > 500L)) {
            val seconds = (scrub.deltaMs / 1000f)
            val sign = if (seconds >= 0) "+" else ""
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!scrub.isCancelPending && session != null && previewThumbnails != null) {
                        PlayerSeekPreview(session, previewThumbnails, scrub.targetPositionMs)
                    }
                    Text(
                        text = when {
                            scrub.isCancelPending -> stringResource(R.string.player_seek_cancel)
                            externalScrubPreview != null -> formatPlayerTimestamp(scrub.targetPositionMs)
                            else -> "$sign${seconds.toInt()}s"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

internal fun renderSubtitleCues(
    subtitleView: SubtitleView?,
    cues: List<androidx.media3.common.text.Cue>,
) {
    subtitleView ?: return
    // 位图字幕的等比修正依赖视图当前宽高；视图未测量时跳过（post 兜底与布局监听会补一次）
    subtitleView.setCues(
        layoutSubtitleCues(subtitleView, cues),
    )
}

/**
 * 容器方向判定：按视频宿主自身宽高比判定竖向容器，而非整屏 Configuration.orientation。
 * 竖折小折叠（Flip）悬停态整体仍为竖屏，但上半屏视频容器为横画幅（宽 > 高），此时允许拉伸模式生效。
 */
internal fun isPortraitContainer(
    containerWidthPx: Int,
    containerHeightPx: Int,
    fallbackOrientation: Int,
): Boolean = if (containerWidthPx > 0 && containerHeightPx > 0) {
    containerHeightPx > containerWidthPx
} else {
    fallbackOrientation == Configuration.ORIENTATION_PORTRAIT
}

/**
 * 生效画面比例：用户选择在部分场景下按自适应回退，选择本身保留、回到适用场景继续生效。
 *
 * - PiP：小窗比例由系统按视频比例出框，固定窗口没有意义；
 * - 竖屏 + 拉伸：横屏片源被非等比拉满竖屏（2.39:1 片源在 9:20 竖屏形变约 5 倍），
 *   不是可观看的画面，与 PiP 同理由自适应兜底（裁剪铺满只裁不拉、固定比例是小窗，均不受影响）。
 */
internal fun effectiveAspectMode(
    requested: DisplayAspectMode,
    isPortrait: Boolean,
    isInPictureInPictureMode: Boolean,
): DisplayAspectMode = when {
    isInPictureInPictureMode -> DisplayAspectMode.FIT
    isPortrait && requested == DisplayAspectMode.STRETCH -> DisplayAspectMode.FIT
    else -> requested
}

/**
 * 画面比例模式 → AspectRatioFrameLayout resize mode。
 * 拉伸铺满用 FILL（非等比铺满，允许变形），裁剪铺满用 ZOOM（等比放大裁边），
 * 自适应与 16:9/4:3 固定比例窗口都用 FIT（在各自可用区域内保持比例完整显示）。
 */
internal fun DisplayAspectMode.toResizeMode(): Int = when (this) {
    DisplayAspectMode.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    DisplayAspectMode.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    DisplayAspectMode.FIT,
    DisplayAspectMode.RATIO_16_9,
    DisplayAspectMode.RATIO_4_3,
    -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

/**
 * 固定比例模式：把内容框限制到容器内居中的 16:9 / 4:3 窗口。
 *
 * 只调整 exo_content_frame，保持 PlayerView 全屏和原有手势热区。
 * AspectRatioFrameLayout 随后在窗口约束内按视频比例自行 FIT：
 * 视频比例等于窗口时正好铺满窗口，否则在窗口内完整显示（与弹幕矩形的窗口逻辑一致）。
 */
internal fun applyAspectWindow(playerView: PlayerView, mode: DisplayAspectMode) {
    val frame = playerView.findViewById<View>(Media3UiR.id.exo_content_frame) ?: return
    val lp = frame.layoutParams as? FrameLayout.LayoutParams ?: return
    val window = when (mode) {
        DisplayAspectMode.RATIO_16_9 -> fixedWindowSize(playerView.width, playerView.height, 16f / 9f)
        DisplayAspectMode.RATIO_4_3 -> fixedWindowSize(playerView.width, playerView.height, 4f / 3f)
        else -> null
    }
    val width = window?.first ?: FrameLayout.LayoutParams.MATCH_PARENT
    val height = window?.second ?: FrameLayout.LayoutParams.MATCH_PARENT
    if (lp.width == width && lp.height == height && lp.gravity == Gravity.CENTER) return
    lp.width = width
    lp.height = height
    lp.gravity = Gravity.CENTER
    frame.layoutParams = lp
}

/** 容器内最大的固定比例窗口（像素）；容器未测量时返回 null，由布局监听器稍后重算 */
internal fun fixedWindowSize(viewWidth: Int, viewHeight: Int, aspect: Float): Pair<Int, Int>? {
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val containerAspect = viewWidth.toFloat() / viewHeight
    return if (containerAspect > aspect) {
        (viewHeight * aspect).roundToInt() to viewHeight
    } else {
        viewWidth to (viewWidth / aspect).roundToInt()
    }
}

/**
 * 字幕归一化监听器：写回归一化 Cue，并让“该帧最后一次写入”尽量稳定。
 *
 * 注册次序保持最后时（见 PlayerScreen 注册处注释），[onCues] 里的同步写回就是同一轮分发的最后一次
 * 写入，直接覆盖 PlayerView 先写入的原始 Cue；[SubtitleView.post] 延迟写保留为兜底，覆盖监听器次序
 * 意外反转的情况。
 */
internal class SubtitleCueNormalizerListener(
    private val subtitleViewProvider: () -> SubtitleView?,
    private val currentCuesProvider: () -> List<Cue>,
) : Player.Listener {
    override fun onCues(cueGroup: CueGroup) {
        val subtitleView = subtitleViewProvider() ?: return
        renderSubtitleCues(subtitleView, cueGroup.cues)
        subtitleView.post {
            if (subtitleViewProvider() !== subtitleView) return@post
            renderSubtitleCues(subtitleView, currentCuesProvider())
        }
    }
}

internal fun createSubtitleCaptionStyle(typeface: Typeface): androidx.media3.ui.CaptionStyleCompat =
    androidx.media3.ui.CaptionStyleCompat(
        android.graphics.Color.WHITE,
        android.graphics.Color.TRANSPARENT,
        android.graphics.Color.TRANSPARENT,
        androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
        android.graphics.Color.BLACK,
        typeface,
    )
