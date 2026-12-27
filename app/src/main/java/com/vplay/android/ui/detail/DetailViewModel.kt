/*
 * 媒体详情 ViewModel：管理详情页加载状态和收藏/已播切换。
 *
 * 状态机设计：
 * - Loading：正在加载中
 * - Success：加载成功，持有 item、people、similar、seasons（isRefreshing=true 表示正在后台拉新）
 * - Error：加载失败，持有错误消息
 *
 * 缓存策略：
 * - 进入详情先渲染该 item 的快照（isRefreshing=true），后台全量拉新后一次性替换并写回
 * - 拉新失败保留快照内容；无快照才进 Error
 * - 收藏/已播切换成功、切季加载成功后同步更新快照，冷启动不显示过期状态
 *
 * 乐观更新策略：
 * - 收藏/已播切换时先更新本地 state
 * - 网络请求成功后保持状态
 * - 网络请求失败时回滚到原始状态
 *
 * 边界纪律：
 * - UI 只依赖 domain 接口，不直接使用 data 层实现
 * - 不吞异常，加载失败时传递错误消息给 UI 层
 * - init 不自动 load()，等待 UI 层传入 itemId 后手动触发
 */

package com.vplay.android.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.NoOpContentCacheStore
import com.vplay.android.data.cache.PersistedDetailSnapshot
import com.vplay.android.data.cache.snapshotBelongsToSession
import com.vplay.android.data.cache.snapshotServerUrl
import com.vplay.android.data.cache.toDomain
import com.vplay.android.data.cache.toDomainItems
import com.vplay.android.data.cache.toPersisted
import com.vplay.android.data.cache.toPersistedItems
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.selectPreferredSubtitleIndex
import com.vplay.android.domain.model.FavoriteStateChanges
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.playback.AndroidDeviceProfile
import com.vplay.android.domain.model.DeviceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface SeasonRequest {
    data class Loading(val seasonId: String) : SeasonRequest
    data class Failed(val seasonId: String) : SeasonRequest
}

sealed interface DetailUiState {
    data object Loading : DetailUiState
    data class Success(
        val item: BaseItem,
        val people: List<Person>,
        val similar: List<BaseItem>,
        val seasons: List<BaseItem>? = null,
        val episodes: List<BaseItem> = emptyList(),
        val selectedSeasonId: String? = null,
        val seasonRequest: SeasonRequest? = null,
        val playbackTarget: BaseItem? = null,
        // 剧集总详情播放目标是否为续播/下一集（含 0 进度预播集，供操作区提示具体续播集）
        val isPlaybackTargetResume: Boolean = false,
        val session: EmbySession,
        // 当前 item 为单集时，其所属剧集的 id 与名称，供 TopAppBar 剧集名入口返回总详情
        val parentSeriesId: String? = null,
        val parentSeriesName: String? = null,
        // 起播前可选的媒体源/轨（无多选项时为空，UI 不占位）
        val mediaSources: List<MediaSource> = emptyList(),
        val selectedMediaSourceId: String? = null,
        val selectedAudioIndex: Int? = null,
        val selectedSubtitleIndex: Int? = null,
        val streamsLoading: Boolean = false,
        // 缓存快照先行渲染、后台拉新期间为 true
        val isRefreshing: Boolean = false,
        val refreshError: String? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 refreshError
        val refreshErrorDetail: String? = null,
    ) : DetailUiState
    data class Error(
        val message: String,
        val detail: String? = null,
    ) : DetailUiState
}

class DetailViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val contentCache: ContentCacheStore = NoOpContentCacheStore,
    private val settingsStore: SettingsStore = NoOpSettingsStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow<DetailUiState>(DetailUiState.Loading)
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()
    private var loadJob: Job? = null
    private var favoriteJob: Job? = null
    private var favoriteRequestGeneration = 0L
    private var favoriteDesired = false
    private var lastItemId: String? = null
    private var episodesLoadJob: Job? = null
    private var episodesRequestGeneration = 0L
    private var playedRequestGeneration = 0L
    private var streamsLoadJob: Job? = null
    private var streamsLoadedForItemId: String? = null
    // 当前剧集的服务端续播/下一集（含 0 进度预播集），供切季保留全局续播目标与缓存快照写回
    private var seriesResumeEpisode: BaseItem? = null

    /**
     * 加载详情数据
     *
     * @param itemId 媒体项 ID
     */
    fun load(itemId: String) {
        if (lastItemId != itemId) {
            ++favoriteRequestGeneration
            favoriteJob?.cancel()
            seriesResumeEpisode = null
        }
        loadJob?.cancel()
        lastItemId = itemId
        ++playedRequestGeneration
        episodesLoadJob?.cancel()
        streamsLoadJob?.cancel()
        streamsLoadedForItemId = null
        val initialEpisodesRequestGeneration = ++episodesRequestGeneration
        loadJob = viewModelScope.launch {
            var restoredSuccess = (_uiState.value as? DetailUiState.Success)?.takeIf { it.item.id == itemId }
            // 只继承当前返回栈里浏览的季。新页面读到的磁盘快照不能抢占续播季。
            val browsingSeasonId = restoredSuccess?.selectedSeasonId
            try {
                restoredSuccess = restoredSuccess?.copy(isRefreshing = true, refreshError = null, seasonRequest = null)
                _uiState.value = restoredSuccess ?: DetailUiState.Loading
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")

                // 先上该 item 的快照：详情立即可读，后台继续拉新
                restoredSuccess = restoredSuccess ?: restoreFromCache(itemId, session)
                if (restoredSuccess != null && lastItemId == itemId) {
                    _uiState.value = restoredSuccess
                }

                // 对齐桌面端 main.ts 详情页 Fields；SeriesId/SeasonId 供单集详情回所属剧集与加载同季剧集
                val item = embyRepository.getUserItem(
                    session = session,
                    itemId = itemId,
                    query = mapOf(
                        "Fields" to "PrimaryImageAspectRatio,ImageTags,BackdropImageTags,Overview,CommunityRating,OfficialRating,RunTimeTicks,Genres,Studios,People,UserData,ProductionYear,SeasonCount,SeriesId,SeasonId,SeriesName,ParentIndexNumber,IndexNumber,Chapters",
                        "EnableImageTypes" to "Primary,Backdrop,Thumb",
                        "EnableUserData" to "true"
                    )
                ) ?: throw IllegalStateException("未找到媒体项")


                // seasons 与 resume 互不依赖：并行拉取，别让首屏串行等两个请求。
                // 用 coroutineScope 收口：任一请求失败按原异常抛给外层，不把整个 loadJob 取消成静默取消
                val (seasons, resumeEpisode) = coroutineScope {
                    val seasonsDeferred = if (item.type == "Series") {
                        async {
                            normalizeDetailSeasons(
                                embyRepository.getShowSeasons(
                                    session = session,
                                    seriesId = itemId,
                                    query = mapOf(
                                        "UserId" to session.userId,
                                        "Fields" to "PrimaryImageAspectRatio,ImageTags,UserData,ProductionYear,IndexNumber",
                                        "EnableImageTypes" to "Primary",
                                        "EnableUserData" to "true"
                                    )
                                ),
                            )
                        }
                    } else {
                        null
                    }

                    // 剧集：用 Resume/NextUp 找「上次看到的集或下一集」，避免只扫默认第一季漏掉跨季/0 进度续播
                    val resumeEpisodeDeferred = if (item.type == "Series") {
                        async { loadSeriesResumeEpisode(session, itemId) }
                    } else {
                        null
                    }
                    seasonsDeferred?.await() to resumeEpisodeDeferred?.await()
                }

                if (lastItemId == itemId) {
                    seriesResumeEpisode = if (item.type == "Series") resumeEpisode else null
                    val cachedSelectedSeasonId = (_uiState.value as? DetailUiState.Success)
                        ?.takeIf { it.item.id == itemId }
                        ?.selectedSeasonId
                    // 单集的 seriesId/seriesName 由 Emby 返回，作为 TopAppBar 剧集名入口的返回目标
                    val parentSeriesId = if (item.type == "Episode") item.seriesId else null
                    val parentSeriesName = if (item.type == "Episode") item.seriesName else null
                    val initialSeasonId = when (item.type) {
                        "Series" -> {
                            // 浏览位置与播放目标分别解析。
                            val resumeSeasonId = resumeEpisode?.seasonId
                                ?: resumeEpisode?.parentIndexNumber?.let { seasonNumber ->
                                    seasons?.firstOrNull { it.indexNumber == seasonNumber }?.id
                                }
                            val retained = browsingSeasonId?.takeIf { id -> seasons?.any { it.id == id } == true }
                            resolveSelectedSeasonId(seasons, retained ?: resumeSeasonId ?: cachedSelectedSeasonId)
                        }
                        "Episode" -> item.seasonId?.takeIf { it.isNotBlank() }
                        else -> null
                    }

                    // 刷新窗口内用户可能已切换收藏/已播（快照先行渲染让页面提前可交互）：
                    // 本地 userData 与恢复时不同说明有已确认的切换，保留它，不被拉新前的旧值覆盖
                    val currentSuccess = (_uiState.value as? DetailUiState.Success)
                        ?.takeIf { it.item.id == itemId }
                    val currentUserData = currentSuccess?.item?.userData
                    var mergedItem = if (
                        currentUserData != null &&
                        currentUserData != restoredSuccess?.item?.userData
                    ) {
                        item.copy(userData = currentUserData)
                    } else {
                        item
                    }
                    if (favoriteJob?.isActive == true) {
                        mergedItem = mergedItem.copy(userData = (mergedItem.userData ?: UserItemData())
                            .copy(isFavorite = favoriteDesired))
                    }

                    // 用户切季会递增代次。后台初始请求回来时只替换详情元数据，
                    // 保留当前选季和它的集列表，避免把用户重新带回默认季。
                    val preserveSelectedSeason =
                        item.type == "Series" &&
                            initialEpisodesRequestGeneration != episodesRequestGeneration &&
                            currentSuccess?.selectedSeasonId != null &&
                            seasons?.any { it.id == currentSuccess.selectedSeasonId } == true
                    val selectedSeasonId = if (preserveSelectedSeason) {
                        currentSuccess.selectedSeasonId
                    } else {
                        initialSeasonId
                    }
                    // 首屏先复用快照里同一季的集（缓存冷启动不闪空列表）；新鲜集列表在下面补，
                    // 换季时旧季的集不得贴到新选季上，因此只认选中季一致的情况
                    val episodes = when {
                        preserveSelectedSeason -> currentSuccess.episodes
                        initialSeasonId != null && cachedSelectedSeasonId == initialSeasonId ->
                            syncEpisodeUserData(currentSuccess?.episodes.orEmpty(), itemId, mergedItem.userData)
                        else -> emptyList()
                    }
                    val playbackResolution = resolveDetailPlayback(
                        item = mergedItem,
                        episodes = episodes,
                        resumeEpisode = resumeEpisode,
                    )
                    val episodeListSeriesId = when (item.type) {
                        "Series" -> itemId
                        "Episode" -> parentSeriesId?.takeIf { it.isNotBlank() }
                        else -> null
                    }
                    val freshState = DetailUiState.Success(
                        item = mergedItem,
                        people = currentSuccess?.people.orEmpty(),
                        similar = currentSuccess?.similar.orEmpty(),
                        seasons = seasons,
                        episodes = episodes,
                        selectedSeasonId = selectedSeasonId,
                        seasonRequest = when {
                            initialEpisodesRequestGeneration != episodesRequestGeneration -> currentSuccess?.seasonRequest
                            episodeListSeriesId != null && initialSeasonId != null -> SeasonRequest.Loading(initialSeasonId)
                            else -> null
                        },
                        playbackTarget = playbackResolution.target,
                        isPlaybackTargetResume = playbackResolution.isResume,
                        // 等待同季列表时轨道仍待加载，不能提前发布空轨道的完成态。
                        streamsLoading = playbackResolution.target != null &&
                            initialEpisodesRequestGeneration == episodesRequestGeneration,
                        session = session,
                        parentSeriesId = parentSeriesId,
                        parentSeriesName = parentSeriesName,
                    )
                    _uiState.value = freshState
                    if (
                        episodeListSeriesId != null &&
                        initialSeasonId != null &&
                        initialEpisodesRequestGeneration == episodesRequestGeneration
                    ) {
                        updateSeasonEpisodes(
                            session, itemId, episodeListSeriesId, initialSeasonId,
                            initialEpisodesRequestGeneration, resumeEpisode,
                        )
                        currentCoroutineContext().ensureActive()
                        if (lastItemId != itemId) return@launch
                    }
                    val initial = _uiState.value as? DetailUiState.Success ?: return@launch
                    if (initial.item.id != itemId) return@launch
                    ensurePlaybackStreams(initial.playbackTarget?.id)
                    persistSnapshot(itemId, initial)
                    val people = loadPeople(session, item)
                    currentCoroutineContext().ensureActive()
                    _uiState.update { state ->
                        if (state is DetailUiState.Success && state.item.id == itemId) state.copy(people = people) else state
                    }
                    val similar = loadSimilarItems(session, itemId)
                    currentCoroutineContext().ensureActive()
                    _uiState.update { state ->
                        if (state is DetailUiState.Success && state.item.id == itemId) state.copy(similar = similar) else state
                    }
                    if (people != initial.people || similar != initial.similar) {
                        persistCurrentSnapshot(itemId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (lastItemId == itemId) {
                    // 失败回退用当前 state（含刷新窗口内的乐观更新），而非 load 开始时的旧快照
                    val currentSuccess = (_uiState.value as? DetailUiState.Success)
                        ?.takeIf { it.item.id == itemId }
                    _uiState.value = currentSuccess?.copy(
                        isRefreshing = false,
                        refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已保留原内容"),
                        refreshErrorDetail = errorDetail(e),
                    )
                        ?: restoredSuccess?.copy(
                            isRefreshing = false,
                            refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已保留原内容"),
                            refreshErrorDetail = errorDetail(e),
                        )
                        ?: DetailUiState.Error(
                            message = userFacingErrorMessage(e, fallback = "加载失败，请重试"),
                            detail = errorDetail(e),
                        )
                }
            }
        }
    }

    fun consumeRefreshError() {
        _uiState.update { state ->
            if (state is DetailUiState.Success) {
                state.copy(refreshError = null, refreshErrorDetail = null)
            } else {
                state
            }
        }
    }

    fun retry() {
        lastItemId?.let { load(it) }
    }

    fun selectMediaSource(mediaSourceId: String) {
        _uiState.update { state ->
            if (state !is DetailUiState.Success) return@update state
            if (state.selectedMediaSourceId == mediaSourceId) return@update state
            val source = state.mediaSources.firstOrNull { it.id == mediaSourceId } ?: return@update state
            val audio = source.mediaStreams.filter { it.type.equals("Audio", ignoreCase = true) }
            val defaultAudio = audio.firstOrNull { it.isDefault } ?: audio.firstOrNull()
            state.copy(
                selectedMediaSourceId = mediaSourceId,
                selectedAudioIndex = defaultAudio?.index,
                selectedSubtitleIndex = null,
            )
        }
    }

    fun selectAudioIndex(index: Int) {
        _uiState.update { state ->
            if (state !is DetailUiState.Success) return@update state
            state.copy(selectedAudioIndex = index)
        }
    }

    fun selectSubtitleIndex(index: Int?) {
        _uiState.update { state ->
            if (state !is DetailUiState.Success) return@update state
            state.copy(selectedSubtitleIndex = index)
        }
    }

    /** 为 playbackTarget 拉 PlaybackInfo 轨列表；已加载过则跳过 */
    private fun ensurePlaybackStreams(playableItemId: String?) {
        val current = _uiState.value as? DetailUiState.Success ?: return
        if (current.playbackTarget?.id != playableItemId) return
        if (playableItemId != null && streamsLoadedForItemId == playableItemId) return
        streamsLoadJob?.cancel()
        streamsLoadedForItemId = null
        // 源 ID 和轨道索引只属于当前可播项；目标一变先清空，不能在新请求等待期间带旧选项起播。
        _uiState.update { state ->
            if (state is DetailUiState.Success && state.playbackTarget?.id == playableItemId) {
                state.copy(
                    mediaSources = emptyList(),
                    selectedMediaSourceId = null,
                    selectedAudioIndex = null,
                    selectedSubtitleIndex = null,
                    streamsLoading = playableItemId != null,
                )
            } else {
                state
            }
        }
        if (playableItemId == null) return
        streamsLoadJob = viewModelScope.launch {
            Logger.i(TAG, "Load playback streams start: playableItemId=$playableItemId, detailId=${current.item.id}")
            try {
                // 仅用于列出可选源/轨，不真正开播；失败则轨区隐藏
                val info = embyRepository.getPlaybackInfo(
                    session = current.session,
                    itemId = playableItemId,
                    userId = current.session.userId,
                    mediaSourceId = null,
                    audioStreamIndex = null,
                    subtitleStreamIndex = null,
                    maxStreamingBitrate = AndroidDeviceProfile.deviceProfile.MaxStreamingBitrate,
                    deviceProfile = AndroidDeviceProfile.deviceProfile as DeviceProfile,
                    enableDirectPlay = true,
                    enableDirectStream = true,
                    enableTranscoding = false,
                )
                val sources = info.mediaSources
                val first = sources.firstOrNull()
                val audio = first?.mediaStreams?.filter { it.type.equals("Audio", ignoreCase = true) }.orEmpty()
                val subs = first?.mediaStreams?.filter { it.type.equals("Subtitle", ignoreCase = true) }.orEmpty()
                val defaultAudio = audio.firstOrNull { it.isDefault } ?: audio.firstOrNull()
                // 字幕默认选中：按本地首选字幕语言预选，进入播放器即生效
                val preferredSubtitle = settingsStore.preferredSubtitleLanguage()
                val defaultSubIndex = if (preferredSubtitle.isNotBlank()) {
                    selectPreferredSubtitleIndex(
                        languages = subs.map { it.language },
                        preferredCode = preferredSubtitle,
                    )?.let { idx -> subs.getOrNull(idx)?.index }
                } else {
                    null
                }
                // 取消后的晚到结果不得复活；同一 Series 内切换播放目标也必须重新校验。
                currentCoroutineContext().ensureActive()
                val latest = _uiState.value as? DetailUiState.Success ?: return@launch
                if (lastItemId != current.item.id || latest.playbackTarget?.id != playableItemId) return@launch
                Logger.i(
                    TAG,
                    "Load playback streams ok: sources=${sources.size}, " +
                        "audio=${audio.size}, subs=${subs.size}, " +
                        "defaultSub=$defaultSubIndex, " +
                        "types=${first?.mediaStreams?.mapNotNull { it.type }?.distinct()}",
                )
                streamsLoadedForItemId = playableItemId
                _uiState.update { state ->
                    if (state !is DetailUiState.Success || state.item.id != current.item.id || state.playbackTarget?.id != playableItemId) {
                        state
                    } else {
                        state.copy(
                            mediaSources = sources,
                            selectedMediaSourceId = first?.id,
                            selectedAudioIndex = defaultAudio?.index,
                            selectedSubtitleIndex = defaultSubIndex,
                            streamsLoading = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Logger.e(TAG, "Load playback streams failed: playableItemId=$playableItemId", e)
                if (lastItemId == current.item.id) {
                    _uiState.update { state ->
                        if (state is DetailUiState.Success && state.playbackTarget?.id == playableItemId) {
                            state.copy(streamsLoading = false, mediaSources = emptyList())
                        } else {
                            state
                        }
                    }
                }
            }
        }
    }

    /**
     * 演职人员：item 已带 People 字段则复用；否则单独请求。
     * 失败返回空列表——次级数据不得把详情打成 Error。
     */
    private suspend fun loadPeople(
        session: EmbySession,
        item: BaseItem,
    ): List<Person> {
        if (item.people.isNotEmpty()) {
            return item.people
        }
        return runCatchingCancellable {
            embyRepository.getItemPeople(session, item.id, emptyMap())
        }.onFailure { e ->
            Logger.w(TAG, "Load item people failed", e)
        }.getOrElse { emptyList() }
    }

    private suspend fun loadSimilarItems(
        session: EmbySession,
        itemId: String,
    ): List<BaseItem> {
        return runCatchingCancellable {
            embyRepository.getSimilarItems(
                session = session,
                itemId = itemId,
                query = mapOf(
                    "UserId" to session.userId,
                    "Limit" to 24,
                    "Fields" to "PrimaryImageAspectRatio,ImageTags,UserData,ProductionYear",
                    "EnableImageTypes" to "Primary",
                    "EnableUserData" to "true",
                ),
            ).filter { it.type == "Movie" || it.type == "Series" }
        }.onFailure { e ->
            Logger.w(TAG, "Load similar items failed", e)
        }.getOrElse { emptyList() }
    }

    /**
     * 剧集续播/下一集查询：优先 Emby Items/Resume（保留有进度与 0 进度预播集）；
     * 未命中时兜底 Shows/NextUp，覆盖不合并 NextUp 或仅手动标记已看的进度场景。失败不阻断详情。
     */
    private suspend fun loadSeriesResumeEpisode(
        session: EmbySession,
        seriesId: String,
    ): BaseItem? {
        val resumeCandidate = runCatchingCancellable {
            val items = embyRepository.getResumeItems(
                session = session,
                query = mapOf(
                    "ParentId" to seriesId,
                    "Recursive" to true,
                    "MediaTypes" to "Video",
                    "IncludeItemTypes" to "Episode",
                    "Limit" to 5,
                    "EnableUserData" to true,
                    "Fields" to SERIES_RESUME_FIELDS,
                ),
            ).filter { episode ->
                episode.seriesId == seriesId || episode.seriesId.isNullOrEmpty()
            }
            items.firstOrNull { it.hasPlaybackProgress() }
                ?: items.firstOrNull { it.userData?.played != true }
        }.onFailure { e ->
            Logger.w(TAG, "Load series resume episode failed", e)
        }.getOrNull()
        if (resumeCandidate != null) {
            return resumeCandidate
        }

        return runCatchingCancellable {
            embyRepository.getNextUp(
                session = session,
                query = mapOf(
                    "UserId" to session.userId,
                    "SeriesId" to seriesId,
                    "Limit" to 1,
                    "EnableUserData" to true,
                    "Fields" to SERIES_RESUME_FIELDS,
                ),
            ).items.firstOrNull { episode ->
                (episode.seriesId == seriesId || episode.seriesId.isNullOrEmpty()) &&
                    (episode.hasPlaybackProgress() || episode.userData?.played != true)
            }
        }.onFailure { e ->
            Logger.w(TAG, "Load series next-up episode failed", e)
        }.getOrNull()
    }

    /**
     * 加载指定季的集列表（用户在季选择器切换季时触发）。
     *
     * 切季成功后才替换列表与续播目标，失败可重试同一季。
     */
    fun loadEpisodes(seasonId: String) {
        val state = _uiState.value as? DetailUiState.Success ?: return
        val itemId = state.item.id
        val seriesId = if (state.item.type == "Series") itemId else state.parentSeriesId ?: return
        episodesLoadJob?.cancel()
        val generation = ++episodesRequestGeneration
        _uiState.value = state.copy(seasonRequest = SeasonRequest.Loading(seasonId))
        episodesLoadJob = viewModelScope.launch {
            val resume = seriesResumeEpisode ?: state.playbackTarget?.takeIf { it.hasPlaybackProgress() }
            if (!updateSeasonEpisodes(state.session, itemId, seriesId, seasonId, generation, resume)) return@launch
            val latest = _uiState.value as? DetailUiState.Success ?: return@launch
            ensurePlaybackStreams(latest.playbackTarget?.id)
            if (latest.episodes.isNotEmpty()) persistSnapshot(itemId, latest)
        }
    }

    private suspend fun updateSeasonEpisodes(
        session: EmbySession,
        itemId: String,
        seriesId: String,
        seasonId: String,
        generation: Long,
        resumeEpisode: BaseItem?,
    ): Boolean {
        val fetched = fetchSeasonEpisodes(session, seriesId, seasonId)
        currentCoroutineContext().ensureActive()
        if (lastItemId != itemId || generation != episodesRequestGeneration) return false
        _uiState.update { state ->
            if (state !is DetailUiState.Success || state.item.id != itemId) return@update state
            if (fetched == null) return@update state.copy(seasonRequest = SeasonRequest.Failed(seasonId))
            val episodes = syncEpisodeUserData(fetched, itemId, state.item.userData)
            val resolution = resolveDetailPlayback(
                item = state.item,
                episodes = episodes,
                resumeEpisode = resumeEpisode,
            )
            state.copy(
                episodes = episodes,
                selectedSeasonId = seasonId,
                seasonRequest = null,
                playbackTarget = resolution.target,
                isPlaybackTargetResume = resolution.isResume,
            )
        }
        return fetched != null
    }

    /**
     * 单集拉取的唯一查询入口：失败返回 null（调用方决定用空列表还是保留旧列表），
     * 查询契约（UserId/Fields 等）只维护在这里，避免多处漂移。
     */
    private suspend fun fetchSeasonEpisodes(
        session: EmbySession,
        seriesId: String,
        seasonId: String,
    ): List<BaseItem>? {
        // 协程取消必须向上传播，否则快速切换季时取消被当成空结果覆盖已加载剧集
        return runCatchingCancellable {
            embyRepository.getShowEpisodes(
                session = session,
                seriesId = seriesId,
                query = mapOf(
                    // Emby 官方契约（MediaBrowser.Api/TvShowsService.cs GetEpisodes）：
                    // UserId 为 IsRequired=true，服务端据此取 user 填充 UserData；
                    // 缺它时响应不含播放进度/已看，单集行无法渲染进度条与已看角标
                    "UserId" to session.userId,
                    "SeasonId" to seasonId,
                    "Fields" to "Overview,RunTimeTicks,SeasonId,ParentIndexNumber,IndexNumber,UserData,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentBackdropItemId,SeriesName,ProductionYear",
                    "EnableImageTypes" to "Primary,Backdrop,Thumb",
                    "EnableUserData" to "true",
                ),
            ).items
                .distinctBy { it.id }
                .sortedWith(
                    compareBy<BaseItem> { it.parentIndexNumber ?: Int.MAX_VALUE }
                        .thenBy { it.indexNumber ?: Int.MAX_VALUE }
                        .thenBy { it.sortName.ifBlank { it.name } }
                        .thenBy { it.id },
                )
        }.onFailure { e ->
            // 保留失败原因，页面提供按季重试。
            Logger.w(TAG, "Load season episodes failed", e)
        }.getOrNull()
    }

    /**
     * 剧集页已播放切换后的级联刷新：Emby 把已看级联到整剧所有单集，
     * 本地必须重拉当前季单集并重算播放入口，否则单集角标/顶部进度要等下次重进才更新。
     * resumeEpisode 置空：标记已看后服务端 Resume 同步消失，旧 target 的进度已非真值。
     * 下拉失败（null）保留旧列表只记日志，不回滚已生效的已看状态。
     */
    private suspend fun refreshSeriesEpisodesAfterPlayedToggle(seriesId: String, playedGeneration: Long) {
        // 先等用户正在进行的切季完成，再刷新其选择，避免级联刷新取消或夺回切季操作。
        while (playedGeneration == playedRequestGeneration && episodesLoadJob?.isActive == true) {
            episodesLoadJob?.join()
        }
        if (playedGeneration != playedRequestGeneration) return
        val state = _uiState.value as? DetailUiState.Success ?: return
        if (state.item.id != seriesId) return
        val seasonId = state.selectedSeasonId ?: return
        val requestGeneration = ++episodesRequestGeneration
        val episodes = fetchSeasonEpisodes(state.session, seriesId, seasonId) ?: return
        val refreshedSeasons = runCatchingCancellable {
            normalizeDetailSeasons(
                embyRepository.getShowSeasons(
                    session = state.session,
                    seriesId = seriesId,
                    query = mapOf(
                        "UserId" to state.session.userId,
                        "Fields" to "PrimaryImageAspectRatio,ImageTags,UserData,ProductionYear,IndexNumber",
                        "EnableImageTypes" to "Primary",
                        "EnableUserData" to "true",
                    ),
                ),
            )
        }.getOrNull()
        if (
            lastItemId != seriesId ||
            playedGeneration != playedRequestGeneration ||
            requestGeneration != episodesRequestGeneration
        ) return
        seriesResumeEpisode = null
        _uiState.update { current ->
            if (
                current is DetailUiState.Success &&
                current.item.id == seriesId &&
                current.selectedSeasonId == seasonId &&
                playedGeneration == playedRequestGeneration &&
                requestGeneration == episodesRequestGeneration
            ) {
                val playbackResolution = resolveDetailPlayback(
                    item = current.item,
                    episodes = episodes,
                    resumeEpisode = null,
                )
                current.copy(
                    seasons = refreshedSeasons ?: current.seasons,
                    episodes = episodes,
                    playbackTarget = playbackResolution.target,
                    isPlaybackTargetResume = playbackResolution.isResume,
                )
            } else {
                current
            }
        }
        ensurePlaybackStreams((_uiState.value as? DetailUiState.Success)?.playbackTarget?.id)
        persistCurrentSnapshot(seriesId)
    }

    // region 缓存快照

    private suspend fun restoreFromCache(
        itemId: String,
        session: EmbySession,
    ): DetailUiState.Success? {
        val snapshot = contentCache.get(ContentCacheKeys.detail(itemId), PersistedDetailSnapshot.serializer())
            ?: return null
        // 跨账号快照弃用；itemId 校验防 key 编码异常时错位渲染
        if (!snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) || snapshot.item.id != itemId) {
            return null
        }
        val item = snapshot.item.toDomain()
        val cachedSeasons = snapshot.seasons?.toDomainItems()
        val seasons = cachedSeasons?.let(::normalizeDetailSeasons)
        val cachedSelectedSeason = cachedSeasons?.firstOrNull { it.id == snapshot.selectedSeasonId }
        val selectedSeasonId = if (seasons != null) {
            seasons
                .firstOrNull { it.id == snapshot.selectedSeasonId }
                ?.id
                ?: cachedSelectedSeason?.indexNumber?.let { indexNumber ->
                    seasons.firstOrNull { it.indexNumber == indexNumber }?.id
                }
                ?: seasons.firstOrNull()?.id
        } else {
            snapshot.selectedSeasonId ?: item.seasonId
        }
        val episodes = snapshot.episodes.toDomainItems()
        val cachedResumeEpisode = snapshot.resumeEpisode?.toDomain()?.takeIf { item.type == "Series" }
        if (lastItemId == itemId) {
            seriesResumeEpisode = cachedResumeEpisode
        }
        val playbackResolution = resolveDetailPlayback(
            item = item,
            episodes = episodes,
            resumeEpisode = cachedResumeEpisode,
        )
        return DetailUiState.Success(
            item = item,
            people = snapshot.people.map { it.toDomain() },
            similar = snapshot.similar.toDomainItems(),
            seasons = seasons,
            episodes = episodes,
            selectedSeasonId = selectedSeasonId,
            playbackTarget = playbackResolution.target,
            isPlaybackTargetResume = playbackResolution.isResume,
            session = session,
            parentSeriesId = snapshot.parentSeriesId,
            parentSeriesName = snapshot.parentSeriesName,
            isRefreshing = true,
        )
    }

    /** 快照写盘失败只降级为"下次无缓存"，不影响页面成功状态 */
    private suspend fun persistSnapshot(itemId: String, state: DetailUiState.Success) {
        runCatchingCancellable {
            contentCache.put(
                ContentCacheKeys.detail(itemId),
                PersistedDetailSnapshot(
                    userId = state.session.userId,
                    serverUrl = snapshotServerUrl(state.session),
                    item = state.item.toPersisted(),
                    people = state.people.map { it.toPersisted() },
                    similar = state.similar.toPersistedItems(),
                    seasons = state.seasons?.toPersistedItems(),
                    episodes = state.episodes.toPersistedItems(),
                    selectedSeasonId = state.selectedSeasonId,
                    resumeEpisode = seriesResumeEpisode
                        ?.takeIf { state.item.type == "Series" }
                        ?.toPersisted(),
                    parentSeriesId = state.parentSeriesId,
                    parentSeriesName = state.parentSeriesName,
                ),
                PersistedDetailSnapshot.serializer(),
            )
        }.onFailure { e ->
            Logger.w(TAG, "Persist detail snapshot failed", e)
        }
    }

    // endregion

    /**
     * 切换收藏状态（乐观更新）
     *
     * 乐观更新策略：
     * 1. 先更新本地 state，UI 立即响应
     * 2. 发送网络请求
     * 3. 请求失败时回滚到原始状态
     */
    fun toggleFavorite() {
        val currentState = _uiState.value
        if (currentState !is DetailUiState.Success) return

        val itemId = currentState.item.id
        val originalUserData = currentState.item.userData ?: UserItemData()
        val newFavorite = !originalUserData.isFavorite
        favoriteDesired = newFavorite
        val session = currentState.session

        // 收藏和已播可能并发切换，只更新收藏字段，避免互相覆盖对方的乐观状态。
        _uiState.update { state ->
            if (state is DetailUiState.Success && state.item.id == itemId) {
                val updatedUserData = (state.item.userData ?: UserItemData()).copy(isFavorite = newFavorite)
                state.withUpdatedItemUserData(itemId, updatedUserData)
            } else {
                state
            }
        }

        ++favoriteRequestGeneration
        if (favoriteJob?.isActive == true) return
        favoriteJob = viewModelScope.launch {
            var confirmedFavorite = originalUserData.isFavorite
            while (lastItemId == itemId) {
                val generation = favoriteRequestGeneration
                val desired = favoriteDesired
                runCatchingCancellable {
                    val userData = embyRepository.setItemFavoriteState(session, itemId, desired)
                    confirmedFavorite = userData.isFavorite
                    FavoriteStateChanges.markConfirmed()
                    if (generation == favoriteRequestGeneration) {
                        _uiState.update { state ->
                            if (state is DetailUiState.Success && state.item.id == itemId) {
                                val updatedUserData = userData.copy(
                                    played = state.item.userData?.played ?: false,
                                )
                                state.withUpdatedItemUserData(itemId, updatedUserData)
                            } else state
                        }
                        persistCurrentSnapshot(itemId)
                    }
                }.onFailure { e ->
                    Logger.w(TAG, "Set favorite=$desired failed: itemId=$itemId", e)
                    if (generation == favoriteRequestGeneration) {
                        _uiState.update { state ->
                            if (state is DetailUiState.Success && state.item.id == itemId) {
                                val rolledBackUserData = (state.item.userData ?: UserItemData())
                                    .copy(isFavorite = confirmedFavorite)
                                state.withUpdatedItemUserData(itemId, rolledBackUserData)
                                    .copy(refreshError = "收藏更新失败，请重试")
                            } else state
                        }
                        persistCurrentSnapshot(itemId)
                    }
                }
                // 一次在途写入 + 一个最新意图；快速连点不产生无界请求队列。
                if (generation == favoriteRequestGeneration) break
            }
        }
    }

    /**
     * 切换已播状态（乐观更新）
     *
     * 乐观更新策略：
     * 1. 先更新本地 state，UI 立即响应
     * 2. 发送网络请求
     * 3. 请求失败时回滚到原始状态
     */
    fun togglePlayed() {
        val currentState = _uiState.value
        if (currentState !is DetailUiState.Success) return

        val itemId = currentState.item.id
        val originalUserData = currentState.item.userData ?: UserItemData()
        val newPlayed = !originalUserData.played
        val session = currentState.session
        // 每次操作即使最终值相同也属于新请求；旧刷新不能凭 played 布尔值判断是否仍有效。
        val requestGeneration = ++playedRequestGeneration

        // 收藏和已播可能并发切换，只更新已播字段，避免互相覆盖对方的乐观状态；
        // 标记已播时乐观清空残留播放进度，与服务端标记已播会清零进度保持一致。
        _uiState.update { state ->
            if (state is DetailUiState.Success && state.item.id == itemId) {
                val currentUserData = state.item.userData ?: UserItemData()
                val updatedUserData = if (newPlayed) {
                    currentUserData.copy(
                        played = true,
                        playbackPositionTicks = 0L,
                        playedPercentage = null,
                    )
                } else {
                    currentUserData.copy(played = false)
                }
                state.withUpdatedItemUserData(itemId, updatedUserData)
            } else {
                state
            }
        }

        viewModelScope.launch {
            val result = runCatchingCancellable {
                val newUserData = embyRepository.setItemPlayedState(
                    session = session,
                    itemId = itemId,
                    played = newPlayed
                )
                if (requestGeneration != playedRequestGeneration || lastItemId != itemId) return@runCatchingCancellable
                _uiState.update { state ->
                    if (state is DetailUiState.Success && state.item.id == itemId && requestGeneration == playedRequestGeneration) {
                        val currentUserData = state.item.userData ?: UserItemData()
                        if (currentUserData.played == newPlayed) {
                            val confirmedUserData = newUserData.copy(isFavorite = currentUserData.isFavorite)
                            state.withUpdatedItemUserData(itemId, confirmedUserData)
                        } else {
                            state
                        }
                    } else {
                        state
                    }
                }
                persistCurrentSnapshot(itemId)
            }
            result.onFailure { e ->
                // 乐观回滚保持静默交互，但失败必须留痕（否则表现为"点了没反应"）
                Logger.w(TAG, "Set played=$newPlayed failed: itemId=$itemId", e)
                _uiState.update { state ->
                    if (state is DetailUiState.Success && state.item.id == itemId && requestGeneration == playedRequestGeneration) {
                        val currentUserData = state.item.userData ?: UserItemData()
                        if (currentUserData.played == newPlayed) {
                            val rolledBackUserData = currentUserData.copy(
                                played = originalUserData.played,
                                playbackPositionTicks = originalUserData.playbackPositionTicks,
                                playedPercentage = originalUserData.playedPercentage,
                            )
                            state.withUpdatedItemUserData(itemId, rolledBackUserData)
                        } else {
                            state
                        }
                    } else {
                        state
                    }
                }
            }
            if (result.isSuccess && requestGeneration == playedRequestGeneration) {
                // 剧集页：Emby 已看会级联到整剧所有单集，本地单集列表与播放入口必须同步刷新，
                // 否则角标/进度要等下次重进页面才更新；刷新失败只记日志，不回滚已生效的已看
                val latestState = _uiState.value
                if (
                    latestState is DetailUiState.Success &&
                    latestState.item.id == itemId &&
                    latestState.item.type == "Series"
                ) {
                    refreshSeriesEpisodesAfterPlayedToggle(itemId, requestGeneration)
                }
            }
        }
    }

    private suspend fun persistCurrentSnapshot(itemId: String) {
        val state = _uiState.value
        if (state is DetailUiState.Success && state.item.id == itemId) {
            persistSnapshot(itemId, state)
        }
    }

    private companion object {
        private const val TAG = "DetailViewModel"
        private const val SERIES_RESUME_FIELDS =
            "Overview,RunTimeTicks,ProductionYear,UserData,SeriesName,SeriesId,SeasonId,ParentIndexNumber,IndexNumber,ImageTags,BackdropImageTags"
    }
}

private fun DetailUiState.Success.withUpdatedItemUserData(
    itemId: String,
    userData: UserItemData,
): DetailUiState.Success {
    val updatedItem = item.copy(userData = userData)
    val updatedTarget = if (playbackTarget?.id == itemId) {
        playbackTarget.copy(userData = userData)
    } else {
        playbackTarget
    }
    val updatedIsResume = if (playbackTarget?.id == itemId && !item.type.equals("Series", ignoreCase = true)) {
        updatedItem.hasPlaybackProgress()
    } else {
        isPlaybackTargetResume
    }
    return copy(
        item = updatedItem,
        episodes = syncEpisodeUserData(episodes, itemId, userData),
        playbackTarget = updatedTarget,
        isPlaybackTargetResume = updatedIsResume,
    )
}
