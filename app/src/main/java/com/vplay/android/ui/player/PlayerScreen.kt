/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 播放器屏幕：MediaController 事件 → 界面状态的编排层。
 *
 * 关键实现：
 * - 使用 media3-ui PlayerView + MediaController
 * - 播放列表 / 音轨 / 字幕均为独立顶栏入口，统一深色 BottomSheet 列表样式
 * - 字幕关闭：setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
 * - PiP：监听 videoSize 通知 MainActivity
 *
 * 同级文件按职责分工，本文件只保留状态机与副作用编排：
 * - PlayerVideoSurface：PlayerView 的 AndroidView 绑定、字幕样式、旋转/⚙ 按钮、手势 seek
 * - PlayerScreenChrome：加载/错误/行内提示/跳过按钮等覆盖控件
 * - PlayerOptionSheets：面板分发与样式
 * - PlayerTrackOptions：Tracks → 音轨/字幕选项的翻译与选择
 * - PlayerTopBar / PlayerQueueCommands / PlayerViewModel
 *
 * 边界纪律：
 * - UI 不直接构造 ExoPlayer，只使用 MediaController
 * - 状态只有一个来源：MediaController
 * - PlaybackSessionRegistry 用于传递会话到 Service
 * - 播放失败只有一个来源：uiState.error（类别 + 详情），错误以覆盖卡片叠在画面上，
 *   不整屏替换 PlayerVideoSurface——画面、字幕与控制栏都要留着
 * - playerViewRef / controlsVisible 以 MutableState 传给 PlayerVideoSurface：原生监听器只捕获创建期
 *   的 lambda，必须经状态对象写回，本层的顶栏与字幕效应才能观察到变化
 */

package com.vplay.android.ui.player

import com.vplay.android.R
import com.vplay.android.resolvePlayerRequestedOrientation

