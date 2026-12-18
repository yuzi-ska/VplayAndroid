/*
 * 创建时间：2026-06-22 12:00:00
 *
 * EmbyRepository 实现：桥接 domain 契约与 data/emby 层。
 *
 * 设计原则：
 * - 构造注入 EmbyApi（接口而非实现，便于测试 mock）
 * - 每个方法调用 EmbyApi，通过 DtoMappers 转换为 domain 模型
 * - 异常透传：不吞异常，让上层 UI 处理（显示错误提示）
 * - EmbySession → EmbyAuth：构建认证信息
 * - buildMediaBrowserAuthHeader：用 session 构建完整认证头
 */

package com.vplay.android.data.repository

import com.vplay.android.domain.model.SeekThumbnail
import com.vplay.android.domain.model.SeekThumbnails
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.danmaku.fileNameFromPath
import com.vplay.android.data.emby.EmbyApi
import com.vplay.android.data.emby.EmbyUrlBuilder
import com.vplay.android.data.emby.dto.AuthenticateUserByNameDto
import com.vplay.android.data.emby.dto.DeviceProfileDto
import com.vplay.android.data.emby.dto.PlaybackInfoRequestDto
import com.vplay.android.data.emby.dto.ThumbnailSetDto
import com.vplay.android.data.emby.toDomain
import com.vplay.android.data.emby.toDomainItems
import com.vplay.android.data.emby.toDomainViews
import com.vplay.android.data.emby.toDomainPeople
import com.vplay.android.data.emby.toDomainChapters
import com.vplay.android.data.emby.toPersonDetail
import com.vplay.android.data.emby.toSession
import com.vplay.android.data.emby.toDto
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.DeviceProfile
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.MediaStream
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PersonWorkType
import com.vplay.android.domain.model.PlaybackInfo
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.PlayMethod
import com.vplay.android.domain.model.SubtitleTrack
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.playback.AndroidDeviceProfile
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

