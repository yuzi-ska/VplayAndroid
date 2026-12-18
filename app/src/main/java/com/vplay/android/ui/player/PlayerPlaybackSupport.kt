/*
 * 创建时间：2026-11-26 16:40:00
 *
 * 播放器启动/错误分类与次级元数据辅助模块：
 * 从 PlayerViewModel 拆出无状态数据模型、错误映射、恢复时间换算、顶栏展示文案提取，
 * 以及章节与季集播放列表种子的异步拉取，让 PlayerViewModel 聚焦会话状态机与连播编排。
 */

package com.vplay.android.ui.player

import androidx.annotation.StringRes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.vplay.android.R
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.network.EmbyHttpException
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.createPlaybackPlaylistSeed
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.playback.EmbyMediaSourceFactory
import com.vplay.android.playback.PlaybackSessionRegistry
import java.io.IOException
import kotlinx.coroutines.CancellationException

private const val SUPPORT_TAG = "PlayerPlaybackSupport"

/** 季集列表与跨季目录共用同一套字段：顶栏集号、列表预览图与系统媒体控制封面都靠它 */
internal const val EPISODE_PLAYLIST_FIELDS =
    "SeriesId,SeasonId,SeriesName,ParentIndexNumber,IndexNumber,SortName,ImageTags,BackdropImageTags,ParentBackdropItemId,ParentBackdropImageTags,UserData"

/** 轻量展示信息补查字段：顶栏标题/副标题与系统媒体控制封面共用 */
internal const val DISPLAY_INFO_FIELDS =
    "Name,SeriesName,Type,ParentIndexNumber,IndexNumber,ImageTags,BackdropImageTags,ParentBackdropItemId,ParentBackdropImageTags"

/**
 * 一次媒体启动指令：token 自增去重，UI 只对未消费过的 token 执行 setMediaItem。
 * startPositionMs 仅初始加载或恢复重建时携带 resume 位置；切集始终从头播。
 * autoPlay=false 用于长时间暂停息屏后自动恢复画面与进度条，避免亮屏突然出声。
 */
data class PlayerMediaLaunch(
    val token: Long,
    val itemId: String,
    val playbackSession: PlaybackSession,
    val startPositionMs: Long? = null,
    val autoPlay: Boolean = true,
) {
    // 同条目、同片源重建时，旧 MediaItem 和待启动会话必须拥有不同的注册键。
    val mediaId: String = "$itemId|vplay:$token"
}

internal enum class PlaybackToggleAction {
    REPLAY_FROM_START,
    RECOVER_MEDIA,
    PREPARE_AND_PLAY,
    TOGGLE_PLAY_WHEN_READY,
}

/**
 * 统一播放/暂停按键与双击中心决策：
 * 长时间暂停息屏后，ExoPlayer 可能因系统回收/通知清除/连接失效退回 STATE_IDLE 或清空媒体项；
 * 此时直接翻转 playWhenReady 不会触发 prepare()，必须按状态补 prepare 或重新拉起会话。
 */
internal fun resolvePlaybackToggleAction(
    playbackState: Int,
    hasCurrentMediaItem: Boolean,
    hasActivePlaybackSession: Boolean,
    hasPlayerError: Boolean,
): PlaybackToggleAction = when {
    playbackState == Player.STATE_ENDED -> PlaybackToggleAction.REPLAY_FROM_START
    hasPlayerError -> PlaybackToggleAction.RECOVER_MEDIA
    playbackState == Player.STATE_IDLE && hasCurrentMediaItem && hasActivePlaybackSession ->
        PlaybackToggleAction.PREPARE_AND_PLAY
    playbackState == Player.STATE_IDLE -> PlaybackToggleAction.RECOVER_MEDIA
    else -> PlaybackToggleAction.TOGGLE_PLAY_WHEN_READY
}

internal fun toggleOrRecoverPlayback(
    controller: Player,
    onCancelPendingAutoNext: () -> Unit,
    onRecoverPlayback: () -> Unit,
    onPlayPendingLaunch: () -> Boolean = { false },
): Boolean {
    if (onPlayPendingLaunch()) return true
    val currentMediaId = controller.currentMediaItem?.mediaId
    val action = resolvePlaybackToggleAction(
        playbackState = controller.playbackState,
        hasCurrentMediaItem = currentMediaId != null,
        hasActivePlaybackSession = currentMediaId != null && PlaybackSessionRegistry.get(currentMediaId) != null,
        hasPlayerError = controller.playerError != null,
    )
    return when (action) {
        PlaybackToggleAction.REPLAY_FROM_START -> {
            onCancelPendingAutoNext()
            controller.seekTo(0L)
            controller.play()
            true
        }
        PlaybackToggleAction.RECOVER_MEDIA -> {
            onCancelPendingAutoNext()
            onRecoverPlayback()
            true
        }
        PlaybackToggleAction.PREPARE_AND_PLAY -> {
            onCancelPendingAutoNext()
            controller.prepare()
            controller.play()
            true
        }
        PlaybackToggleAction.TOGGLE_PLAY_WHEN_READY -> {
            val next = !controller.playWhenReady
            controller.playWhenReady = next
            next
        }
    }
}

