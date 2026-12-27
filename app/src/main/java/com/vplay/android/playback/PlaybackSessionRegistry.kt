package com.vplay.android.playback

import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.data.emby.EmbyUrlBuilder
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackSession
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object PlaybackSessionRegistry {

    private data class Entry(
        val account: MutableStateFlow<EmbySession>,
        val original: PlaybackSession,
        val playback: PlaybackSession = original,
        val renewedUrls: Map<String, String> = emptyMap(),
    ) {
        fun belongsTo(other: EmbySession): Boolean {
            val current = account.value
            return current.userId == other.userId && current.serverUrl.trimEnd('/') == other.serverUrl.trimEnd('/')
        }
    }

    private val registry = ConcurrentHashMap<String, Entry>()
    private val stopPositionsMs = ConcurrentHashMap<String, Long>()
    private val playbackAdvanceTimesMs = ConcurrentHashMap<String, Long>()

    fun put(mediaId: String, session: PlaybackSession, owner: EmbySession): StateFlow<EmbySession> {
        val entry = Entry(MutableStateFlow(owner), session)
        registry[mediaId] = entry
        return entry.account
    }

    fun get(mediaId: String): PlaybackSession? = registry[mediaId]?.playback

    // 连接控制器是异步的，停播只能作用于发起操作时已存在的旧账号媒体。
    internal fun mediaIdsToStop(remaining: EmbySession?): Set<String> =
        registry.filterValues { remaining == null || !it.belongsTo(remaining) }.keys

    internal fun forAccount(mediaId: String, account: EmbySession): PlaybackSession? {
        val entry = registry[mediaId] ?: return null
        if (!entry.belongsTo(account)) return null
        val previous = entry.account.value.accessToken
        if (previous == account.accessToken) return entry.playback

        // 仅替换属于当前账号的凭据。外部媒体源和 CDN 自己的签名保持原样。
        val urls = mutableMapOf<String, String>()
        fun renew(originalUrl: String, url: String): String {
            val parsed = url.toHttpUrlOrNull() ?: return url
            if (parsed.queryParameter("api_key") != previous) return url
            val renewed = parsed.newBuilder().setQueryParameter("api_key", account.accessToken).build().toString()
            urls[originalUrl] = renewed
            return renewed
        }

        val playback = entry.playback
        val header = EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN
        val trusted = playback.httpHeaders[header] == previous
        val updated = playback.copy(
            streamUrl = if (trusted) renew(entry.original.streamUrl, playback.streamUrl) else playback.streamUrl,
            httpHeaders = if (trusted) playback.httpHeaders + (header to account.accessToken) else playback.httpHeaders,
            externalSubtitles = playback.externalSubtitles.mapIndexed { index, track ->
                track.copy(url = renew(entry.original.externalSubtitles[index].url, track.url))
            },
        )
        registry[mediaId] = entry.copy(playback = updated, renewedUrls = urls)
        entry.account.value = account
        return updated
    }

    // Media3 持有起播时的 URI，重新打开流或外挂字幕时用同一份快照解析地址和请求头。
    internal fun request(mediaId: String, url: String): MediaRequest {
        val entry = registry[mediaId] ?: return MediaRequest(url, emptyMap())
        val headers = entry.playback.httpHeaders
        // HLS 清单可直接引用外站分片，不经过 OkHttp 重定向。
        if (url != entry.original.streamUrl && EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN in headers &&
            !EmbyUrlBuilder.isRelativeOrTrustedOrigin(listOf(entry.original.streamUrl), url)
        ) return MediaRequest(url, emptyMap())
        return MediaRequest(entry.renewedUrls[url] ?: url, headers)
    }

    internal data class MediaRequest(val url: String, val headers: Map<String, String>)

    /**
     * 移除 PlaybackSession。
     *
     * @param mediaId 编码后的 mediaId
     */
    fun remove(mediaId: String) {
        registry.remove(mediaId)
        stopPositionsMs.remove(mediaId)
        playbackAdvanceTimesMs.remove(mediaId)
    }

    /** 播放项替换会重置 Player 位置，先保留旧项位置供 Service 上报 Stop。 */
    fun recordStopPosition(mediaId: String, positionMs: Long) {
        if (positionMs >= 0L) {
            stopPositionsMs[mediaId] = positionMs
        }
    }

    fun takeStopPosition(mediaId: String?): Long? = mediaId?.let(stopPositionsMs::remove)

    /** 只由 Service 的真实播放器进度采样更新，单位为 elapsedRealtime 毫秒。 */
    fun recordPlaybackAdvance(mediaId: String, elapsedRealtimeMs: Long) {
        playbackAdvanceTimesMs[mediaId] = elapsedRealtimeMs
    }

    fun lastPlaybackAdvanceAtMs(mediaId: String?): Long? = mediaId?.let(playbackAdvanceTimesMs::get)

    /**
     * 清空所有 PlaybackSession。
     * 通常在 Service onDestroy 时调用。
     */
    fun clear() {
        registry.clear()
        stopPositionsMs.clear()
        playbackAdvanceTimesMs.clear()
    }

    /**
     * 检查是否包含指定 mediaId。
     */
    fun contains(mediaId: String): Boolean {
        return registry.containsKey(mediaId)
    }
}