class EmbyRepositoryImpl(
    private val embyApi: EmbyApi,
    private val deviceId: String,
    private val appVersion: String
) : EmbyRepository {

    // 活跃续看单集对应的所属剧集进度（key = "$userId|$seriesId" / "$userId|name:$seriesName"）：
    // 解决剧集仅第 1 集看到一半（尚无完整已播集）时 Emby Series.UserData.PlayedPercentage 为空导致剧集海报无已播放提示的问题
    private val resumableSeriesProgress = ConcurrentHashMap<String, Double>()

    override suspend fun authenticateByName(
        serverUrl: String,
        username: String,
        password: String?
    ): EmbySession {
        // 登录探针：构建不带 token 的 MediaBrowser 头
        val authHeader = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = deviceId,
            appVersion = appVersion,
            token = null
        )
        val payload = AuthenticateUserByNameDto(
            Username = username,
            Pw = password
        )

        val result = embyApi.authenticateByName(serverUrl, authHeader, payload)
        return result.toSession(serverUrl, username)
            ?: throw IllegalStateException("Authentication succeeded but session data is missing")
    }

    override suspend fun getUserViews(session: EmbySession): List<View> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getUserViews(auth, session.userId)
        return response.Items.toDomainViews()
    }

    override suspend fun getLatestItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): List<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getLatestItems(auth, session.userId, query)
        return enrichSeriesWithResumableProgress(session, response.Items.toDomainItems())
    }

    override suspend fun getResumeItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): List<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getResumeItems(auth, session.userId, query)
        val items = response.Items.toDomainItems()
        if (query["ParentId"] == null) {
            clearResumableSeriesProgress(session)
        }
        recordResumableEpisodes(session, items, fromResumeEndpoint = true)
        return items
    }

    override suspend fun getUserItems(
        session: EmbySession,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getUserItems(auth, session.userId, query)
        val items = enrichSeriesWithResumableProgress(session, response.Items.toDomainItems())
        return ItemsPage(
            items = items,
            totalRecordCount = response.TotalRecordCount ?: 0
        )
    }

    override suspend fun getUserItem(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): BaseItem? {
        val auth = session.toEmbyAuth()
        val response = embyApi.getUserItem(auth, session.userId, itemId, query)
        return response?.toDomain()
    }

    override suspend fun getItemPeople(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): List<Person> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getItemPeople(auth, itemId, query)
        return response.Items.toDomainPeople()
    }

    override suspend fun getSimilarItems(
        session: EmbySession,
        itemId: String,
        query: Map<String, Any?>
    ): List<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getSimilarItems(auth, itemId, query)
        return enrichSeriesWithResumableProgress(session, response.Items.toDomainItems())
    }

    override suspend fun getShowSeasons(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?>
    ): List<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getShowSeasons(auth, seriesId, query)
        return response.Items.toDomainItems()
    }

    override suspend fun getShowEpisodes(
        session: EmbySession,
        seriesId: String,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getShowEpisodes(auth, seriesId, query)
        val items = response.Items.toDomainItems()
        recordResumableEpisodes(session, items, fromResumeEndpoint = false)
        return ItemsPage(
            items = items,
            totalRecordCount = response.TotalRecordCount ?: 0
        )
    }

    override suspend fun getNextUp(
        session: EmbySession,
        query: Map<String, Any?>
    ): ItemsPage<BaseItem> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getNextUp(auth, query)
        val items = response.Items.toDomainItems()
        recordResumableEpisodes(session, items, fromResumeEndpoint = false)
        return ItemsPage(
            items = items,
            totalRecordCount = response.TotalRecordCount ?: 0
        )
    }

    override suspend fun getItemUserData(
        session: EmbySession,
        itemId: String
    ): UserItemData {
        val auth = session.toEmbyAuth()
        val response = embyApi.getItemWithUserData(auth, session.userId, itemId)
        return response?.UserData?.toDomain()
            ?: throw IllegalStateException("User data not found for item $itemId")
    }

    override suspend fun getItemChapters(
        session: EmbySession,
        itemId: String
    ): List<Chapter> {
        val auth = session.toEmbyAuth()
        val response = embyApi.getItemWithChapters(auth, session.userId, itemId)
        return response?.Chapters.toDomainChapters()
    }

    override suspend fun getSeekThumbnails(
        session: EmbySession,
        itemId: String,
        mediaSourceId: String?,
    ): SeekThumbnails? =
        thumbnailSetToSeekThumbnails(
            set = embyApi.getThumbnailSet(session.toEmbyAuth(), itemId, mediaSourceId),
            itemId = itemId,
            mediaSourceId = mediaSourceId,
        )

    override suspend fun setItemPlayedState(
        session: EmbySession,
        itemId: String,
        played: Boolean
    ): UserItemData {
        val auth = session.toEmbyAuth()
        val response = if (played) {
            embyApi.setItemPlayed(auth, session.userId, itemId)
        } else {
            embyApi.unsetItemPlayed(auth, session.userId, itemId)
        }
        clearResumableSeriesProgress(session)
        return response.toDomain()
    }

    override suspend fun setItemFavoriteState(
        session: EmbySession,
        itemId: String,
        favorite: Boolean
    ): UserItemData {
        val auth = session.toEmbyAuth()
        val response = if (favorite) {
            embyApi.setItemFavorite(auth, session.userId, itemId)
        } else {
            embyApi.unsetItemFavorite(auth, session.userId, itemId)
        }
        return response.toDomain()
    }

    override suspend fun getPlaybackInfo(
        session: EmbySession,
        itemId: String,
        userId: String,
        mediaSourceId: String?,
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        maxStreamingBitrate: Long?,
        deviceProfile: DeviceProfile?,
        enableDirectPlay: Boolean,
        enableDirectStream: Boolean,
        enableTranscoding: Boolean
    ): PlaybackInfo {
        val auth = session.toEmbyAuth()
        val payload = PlaybackInfoRequestDto(
            Id = itemId,
            UserId = userId,
            MaxStreamingBitrate = maxStreamingBitrate,
            StartTimeTicks = 0L,
            MediaSourceId = mediaSourceId,
            AudioStreamIndex = audioStreamIndex,
            SubtitleStreamIndex = subtitleStreamIndex,
            DeviceProfile = deviceProfile as? DeviceProfileDto,
            EnableDirectPlay = enableDirectPlay,
            EnableDirectStream = enableDirectStream,
            EnableTranscoding = enableTranscoding,
            AllowInterlacedVideoStreamCopy = true,
            AllowVideoStreamCopy = true,
            AllowAudioStreamCopy = true,
            IsPlayback = true,
            AutoOpenLiveStream = true
        )
        val response = embyApi.getPlaybackInfo(auth, itemId, payload)
        return response.toDomain()
    }

    override suspend fun reportPlaybackStarted(
        session: EmbySession,
        report: PlaybackReport
    ) {
        val auth = session.toEmbyAuth()
        val payload = report.toDto()
        embyApi.reportPlaybackStarted(auth, payload)
    }

    override suspend fun reportPlaybackProgress(
        session: EmbySession,
        report: PlaybackReport
    ) {
        val auth = session.toEmbyAuth()
        val payload = report.toDto()
        embyApi.reportPlaybackProgress(auth, payload)
    }

    override suspend fun reportPlaybackStopped(
        session: EmbySession,
        report: PlaybackReport
    ) {
        val auth = session.toEmbyAuth()
        val payload = report.toDto()
        embyApi.reportPlaybackStopped(auth, payload)
    }

    override suspend fun startPlayback(
        session: EmbySession,
        itemId: String,
        mediaSourceId: String?,
        audioIndex: Int?,
        subtitleIndex: Int?
    ): PlaybackSession {
        // 产品禁止转码：PlaybackInfo 永不开启 EnableTranscoding
        val playbackInfo = getPlaybackInfo(
            session = session,
            itemId = itemId,
            userId = session.userId,
            mediaSourceId = mediaSourceId,
            audioStreamIndex = audioIndex,
            subtitleStreamIndex = subtitleIndex,
            maxStreamingBitrate = AndroidDeviceProfile.deviceProfile.MaxStreamingBitrate,
            deviceProfile = AndroidDeviceProfile.deviceProfile as DeviceProfile,
            enableDirectPlay = true,
            enableDirectStream = true,
            enableTranscoding = false,
        )
        playbackInfo.errorCode?.takeIf { it.isNotBlank() }?.let { errorCode ->
            throw IllegalStateException("播放初始化失败：Emby 服务器拒绝请求（$errorCode）")
        }

        val selectedMediaSource = selectMediaSource(playbackInfo.mediaSources, mediaSourceId)
            ?: throw IllegalStateException("播放初始化失败：服务器未返回可播放媒体源")

        val playMethod = determinePlayMethod(selectedMediaSource)
        // 同一次起播只读一次内网映射：流与字幕地址保持一致，半途网络切换不产生混合地址
        val effectiveServerUrl = ServerAddressRegistry.effectiveBaseUrl(session.serverUrl)
        val streamUrl = buildStreamUrl(
            serverUrl = session.serverUrl,
            effectiveServerUrl = effectiveServerUrl,
            apiKey = session.accessToken,
            itemId = itemId,
            mediaSource = selectedMediaSource,
            playSessionId = playbackInfo.playSessionId
        )

        // 信任范围与 URL 的 api_key 一致；外部 STRM/CDN 只保留它自身需要的头。
        val trustedStream = EmbyUrlBuilder.isRelativeOrTrustedOrigin(
            listOf(session.serverUrl, effectiveServerUrl), streamUrl,
        )
        val httpHeaders = buildMap {
            putAll(selectedMediaSource.requiredHttpHeaders.filterKeys { name ->
                trustedStream || (!name.equals(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN, true) &&
                    !name.equals(EmbyAuthInterceptor.HEADER_X_EMBY_AUTHORIZATION, true))
            })
            if (trustedStream && session.accessToken.isNotBlank()) {
                put(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN, session.accessToken)
            }
        }
        val externalSubtitles = buildExternalSubtitles(
            // 字幕 URL 全程自建（无服务器回显地址），直接挂生效地址即可
            serverUrl = effectiveServerUrl,
            apiKey = session.accessToken,
            itemId = itemId,
            mediaSourceId = selectedMediaSource.id,
            mediaStreams = selectedMediaSource.mediaStreams,
            playSessionId = playbackInfo.playSessionId
        )

        val audioStreams = selectedMediaSource.mediaStreams.filter {
            it.type?.equals("Audio", ignoreCase = true) == true
        }
        val subtitleStreams = selectedMediaSource.mediaStreams.filter {
            it.type?.equals("Subtitle", ignoreCase = true) == true
        }
        return PlaybackSession(
            itemId = itemId,
            mediaSourceId = selectedMediaSource.id,
            playSessionId = playbackInfo.playSessionId,
            playMethod = playMethod,
            streamUrl = streamUrl,
            httpHeaders = httpHeaders,
            externalSubtitles = externalSubtitles,
            audioStreams = audioStreams,
            subtitleStreams = subtitleStreams,
            durationMs = null,
            container = selectedMediaSource.container,
            // 弹幕按文件名匹配：优先 Path 的 basename，Path 缺失时回退媒体源 Name
            fileName = fileNameFromPath(selectedMediaSource.path)
                ?: selectedMediaSource.name?.trim()?.takeIf { it.isNotEmpty() },
            fileSizeBytes = selectedMediaSource.size,
            selectedAudioStreamIndex = audioIndex,
            selectedExternalSubtitleIndex = subtitleIndex?.takeIf { index ->
                (mediaSourceId.isNullOrEmpty() || mediaSourceId == selectedMediaSource.id) &&
                    externalSubtitles.any { it.streamIndex == index }
            },
        )
    }

    // region MediaSource 选择与 PlayMethod 判定

    private fun selectMediaSource(
        mediaSources: List<MediaSource>,
        targetMediaSourceId: String? = null
    ): MediaSource? {
        if (mediaSources.isEmpty()) {
            return null
        }

        // 1. 优先选择指定 mediaSourceId 的
        if (!targetMediaSourceId.isNullOrEmpty()) {
            mediaSources.find { it.id == targetMediaSourceId }?.let { return it }
        }

        // 2. 选择第一个 SupportsDirectPlay 或 SupportsDirectStream 的
        mediaSources.find { it.supportsDirectPlay || it.supportsDirectStream }?.let { return it }

        // 3. 回退到第一个
        return mediaSources.first()
    }

    private fun determinePlayMethod(mediaSource: MediaSource): PlayMethod {
        val isStrm = isStrmSource(mediaSource)

        // 产品禁止转码：永不返回 Transcode
        if (!mediaSource.directStreamUrl.isNullOrEmpty()) {
            return PlayMethod.DirectStream
        }
        if (mediaSource.supportsDirectStream) {
            return PlayMethod.DirectStream
        }
        // STRM 无 DirectStream 时仍只能按 DirectPlay 尝试 static（可能失败，由播放器报错）
        if (mediaSource.supportsDirectPlay || !isStrm) {
            return PlayMethod.DirectPlay
        }
        return PlayMethod.DirectPlay
    }

    private fun isStrmSource(mediaSource: MediaSource): Boolean {
        val path = mediaSource.path?.lowercase()
        val container = mediaSource.container?.lowercase()
        return (path != null && path.endsWith(".strm")) || (container == "strm")
    }

    // endregion

    // region URL 构建

    private fun buildStreamUrl(
        serverUrl: String,
        effectiveServerUrl: String,
        apiKey: String,
        itemId: String,
        mediaSource: MediaSource,
        playSessionId: String? = null
    ): String {
        val mediaSourceData = EmbyUrlBuilder.MediaSourceData(
            id = mediaSource.id,
            directStreamUrl = mediaSource.directStreamUrl,
            transcodingUrl = mediaSource.transcodingUrl
        )

        return EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            effectiveServerUrl = effectiveServerUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSourceData,
            playSessionId = playSessionId
        )
    }

    private fun buildExternalSubtitles(
        serverUrl: String,
        apiKey: String,
        itemId: String,
        mediaSourceId: String,
        mediaStreams: List<MediaStream>,
        playSessionId: String? = null
    ): List<SubtitleTrack> {
        return mediaStreams
            .filter { it.isExternal && it.isTextSubtitleStream }
            .mapNotNull { stream ->
                val streamIndex = stream.index
                val format = inferSubtitleFormat(stream) ?: return@mapNotNull null

                val url = EmbyUrlBuilder.buildExternalSubtitleStreamUrl(
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    itemId = itemId,
                    mediaSourceId = mediaSourceId,
                    streamIndex = streamIndex,
                    format = format,
                    playSessionId = playSessionId
                )

                SubtitleTrack(
                    url = url,
                    streamIndex = streamIndex,
                    format = format,
                    language = stream.language,
                    title = stream.displayTitle
                )
            }
    }

    private fun inferSubtitleFormat(mediaStream: MediaStream): String? {
        val codec = mediaStream.codec?.lowercase()
        return when {
            codec == "vtt" || codec == "webvtt" -> "vtt"
            codec == "srt" || codec == "subrip" -> "srt"
            codec == "ass" || codec == "ssa" -> "ass"
            mediaStream.path?.lowercase()?.endsWith(".vtt") == true -> "vtt"
            mediaStream.path?.lowercase()?.endsWith(".srt") == true -> "srt"
            mediaStream.path?.lowercase()?.endsWith(".ass") == true -> "ass"
            else -> "vtt" // 默认 vtt
        }
    }

    // endregion

    // region Person 相关

    override suspend fun getPersonDetail(
        session: EmbySession,
        personId: String,
    ): PersonDetail {
        val auth = session.toEmbyAuth()
        val query = mapOf(
            "Fields" to "Overview,ImageTags,PremiereDate,EndDate,ProductionLocations",
        )
        val dto = embyApi.getUserItem(auth, session.userId, personId, query)
            ?: throw IllegalStateException("Person $personId not found")
        return dto.toPersonDetail()
    }

    override suspend fun getPersonWorks(
        session: EmbySession,
        personId: String,
        workType: PersonWorkType,
        startIndex: Int,
        limit: Int,
    ): ItemsPage<BaseItem> {
        val auth = session.toEmbyAuth()
        val query = mapOf(
            "Recursive" to true,
            "PersonIds" to personId,
            "IncludeItemTypes" to workType.name,
            "StartIndex" to startIndex,
            "Limit" to limit,
            "SortBy" to "SortName",
            "SortOrder" to "Ascending",
            "EnableUserData" to true,
            "Fields" to "Overview,RunTimeTicks,ChildCount,RecursiveItemCount,SeasonCount,ProductionYear,CommunityRating,DateCreated,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentLogoImageTag,SeriesName,ParentIndexNumber,IndexNumber,UserData,Chapters",
        )
        val response = embyApi.getUserItems(auth, session.userId, query)
        return ItemsPage(
            items = enrichSeriesWithResumableProgress(session, response.Items.toDomainItems()),
            totalRecordCount = response.TotalRecordCount ?: 0,
        )
    }

    // endregion

    // region Helpers

    private fun accountPrefix(session: EmbySession): String =
        "${session.serverUrl.trimEnd('/')}|${session.userId}|"

    private fun clearResumableSeriesProgress(session: EmbySession) {
        val prefix = accountPrefix(session)
        resumableSeriesProgress.keys.removeIf { it.startsWith(prefix) }
    }

    private fun recordResumableEpisodes(
        session: EmbySession,
        items: List<BaseItem>,
        fromResumeEndpoint: Boolean,
    ) {
        val prefix = accountPrefix(session)
        for (item in items) {
            if (!item.type.equals("Episode", ignoreCase = true)) continue
            val userData = item.userData
            if (userData?.played == true) continue
            val hasPartialProgress = (userData?.playedPercentage ?: 0.0) > 0.0 ||
                (userData?.playbackPositionTicks ?: 0L) > 0L
            // 非 Resume 端点（如 getShowEpisodes / getUserItems）必须有真实部分播放进度才记录，
            // 严禁把未播放单集（played=false, ticks=0）误记为 1% 进度污染剧集海报
            if (!hasPartialProgress && !fromResumeEndpoint) continue
            val pct = when {
                (userData?.playedPercentage ?: 0.0) > 0.0 -> userData!!.playedPercentage!!.coerceIn(1.0, 100.0)
                (userData?.playbackPositionTicks ?: 0L) > 0L && (item.runTimeTicks ?: 0L) > 0L ->
                    ((userData!!.playbackPositionTicks.toDouble() / item.runTimeTicks!!.toDouble()) * 100.0)
                        .coerceIn(1.0, 100.0)
                else -> 1.0
            }
            item.seriesId?.takeIf { it.isNotBlank() }?.let { seriesId ->
                val key = "${prefix}id:$seriesId"
                resumableSeriesProgress.compute(key) { _, prev -> max(prev ?: 0.0, pct) }
            }
            item.seriesName?.takeIf { it.isNotBlank() }?.let { seriesName ->
                val key = "${prefix}name:$seriesName"
                resumableSeriesProgress.compute(key) { _, prev -> max(prev ?: 0.0, pct) }
            }
        }
    }

    private fun enrichSeriesWithResumableProgress(
        session: EmbySession,
        items: List<BaseItem>,
    ): List<BaseItem> {
        if (items.isEmpty()) return items
        recordResumableEpisodes(session, items, fromResumeEndpoint = false)
        val prefix = accountPrefix(session)
        return items.map { item ->
            if (!item.type.equals("Series", ignoreCase = true)) return@map item
            val userData = item.userData
            if (userData?.played == true || (userData?.playedPercentage ?: 0.0) > 0.0) {
                return@map item
            }
            val resumablePct = resumableSeriesProgress["${prefix}id:${item.id}"]
                ?: item.name.takeIf { it.isNotBlank() }?.let { resumableSeriesProgress["${prefix}name:$it"] }
                ?: return@map item
            item.copy(
                userData = (userData ?: UserItemData()).copy(
                    playedPercentage = resumablePct,
                ),
            )
        }
    }

    private fun EmbySession.toEmbyAuth(): EmbyAuth {
        val authHeader = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = deviceId,
            appVersion = appVersion,
            token = accessToken
        )
        return EmbyAuth(
            serverUrl = serverUrl,
            accessToken = accessToken,
            authorizationHeader = authHeader
        )
    }

    // endregion
}

/**
 * 空索引 → null：UI 据此进入「无索引」终态并降级为秒数提示。
 * 把「服务端明确没有索引」和「索引还没回来」混成同一个空列表，会让预览永远停在加载态。
 */
internal fun thumbnailSetToSeekThumbnails(
    set: ThumbnailSetDto?,
    itemId: String,
    mediaSourceId: String?,
): SeekThumbnails? {
    set ?: return null
    require(set.Thumbnails.size <= 10_000) { "Too many seek thumbnails" }
    val frames = set.Thumbnails
        .filter { it.PositionTicks >= 0 && it.ImageTag.isNotBlank() }
        .distinctBy { it.PositionTicks }
        .sortedBy { it.PositionTicks }
        .map { SeekThumbnail(it.PositionTicks, it.ImageTag) }
    return SeekThumbnails(itemId, mediaSourceId, frames).takeIf { frames.isNotEmpty() }
}
