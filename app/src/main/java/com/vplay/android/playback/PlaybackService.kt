/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 持有 ExoPlayer 和 MediaSession，管理前台播放与系统媒体控制。
 * 按 mediaId 从 PlaybackSessionRegistry 读取会话，为当前媒体绑定进度上报。
 */

package com.vplay.android.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.vplay.android.MainActivity
import com.vplay.android.VplayApplication
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@UnstableApi
class PlaybackService : MediaSessionService() {

    private companion object {
        private const val TAG = "PlaybackService"
        private const val SEEK_INCREMENT_MS = 10_000L
    }

    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSession

    // 协程 Scope：用于 PlaybackCoordinator 的上报协程
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // 当前的 PlaybackCoordinator：最多一个，因为只有一个播放器
    private var currentCoordinator: PlaybackCoordinator? = null
    private var currentCoordinatorMediaId: String? = null

    // EmbySession：主线程更新、BitmapLoader 后台线程读取，@Volatile 保证跨线程可见性
    @Volatile
    private var embySession: EmbySession? = null

    // 当前播放的 mediaId，供动态 DataSource.Factory 查询 headers 使用
    @Volatile
    private var currentMediaId: String? = null
    private var pendingInitialAudioIndex: Int? = null

    // 监听 MediaItem 变化，用于绑定 Coordinator 和更新当前 mediaId
    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId != currentMediaId) {
                pendingInitialAudioIndex = mediaItem?.mediaId?.let(PlaybackSessionRegistry::get)?.let(::resolveInitialPlaybackAudioIndex)
            }
            handleMediaItemTransition(mediaItem)
        }
        override fun onTracksChanged(tracks: Tracks) {
            val index = pendingInitialAudioIndex ?: return
            val override = resolveBlurayAudioOverride(tracks, index) ?: return
            // 先消费首次选择，避免回调重入或覆盖用户随后手动切换的轨道。
            pendingInitialAudioIndex = null
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setOverrideForType(override).build()
        }
    }

    override fun onCreate() {
        super.onCreate()

        // 使用动态 DataSource.Factory：每次打开时从 Registry 查询当前 mediaId 的 headers
        val appContainer = (application as VplayApplication).container
        val mediaSourceFactory = EmbyMediaSourceFactory.createPlaybackMediaSourceFactory(
            context = this,
            okHttpClient = appContainer.okHttpClient,
            currentMediaIdProvider = { currentMediaId }
        )
        // HDR/HEVC 在部分机型上硬解 profile 声明不足时，允许回退到其它可用解码器（仍不转码）
        val renderersFactory = createPlaybackRenderersFactory(this)
            .setEnableDecoderFallback(true)
            // 平台优先：有硬解（含杜比）的机型继续走硬件，缺解码器时由 FFmpeg 扩展补软解
            // （仅 ac3/eac3/dca/truehd，见 app/libs 的扩展 AAR 与 scripts/ffmpeg/README.md）
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // MediaCodecInfo 对 Main10/HDR 常误报 NoSupport；允许在能力边界外仍尝试直连解码
        // 这些 API 在 DefaultTrackSelector.ParametersBuilder 上，不在 TrackSelectionParameters.Builder
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setAllowVideoMixedMimeTypeAdaptiveness(true)
                    .setViewportSizeToPhysicalDisplaySize(
                        this@PlaybackService,
                        /* orientationMayChange= */ true,
                    ),
            )
        }

        val playbackAudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(this)
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(createPlaybackLoadControl(Runtime.getRuntime().maxMemory()))
            // 统一系统媒体控制与蓝牙/耳机按键的快退/快进步长为 10s
            .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
            // 接入系统音频焦点与耳机断开自动暂停：来电/语音/其他媒体冲突时自动暂停或闪避，拔耳机不外放
            .setAudioAttributes(playbackAudioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        player.addListener(playerListener)

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val artworkBitmapLoader = CacheBitmapLoader(
            DataSourceBitmapLoader.Builder(this)
                .setDataSourceFactory(
                    EmbyMediaSourceFactory.createArtworkDataSourceFactory(
                        okHttpClient = appContainer.okHttpClient,
                        sessionProvider = { embySession },
                        fallbackOriginAndTokenProvider = {
                            currentMediaId?.let(PlaybackSessionRegistry::get)?.let { playback ->
                                val token = playback.httpHeaders[EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN].orEmpty()
                                if (token.isNotBlank()) playback.streamUrl to token else null
                            }
                        },
                    ),
                )
                .build(),
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityIntent)
            .setBitmapLoader(artworkBitmapLoader)
            .build()

        // 持续订阅活动会话变化：切号或刷新 token 后实时更新 embySession，防止进度错报给旧账号
        serviceScope.launch {
            runCatchingCancellable {
                appContainer.sessionRepository.observeSession().collect { latestSession ->
                    val previous = embySession
                    embySession = latestSession
                    Logger.d(TAG, "EmbySession updated: userId=${latestSession?.userId}")
                    if (latestSession == null) {
                        releaseCurrentCoordinator()
                    } else if (shouldRebindCoordinatorForSessionChange(previous, latestSession)) {
                        releaseCurrentCoordinator()
                        bindCoordinatorForCurrentMediaItem()
                    } else {
                        bindCoordinatorForCurrentMediaItem()
                    }
                }
            }.onFailure { e ->
                Logger.e(TAG, "Failed to observe EmbySession", e)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession {
        return mediaSession
    }

    override fun onDestroy() {
        // 按顺序释放
        releaseCurrentMedia()

        player.removeListener(playerListener)
        mediaSession.release()
        player.release()
        clearPlaybackNavigationRegistries()

        // 取消协程 Scope
        serviceScope.cancel()

        super.onDestroy()
    }

    // region 内部方法

    private fun handleMediaItemTransition(mediaItem: MediaItem?) {
        val mediaId = mediaItem?.mediaId
        if (mediaId != currentMediaId) {
            releaseCurrentMedia()
        }
        if (mediaId == null) {
            Logger.d(TAG, "MediaItem transition: null")
            PlaybackPlaylistRegistry.clear()
            if (shouldStopPlaybackService(hasMediaItem = false)) {
                stopSelf()
            }
            return
        }

        currentMediaId = mediaId
        Logger.d(TAG, "MediaItem transition: mediaId=$mediaId")

        bindCoordinatorForCurrentMediaItem()
    }

    private fun bindCoordinatorForCurrentMediaItem() {
        val mediaId = currentMediaId

        if (mediaId == null) {
            Logger.d(TAG, "No current mediaId, skipping coordinator creation")
            return
        }

        val playbackSession = PlaybackSessionRegistry.get(mediaId)
        val session = embySession

        if (!shouldBindPlaybackCoordinator(
                currentMediaId = mediaId,
                activeCoordinatorMediaId = currentCoordinatorMediaId,
                hasPlaybackSession = playbackSession != null,
                hasEmbySession = session != null
            )
        ) {
            if (playbackSession == null) {
                Logger.w(TAG, "No PlaybackSession found for mediaId=$mediaId")
            } else if (session == null) {
                Logger.w(TAG, "EmbySession not loaded yet, waiting for session before coordinator creation")
            }
            return
        }

        if (playbackSession == null) {
            Logger.w(TAG, "No PlaybackSession found for mediaId=$mediaId")
            return
        }
        if (session == null) {
            Logger.w(TAG, "EmbySession not loaded yet, waiting for session before coordinator creation")
            return
        }

        // 创建并启动 Coordinator
        val appContainer = (application as VplayApplication).container
        val coordinator = PlaybackCoordinator(
            player = player,
            session = playbackSession,
            repository = appContainer.embyRepository,
            coroutineScope = serviceScope,
            embySession = session,
            onPlaybackAdvanced = {
                PlaybackSessionRegistry.recordPlaybackAdvance(mediaId, SystemClock.elapsedRealtime())
            },
        )
        coordinator.start()
        currentCoordinator = coordinator
        currentCoordinatorMediaId = mediaId

        Logger.d(TAG, "PlaybackCoordinator started for itemId=${playbackSession.itemId}")
    }

    private fun releaseCurrentCoordinator() {
        val releasedMediaId = currentCoordinatorMediaId
        currentCoordinator?.release(PlaybackSessionRegistry.takeStopPosition(releasedMediaId))
        releasedMediaId?.let(PlaybackSessionRegistry::remove)
        currentCoordinator = null
        currentCoordinatorMediaId = null
    }

    private fun releaseCurrentMedia() {
        releaseCurrentCoordinator()
        // 尚未完成账号绑定的 MediaItem 也归 Service 回收，未提交的其他条目归 UI。
        currentMediaId?.let(PlaybackSessionRegistry::remove)
        currentMediaId = null
    }

    // endregion
}

internal fun shouldBindPlaybackCoordinator(
    currentMediaId: String?,
    activeCoordinatorMediaId: String?,
    hasPlaybackSession: Boolean,
    hasEmbySession: Boolean
): Boolean {
    if (currentMediaId == null) {
        return false
    }
    if (activeCoordinatorMediaId == currentMediaId) {
        return false
    }
    return hasPlaybackSession && hasEmbySession
}

internal fun resolveInitialPlaybackAudioIndex(session: PlaybackSession): Int? =
    // 首页续播没有显式轨道选择，沿用详情页的默认轨规则，避免平台音轨分组抢先选中。
    session.selectedAudioStreamIndex ?: session.audioStreams.firstOrNull { it.isDefault }?.index
        ?: session.audioStreams.firstOrNull()?.index

internal fun resolveBlurayAudioOverride(tracks: Tracks, embyIndex: Int): TrackSelectionOverride? {
    val id = "emby-stream:$embyIndex"
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (index in 0 until group.length) {
            val formatId = group.getTrackFormat(index).id ?: continue
            // 外挂字幕的 MergingMediaSource 给主流 Format.id 加上子源编号前缀。
            if ((formatId == id || formatId.endsWith(":$id")) && group.isTrackSupported(index)) {
                return TrackSelectionOverride(group.mediaTrackGroup, index)
            }
        }
    }
    return null
}

internal fun shouldStopPlaybackService(hasMediaItem: Boolean): Boolean {
    return !hasMediaItem
}

/** 切号或凭据刷新（serverUrl / userId / accessToken 任一变化）时需重建进度上报器，避免沿用旧会话。 */
internal fun shouldRebindCoordinatorForSessionChange(
    previous: EmbySession?,
    latest: EmbySession?,
): Boolean {
    if (previous == null || latest == null) return false
    return previous.serverUrl != latest.serverUrl ||
        previous.userId != latest.userId ||
        previous.accessToken != latest.accessToken
}

/** 创建时间：2026-10-12 11:53:00。压缩媒体与图片缓存各留约四分之一堆，其余供界面/解码输入。 */
internal fun createPlaybackLoadControl(maxHeapBytes: Long): DefaultLoadControl {
    val targetBytes = (maxHeapBytes / 4).coerceIn(8L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    return DefaultLoadControl.Builder()
        .setTargetBufferBytes(targetBytes)
        // 高码率先守住字节预算；低码率仍沿用默认 50s，起播 1s / 重缓冲 2s。
        .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
        .build()
}