internal enum class PlaybackAutoRecoveryAction {
    NONE,
    PREPARE_IN_PLACE,
    RELOAD_MEDIA_PAUSED,
}

internal enum class PostResumeErrorRecovery {
    NONE,
    RECOVER_PAUSED,
    RECOVER_AND_PLAY,
}

/**
 * 亮屏返回后的首次可恢复播放错误决策：
 * 退播期间一律跳过（防重新写入注册表）；仅当息屏前在播或用户已触发播放意图时自动续播，
 * 手动暂停态下的偶发底层重连错误只静默恢复到暂停态，避免亮屏突然出声。
 */
internal fun resolvePostResumeErrorRecovery(
    isExitingPlayback: Boolean,
    resumedAtMs: Long?,
    isRecoverableError: Boolean,
    pausedByLifecycle: Boolean,
    controllerPlayWhenReady: Boolean,
    lastPlaybackAdvanceAtMs: Long? = null,
): PostResumeErrorRecovery = when {
    isExitingPlayback || resumedAtMs == null || !isRecoverableError ->
        PostResumeErrorRecovery.NONE
    lastPlaybackAdvanceAtMs != null && lastPlaybackAdvanceAtMs > resumedAtMs ->
        PostResumeErrorRecovery.NONE
    pausedByLifecycle || controllerPlayWhenReady ->
        PostResumeErrorRecovery.RECOVER_AND_PLAY
    else -> PostResumeErrorRecovery.RECOVER_PAUSED
}

/** STATE_IDLE 原地 prepare 时的自动播放判定：保留已有 playWhenReady=true，防止 IPC 未回包前倒退为暂停。 */
internal fun shouldAutoPlayOnIdleRecovery(
    pausedByLifecycle: Boolean,
    controllerPlayWhenReady: Boolean,
): Boolean = pausedByLifecycle || controllerPlayWhenReady

/** 亮屏回到播放器或重连服务后的自动自愈判定（纯函数，避免在加载中或错误态重复触发）。 */
internal fun resolvePlaybackAutoRecoveryAction(
    currentItemId: String,
    isLoading: Boolean,
    hasPendingMediaLaunch: Boolean,
    hasUiError: Boolean,
    controllerMediaItemId: String?,
    playbackState: Int,
    hasActivePlaybackSession: Boolean,
    hasPlayerError: Boolean,
): PlaybackAutoRecoveryAction {
    if (currentItemId.isEmpty() || isLoading || hasPendingMediaLaunch || hasUiError) {
        return PlaybackAutoRecoveryAction.NONE
    }
    if (controllerMediaItemId != currentItemId || hasPlayerError || !hasActivePlaybackSession) {
        return PlaybackAutoRecoveryAction.RELOAD_MEDIA_PAUSED
    }
    if (playbackState == Player.STATE_IDLE) {
        return PlaybackAutoRecoveryAction.PREPARE_IN_PLACE
    }
    return PlaybackAutoRecoveryAction.NONE
}

/**
 * 仅当底层 controller 当前承载的媒体项确实属于 [expectedItemId] 时才返回有效播放位置：
 * 防止切集后 UI 尚未消费新 mediaLaunch 的窗口里，把上一集的位置误记到下一集名下。
 */
internal fun currentPositionForItem(
    controllerItemId: String?,
    controllerPositionMs: Long,
    expectedItemId: String,
    isPositionConfirmed: Boolean = false,
): Long? {
    if (expectedItemId.isEmpty() || controllerItemId != expectedItemId) return null
    return controllerPositionMs.takeIf { it > 0L || (it == 0L && isPositionConfirmed) }
}

internal fun currentPositionForItem(
    player: Player?,
    expectedItemId: String,
): Long? {
    player ?: return null
    val mediaId = player.currentMediaItem?.mediaId ?: return null
    return currentPositionForItem(
        controllerItemId = EmbyMediaSourceFactory.itemIdOfMediaId(mediaId),
        controllerPositionMs = player.currentPosition,
        expectedItemId = expectedItemId,
        isPositionConfirmed = player.playbackState == Player.STATE_READY && PlaybackSessionRegistry.contains(mediaId),
    )
}

/** 播放列表种子解析结果：item 是种子解析过程中已抓取的当前条目（非剧集时 seed 为空但 item 有效） */
internal data class SeedResolution(
    val seed: PlaybackPlaylistSeed?,
    val item: BaseItem?,
)