import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.HttpDataSource
import com.vplay.android.BuildConfig
import com.vplay.android.MainActivity
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.domain.playback.SkipAction
import com.vplay.android.domain.playback.resolveActiveSkipAction
import com.vplay.android.playback.EmbyMediaSourceFactory
import com.vplay.android.playback.BlurayIsoSession
import com.vplay.android.playback.PlaybackSessionRegistry
import com.vplay.android.playback.PlaybackService
import com.vplay.android.playback.blockedDolbyVision
import com.vplay.android.playback.clearPlaybackNavigationRegistries
import com.vplay.android.playback.currentDecoderSnapshot
import com.vplay.android.playback.playbackDisplayOf
import com.vplay.android.playback.rememberPlaybackConnection
import com.vplay.android.playback.videoPathDiagnostic
import com.vplay.android.ui.components.currentWindowHeightDp
import com.vplay.android.ui.components.currentWindowWidthDp
import com.vplay.android.ui.player.danmaku.DanmakuOverlay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val TAG = "PlayerScreen"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    itemId: String,
    viewModel: PlayerViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    // 继续观看"继续播放"携带的 resume 位置（ticks）；null/0 从头播
    resumeTicks: Long? = null,
) {
    val context = LocalContext.current
    val mainActivity = context as? MainActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val connection = rememberPlaybackConnection(serviceClass = PlaybackService::class.java)
    val connectionError by connection.error
    val controller = connection.controller.value
    val currentController by rememberUpdatedState(controller)

    // 会话/播放列表/跳过标记/加载与错误：业务状态统一收敛在 PlayerViewModel
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 播放列表 / 音轨 / 字幕：独立 sheet，不塞进更多菜单
    var playerSheet by remember { mutableStateOf<PlayerSheet?>(null) }
    // 错误卡片「详情」弹层的开关：技术定位信息只在这个弹层里出现
    var showErrorDetail by remember { mutableStateOf(false) }
    var currentTracks by remember { mutableStateOf<Tracks?>(null) }
    var nativeChapterTimesMs by remember { mutableStateOf<List<Long>>(emptyList()) }
    val chapterTimesMs = nativeChapterTimesMs.ifEmpty { uiState.chapters.map { it.startPositionTicks / 10_000 } }
    // PiP 相关状态
    var isInPictureInPictureMode by remember { mutableStateOf(false) }
    // 折叠屏姿态与窗口尺寸：纯函数状态机统一派生 Standard / Tabletop
    var windowSize by remember { mutableStateOf(IntSize.Zero) }
    val foldableSnapshot = rememberPlayerFoldableSnapshot(mainActivity)
    var manualFullscreenOverride by remember { mutableStateOf(false) }
    var debugSimulatedTabletop by remember { mutableStateOf(false) }
    val activeDebugSimulatedTabletop = BuildConfig.DEBUG && debugSimulatedTabletop
    LaunchedEffect(foldableSnapshot, activeDebugSimulatedTabletop) {
        if (shouldResetManualFullscreenOverride(foldableSnapshot, activeDebugSimulatedTabletop)) {
            manualFullscreenOverride = false
        }
    }
    val minPaneHeightPx = with(density) { TABLETOP_MIN_PANE_HEIGHT_DP.dp.roundToPx() }
    val isInMultiWindowMode = mainActivity?.isInMultiWindowModeState == true
    val foldableMode = resolvePlayerFoldableMode(
        feature = foldableSnapshot,
        windowHeightPx = windowSize.height,
        minPaneHeightPx = minPaneHeightPx,
        isInPictureInPictureMode = isInPictureInPictureMode,
        isInMultiWindowMode = isInMultiWindowMode,
        manualFullscreenOverride = manualFullscreenOverride,
        debugSimulatedTabletop = activeDebugSimulatedTabletop,
    )
    val isTabletopMode = foldableMode is PlayerFoldableMode.Tabletop
    val currentIsTabletopMode by rememberUpdatedState(isTabletopMode)
    LogFoldablePostureChanges(
        feature = foldableSnapshot,
        windowWidthPx = windowSize.width,
        windowHeightPx = windowSize.height,
        isInPictureInPictureMode = isInPictureInPictureMode,
        isInMultiWindowMode = isInMultiWindowMode,
        manualFullscreenOverride = manualFullscreenOverride,
        debugSimulatedTabletop = activeDebugSimulatedTabletop,
        resolvedMode = foldableMode,
    )

    // 手机全屏独立跟随传感器，展开的大屏保留系统方向策略。
    val allowNaturalOrientation = shouldAllowNaturalPlayerOrientation(
        hasFoldingFeature = foldableSnapshot != null,
        smallestScreenWidthDp = mainActivity?.currentDisplaySmallestWidthDp(configuration)
            ?: configuration.smallestScreenWidthDp,
    )
    val windowManaged = isInPictureInPictureMode || isInMultiWindowMode || isTabletopMode
    var manualLandscapeOverride by rememberPlayerOrientationOverride(allowNaturalOrientation, windowManaged)
    val effectiveLandscape = manualLandscapeOverride
        ?: (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
    val rotationButtonContentDescription = stringResource(
        rotationButtonContentDescriptionRes(effectiveLandscape),
    )
    val currentEffectiveLandscape by rememberUpdatedState(effectiveLandscape)
    val currentAllowNaturalOrientation by rememberUpdatedState(allowNaturalOrientation)
    val currentManualLandscapeOverride by rememberUpdatedState(manualLandscapeOverride)
    var barScrubPreview by remember { mutableStateOf<ScrubPreview?>(null) }
    var isScreenLocked by remember(allowNaturalOrientation, windowManaged) { mutableStateOf(false) }
    var controlsInteractionTick by remember { mutableIntStateOf(0) }
    val onControlsInteraction: () -> Unit = { controlsInteractionTick += 1 }
    var activeSkipAction by remember { mutableStateOf<SkipAction?>(null) }
    var skipDismissedIntro by remember { mutableStateOf(false) }
    var skipDismissedCredits by remember { mutableStateOf(false) }
    var preferredSubtitleApplied by remember { mutableStateOf(false) }
    // 统一纯 Compose 控制栏可见性；顶栏与全屏底部控条只在可见或片尾时出现，播放中不常驻遮罩
    val controlsVisible = remember { mutableStateOf(false) }
    val playerViewRef = remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }
    val playbackSnapshot = controller?.let {
        rememberPlayerPlaybackSnapshot(controller = it, isScrubbing = barScrubPreview != null)
    }
    val ended = playbackSnapshot?.playbackState == Player.STATE_ENDED
    val requestedOrientation = resolvePlayerRequestedOrientation(
        allowNaturalOrientation, manualLandscapeOverride, isScreenLocked, windowManaged, ended,
    )
    LaunchedEffect(mainActivity, requestedOrientation, playbackSnapshot?.playbackState, uiState.isExitingPlayback) {
        if (!uiState.isExitingPlayback) mainActivity?.setPlayerOrientationPolicy(requestedOrientation, ended)
    }
    val manualTarget = manualLandscapeOverride
    if (mainActivity != null && !allowNaturalOrientation && !windowManaged && !isScreenLocked &&
        !ended && !uiState.isExitingPlayback && manualTarget != null) {
        FollowRotationAfterManualTurn(mainActivity, manualTarget) {
            if (manualLandscapeOverride == manualTarget) manualLandscapeOverride = null
        }
    }
    LaunchedEffect(isTabletopMode, isInPictureInPictureMode, playbackSnapshot?.playbackState, uiState.error, connectionError) {
        if (isTabletopMode || isInPictureInPictureMode) {
            controlsVisible.value = false
        }
        if (ended || uiState.error != null || connectionError != null) {
            isScreenLocked = false
            manualLandscapeOverride = null
        }
        barScrubPreview = null
    }
    val shouldAutoHideControls = shouldAutoHideFullscreenControls(
        controlsVisible = controlsVisible.value,
        isTabletopMode = isTabletopMode,
        isInPictureInPictureMode = isInPictureInPictureMode,
        isPlaying = playbackSnapshot?.isPlaying == true,
        isEnded = playbackSnapshot?.playbackState == Player.STATE_ENDED,
        isScrubbing = barScrubPreview != null,
        hasActiveSheet = playerSheet != null,
        hasError = uiState.error != null,
    )
    LaunchedEffect(shouldAutoHideControls, controlsInteractionTick) {
        if (!shouldAutoHideControls) return@LaunchedEffect
        delay(FULLSCREEN_CONTROLS_AUTO_HIDE_MS)
        controlsVisible.value = false
    }
    // ForwardingPlayer 稳定引用：AndroidView.update 回调按此比较，避免重组时被真 controller 覆盖
    val queueCommandsPlayer = remember(controller) {
        controller?.let {
            createQueueCommandsPlayer(
                player = it,
                hasNext = viewModel::hasNextInQueue,
                onNext = viewModel::playNext,
                hasPrevious = viewModel::hasPreviousInQueue,
                onPrevious = viewModel::playPrevious,
            )
        }
    }
    var pausedByLifecycle by remember { mutableStateOf(false) }
    var foregroundResumeTick by remember { mutableIntStateOf(0) }
    // 只给回到前台的当前条目一次自愈机会。后台记录条目，ON_START 再记录恢复时间。
    var postResumeRecovery by remember { mutableStateOf<Pair<String, Long?>?>(null) }
    val recoverCurrentPlayback: (Boolean) -> Unit = { autoPlay ->
        if (!viewModel.uiState.value.isExitingPlayback) {
            val activeId = viewModel.uiState.value.currentItemId
            val pos = currentPositionForItem(currentController, activeId)
            viewModel.recoverPlayback(resumePositionMs = pos, autoPlay = autoPlay)
        }
    }
    val playPendingLaunch = {
        viewModel.uiState.value.isExitingPlayback || viewModel.requestPlayDuringLaunch()
    }
    val finishPlaybackAndNavigateBack = {
        // 先取消在途切集/加载：晚到的响应不得在注册表清空后重新写入种子
        viewModel.onPlayerExit()
        clearPlaybackNavigationRegistries()
        stopPlaybackForExit(currentController)
        // 返回前退出播放器全屏并恢复主界面方向策略。
        mainActivity?.setPlaybackUiActive(false)
        onNavigateBack()
    }

    // 播放页进入沉浸模式，离开时恢复主界面方向与系统栏。
    DisposableEffect(Unit) {
        mainActivity?.setPlaybackUiActive(true)
        onDispose {
            mainActivity?.setPlaybackUiActive(false)
            mainActivity?.setPictureInPicturePlaybackActive(false)
        }
    }

    // 日志和杜比视界判定共用解码器快照，Release 通过 Logger.w 记录轨道信息。
    val reportVideoPath: (Tracks, String) -> Unit = { tracks, via ->
        val decoders = currentDecoderSnapshot()
        Logger.w(
            TAG,
            "Video path via=$via: ${videoPathDiagnostic(tracks, playbackDisplayOf(mainActivity), decoders)}",
        )
        val block = blockedDolbyVision(tracks, decoders)
        if (block == null) {
            // 只有快照确实选中了视频轨才算「通路恢复正常」。Tracks.EMPTY（setMediaItem、重置、控制器
            // 重连时的快照读取都会给一次）不含任何事实，拿它抹掉刚写入的解码失败会变成无声无画也没提示。
            if (tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) viewModel.onVideoPathFailure(null)
        } else {
            val detail = "缺少解码组件 ${block.mimeType}: " +
                "codecs=${block.codecs ?: "-"}, profile=${block.profile ?: "-"}, " +
                "itemId=${viewModel.uiState.value.currentItemId}"
            Logger.e(TAG, "Dolby Vision blocked: $detail")
            viewModel.onVideoPathFailure(
                PlayerPlaybackError(PlayerFailureKind.DolbyVisionUnsupported, detail),
            )
            // 出不了画面还占着小窗，只会让用户以为播放器坏了
            mainActivity?.setPictureInPicturePlaybackActive(false)
        }
    }

    // Player.Listener 用于监听播放状态变化；业务状态回写 ViewModel，UI 副作用（系统栏/PiP/控制器）留本地
    val playerListener = remember {
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (viewModel.uiState.value.isExitingPlayback) return
                Logger.d(TAG, "Playback state changed: $playbackState")
                when (playbackState) {
                    Player.STATE_BUFFERING -> viewModel.updatePlayerLoading(true)
                    Player.STATE_READY -> {
                        viewModel.updatePlayerLoading(false)
                        // 从片尾 seek 回播：重新藏系统栏
                        (context as? MainActivity)?.setPlaybackEndedChrome(false)
                        // 仅在「存在视频类型且类型支持，但当前未选中视频」时提示；
                        // 勿用 group.isSelected 硬判，Media3 在 READY 瞬间可能尚未稳定选中视频组，会误杀全部片源。
                        val tracks = currentTracks
                        if (
                            tracks != null &&
                            tracks.containsType(C.TRACK_TYPE_VIDEO) &&
                            !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) &&
                            tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, /* allowExceedsCapabilities= */ true) &&
                            tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                        ) {
                            Logger.e(
                                TAG,
                                "Audio selected without video at READY: " +
                                    "itemId=${viewModel.uiState.value.currentItemId}, " +
                                    "groups=${tracks.groups.size}",
                            )
                            viewModel.onVideoPathFailure(
                                PlayerPlaybackError(
                                    kind = PlayerFailureKind.VideoTrackUnplayable,
                                    detail = "READY 时音频轨已选中但视频轨未选中: " +
                                        "itemId=${viewModel.uiState.value.currentItemId}, " +
                                        "videoGroups=${tracks.groups.count { it.type == C.TRACK_TYPE_VIDEO }}, " +
                                        "trackGroups=${tracks.groups.size}",
                                ),
                            )
                            (context as? MainActivity)?.setPictureInPicturePlaybackActive(false)
                        } else {
                            viewModel.onPlaybackReady()
                        }
                    }
                    Player.STATE_ENDED -> {
                        viewModel.updatePlayerLoading(false)
                        (context as? MainActivity)?.setPictureInPicturePlaybackActive(false)
                        // 片尾：恢复系统栏并保持全屏顶栏/重播可见；悬停态保持当前方向与上下分屏
                        controlsVisible.value = !currentIsTabletopMode
                        mainActivity?.setPlaybackEndedChrome(ended = true)
                        // 自动连播：开关判定、季内/队列切集与季末跨季解析全部在 ViewModel
                        viewModel.onPlaybackEnded()
                    }
                    Player.STATE_IDLE -> {
                        viewModel.updatePlayerLoading(false)
                        (context as? MainActivity)?.setPictureInPicturePlaybackActive(false)
                    }
                    else -> {}
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                (context as? MainActivity)?.setPictureInPicturePlaybackActive(
                    isPlaying && !viewModel.uiState.value.isExitingPlayback,
                )
            }

            /**
             * 用户在片尾连播决策窗口内 seek（拖回本集等）：取消本次连播，
             * 避免晚到的目录结果把用户拉回的位置顶掉。
             */
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (
                    reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                ) {
                    viewModel.cancelPendingAutoNext()
                    val state = viewModel.uiState.value
                    val mediaId = newPosition.mediaItem?.mediaId
                    currentPositionForItem(
                        controllerItemId = mediaId?.let(EmbyMediaSourceFactory::itemIdOfMediaId),
                        controllerPositionMs = newPosition.positionMs,
                        expectedItemId = state.currentItemId,
                        isPositionConfirmed = mediaId != null && PlaybackSessionRegistry.contains(mediaId),
                    )?.let { viewModel.rememberPlaybackPosition(state.currentItemId, it) }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                currentTracks = tracks
                reportVideoPath(tracks, "tracks-changed")
            }

            override fun onMediaMetadataChanged(metadata: androidx.media3.common.MediaMetadata) {
                nativeChapterTimesMs = metadata.extras?.getLongArray(BlurayIsoSession.CHAPTER_TIMES)?.toList().orEmpty()
            }

            override fun onCues(cueGroup: CueGroup) {
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                mediaItem?.let {
                    val nextItemId = EmbyMediaSourceFactory.itemIdOfMediaId(it.mediaId)
                    viewModel.onMediaItemTransition(nextItemId)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // 只记错误码与异常类名，不把 Throwable 交给 Logger：Log.e 的第三参数会连
                // toString() 与整条 Caused by 链一起输出，而 Media3 的 message 常带完整播放 URL（含 api_key），
                // 传 Throwable 与拼 message 等价。这是 logging-guidelines「已接受的风险」里逐通路判定为
                // 不打印的一条——同节的残留只在 PlaybackInfo 解码异常那两处，不在此处。
                val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)
                    ?.let { ", httpStatus=${it.responseCode}" }.orEmpty()
                Logger.e(
                    TAG,
                    "Player error: itemId=${viewModel.uiState.value.currentItemId}, " +
                        "code=${error.errorCode}, name=${error.errorCodeName}$httpStatus, " +
                        "cause=${error.cause?.javaClass?.simpleName ?: "-"}",
                )
                val state = viewModel.uiState.value
                if (state.isExitingPlayback) return
                val mappedError = playerPlaybackErrorOf(error, state.currentItemId)
                val player = currentController
                when (
                    resolvePostResumeErrorRecovery(
                        isExitingPlayback = state.isExitingPlayback,
                        resumedAtMs = postResumeRecovery?.takeIf { it.first == state.currentItemId }?.second,
                        isRecoverableError = mappedError.kind.recoverable,
                        pausedByLifecycle = pausedByLifecycle,
                        controllerPlayWhenReady = player?.playWhenReady == true,
                        lastPlaybackAdvanceAtMs = PlaybackSessionRegistry.lastPlaybackAdvanceAtMs(player?.currentMediaItem?.mediaId),
                    )
                ) {
                    PostResumeErrorRecovery.RECOVER_AND_PLAY -> {
                        postResumeRecovery = null
                        pausedByLifecycle = false
                        Logger.w(
                            TAG,
                            "Auto-recovering once after background/screen-off resume: " +
                                "itemId=${viewModel.uiState.value.currentItemId}, kind=${mappedError.kind}, autoPlay=true",
                        )
                        recoverCurrentPlayback(true)
                        return
                    }
                    PostResumeErrorRecovery.RECOVER_PAUSED -> {
                        postResumeRecovery = null
                        Logger.w(
                            TAG,
                            "Auto-recovering once after background/screen-off resume: " +
                                "itemId=${viewModel.uiState.value.currentItemId}, kind=${mappedError.kind}, autoPlay=false",
                        )
                        recoverCurrentPlayback(false)
                        return
                    }
                    PostResumeErrorRecovery.NONE -> Unit
                }
                viewModel.updateError(mappedError)
                (context as? MainActivity)?.setPictureInPicturePlaybackActive(false)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                Logger.d(TAG, "Video size changed: ${videoSize.width}x${videoSize.height}")
                (context as? MainActivity)?.setVideoSize(videoSize.width, videoSize.height)
                // 已起播但宽高为 0 通常表示 surface/解码未出帧
                if (videoSize.width <= 0 || videoSize.height <= 0) {
                    Logger.w(TAG, "Zero video size after size change: itemId=${viewModel.uiState.value.currentItemId}")
                }
            }
        }
    }

    // 播放失败只有一个来源：uiState.error。错误出现即暂停——报错还在放声音，用户会以为只是画面坏了。
    // 行内的 playlistErrorMessage（切集失败停留片尾）不走这里，仍保持可继续等待连播。
    LaunchedEffect(uiState.error, controller) {
        if (uiState.error == null) {
            // 错误被清（切集、重试成功）时弹窗随内容消失，标志必须一起复位：
            // 否则残留的 true 会让下一次错误在用户没点「详情」的情况下自己弹出来
            showErrorDetail = false
        } else {
            controller?.pause()
        }
    }

    // 注册/注销 Player.Listener
    DisposableEffect(controller) {
        val player = controller ?: return@DisposableEffect onDispose { }
        player.addListener(playerListener)
        // 首页直达播放时，Service 可能早于 Compose 完成 prepare；此时不会再补发一次
        // onTracksChanged，必须先读取控制器当前快照，否则字幕入口会一直按“无轨道”处理。
        currentTracks = player.currentTracks
        nativeChapterTimesMs = player.mediaMetadata.extras?.getLongArray(BlurayIsoSession.CHAPTER_TIMES)?.toList().orEmpty()
        if (player.currentTracks.groups.isNotEmpty()) {
            reportVideoPath(player.currentTracks, "snapshot")
        }

        onDispose {
            player.removeListener(playerListener)
            (context as? MainActivity)?.setPictureInPicturePlaybackActive(false)
        }
    }

    // ASS 双语轨既可能把两条 Dialogue 放到同一行，也可能依靠不同字号和相邻坐标避让。
    // 保留作者的 Cue 级字号与坐标，只剥离会破坏 CJK 回退或可读性的颜色/字体/局部字号 Span；边界碰撞的
    // 文本 Cue 再单独分行（包含单语、未定位字幕）；水平通道按 SubtitlePainter 的实际布局语义归一化，避免“未设置位置”和
    // “显式居中”虽然画在同一列，却因原始字段不同而漏过碰撞处理。
    //
    // 写入次序是硬约束：PlayerView 会在同一轮 onCues 里先写入原始 Cue，归一化写回必须成为该帧的
    // 最后一次写入——否则双语原始坐标会先叠着画一帧、再被归一化版本切开（真机表现为“一瞬间叠在一起
    // 再分开”）。归一路径分两层：
    // 1) 注册次序保持最后：PlayerView 每次绑定/重绑 player 都会把自己注册到监听器末尾，
    //    PlayerVideoSurface 在赋值后回调 rebindSubtitleNormalizer 把本监听器 remove+add 置尾，
    //    onCues 内同步写回即覆盖原始写入；
    // 2) post 延迟写保留为兜底：监听器次序意外反转时，也能在本轮分发结束后覆盖一次。
    val rebindSubtitleNormalizer = remember { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(controller, playerViewRef.value) {
        val player = controller ?: return@DisposableEffect onDispose { }
        renderSubtitleCues(
            playerViewRef.value?.subtitleView,
            player.currentCues.cues,
        )
        val subtitleNormalizer = SubtitleCueNormalizerListener(
            subtitleViewProvider = { playerViewRef.value?.subtitleView },
            currentCuesProvider = { player.currentCues.cues },
        )
        val attach = {
            player.removeListener(subtitleNormalizer)
            player.addListener(subtitleNormalizer)
            Unit
        }
        attach()
        rebindSubtitleNormalizer.value = attach
        // 视图尺寸变化（旋转、画面比例窗口切换、PiP）会改变位图字幕等比修正的系数，
        // 需要用新尺寸重写一次 Cue；文本路径重复写入幂等
        val subtitleView = playerViewRef.value?.subtitleView
        val subtitleLayoutListener = subtitleView?.let { view ->
            View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    renderSubtitleCues(view, player.currentCues.cues)
                }
            }.also(view::addOnLayoutChangeListener)
        }
        onDispose {
            if (rebindSubtitleNormalizer.value === attach) rebindSubtitleNormalizer.value = null
            player.removeListener(subtitleNormalizer)
            subtitleLayoutListener?.let { subtitleView?.removeOnLayoutChangeListener(it) }
        }
    }

    // PiP 模式监听器：监听 MainActivity 的状态变化
    DisposableEffect(context) {
        val mainActivity = context as? MainActivity
        val listener: (Boolean) -> Unit = { isInPiP ->
            isInPictureInPictureMode = isInPiP
        }
        mainActivity?.addPictureInPictureModeListener(listener)
        // 初始读取当前状态
        isInPictureInPictureMode = mainActivity?.isInPictureInPictureMode ?: false

        onDispose {
            mainActivity?.removePictureInPictureModeListener(listener)
        }
    }

    // 退后台暂停：用 ON_STOP 而非 ON_PAUSE，避免进入 PiP 时被系统 onPause 误停；
    // 息屏/后台返回时仅触发重连与 foregroundResumeTick，具体恢复与续播由下方唯一 LaunchedEffect 裁决，
    // 避免 ON_START 与 LaunchedEffect 在 MediaController 异步 IPC 窗口里双重操作互相覆盖。
    // 见 https://developer.android.com/develop/ui/views/picture-in-picture
    val isInPipUpdated by rememberUpdatedState(isInPictureInPictureMode)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    val state = viewModel.uiState.value
                    if (state.isExitingPlayback) return@LifecycleEventObserver
                    val player = currentController
                    if (player != null) {
                        val currentId = state.currentItemId
                        currentPositionForItem(player, currentId)?.let { pos ->
                            viewModel.rememberPlaybackPosition(currentId, pos)
                        }
                    }
                    if (!isInPipUpdated) {
                        postResumeRecovery = state.currentItemId.takeIf { it.isNotEmpty() }?.let { it to null }
                        if (player?.isPlaying == true) {
                            player.pause()
                            pausedByLifecycle = true
                        }
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (viewModel.uiState.value.isExitingPlayback) return@LifecycleEventObserver
                    postResumeRecovery?.let { (itemId, _) -> postResumeRecovery = itemId to SystemClock.elapsedRealtime() }
                    if (connection.controller.value == null && connection.error.value != null) {
                        connection.connect()
                    }
                    foregroundResumeTick += 1
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 进程被杀重建时恢复用户实际切集后的集 ID，而不是强制回跳路由初始集；
    // 仅在仍处于路由初始集时携带详情/继续观看传入的 resumeTicks。
    var savedPlaybackItemId by rememberSaveable(itemId) { mutableStateOf(itemId) }
    LaunchedEffect(uiState.currentItemId) {
        if (postResumeRecovery?.first != uiState.currentItemId) postResumeRecovery = null
        if (uiState.currentItemId.isNotEmpty()) {
            savedPlaybackItemId = uiState.currentItemId
        }
    }

    // 会话加载归 ViewModel；同参重复调用被 VM 去重，且 key 只绑定路由参数，绝不因同进程切集重复触发 load
    LaunchedEffect(itemId, resumeTicks) {
        preferredSubtitleApplied = false
        skipDismissedIntro = false
        skipDismissedCredits = false
        activeSkipAction = null
        val launchItemId = savedPlaybackItemId
        val effectiveResumeTicks = if (launchItemId == itemId) resumeTicks else null
        viewModel.load(launchItemId, effectiveResumeTicks)
    }

    // 消费 VM 下发的媒体启动指令：controller 就绪后 setMediaItem/prepare/play
    val pendingLaunchToken = uiState.mediaLaunch?.token
    LaunchedEffect(pendingLaunchToken, controller) {
        val player = controller ?: return@LaunchedEffect
        val launchState = viewModel.uiState.value
        if (launchState.isExitingPlayback) return@LaunchedEffect
        val launch = launchState.mediaLaunch?.takeIf { it.token == pendingLaunchToken } ?: return@LaunchedEffect
        try {
            // 切集重播新媒体前，重置该集的跳过按钮关闭记忆与生命周期暂停残留标记
            pausedByLifecycle = false
            skipDismissedIntro = false
            skipDismissedCredits = false
            preferredSubtitleApplied = false
            // 清掉上一集的轨道快照，避免新媒体的首选字幕 effect 把旧 groupIndex 当成当前轨道。
            currentTracks = null
            nativeChapterTimesMs = emptyList()
            // 连播/切集新一集：片尾置真的 controlsVisible 必须复位，否则新一集开来顶栏常驻；
            // 息屏暂停自动恢复（autoPlay=false）保持控条可见，方便用户亮屏直接点播放。
            controlsVisible.value = !launch.autoPlay && !isTabletopMode && !isInPictureInPictureMode

            val mediaItem = EmbyMediaSourceFactory.createMediaItem(
                session = launch.playbackSession,
                title = launchState.currentItemName,
                subtitle = launchState.currentItemSubtitle,
                artworkUrl = launchState.currentArtworkUrl,
                mediaId = launch.mediaId,
            )
            // 换媒体前记录旧媒体位置，PlaybackService 释放旧 coordinator 时用它发送 Stop
            recordCurrentPlaybackPosition(player)
            if (launch.startPositionMs != null) {
                Logger.d(TAG, "Resume playback at ${launch.startPositionMs} ms")
                player.setMediaItem(mediaItem, launch.startPositionMs)
            } else {
                player.setMediaItem(mediaItem)
            }
            player.playWhenReady = launch.autoPlay
            player.prepare()
            if (launch.autoPlay) {
                player.play()
            }
            viewModel.consumeMediaLaunch(launch.token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Media3/controller 错误必须回写可重试状态，不能让 effect 失败后永久卡在 loading。
            viewModel.onMediaLaunchError(launch.token, launch.itemId, e)
        }
    }

    // 直达播放/随机队列的片名、剧集副标题与封面在起播后异步补齐：
    // 同步回写到当前 MediaItem 的 MediaMetadata，确保 Android 高版本系统媒体控制卡片实时展示内容与封面。
    LaunchedEffect(
        controller,
        uiState.currentItemId,
        uiState.currentItemName,
        uiState.currentItemSubtitle,
        uiState.currentArtworkUrl,
    ) {
        val player = controller ?: return@LaunchedEffect
        if (uiState.currentItemName.isBlank() && uiState.currentItemSubtitle.isBlank() && uiState.currentArtworkUrl.isNullOrBlank()) {
            return@LaunchedEffect
        }
        val current = player.currentMediaItem ?: return@LaunchedEffect
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex < 0) return@LaunchedEffect
        if (viewModel.uiState.value.isExitingPlayback ||
            EmbyMediaSourceFactory.itemIdOfMediaId(current.mediaId) != uiState.currentItemId
        ) return@LaunchedEffect
        val desired = EmbyMediaSourceFactory.buildPlaybackMediaMetadata(
            title = uiState.currentItemName,
            subtitle = uiState.currentItemSubtitle,
            artworkUrl = uiState.currentArtworkUrl,
            existingExtras = current.mediaMetadata.extras,
        )
        val existing = current.mediaMetadata
        if (
            existing.title == desired.title &&
            existing.artist == desired.artist &&
            existing.subtitle == desired.subtitle &&
            existing.artworkUri == desired.artworkUri
        ) {
            return@LaunchedEffect
        }
        player.replaceMediaItem(
            currentIndex,
            current.buildUpon().setMediaMetadata(desired).build(),
        )
    }

    // 外挂轨可能晚于内封轨到达，等到本次预选的轨道再消费。
    val preferredSubtitleLanguage = uiState.preferredSubtitleLanguage
    LaunchedEffect(currentTracks, preferredSubtitleLanguage, controller, preferredSubtitleApplied) {
        val player = controller ?: return@LaunchedEffect
        val tracks = currentTracks ?: return@LaunchedEffect
        if (preferredSubtitleApplied) return@LaunchedEffect
        // 首页直达播放可能先拿到 Tracks.EMPTY，之后 Media3 才异步发布视频/音频/字幕组；
        // 空快照不能视为“已处理”，否则后续 chs&jpn 轨到达时默认选择永远不会执行。
        if (!isTrackSnapshotReady(tracks)) return@LaunchedEffect
        val rememberedChoice = viewModel.currentSubtitleChoice()
        val externalIndex = if (rememberedChoice == null) {
            player.currentMediaItem?.mediaId?.let(PlaybackSessionRegistry::get)?.selectedExternalSubtitleIndex
        } else null
        val target = resolvePreferredSubtitleOption(
            tracks = tracks,
            preferredLanguage = preferredSubtitleLanguage,
            rememberedChoice = rememberedChoice,
            externalIndex = externalIndex,
        )
        if (externalIndex != null && target == null) return@LaunchedEffect
        if (target != null) {
            applySubtitleTrack(player, target)
            Logger.i(TAG, "Restored subtitle track: ${target.id}")
        }
        preferredSubtitleApplied = true
    }

    // 旋转/配置变化后重建字幕输出：SurfaceView 重建会中断 TextRenderer 的 cue 输出
    // （字幕轨仍选中但不显示）。直接重设相同的 override 会被 ExoPlayer 忽略，
    // 必须先禁用 TEXT 再恢复选中，强制 TrackSelector 重选字幕轨恢复 cue 输出；
    // 首次组合时无字幕选中时无副作用
    LaunchedEffect(configuration.orientation) {
        val player = controller ?: return@LaunchedEffect
        val tracks = currentTracks ?: return@LaunchedEffect
        if (!isSubtitleEnabled(tracks)) return@LaunchedEffect
        val selected = buildSubtitleTrackOptions(tracks).firstOrNull { it.selected }
            ?: return@LaunchedEffect
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        applySubtitleTrack(player, selected)
        Logger.d(TAG, "Re-applied subtitle track after configuration change: ${selected.id}")
    }

    // 亮屏回到播放页或重连 PlaybackService 后自愈：长时间暂停息屏可能触发系统回收服务、
    // Activity 重建清空播放器或 ExoPlayer 退回 STATE_IDLE，此处按当前进度静默重建会话（保持暂停态）。
    LaunchedEffect(
        controller,
        foregroundResumeTick,
        uiState.currentItemId,
        uiState.isLoading,
        uiState.mediaLaunch,
        uiState.error,
        uiState.isExitingPlayback,
    ) {
        if (viewModel.uiState.value.isExitingPlayback) return@LaunchedEffect
        val player = controller ?: return@LaunchedEffect
        val mediaId = player.currentMediaItem?.mediaId
        val controllerItemId = mediaId?.let(EmbyMediaSourceFactory::itemIdOfMediaId)
        when (
            resolvePlaybackAutoRecoveryAction(
                currentItemId = uiState.currentItemId,
                isLoading = uiState.isLoading,
                hasPendingMediaLaunch = uiState.mediaLaunch != null,
                hasUiError = uiState.error != null,
                controllerMediaItemId = controllerItemId,
                playbackState = player.playbackState,
                hasActivePlaybackSession = mediaId != null && PlaybackSessionRegistry.get(mediaId) != null,
                hasPlayerError = player.playerError != null,
            )
        ) {
            PlaybackAutoRecoveryAction.NONE -> {
                if (uiState.error != null) {
                    pausedByLifecycle = false
                } else if (
                    pausedByLifecycle &&
                    foregroundResumeTick > 0 &&
                    !uiState.isLoading &&
                    uiState.mediaLaunch == null
                ) {
                    pausedByLifecycle = false
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0L)
                    }
                    player.play()
                }
            }
            PlaybackAutoRecoveryAction.PREPARE_IN_PLACE -> {
                val shouldAutoPlay = shouldAutoPlayOnIdleRecovery(
                    pausedByLifecycle = pausedByLifecycle,
                    controllerPlayWhenReady = player.playWhenReady,
                )
                pausedByLifecycle = false
                Logger.w(
                    TAG,
                    "Recovering idle player in-place on resume: itemId=${uiState.currentItemId}, autoPlay=$shouldAutoPlay",
                )
                player.playWhenReady = shouldAutoPlay
                player.prepare()
                if (shouldAutoPlay) {
                    player.play()
                }
            }
            PlaybackAutoRecoveryAction.RELOAD_MEDIA_PAUSED -> {
                val shouldAutoPlay = shouldAutoPlayOnIdleRecovery(
                    pausedByLifecycle = pausedByLifecycle,
                    controllerPlayWhenReady = player.playWhenReady,
                )
                pausedByLifecycle = false
                val pos = currentPositionForItem(player, uiState.currentItemId)
                Logger.w(
                    TAG,
                    "Reloading playback session after background/service loss: itemId=${uiState.currentItemId}, " +
                        "posMs=$pos, autoPlay=$shouldAutoPlay",
                )
                viewModel.recoverPlayback(resumePositionMs = pos, autoPlay = shouldAutoPlay)
            }
        }
    }

    // 轮询播放位置，驱动跳过片头/片尾按钮并持续记录最近位置（防服务意外被杀后恢复归零）
    val skipMarkers = uiState.skipMarkers
    LaunchedEffect(controller, skipMarkers, skipDismissedIntro, skipDismissedCredits) {
        val player = controller ?: return@LaunchedEffect
        while (isActive) {
            val position = player.currentPosition
            val activeId = viewModel.uiState.value.currentItemId
            currentPositionForItem(player, activeId)?.let { validPos ->
                viewModel.rememberPlaybackPosition(activeId, validPos)
            }
            val duration = player.duration.takeIf { it > 0L } ?: 0L
            val action = resolveActiveSkipAction(position, duration, skipMarkers)
            activeSkipAction = when (action) {
                SkipAction.INTRO -> if (skipDismissedIntro) null else action
                SkipAction.CREDITS -> if (skipDismissedCredits) null else action
                null -> null
            }
            delay(500L)
        }
    }

    DisposableEffect(itemId) {
        onDispose {
            val activeId = viewModel.uiState.value.currentItemId
            currentPositionForItem(currentController, activeId)?.let { validPos ->
                viewModel.rememberPlaybackPosition(activeId, validPos)
            }
            if (!viewModel.uiState.value.isExitingPlayback && mainActivity?.isChangingConfigurations != true) {
                viewModel.onPlayerExit()
                clearPlaybackNavigationRegistries()
                stopPlaybackForExit(currentController)
            }
        }
    }

    val performSkipAction: (SkipAction) -> Unit = { action ->
        controller?.let { player ->
            when (action) {
                SkipAction.INTRO -> {
                    skipMarkers.introEndMs?.let { end ->
                        player.seekTo(end + 1L)
                    }
                    skipDismissedIntro = true
                }
                SkipAction.CREDITS -> {
                    val dur = player.duration.takeIf { it > 0L }
                    val target = skipMarkers.creditsStartMs
                        ?.let { start -> dur?.let { d -> (d - 1L).coerceAtLeast(start) } }
                        ?: dur?.minus(1L)
                    if (target != null) player.seekTo(target)
                    skipDismissedCredits = true
                }
            }
        }
    }

    val openPlayerSheet: (PlayerSheet) -> Unit = { sheet ->
        // 打开播放列表/章节说明用户在接管选集或定位，取消待执行的连播；
        // 音轨/字幕面板不取消——用户可能一集连播的同时换字幕语言
        if (sheet == PlayerSheet.Playlist || sheet == PlayerSheet.Chapters) {
            viewModel.cancelPendingAutoNext()
        }
        onControlsInteraction()
        playerSheet = sheet
    }

    val selectAudioTrack: (PlayerTrackOption) -> Unit = { option ->
        controller?.let { applyAudioTrack(it, option) }
    }

    val selectSubtitleTrack: (PlayerTrackOption) -> Unit = { option ->
        preferredSubtitleApplied = true
        controller?.let { applySubtitleTrack(it, option) }
        viewModel.rememberSubtitleTrack(option.id)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { windowSize = it },
    ) {
        // 根布局保持单一 Column：Standard 与 Tabletop 切换时视频容器处于同一 Compose 槽位与同一
        // AndroidView 父节点，只调整高度约束，不销毁重建 SurfaceView，做到零黑屏零断流切换。
        Column(modifier = Modifier.fillMaxSize()) {
            val videoStageModifier = when (val mode = foldableMode) {
                is PlayerFoldableMode.Tabletop -> Modifier
                    .fillMaxWidth()
                    .height(with(density) { mode.hingeTopPx.toDp() })
                PlayerFoldableMode.Standard -> Modifier.fillMaxSize()
            }

            Box(modifier = videoStageModifier) {
                // 错误只以覆盖卡片出现：画面、字幕与控制栏都留在原地（成熟播放器不用整屏替换页做错误态）
                if (controller != null) {
                    PlayerVideoSurface(
                        controller = controller,
                        queueCommandsPlayer = queueCommandsPlayer,
                        playerViewRef = playerViewRef,
                        controlsVisible = controlsVisible,
                        isInPictureInPictureMode = isInPictureInPictureMode,
                        displayAspectMode = uiState.displayAspectMode,
                        session = uiState.session,
                        loadSeekThumbnails = viewModel::loadSeekThumbnails,
                        onControlsInteraction = onControlsInteraction,
                        onCancelPendingAutoNext = viewModel::cancelPendingAutoNext,
                        onPlayerAssigned = { rebindSubtitleNormalizer.value?.invoke() },
                        isTabletopMode = isTabletopMode,
                        isScreenLocked = isScreenLocked,
                        externalScrubPreview = barScrubPreview,
                        onVideoBoundsChanged = { mainActivity?.setVideoSourceRectHint(it) },
                        onRecoverPlayback = { recoverCurrentPlayback(true) },
                        onPlayPendingLaunch = playPendingLaunch,
                        modifier = Modifier.fillMaxSize(),
                    )

                    // 弹幕图层：画面之上、跳过按钮与顶栏之下；PiP 不挂载（小窗不糊画面）。
                    // 触摸穿透由 DanmakuView 保证，控制栏与手势 seek 不受影响。
                    if (!isInPictureInPictureMode) {
                        DanmakuOverlay(
                            player = controller,
                            items = (uiState.danmaku as? DanmakuUiState.Ready)?.items.orEmpty(),
                            enabled = uiState.danmakuPreferences.enabled,
                            preferences = uiState.danmakuPreferences,
                            displayAspectMode = uiState.displayAspectMode,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }

                // 缓冲指示留上半屏纯视觉区（只在非 PiP 模式下显示）
                if (uiState.isLoading && connectionError == null && !isInPictureInPictureMode) {
                    LoadingDisplay()
                }
            }

            // 悬停态下半屏：精准避让折痕带 + 常驻深色控制台（含内嵌选项面板与下沉动态交互）
            if (foldableMode is PlayerFoldableMode.Tabletop && controller != null && playbackSnapshot != null && !isInPictureInPictureMode) {
                if (foldableMode.hingeHeightPx > 0) {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(with(density) { foldableMode.hingeHeightPx.toDp() })
                            .background(Color.Black),
                    )
                }
                PlayerTabletopControls(
                    controller = controller,
                    snapshot = playbackSnapshot,
                    uiState = uiState,
                    currentTracks = currentTracks,
                    chapterTimesMs = chapterTimesMs,
                    activeSheet = playerSheet,
                    activeSkipAction = activeSkipAction,
                    hasPreviousInQueue = viewModel.hasPreviousInQueue(),
                    hasNextInQueue = viewModel.hasNextInQueue(),
                    onFinish = finishPlaybackAndNavigateBack,
                    onExitTabletopToFullscreen = {
                        if (activeDebugSimulatedTabletop && !isPhysicalHorizontalHalfOpened(foldableSnapshot)) {
                            debugSimulatedTabletop = false
                        } else {
                            manualFullscreenOverride = true
                        }
                    },
                    onSkipAction = performSkipAction,
                    onDismissPlaylistNotice = viewModel::consumePlaylistError,
                    onRetryError = viewModel::retry,
                    onShowErrorDetail = { showErrorDetail = true },
                    onOpenSheet = openPlayerSheet,
                    onDismissSheet = { playerSheet = null },
                    onPickItem = viewModel::switchTo,
                    onPlayPrevious = viewModel::playPrevious,
                    onPlayNext = viewModel::playNext,
                    onSelectAudioTrack = selectAudioTrack,
                    onSelectSubtitleTrack = selectSubtitleTrack,
                    onAutoPlayNextChanged = viewModel::setAutoPlayNextEnabled,
                    onDisplayAspectModeChanged = viewModel::setDisplayAspectMode,
                    onDanmakuEnabledChanged = viewModel::setDanmakuEnabled,
                    onDanmakuPreview = viewModel::previewDanmakuPreferences,
                    onDanmakuCommit = viewModel::commitDanmakuPreferences,
                    onDanmakuAddKeyword = viewModel::addDanmakuBlockedKeyword,
                    onDanmakuRemoveKeyword = viewModel::removeDanmakuBlockedKeyword,
                    onCancelPendingAutoNext = viewModel::cancelPendingAutoNext,
                    onScrubPreviewChanged = { barScrubPreview = it },
                    onRecoverPlayback = { recoverCurrentPlayback(true) },
                    onPlayPendingLaunch = playPendingLaunch,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }

        // 常规全屏模式下的叠加交互控件（悬停态已全部下沉到下半屏，上半屏保持 100% 零遮挡）
        val fullscreenSheetPresentation = resolvePlayerOptionSheetPresentation(
            isTabletopMode = false,
            windowWidthDp = currentWindowWidthDp(),
            windowHeightDp = currentWindowHeightDp(),
        )
        val isSideDrawerOpen = !isTabletopMode &&
            !isInPictureInPictureMode &&
            playerSheet != null &&
            fullscreenSheetPresentation == PlayerOptionSheetPresentation.SideDrawer
        if (controller != null && playbackSnapshot != null && !isTabletopMode && !isInPictureInPictureMode) {
            // 锁屏态：仅单击唤出左侧单枚解锁键，屏蔽顶栏/底栏/跳过按钮与手势误触
            if (isScreenLocked) {
                if (controlsVisible.value) {
                    PlayerScreenLockedOverlay(
                        isInMultiWindowMode = isInMultiWindowMode,
                        onUnlock = {
                            manualLandscapeOverride = null
                            isScreenLocked = false
                            controlsVisible.value = true
                            onControlsInteraction()
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // 播放中：点一下才出左下角纯 Compose 控条与顶栏（零淡入淡出动画）；片尾：固定常显方便返回/重播；
                // 右侧半透明抽屉展开时隐去底/顶控条，避免半透明抽屉背后的重影图标并让左侧画面 100% 纯净。
                val showFullscreenControls = !isSideDrawerOpen &&
                    (controlsVisible.value || playbackSnapshot.playbackState == Player.STATE_ENDED)
                if (showFullscreenControls) {
                    PlayerFullscreenControls(
                        controller = controller,
                        snapshot = playbackSnapshot,
                        hasPreviousInQueue = viewModel.hasPreviousInQueue(),
                        hasNextInQueue = viewModel.hasNextInQueue(),
                        landscapeFullscreen = effectiveLandscape,
                        isInMultiWindowMode = isInMultiWindowMode,
                        rotationButtonContentDescription = rotationButtonContentDescription,
                        onLockScreen = {
                            isScreenLocked = true
                            controlsVisible.value = true
                            onControlsInteraction()
                        },
                        onToggleLandscape = {
                            if (mainActivity != null) {
                                manualLandscapeOverride = nextManualLandscapeOverride(
                                    allowNaturalOrientation = currentAllowNaturalOrientation,
                                    currentEffectiveLandscape = currentEffectiveLandscape,
                                    currentManualOverride = currentManualLandscapeOverride,
                                )
                            }
                        },
                        onOpenSettings = { openPlayerSheet(PlayerSheet.Settings) },
                        onPlayPrevious = viewModel::playPrevious,
                        onPlayNext = viewModel::playNext,
                        onCancelPendingAutoNext = viewModel::cancelPendingAutoNext,
                        onScrubPreviewChanged = { barScrubPreview = it },
                        onUserInteraction = onControlsInteraction,
                        onRecoverPlayback = { recoverCurrentPlayback(true) },
                        onPlayPendingLaunch = playPendingLaunch,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 跳过片头/片尾按钮：底部右侧，避让纯 Compose 底栏与导航栏；右侧抽屉展开时一并隐去防透出重影
                val action = activeSkipAction
                if (action != null && !isSideDrawerOpen) {
                    SkipActionButton(
                        action = action,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(end = 16.dp, bottom = 92.dp),
                        onClick = { performSkipAction(action) },
                    )
                }

                if (showFullscreenControls) {
                    val canRestoreTabletop = manualFullscreenOverride &&
                        (isPhysicalHorizontalHalfOpened(foldableSnapshot) || activeDebugSimulatedTabletop)
                    PlayerTopBar(
                        uiState = uiState,
                        currentTracks = currentTracks,
                        chapterCount = chapterTimesMs.size,
                        onFinish = finishPlaybackAndNavigateBack,
                        onSheetSelected = openPlayerSheet,
                        playbackEnded = playbackSnapshot.playbackState == Player.STATE_ENDED,
                        showRestoreTabletopAction = canRestoreTabletop,
                        onRestoreTabletop = { manualFullscreenOverride = false },
                        debugSimulatedTabletop = activeDebugSimulatedTabletop,
                        onToggleDebugSimulatedTabletop = if (BuildConfig.DEBUG) {
                            {
                                debugSimulatedTabletop = !debugSimulatedTabletop
                                manualFullscreenOverride = false
                            }
                        } else {
                            null
                        },
                    )
                }
            }

            uiState.playlistNoticeRes?.let { messageRes ->
                PlaylistErrorMessage(
                    messageRes = messageRes,
                    onDismiss = viewModel::consumePlaylistError,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 24.dp),
                )
            }

            // 错误卡片：小窗里放不下也不叠，退出走卡片自己的「返回」或顶栏
            uiState.error?.let { error ->
                PlayerErrorCard(
                    error = error,
                    onRetry = viewModel::retry,
                    onDetails = { showErrorDetail = true },
                    onBack = finishPlaybackAndNavigateBack,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        // 错误详情：技术定位信息只在这里出现，可复制给服务器管理员
        val errorForDetails = uiState.error
        if (showErrorDetail && errorForDetails != null) {
            PlayerErrorDetailDialog(
                error = errorForDetails,
                onDismiss = { showErrorDetail = false },
            )
        }

        // 连接错误状态（只在非 PiP 模式下显示）
        if (connectionError != null && !isInPictureInPictureMode) {
            com.vplay.android.ui.components.ErrorState(
                message = stringResource(R.string.player_connection_failed),
                detail = connectionError?.let(::errorDetail),
                onRetry = {
                    connection.connect()
                    viewModel.retry()
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 常规全屏模式下的选项面板：竖屏走底部弹窗，横屏/折叠屏展开大屏走右侧半透明抽屉
        if (!isInPictureInPictureMode && !isTabletopMode) {
            PlayerOptionSheetLayer(
                sheet = playerSheet,
                uiState = uiState,
                tracks = currentTracks,
                chapterTimesMs = chapterTimesMs,
                player = controller,
                onDismiss = {
                    playerSheet = null
                    onControlsInteraction()
                },
                onPickItem = viewModel::switchTo,
                onSelectAudioTrack = selectAudioTrack,
                onSelectSubtitleTrack = selectSubtitleTrack,
                onAutoPlayNextChanged = viewModel::setAutoPlayNextEnabled,
                onDisplayAspectModeChanged = viewModel::setDisplayAspectMode,
                onDanmakuEnabledChanged = viewModel::setDanmakuEnabled,
                onDanmakuPreview = viewModel::previewDanmakuPreferences,
                onDanmakuCommit = viewModel::commitDanmakuPreferences,
                onDanmakuAddKeyword = viewModel::addDanmakuBlockedKeyword,
                onDanmakuRemoveKeyword = viewModel::removeDanmakuBlockedKeyword,
                presentation = fullscreenSheetPresentation,
            )
        }
    }
}

/**
 * Media3 异常 → 失败类别。用户只看到类别对应的那一句人话，错误码与异常类名留在 detail 与日志里；
 * 不取 [Throwable.getMessage]——播放异常的 message 常带完整播放 URL（含 api_key）。
 */
internal fun playerPlaybackErrorOf(
    error: PlaybackException,
    itemId: String,
): PlayerPlaybackError {
    val kind = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_TIMEOUT,
        -> PlayerFailureKind.Network

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_REMOTE_ERROR,
        PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED,
        PlaybackException.ERROR_CODE_CONCURRENT_STREAM_LIMIT,
        -> PlayerFailureKind.Server

        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        -> PlayerFailureKind.Decoder

        // 格式/能力/DRM 层面本机就放不了：与"视频轨没被选中"是同一类结论
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        -> PlayerFailureKind.VideoTrackUnplayable

        else -> PlayerFailureKind.Unknown
    }
    val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)
        ?.let { ", httpStatus=${it.responseCode}" }.orEmpty()
    return PlayerPlaybackError(
        kind = kind,
        detail = "itemId=$itemId, code=${error.errorCodeName}(${error.errorCode})$httpStatus, " +
            "cause=${error.cause?.javaClass?.simpleName ?: "-"}",
    )
}

internal fun stopPlaybackForExit(player: Player?) {
    player ?: return
    recordCurrentPlaybackPosition(player)
    player.pause()
    player.stop()
    player.clearMediaItems()
}

internal fun recordCurrentPlaybackPosition(player: Player) {
    val mediaId = player.currentMediaItem?.mediaId ?: return
    PlaybackSessionRegistry.recordStopPosition(mediaId, player.currentPosition)
}
