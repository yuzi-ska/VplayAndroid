/*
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
import com.vplay.android.domain.repository.EmbyRepository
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

    private lateinit var binding: PlaybackBinding
    private var pendingInitialAudioIndex: Int? = null

    // 监听 MediaItem 变化，用于绑定 Coordinator 和更新当前 mediaId
    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId != binding.mediaId) {
                pendingInitialAudioIndex = mediaItem?.mediaId?.let(PlaybackSessionRegistry::get)?.let(::resolveInitialPlaybackAudioIndex)
            }
            binding.onMediaChanged(mediaItem?.mediaId)
            if (mediaItem == null) {
                PlaybackPlaylistRegistry.clear()
                stopSelf()
            }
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

        val appContainer = (application as VplayApplication).container
        val mediaSourceFactory = EmbyMediaSourceFactory.createPlaybackMediaSourceFactory(
            context = this,
            okHttpClient = appContainer.okHttpClient,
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

        binding = PlaybackBinding(player, appContainer.embyRepository, serviceScope)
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
                        sessionProvider = { binding.account },
                        fallbackOriginAndTokenProvider = {
                            binding.mediaId?.let(PlaybackSessionRegistry::get)?.let { playback ->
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

        serviceScope.launch {
            runCatchingCancellable {
                appContainer.sessionRepository.observeSession().collect(binding::onAccountChanged)
            }.onFailure { e ->
                Logger.e(TAG, "Failed to observe EmbySession", e)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession {
        return mediaSession
    }

    override fun onDestroy() {
        binding.onMediaChanged(null)

        player.removeListener(playerListener)
        mediaSession.release()
        player.release()
        clearPlaybackNavigationRegistries()

        // 取消协程 Scope
        serviceScope.cancel()

        super.onDestroy()
    }
}

// 媒体和登录会话可以先后到达。主线程负责交接，封面和数据源线程只读当前值。
internal class PlaybackBinding(
    private val player: Player,
    private val repository: EmbyRepository,
    private val scope: CoroutineScope,
) {
    @Volatile
    var mediaId: String? = null
        private set
    @Volatile
    var account: EmbySession? = null
        private set
    private var coordinator: PlaybackCoordinator? = null
    private var accountLoaded = false

    fun onMediaChanged(next: String?) {
        if (mediaId == next) return
        mediaId?.let { old ->
            coordinator?.release(PlaybackSessionRegistry.takeStopPosition(old))
            PlaybackSessionRegistry.remove(old)
            coordinator = null
        }
        mediaId = next
        if (next != null && accountLoaded) bind(next, account)
    }

    fun onAccountChanged(next: EmbySession?) {
        accountLoaded = true
        account = next
        mediaId?.let { bind(it, next) }
    }

    private fun bind(id: String, active: EmbySession?) {
        val playback = active?.let { PlaybackSessionRegistry.forAccount(id, it) }
        if (playback == null) {
            stopForAccountChange()
            return
        }
        val current = coordinator
        if (current != null) {
            current.updateCredentials(active)
            return
        }
        val created = PlaybackCoordinator(player, playback, repository, scope, active) {
            PlaybackSessionRegistry.recordPlaybackAdvance(id, SystemClock.elapsedRealtime())
        }
        coordinator = created
        created.start()
    }

    private fun stopForAccountChange() {
        onMediaChanged(null)
        player.stop()
        player.clearMediaItems()
    }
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

/** 压缩媒体与图片缓存各留约四分之一堆，其余供界面/解码输入。 */
internal fun createPlaybackLoadControl(maxHeapBytes: Long): DefaultLoadControl {
    val targetBytes = (maxHeapBytes / 4).coerceIn(8L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    return DefaultLoadControl.Builder()
        .setTargetBufferBytes(targetBytes)
        // 高码率先守住字节预算；低码率仍沿用默认 50s，起播 1s / 重缓冲 2s。
        .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
        .build()
}