/**
 * 播放失败类别：用户可见的那句话只按类别取 `player_error_*` 资源，一句一个原因，
 * 不出现 MIME、codec、Media3 错误码（那些进 [PlayerPlaybackError.detail] 与日志）。
 *
 * `recoverable=false` 的两类是设备/片源本身的结论，点重试必然得到同样结果，所以卡片不给重试。
 */
enum class PlayerFailureKind(
    @param:StringRes val messageRes: Int,
    val recoverable: Boolean,
) {
    /** 本机没有该杜比视界轨的解码器：不抛 PlaybackException，由轨道快照判定 */
    DolbyVisionUnsupported(R.string.player_error_dolby_vision, recoverable = false),

    /** 片源有视频轨但本机一条都放不了：同样由轨道快照/READY 判定，不抛异常 */
    VideoTrackUnplayable(R.string.player_error_video_unplayable, recoverable = false),

    /** Media3 解码器初始化或运行失败：释放后重试有可能恢复 */
    Decoder(R.string.player_error_decoder, recoverable = true),

    /** 网络与 IO 中断 */
    Network(R.string.player_error_network, recoverable = true),

    /** 服务器返回 4xx/5xx 或拒绝 PlaybackInfo */
    Server(R.string.player_error_server, recoverable = true),

    /** 归不了类的失败 */
    Unknown(R.string.player_error_unknown, recoverable = true),
    ;

    /** READY 时保留这两类错误，视频轨恢复选中后再清除。 */
    fun writtenByVideoPath() = this == DolbyVisionUnsupported || this == VideoTrackUnplayable
}

/**
 * 一次播放失败。[kind] 决定文案与可用动作，[detail] 是给人看的定位信息（详情弹层、日志、复制给支持人员）。
 */
data class PlayerPlaybackError(
    val kind: PlayerFailureKind,
    val detail: String,
)

/**
 * 顶栏显示信息提取：第一行集名/片名，第二行「剧集名 · S#E#」。
 * 集号只对 Episode（或未带 type 的轻量结果）尝试；电影永不显示集号。
 * 字段缺哪个就少一段，全缺返回空串——顶栏按空串不渲染，不留占位。
 */
internal fun displayInfoOf(item: BaseItem?): Pair<String, String> {
    if (item == null) return "" to ""
    val type = item.type
    val mayCarryEpisodeCode = type == null || type.equals("Episode", ignoreCase = true)
    val episodeCode = if (mayCarryEpisodeCode) episodeCodeLabel(item) else null
    val subtitle = listOfNotNull(item.seriesName?.takeIf { it.isNotBlank() }, episodeCode)
        .joinToString(" · ")
    return item.name to subtitle
}

/**
 * 系统媒体控制（Android 通知栏/锁屏媒体卡片）封面 URL 解析：
 * 优先本集 Thumb → 本条目 Backdrop → 本条目 Primary → 父级剧集 Backdrop，
 * URL 不携带 api_key，由 PlaybackService 的认证 BitmapLoader 经请求头注入凭据。
 */
internal fun artworkUrlOf(
    session: EmbySession?,
    item: BaseItem?,
    maxWidth: Int = 640,
): String? {
    val serverUrl = session?.serverUrl?.takeIf { it.isNotBlank() } ?: return null
    item ?: return null
    item.imageTags["Thumb"]?.takeIf { it.isNotBlank() }?.let { tag ->
        return EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = item.id,
            imageType = "Thumb",
            imageTag = tag,
            maxWidth = maxWidth,
        )
    }
    item.backdropImageTags.firstOrNull()?.takeIf { it.isNotBlank() }?.let { tag ->
        return EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = item.id,
            imageType = "Backdrop",
            imageTag = tag,
            imageIndex = 0,
            maxWidth = maxWidth,
        )
    }
    item.imageTags["Primary"]?.takeIf { it.isNotBlank() }?.let { tag ->
        return EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = item.id,
            imageType = "Primary",
            imageTag = tag,
            maxWidth = maxWidth,
        )
    }
    val parentId = item.parentBackdropItemId?.takeIf { it.isNotBlank() } ?: item.seriesId?.takeIf { it.isNotBlank() }
    val parentBackdropTag = item.parentBackdropImageTags.firstOrNull()?.takeIf { it.isNotBlank() }
    if (parentId != null && parentBackdropTag != null) {
        return EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = parentId,
            imageType = "Backdrop",
            imageTag = parentBackdropTag,
            imageIndex = 0,
            maxWidth = maxWidth,
        )
    }
    return null
}

