package com.vplay.android.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.SeekThumbnail
import com.vplay.android.domain.model.SeekThumbnails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withTimeout

/** 只在手势期间挂载；离开即取消取图，索引由宿主按当前媒体保存。 */
@Composable
internal fun PlayerSeekPreview(
    session: EmbySession,
    thumbnails: SeekThumbnails,
    positionMs: Long,
) {
    var failed by remember { mutableStateOf(false) }
    if (failed) return
    val frame = thumbnails.frameAt(positionMs)
    val currentFrame by rememberUpdatedState(frame)
    var requestedFrame by remember { mutableStateOf<SeekThumbnail?>(null) }
    // 最多约 8 次/秒，消费者等待期间仅保留最新时间点；相同索引帧不重复取图。
    LaunchedEffect(thumbnails) {
        snapshotFlow { currentFrame }.conflate().collect {
            requestedFrame = it
            delay(120)
        }
    }
    val requested = requestedFrame ?: return
    val context = LocalPlatformContext.current
    val mappingVersion by ServerAddressRegistry.mappingVersion.collectAsState()
    val request = remember(session, thumbnails, requested, mappingVersion) {
        val url = EmbyImageUrlBuilder.buildSeekThumbnailUrl(
            session.serverUrl, thumbnails.itemId, thumbnails.mediaSourceId,
            requested.positionTicks, requested.imageTag,
        )
        ImageRequest.Builder(context)
            .data(ServerAddressRegistry.rebaseUrl(url, session.serverUrl))
            .httpHeaders(NetworkHeaders.Builder().set(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN, session.accessToken).build())
            .diskCacheKey("$url#user=${session.userId}")
            // 不挤占海报内存缓存，也不让一部影片的几百张预览驻留；磁盘复用现有有界缓存。
            .memoryCachePolicy(CachePolicy.DISABLED)
            .size(320, 180)
            .crossfade(false)
            .build()
    }
    val painter = key(request) { rememberAsyncImagePainter(request) }
    val state by painter.state.collectAsState()
    LaunchedEffect(state) {
        if (state is AsyncImagePainter.State.Error) {
            failed = true
            Logger.w("SeekPreview", "Thumbnail unavailable; retaining seek text")
        }
    }
    // 目标已变时立即隐藏旧图，不能把新时间的文字配在上一帧画面上。
    if (requested == frame && state is AsyncImagePainter.State.Success) {
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(160.dp, 90.dp),
        )
    }
}

/** 预览索引的显式状态：未加载 / 加载中 / 无索引 / 失败 / 可用。null 既表示「还没查」又表示「服务端没有」，必然卡在加载态。 */
internal sealed interface SeekIndexState {
    data object NotLoaded : SeekIndexState
    data object Loading : SeekIndexState
    /** 服务端明确没有索引（204/空列表）：终态，本次播放内不再请求。 */
    data object Unavailable : SeekIndexState
    /** 超时/网络/5xx/解析失败：不是终态，下一次手势再试一次。 */
    data object Failed : SeekIndexState
    data class Ready(val thumbnails: SeekThumbnails) : SeekIndexState
}

/** 只有 NotLoaded/Failed 允许发起请求：Loading 不重入，Unavailable/Ready 是终态。 */
internal val SeekIndexState.canAttempt: Boolean
    get() = this == SeekIndexState.NotLoaded || this == SeekIndexState.Failed

/** 只有可用索引才渲染缩略图；其余状态一律回落到秒数提示，不进入加载分支。 */
internal fun seekIndexThumbnails(state: SeekIndexState): SeekThumbnails? =
    (state as? SeekIndexState.Ready)?.thumbnails

/**
 * 预览索引的加载状态机，从 Compose 里抽出来以覆盖取消语义。
 *
 * 松手会取消 [LaunchedEffect]（`active` 在它的键里），所以「先把 state 置 Loading 再挂起」的写法
 * 必须在取消时回滚：否则 state 永远停在 Loading，命中「非可试态早退」后本次播放内再无缩略图。
 * 服务端无索引与超时/异常不能混成一个终态，否则一次抖动就会让本次播放永久失去预览。
 */
internal class SeekIndexLoader(
    private val load: suspend (String) -> SeekThumbnails?,
    private val timeoutMs: Long = SEEK_INDEX_TIMEOUT_MS,
) {
    var state: SeekIndexState by mutableStateOf(SeekIndexState.NotLoaded)
        private set

    /** 一次手势内最多一次尝试；返回后 [state] 已是结论（取消时会回滚并重新抛出）。 */
    suspend fun attempt(mediaId: String) {
        if (!state.canAttempt) return
        state = SeekIndexState.Loading
        try {
            state = withTimeout(timeoutMs) { load(mediaId) }
                ?.let(SeekIndexState::Ready)
                ?: SeekIndexState.Unavailable
        } catch (e: TimeoutCancellationException) {
            Logger.w("SeekPreview", "Thumbnail index timed out after ${timeoutMs}ms; retaining seek text")
            state = SeekIndexState.Failed
        } catch (e: CancellationException) {
            state = SeekIndexState.NotLoaded
            throw e
        } catch (e: Exception) {
            Logger.w("SeekPreview", "Thumbnail index unavailable (${e.javaClass.simpleName}); retaining seek text")
            state = SeekIndexState.Failed
        }
    }
}

@Composable
internal fun rememberSeekThumbnails(
    mediaId: String,
    session: EmbySession?,
    active: Boolean,
    load: suspend (String) -> SeekThumbnails?,
): SeekIndexState {
    val currentLoad by rememberUpdatedState(load)
    // 索引按媒体与会话存活：松手只取消进行中的请求，不丢已加载的索引
    val loader = remember(mediaId, session) { SeekIndexLoader(load = { currentLoad(it) }) }
    LaunchedEffect(mediaId, session, active) {
        if (!active || session == null) return@LaunchedEffect
        loader.attempt(mediaId)
    }
    return loader.state
}

/** 2–3 秒拿不到索引就落 Failed：不能让预览无限等一个可能永远不来的响应，下一次手势再试一次。 */
private const val SEEK_INDEX_TIMEOUT_MS = 3_000L
