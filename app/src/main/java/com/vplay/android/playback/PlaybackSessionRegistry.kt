package com.vplay.android.playback

import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.emby.EmbyUrlBuilder
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackSession
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object PlaybackSessionRegistry {

    private data class Entry(
        val account: MutableStateFlow<EmbySession>,
        val playback: PlaybackSession,
        val active: EmbySession,
        val server: HttpUrl? = active.serverUrl.toHttpUrlOrNull(),
        val stream: HttpUrl? = playback.streamUrl.toHttpUrlOrNull(),
        val previousTokens: Set<String> = emptySet(),
    ) {
        fun belongsTo(other: EmbySession) =
            active.userId == other.userId && active.serverUrl.trimEnd('/') == other.serverUrl.trimEnd('/')
    }

    private val registry = ConcurrentHashMap<String, Entry>()
    private val stopPositionsMs = ConcurrentHashMap<String, Long>()
    private val playbackAdvanceTimesMs = ConcurrentHashMap<String, Long>()

    fun put(
        mediaId: String,
        session: PlaybackSession,
        owner: EmbySession,
        active: EmbySession = owner,
    ): StateFlow<EmbySession> {
        val entry = Entry(MutableStateFlow(active), session, owner)
        require(entry.belongsTo(active))
        registry[mediaId] = entry.renew(active)
        return entry.account
    }

    fun get(mediaId: String): PlaybackSession? = registry[mediaId]?.playback

    // 连接控制器是异步的，停播只能作用于发起操作时已存在的旧账号媒体。
    internal fun mediaIdsToStop(remaining: EmbySession?): Set<String> =
        registry.filterValues { remaining == null || !it.belongsTo(remaining) }.keys

    internal fun activeAccount(mediaId: String): EmbySession? = registry[mediaId]?.active

    internal fun forAccount(mediaId: String, account: EmbySession): PlaybackSession? {
        val entry = registry[mediaId] ?: return null
        if (!entry.belongsTo(account)) return null
        val current = entry.renew(account)
        if (current !== entry) {
            registry[mediaId] = current
            current.account.value = account
        }
        return current.playback
    }

    private fun Entry.renew(next: EmbySession): Entry {
        val previous = active.accessToken
        if (previous == next.accessToken) return this
        val header = EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN
        val updated = if (playback.httpHeaders[header] == previous) {
            playback.copy(httpHeaders = playback.httpHeaders + (header to next.accessToken))
        } else playback
        // 同一媒体的多级清单可能分别引用不同轮次的凭据，随注册项一起释放。
        return copy(playback = updated, active = next, previousTokens = previousTokens + previous)
    }

    internal fun request(mediaId: String, url: String): MediaRequest {
        val entry = registry[mediaId] ?: return MediaRequest(url, emptyMap())
        val playback = entry.playback
        val headers = playback.httpHeaders
        val embyStream = EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN in headers
        // 外链的签名与请求头归外链所有，外挂字幕仍由 Emby 提供。
        if (!embyStream && playback.externalSubtitles.none { it.url == url }) return MediaRequest(url, headers)

        val target = if (url == playback.streamUrl) entry.stream else url.toHttpUrlOrNull()
        if (target == null) return MediaRequest(url, emptyMap())
        val account = entry.active
        val downgrade = embyStream && entry.stream?.isHttps == true && !target.isHttps
        val trusted = !downgrade && entry.server != null &&
            ServerAddressRegistry.isTrustedRedirect(entry.server, target, account.serverUrl)
        val resolved = EmbyUrlBuilder.resolvePlaybackCredentials(target, account.accessToken, entry.previousTokens, trusted)
        return MediaRequest(resolved ?: url, if (trusted && embyStream) headers else emptyMap())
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