internal suspend fun loadItemChapters(
    embyRepository: EmbyRepository,
    session: EmbySession,
    itemId: String,
): List<Chapter> {
    return runCatchingCancellable {
        embyRepository.getItemChapters(session = session, itemId = itemId)
    }.onFailure { e ->
        // 章节拉取失败不阻断播放；原盘章节还能由媒体源提供，普通文件保留错误留痕。
        Logger.w(SUPPORT_TAG, "Load chapters failed, skip markers disabled: itemId=$itemId, error=${e.javaClass.simpleName}")
    }.getOrDefault(emptyList())
}

/**
 * 按季解析播放列表种子，同时带回落取过的条目本身：
 * 非剧集（电影）时种子为 null 但条目仍返回，顶栏显示信息直接复用这次请求结果，
 * 不再为名称额外发一次 getUserItem。
 */
internal suspend fun resolveEpisodePlaylistSeed(
    embyRepository: EmbyRepository,
    session: EmbySession,
    itemId: String,
): SeedResolution {
    return try {
        val item = embyRepository.getUserItem(
            session = session,
            itemId = itemId,
            query = mapOf(
                "Fields" to EPISODE_PLAYLIST_FIELDS,
                "EnableUserData" to true,
                "EnableImageTypes" to "Primary,Thumb,Backdrop",
            ),
        ) ?: return SeedResolution(null, null)
        if (item.type != "Episode") return SeedResolution(null, item)
        val seriesId = item.seriesId ?: return SeedResolution(null, item)
        val seasonId = item.seasonId ?: return SeedResolution(null, item)
        val episodes = embyRepository.getShowEpisodes(
            session = session,
            seriesId = seriesId,
            query = mapOf(
                "SeasonId" to seasonId,
                "Fields" to EPISODE_PLAYLIST_FIELDS,
                "EnableUserData" to true,
                "EnableImageTypes" to "Primary,Thumb,Backdrop",
            ),
        ).items
        val seed = createPlaybackPlaylistSeed(
            userId = session.userId,
            currentItem = item,
            episodes = episodes,
        )
        SeedResolution(seed, item)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 播放列表是增强功能：解析失败退化为单集播放，不阻断起播
        Logger.w(SUPPORT_TAG, "Resolve playback playlist failed: itemId=$itemId, error=${e.javaClass.simpleName}")
        SeedResolution(null, null)
    }
}

internal fun resolveResumeStartPositionMs(resumeTicks: Long?): Long? {
    return resumeTicks
        ?.takeIf { it > 0L }
        ?.let { TicksUtil.ticksToMs(it) }
        ?.takeIf { it > 0L }
}

internal fun playbackErrorOf(itemId: String, error: Throwable): PlayerPlaybackError = when (error) {
    // EmbyHttpException 继承 IOException，必须先判它，否则服务器状态码会被归成网络中断
    is EmbyHttpException -> PlayerPlaybackError(
        kind = PlayerFailureKind.Server,
        detail = "itemId=$itemId, status=${error.statusCode}, path=${error.path}, " +
            "bodySummary=${error.bodySummary ?: "<empty>"}",
    )

    // 不取 error.message：IOException 的 message 常是「Response for <播放 URL>: ...」，
    // URL 里有 api_key，而 detail 会显示在详情弹窗并被一键复制外发。只给类名链条。
    is IOException -> PlayerPlaybackError(
        kind = PlayerFailureKind.Network,
        detail = "itemId=$itemId, ${error.javaClass.simpleName}${causeBrief(error)}",
    )

    // Media3 错误码是 release 下唯一能区分解码器/解析/TLS 的线索：类别映射与 detail 复用同一套
    is PlaybackException -> playerPlaybackErrorOf(error, itemId)

    else -> PlayerPlaybackError(
        kind = PlayerFailureKind.Unknown,
        detail = "itemId=$itemId, ${error.javaClass.simpleName}${causeBrief(error)}",
    )
}

/** 原因只给类名：`detail` 面向用户与剪贴板，而 message 常带播放 URL；类名足够区分 DNS、连接重置还是 TLS。 */
private fun causeBrief(error: Throwable): String =
    error.cause?.let { ", cause=${it.javaClass.simpleName}" } ?: ""

/** Media3 错误码名是 release 下唯一能区分解码器/解析/TLS 的线索；只写名字，不带 message。 */
internal fun playbackErrorCodeBrief(error: Throwable): String =
    (error as? PlaybackException)?.let { ", code=${it.errorCodeName}" }.orEmpty()

internal fun playbackFailureLogMessage(itemId: String, error: Throwable): String {
    return if (error is EmbyHttpException) {
        val body = error.bodySummary ?: "<empty>"
        "PlaybackInfo rejected: itemId=$itemId, status=${error.statusCode}, path=${error.path}, bodySummary=$body"
    } else {
        "Failed to load playback session: itemId=$itemId, error=${error.javaClass.simpleName}" +
            playbackErrorCodeBrief(error)
    }
}
