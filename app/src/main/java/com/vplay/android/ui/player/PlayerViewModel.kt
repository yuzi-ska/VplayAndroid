package com.vplay.android.ui.player

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.R
import com.vplay.android.core.log.Logger
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.danmaku.DanmakuSource
import com.vplay.android.data.danmaku.NoOpDanmakuSource
import com.vplay.android.data.settings.DEFAULT_AUTO_PLAY_NEXT_ENABLED
import com.vplay.android.data.settings.DEFAULT_DISPLAY_ASPECT_MODE
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.SeekThumbnails
import com.vplay.android.domain.model.createPlaybackPlaylistSeed
import com.vplay.android.domain.playback.AutoNextTarget
import com.vplay.android.domain.playback.SkipMarkers
import com.vplay.android.domain.playback.resolveNextAutoEpisode
import com.vplay.android.domain.playback.resolveSkipMarkers
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.playback.EmbyMediaSourceFactory
import com.vplay.android.playback.PlaybackOptions
import com.vplay.android.playback.PlaybackPlaylistRegistry
import com.vplay.android.playback.PlaybackSessionRegistry
import com.vplay.android.playback.RandomPlaybackQueueRegistry
import com.vplay.android.playback.isCurrentPlaylistSwitch
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class PlayerUiState(
    val isLoading: Boolean = true,
    val isExitingPlayback: Boolean = false,
    // 播放失败的唯一来源：谁写谁清，见 updateError / onVideoPathFailure / onPlaybackReady
    val error: PlayerPlaybackError? = null,
    // 行内轻提示（切集失败 / 未自动连播 / 设置保存失败）：只放资源 id，文案一律在 strings.xml；
    // 保留当前播放，不整屏 Error，也不与 [error] 混用同一个字段
    @param:StringRes val playlistNoticeRes: Int? = null,
    val session: EmbySession? = null,
    val playlistSeed: PlaybackPlaylistSeed? = null,
    // 随机播放队列：媒体库"随机播放"进入时由注册表装载；队列一旦建立即冻结，
    // 片尾自动连播到队尾停止。null 表示当前会话不携带随机队列（普通/季集播放）
    val randomQueueItemIds: List<String>? = null,
    val randomQueueIndex: Int = 0,
    val currentItemId: String = "",
    // 顶栏与系统媒体控制信息：集名 + 剧集名（电影只有片名）+ 封面 URL；随机队列路径初始允许为空
    val currentItemName: String = "",
    val currentItemSubtitle: String = "",
    val currentArtworkUrl: String? = null,
    val skipMarkers: SkipMarkers = SkipMarkers(),
    val chapters: List<Chapter> = emptyList(),
    val preferredSubtitleLanguage: String = "",
    // 顶栏播放设置面板里开关的当前值；仅用于回显，EOF 连播判定仍直读 SettingsStore 真值
    val autoPlayNextEnabled: Boolean = DEFAULT_AUTO_PLAY_NEXT_ENABLED,
    // 画面比例模式：渲染层（PlayerView resizeMode / 弹幕矩形）与设置面板回显共用
    val displayAspectMode: DisplayAspectMode = DEFAULT_DISPLAY_ASPECT_MODE,
    val mediaLaunch: PlayerMediaLaunch? = null,
    // 弹幕：开关/样式偏好 + 本集取数状态；关闭时渲染层不请求也不渲染
    val danmakuPreferences: DanmakuPreferences = DanmakuPreferences(),
    val danmaku: DanmakuUiState = DanmakuUiState.Disabled,
)

class PlayerViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val settingsStore: SettingsStore = NoOpSettingsStore,
    private val danmakuSource: DanmakuSource = NoOpDanmakuSource,
    initialOptions: PlaybackOptions? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var pendingOptions = initialOptions
    private var loadJob: Job? = null
    private class RecoveryRequest(var autoPlay: Boolean)
    private var pendingRecovery: RecoveryRequest? = null
    private var switchJob: Job? = null
    // 片尾自动连播决策单飞：同一集重复 EOF 只决定一次
    private var autoNextJob: Job? = null
    private var autoPlaySettingJob: Job? = null
    private var autoPlaySettingVersion = 0L
    // 画面比例偏好写入单飞：快速连续切换只保留最新一次落盘
    private var aspectModeSettingJob: Job? = null
    private var currentMediaId: String? = null
    private var accountJob: Job? = null
    private val danmakuController = PlayerDanmakuController(
        scope = viewModelScope,
        settingsStore = settingsStore,
        danmakuSource = danmakuSource,
        uiState = _uiState,
    )
    // 当前媒体的业务元数据独立于列表入口：只有一集的季没有列表种子，但仍可跨季。
    private var currentEpisode: BaseItem? = null
    // 全剧分集目录缓存（"userId:seriesId" → 有序集列表）：季末才请求，本次播放会话内复用
    private var seriesCatalog: Pair<String, List<BaseItem>>? = null
    // 用户手动选择的字幕轨 id（"off" 表示显式关闭）：Activity 重建/controller 重连后
    // 由 PlayerScreen 按此恢复选中，进程被杀后回到默认（不自动开字幕）行为
    private var subtitleChoiceTrackId: String? = null
    // 切集竞态守卫：连续点击多集时，只有最后一次请求的响应允许生效
    private var switchToken = 0L
    private var switchTargetItemId = ""
    private var metadataJob: Job? = null
    // 同参重组不能把播放拉回路由初始集。
    private var loadedKey: Pair<String, Long?>? = null
    // 记录当前条目最近一次有效播放位置与片源 ID（itemId → ms / mediaSourceId）：
    // 息屏/服务回收/Activity 重建后恢复到原位且保留多版本片源选择，避免回退默认源或从头重播
    private var lastKnownPosition: Pair<String, Long>? = null
    private var lastKnownMediaSourceId: Pair<String, String>? = null

    suspend fun loadSeekThumbnails(mediaId: String): SeekThumbnails? {
        if (mediaId != currentMediaId) return null
        val playback = PlaybackSessionRegistry.get(mediaId) ?: return null
        val session = _uiState.value.session ?: return null
        val thumbnails = embyRepository.getSeekThumbnails(session, playback.itemId, playback.mediaSourceId)
        // Controller 与 ViewModel 切集不同步的窗口里，旧片源的返回值不能成为新画面的预览。
        return thumbnails.takeIf { currentMediaId == mediaId && _uiState.value.session == session }
    }

    fun load(itemId: String, resumeTicks: Long?) {
        if (_uiState.value.isExitingPlayback) return
        val key = itemId to resumeTicks
        if (loadedKey == key) return
        loadedKey = key
        clearMediaBinding()
        danmakuController.resetForMediaChange()
        cancelPlaybackLoad()
        _uiState.value.mediaLaunch?.let { PlaybackSessionRegistry.remove(it.mediaId) }
        switchJob?.cancel()
        metadataJob?.cancel()
        autoNextJob?.cancel()
        autoNextJob = null
        // 新一段播放会话不复用上一会话的目录缓存（key 含 userId，账号切换也会 miss）
        seriesCatalog = null
        currentEpisode = null
        if (lastKnownPosition?.first != itemId) {
            lastKnownPosition = null
        }
        if (lastKnownMediaSourceId?.first != itemId) {
            lastKnownMediaSourceId = null
        }
        // load 取消切集协程时也要让已进入返回竞态的旧结果失效。
        switchToken += 1
        switchTargetItemId = itemId
        // 随机播放队列随首个媒体 ID 装载：命中即记录队列与当前项位置，片尾据此自动连播
        val (queueItemIds, queueIndex) = resolveRandomQueue(itemId)
        _uiState.value = PlayerUiState(
            isLoading = true,
            currentItemId = itemId,
            danmakuPreferences = _uiState.value.danmakuPreferences,
            randomQueueItemIds = queueItemIds,
            randomQueueIndex = queueIndex,
        )
        loadJob = viewModelScope.launch {
            runCatchingCancellable {
                autoPlaySettingJob?.join()
                val preferences = settingsStore.playbackPreferences()
                ensureActive()
                danmakuController.editor.initialize(preferences.danmakuPreferences)
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                ensureActive()
                // 只有成功起播才消耗当前条目的预选，失败重试复用同一份。
                val options = pendingOptions?.takeIf { it.itemId == itemId }
                val playbackSession = embyRepository.startPlayback(
                    session, itemId, options?.mediaSourceId, options?.audioIndex, options?.subtitleIndex,
                )
                ensureActive()
                pendingOptions = null
                val playlistSeed = PlaybackPlaylistRegistry.get(itemId)?.takeIf { it.userId == session.userId }
                val matchItem = playlistSeed?.currentEpisode
                Logger.d(
                    TAG,
                    "PlaybackSession loaded: method=${playbackSession.playMethod}, " +
                        "container=${playbackSession.container}, " +
                        "mediaSourceId=${playbackSession.mediaSourceId}",
                )

                currentEpisode = matchItem?.takeIf { it.type == "Episode" }
                val (itemName, itemSubtitle) = displayInfoOf(matchItem)
                val artworkUrl = artworkUrlOf(session, matchItem)
                lastKnownMediaSourceId = playbackSession.mediaSourceId?.takeIf { it.isNotBlank() }?.let { itemId to it }
                val launch = registerMediaLaunch(session, itemId, playbackSession, resolveResumeStartPositionMs(resumeTicks))
                // isLoading 保持 true：起播缓冲由 Player.Listener 在 READY 时经 updatePlayerLoading 关闭
                _uiState.update {
                    it.copy(
                        session = session,
                        playlistSeed = playlistSeed,
                        currentItemName = itemName,
                        currentItemSubtitle = itemSubtitle,
                        currentArtworkUrl = artworkUrl,
                        preferredSubtitleLanguage = preferences.preferredSubtitleLanguage,
                        autoPlayNextEnabled = preferences.autoPlayNextEnabled,
                        displayAspectMode = preferences.displayAspectMode,
                        mediaLaunch = launch,
                    )
                }
                loadPlaybackMetadata(session, playbackSession, matchItem, resolveSeed = playlistSeed == null)
            }.onFailure { e ->
                if (!isActive) return@onFailure
                // 不传 Throwable：解码异常的 message 内嵌整段响应体（可能含 api_key），
                // 一旦进 release logcat 就没法收回；结构化字段足够定位
                Logger.e(TAG, playbackFailureLogMessage(itemId, e))
                // 失败发生在 put 之后时，这条永远起播不了的条目不能留在注册表里
                _uiState.value.mediaLaunch?.let { PlaybackSessionRegistry.remove(it.mediaId) }
                _uiState.update {
                    it.copy(isLoading = false, error = playbackErrorOf(itemId, e), mediaLaunch = null)
                }
            }
        }
    }

    fun switchTo(target: BaseItem) {
        cancelPendingAutoNext()
        switchToInternal(target) { state ->
            // 季内切集只把种子的当前项换掉；无种子（电影等）保持无列表
            state.playlistSeed?.copy(currentItemId = target.id)
        }
    }

    /**
     * 切集统一事务：[seedResolver] 决定切集后的播放列表种子，请求成功前不写
     * currentItemId/种子/注册表，失败只留行内提示，当前播放与列表状态自然保持原样。
     */
    private fun switchToInternal(
        target: BaseItem,
        cancelAutoNext: Boolean = true,
        seedResolver: (PlayerUiState) -> PlaybackPlaylistSeed?,
    ): Job? {
        val state = _uiState.value
        val session = state.session ?: return null
        val originId = currentMediaId ?: return null
        // currentItemId 会在切集请求成功、UI 消费 mediaLaunch 之前先更新。
        // 此时再次 next/previous 若重算邻居，会覆盖尚未播放的启动指令而跳过一集；
        // 在网络切集或 UI 启动指令任一阶段未完成时，统一忽略新的切集命令。
        if (
            state.isExitingPlayback || target.id == state.currentItemId ||
            switchJob?.isActive == true ||
            state.mediaLaunch != null
        ) {
            return null
        }

        cancelPlaybackLoad()
        switchJob?.cancel()
        // 只有用户主动切集才取消待执行的片尾连播；连播自身发起的切集不能自我取消
        // （否则 switchToInternal 会 cancel 掉正在运行它的 autoNextJob）
        if (cancelAutoNext) {
            autoNextJob?.cancel()
            autoNextJob = null
        }
        switchToken += 1
        val requestToken = switchToken
        switchTargetItemId = target.id
        _uiState.update { it.copy(isLoading = true, playlistNoticeRes = null) }
        switchJob = viewModelScope.launch {
            try {
                val playbackSession = embyRepository.startPlayback(session = session, itemId = target.id)
                ensureActive()
                if (!isCurrentPlaylistSwitch(
                        requestToken = requestToken,
                        activeToken = switchToken,
                        targetItemId = target.id,
                        activeTargetItemId = switchTargetItemId,
                    )
                ) {
                    return@launch
                }

                // 等待 PlaybackInfo 时可能换号或刷新凭据。
                val active = PlaybackSessionRegistry.activeAccount(originId) ?: return@launch
                val nextSeed = seedResolver(_uiState.value)
                nextSeed?.let(PlaybackPlaylistRegistry::put)
                // 顶栏名称与切集同步更新：种子里有直接取（零请求）；随机队列等无名称来源
                // 先切集（名称暂空），状态落地后异步补名——不在切集关键路径上串行等网络
                val matchedTarget = nextSeed?.currentEpisode ?: target
                currentEpisode = matchedTarget.takeIf { it.type == "Episode" }
                val (targetName, targetSubtitle) = displayInfoOf(matchedTarget)
                val targetArtworkUrl = artworkUrlOf(active, matchedTarget)
                // 切集落地即换掉重试目标：loadedKey 只在 load() 里写会让 retry() 把用户拉回本次会话的
                // 初始集（并连带重建 state 丢掉季内目录种子）。resumeTicks 用 null——服务端进度此时比
                // 详情页带来的旧值更新。
                loadedKey = target.id to null
                lastKnownPosition = null
                lastKnownMediaSourceId = playbackSession.mediaSourceId?.takeIf { it.isNotBlank() }?.let { target.id to it }
                danmakuController.resetForMediaChange()
                val launch = registerMediaLaunch(session, target.id, playbackSession, active = active)
                _uiState.update {
                    it.copy(
                        session = active,
                        currentItemId = target.id,
                        // 队列切换（自动连播/播放列表手动点击）统一在这里重算下标
                        randomQueueIndex = it.randomQueueItemIds
                            ?.indexOf(target.id)
                            ?.takeIf { idx -> idx >= 0 }
                            ?: it.randomQueueIndex,
                        playlistSeed = nextSeed,
                        currentItemName = targetName,
                        currentItemSubtitle = targetSubtitle,
                        currentArtworkUrl = targetArtworkUrl,
                        danmaku = if (it.danmakuPreferences.enabled) DanmakuUiState.Loading else DanmakuUiState.Disabled,
                        skipMarkers = SkipMarkers(),
                        chapters = emptyList(),
                        mediaLaunch = launch,
                    )
                }
                loadPlaybackMetadata(active, playbackSession, matchedTarget, resolveSeed = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, playbackFailureLogMessage(target.id, e))
                // 过期请求的失败不提示：用户已经点了别的集
                if (isCurrentPlaylistSwitch(
                        requestToken = requestToken,
                        activeToken = switchToken,
                        targetItemId = target.id,
                        activeTargetItemId = switchTargetItemId,
                    )
                ) {
                    _uiState.update {
                        it.copy(playlistNoticeRes = playbackErrorOf(target.id, e).kind.messageRes)
                    }
                }
            } finally {
                if (requestToken == switchToken) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
        return switchJob
    }

    // region Player.Listener 回写：缓冲/就绪/媒体切换/运行期错误的状态归口

    /** 手动切集优先使用随机队列，其次使用当季播放列表。自动连播由 [onPlaybackEnded] 决策。 */
    fun playNext() {
        val nextItem = neighborItem(_uiState.value, +1) ?: return
        switchTo(nextItem)
    }

    fun hasNextInQueue(): Boolean = _uiState.value.neighborIndex(+1) != null

    fun playPrevious() {
        val previousItem = neighborItem(_uiState.value, -1) ?: return
        switchTo(previousItem)
    }

    fun hasPreviousInQueue(): Boolean = _uiState.value.neighborIndex(-1) != null

    private fun PlayerUiState.neighborIndex(offset: Int): Int? {
        randomQueueItemIds?.let { ids ->
            if (ids.getOrNull(randomQueueIndex) != currentItemId) return null
            return (randomQueueIndex + offset).takeIf { it in ids.indices }
        }
        val seed = playlistSeed ?: return null
        if (seed.currentIndex < 0 || seed.currentItemId != currentItemId) return null
        return (seed.currentIndex + offset).takeIf { it in seed.episodes.indices }
    }

    private fun neighborItem(state: PlayerUiState, offset: Int): BaseItem? {
        val index = state.neighborIndex(offset) ?: return null
        val id = state.randomQueueItemIds?.get(index)
        return if (id != null) BaseItem(id = id, name = "", type = "") else state.playlistSeed?.episodes?.get(index)
    }

    // region 片尾自动连播：偏好实时读、季内零请求、季末才补目录

    /**
     * 播放器真实 EOF（`Player.STATE_ENDED`）入口：是否连播读持久化偏好，
     * 因此播放途中去设置页改动，下一集片尾即生效。
     *
     * 守卫策略：
     * - 换集/换源在途产生的中间结束态不算真片尾，不重复决策；
     * - 同一集重复 EOF 由 [autoNextJob] 单飞吞掉；
     * - 只信播放器真实结束事件，不按进度临近末尾自建提前切集。
     */
    fun onPlaybackEnded() {
        val state = _uiState.value
        if (state.isExitingPlayback || pendingRecovery != null || autoNextJob?.isActive == true ||
            switchJob?.isActive == true || state.mediaLaunch != null
        ) {
            return
        }
        val itemId = state.currentItemId
        if (itemId.isEmpty()) return
        val capturedToken = switchToken
        autoNextJob = viewModelScope.launch {
            try {
                runAutoNext(itemId = itemId, capturedToken = capturedToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Auto-next decision failed: itemId=$itemId, error=${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * 用户在连播决策窗口内干预（片尾 seek 回本集、打开播放列表）：取消本次决策并让
     * 晚到的目录结果失效。不记录"永久失败"，seek 回播后下一次片尾仍可重新连播。
     */
    fun cancelPendingAutoNext() {
        if (autoNextJob?.isActive != true) return
        // 决策包含目标 PlaybackInfo 请求；seek 必须一起取消尚未交给 UI 的自动切集。
        switchToken += 1
        autoNextJob?.cancel()
        autoNextJob = null
        if (switchJob?.isActive == true) {
            switchJob?.cancel()
            switchJob = null
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun runAutoNext(itemId: String, capturedToken: Long) {
        autoPlaySettingJob?.join()
        if (!settingsStore.autoPlayNextEnabled()) return
        if (!isAutoNextCurrent(itemId, capturedToken)) return
        val state = _uiState.value
        val session = state.session ?: return

        // 随机队列按冻结顺序推进，不使用季集歧义或跨季规则。
        if (state.randomQueueItemIds != null) {
            neighborItem(state, +1)?.let { next ->
                switchToInternal(next, cancelAutoNext = false) { s ->
                    s.playlistSeed?.copy(currentItemId = next.id)
                }?.join()
            }
            return
        }

        val seed = state.playlistSeed
        // 跨季目标仍可从已缓存目录里取到当前集元数据：季末种子被清空（下一季不足 2 集）时连播不断链
        val current = seed?.currentEpisode?.takeIf { it.id == itemId }
            ?: currentEpisode?.takeIf { it.id == itemId }
            ?: seriesCatalog?.second?.firstOrNull { it.id == itemId }
            ?: return
        val seriesId = (seed?.seriesId ?: current.seriesId)?.takeIf { it.isNotBlank() } ?: return

        // 季内同样经过歧义校验，不能直接复用手动 next 的相邻下标规则。
        if (state.neighborIndex(+1) != null) {
            val target = resolveNextAutoEpisode(current, seed?.episodes, emptyList()) ?: return
            switchToInternal(target.episode, cancelAutoNext = false) { s ->
                s.playlistSeed?.copy(currentItemId = target.episode.id)
            }?.join()
            return
        }

        when (val resolution = resolveCrossSeasonTarget(session, seriesId, current, seed?.episodes)) {
            is AutoNextResolution.Ready -> {
                // 二次校验：目录请求在途期间用户可能已切集、退出或关掉开关
                if (!settingsStore.autoPlayNextEnabled()) return
                if (!isAutoNextCurrent(itemId, capturedToken)) return
                switchToCrossSeason(session, resolution.target)
            }
            // 末季/特别季：确认没有下一集，停留片尾结束态（与无列表时的现行为一致）
            AutoNextResolution.Exhausted -> Unit
            // 请求异常/超时：给一次可关闭的行内提示，不黑屏干等
            AutoNextResolution.Failed -> _uiState.update {
                if (isAutoNextCurrent(itemId, capturedToken)) {
                    it.copy(playlistNoticeRes = R.string.player_notice_auto_next_failed)
                } else {
                    it
                }
            }
        }
    }

    private fun isAutoNextCurrent(itemId: String, capturedToken: Long): Boolean =
        switchToken == capturedToken && _uiState.value.currentItemId == itemId

    private suspend fun resolveCrossSeasonTarget(
        session: EmbySession,
        seriesId: String,
        current: BaseItem,
        currentSeasonEpisodes: List<BaseItem>?,
    ): AutoNextResolution {
        val catalog = loadSeriesEpisodeCatalog(session, seriesId) ?: return AutoNextResolution.Failed
        // 种子不在时按 seasonId 从目录里还原当前季，保证集号歧义判定仍只在季内做
        val seasonEpisodes = currentSeasonEpisodes ?: catalog.filter { it.seasonId == current.seasonId }
        val target = resolveNextAutoEpisode(
            current = current,
            currentSeasonEpisodes = seasonEpisodes,
            seriesEpisodes = catalog,
        ) ?: return AutoNextResolution.Exhausted
        return AutoNextResolution.Ready(target)
    }

    /** 全剧分集目录：不带 SeasonId，服务端按季号/集号升序；按 userId+seriesId 缓存在本会话内 */
    private suspend fun loadSeriesEpisodeCatalog(
        session: EmbySession,
        seriesId: String,
    ): List<BaseItem>? {
        val cacheKey = "${session.userId}:$seriesId"
        seriesCatalog?.let { cached -> if (cached.first == cacheKey) return cached.second }
        // 有界超时：元数据慢查询不能把片尾挂在无反馈的等待上（OkHttp read 超时 30s 比这更长）
        val loaded = withTimeoutOrNull(AUTO_NEXT_RESOLVE_TIMEOUT_MS) {
            runCatchingCancellable {
                embyRepository.getShowEpisodes(
                    session = session,
                    seriesId = seriesId,
                    query = mapOf(
                        "Fields" to EPISODE_PLAYLIST_FIELDS,
                        "SortBy" to "ParentIndexNumber,IndexNumber,SortName",
                        "SortOrder" to "Ascending",
                        "EnableUserData" to true,
                        "EnableImageTypes" to "Primary,Thumb,Backdrop",
                    ),
                ).items
            }.onFailure { e ->
                Logger.w(TAG, "Load series episode catalog failed: seriesId=$seriesId, error=${e.javaClass.simpleName}")
            }.getOrNull()
        }
        if (loaded == null) {
            Logger.w(TAG, "Auto-next catalog unavailable or timed out: seriesId=$seriesId")
            return null
        }
        seriesCatalog = cacheKey to loaded
        return loaded
    }

    /**
     * 跨季切集：整体替换为新一季种子（顶栏列表随后就是新一季）。
     * 新一季不足 2 集时不建列表——宁可隐藏列表入口，也不留一份指向旧季的过期列表。
     */
    private suspend fun switchToCrossSeason(session: EmbySession, target: AutoNextTarget) {
        val replacementSeed = createPlaybackPlaylistSeed(
            userId = session.userId,
            currentItem = target.episode,
            episodes = target.seasonEpisodes,
        )
        switchToInternal(target.episode, cancelAutoNext = false) { replacementSeed }?.join()
    }

    /** 跨季目标解析结果：区分"确实没有下一集"与"没查出来"，前者静默停留、后者提示 */
    private sealed interface AutoNextResolution {
        data class Ready(val target: AutoNextTarget) : AutoNextResolution
        data object Exhausted : AutoNextResolution
        data object Failed : AutoNextResolution
    }

    // endregion

    /** 按当前媒体 ID 在活跃随机队列中定位（队列从任意位置进入/resume 均可恢复）；未命中返回空队列（普通播放）。 */
    private fun resolveRandomQueue(itemId: String): Pair<List<String>?, Int> {
        val seed = RandomPlaybackQueueRegistry.findByItemId(itemId) ?: return null to 0
        val index = seed.itemIds.indexOf(itemId)
        if (index < 0) return null to 0
        return seed.itemIds to index
    }

    fun updatePlayerLoading(isLoading: Boolean) {
        _uiState.update { it.copy(isLoading = isLoading) }
    }

    /** 通用失败写入/清除：PlaybackInfo 请求、Media3 异常等路径用；轨道事实那两类走 [onVideoPathFailure]。 */
    fun updateError(error: PlayerPlaybackError?) {
        _uiState.update {
            if (error == null) it.copy(error = null) else it.copy(isLoading = false, error = error)
        }
    }

    /**
     * 轨道事实上报（每次轨道事件与直达播放的快照）：不可解就写，视频轨恢复选中就只清这两类。
     * 传 null 时不动别的来源写的错误——那条可能正是刚发生的网络失败，不该被一次轨道事件抹掉。
     */
    fun onVideoPathFailure(error: PlayerPlaybackError?) {
        _uiState.update { state ->
            when {
                error != null -> state.copy(isLoading = false, error = error)
                state.error?.kind?.writtenByVideoPath() == true -> state.copy(error = null)
                else -> state
            }
        }
    }

    /** READY 可以早于首帧，保留轨道错误直到视频轨恢复选中。 */
    fun onPlaybackReady() {
        _uiState.update {
            if (it.error?.kind?.writtenByVideoPath() == true) it else it.copy(error = null)
        }
    }

    /** 记录当前条目最近有效播放位置，供长时间暂停息屏/服务回收/错误重试恢复原进度。 */
    fun rememberPlaybackPosition(itemId: String, positionMs: Long) {
        val state = _uiState.value
        if (!state.isExitingPlayback && itemId.isNotEmpty() && itemId == state.currentItemId && positionMs >= 0L) {
            lastKnownPosition = itemId to positionMs
        }
    }

    private fun lastKnownPositionMsFor(itemId: String): Long? =
        lastKnownPosition?.takeIf { it.first == itemId }?.second

    private fun lastKnownMediaSourceIdFor(itemId: String): String? =
        lastKnownMediaSourceId?.takeIf { it.first == itemId }?.second?.takeIf { it.isNotBlank() }

    private fun cancelPlaybackLoad() {
        pendingRecovery = null
        loadJob?.cancel()
    }

    private fun clearMediaBinding() {
        accountJob?.cancel()
        accountJob = null
        currentMediaId = null
    }

    private fun registerMediaLaunch(
        owner: EmbySession,
        itemId: String,
        session: PlaybackSession,
        startPositionMs: Long? = null,
        autoPlay: Boolean = true,
        active: EmbySession = owner,
    ): PlayerMediaLaunch {
        val launch = PlayerMediaLaunch(nextLaunchToken.incrementAndGet(), itemId, session, startPositionMs, autoPlay)
        accountJob?.cancel()
        currentMediaId = launch.mediaId
        val account = PlaybackSessionRegistry.put(launch.mediaId, session, owner, active)
        accountJob = viewModelScope.launch {
            account.dropWhile { it == active }.collect { renewed ->
                _uiState.update { it.copy(session = renewed) }
            }
        }
        return launch
    }

    /** 播放键可以升级在途或待交给 Controller 的暂停恢复，避免操作即将被替换的媒体。 */
    fun requestPlayDuringLaunch(): Boolean {
        val state = _uiState.value
        if (state.isExitingPlayback) return false
        val launch = state.mediaLaunch
        if (launch != null) {
            if (!launch.autoPlay) _uiState.update { it.copy(mediaLaunch = launch.copy(autoPlay = true)) }
            return true
        }
        val recovery = pendingRecovery ?: return false
        recovery.autoPlay = true
        return true
    }

    /**
     * 恢复当前条目的播放会话（长时间暂停息屏后 Service 被回收、Activity 重建清空播放器、
     * 或流/解码器失效）：保留现有列表/片源/字幕/弹幕上下文，仅重新拉取 PlaybackSession 并回到最近位置。
     */
    fun recoverPlayback(
        resumePositionMs: Long? = null,
        autoPlay: Boolean = true,
    ) {
        val state = _uiState.value
        if (state.isExitingPlayback || (autoPlay && requestPlayDuringLaunch())) return
        if (loadJob?.isActive == true || pendingRecovery != null || switchJob?.isActive == true || state.mediaLaunch != null) {
            return
        }
        val itemId = state.currentItemId.takeIf { it.isNotEmpty() } ?: loadedKey?.first ?: return
        if (resumePositionMs != null && resumePositionMs >= 0L) {
            rememberPlaybackPosition(itemId, resumePositionMs)
        }
        val effectiveStartPositionMs = resumePositionMs?.takeIf { it >= 0L }
            ?: lastKnownPositionMsFor(itemId)
            ?: resolveResumeStartPositionMs(loadedKey?.second)
        val preferredMediaSourceId = lastKnownMediaSourceIdFor(itemId)
        val capturedSwitchToken = switchToken
        autoNextJob?.cancel()
        autoNextJob = null
        val recovery = RecoveryRequest(autoPlay)
        pendingRecovery = recovery
        _uiState.update { it.copy(isLoading = true, error = null) }
        loadJob = viewModelScope.launch {
            try {
                // 严格以持久化会话为唯一真相，禁止后台注销/401 清空会话后回退复用内存旧令牌
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                val playbackSession = embyRepository.startPlayback(
                    session = session,
                    itemId = itemId,
                    mediaSourceId = preferredMediaSourceId,
                )
                if (!isActive || capturedSwitchToken != switchToken || _uiState.value.currentItemId != itemId) {
                    return@launch
                }
                lastKnownMediaSourceId = playbackSession.mediaSourceId?.takeIf { it.isNotBlank() }?.let { itemId to it }
                val launch = registerMediaLaunch(session, itemId, playbackSession, effectiveStartPositionMs, recovery.autoPlay)
                _uiState.update {
                    it.copy(
                        session = session,
                        currentItemId = itemId,
                        error = null,
                        mediaLaunch = launch,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive || capturedSwitchToken != switchToken || _uiState.value.currentItemId != itemId) {
                    return@launch
                }
                Logger.e(TAG, playbackFailureLogMessage(itemId, e))
                _uiState.update {
                    it.copy(isLoading = false, error = playbackErrorOf(itemId, e))
                }
            } finally {
                if (pendingRecovery === recovery) pendingRecovery = null
            }
        }
    }

    /** 错误卡片的「重试」：已有播放进度时原地恢复会话保进度；否则按原参数重跑 load。 */
    fun retry() {
        val state = _uiState.value
        if (state.isExitingPlayback) return
        val currentId = state.currentItemId.takeIf { it.isNotEmpty() }
        val rememberedMs = currentId?.let(::lastKnownPositionMsFor)
        if (currentId != null && state.session != null && rememberedMs != null) {
            recoverPlayback(resumePositionMs = rememberedMs, autoPlay = true)
            return
        }
        val key = loadedKey ?: return
        loadedKey = null
        load(key.first, key.second)
    }

    fun onMediaItemTransition(mediaId: String) {
        // 应用起播时已提交目标状态。只有当前实例的通知可以确认这次交接。
        if (PlayerMediaLaunch.isLaunchId(mediaId) && mediaId != currentMediaId) return
        val itemId = EmbyMediaSourceFactory.itemIdOfMediaId(mediaId)
        val state = _uiState.value
        // 同条目刷新系统媒体信息时保留选轨、错误和在途元数据。
        if (state.isExitingPlayback || state.currentItemId == itemId) return
        metadataJob?.cancel()
        switchJob?.cancel()
        danmakuController.resetForMediaChange()
        clearMediaBinding()
        _uiState.value = state.copy(
            currentItemId = itemId,
            randomQueueIndex = state.randomQueueItemIds?.indexOf(itemId) ?: 0,
            playlistSeed = state.playlistSeed?.copy(currentItemId = itemId),
            currentItemName = "",
            currentItemSubtitle = "",
            currentArtworkUrl = null,
            chapters = emptyList(),
            skipMarkers = SkipMarkers(),
            danmaku = DanmakuUiState.Disabled,
            error = null,
        )
    }

    fun consumePlaylistError() {
        _uiState.update { it.copy(playlistNoticeRes = null) }
    }

    /** UI 完成 setMediaItem 后清除指令；token 不匹配说明已有更新的启动指令，不清 */
    fun consumeMediaLaunch(token: Long) {
        if (_uiState.value.mediaLaunch?.token != token) return
        // 清除指令即移交注册项，已交给 Media3 的会话由 Service 回收。
        _uiState.update { it.copy(mediaLaunch = null) }
    }

    /** Media3 在 UI 执行启动指令失败时清除指令，避免页面永久停在 loading 且无法重试。 */
    fun onMediaLaunchError(token: Long, itemId: String, error: Throwable) {
        val launch = _uiState.value.mediaLaunch?.takeIf { it.token == token } ?: return
        // 不传 Throwable：PlaybackException 的 cause 常带完整播放 URL（含 api_key）
        Logger.e(TAG, "Failed to start media item: itemId=$itemId, error=${error.javaClass.simpleName}${playbackErrorCodeBrief(error)}")
        clearMediaBinding()
        PlaybackSessionRegistry.remove(launch.mediaId)
        _uiState.update {
            if (it.mediaLaunch?.token == token) {
                it.copy(
                    isLoading = false,
                    error = playbackErrorOf(itemId, error),
                    mediaLaunch = null,
                )
            } else {
                it
            }
        }
    }

    /** 记录用户手动选择的字幕轨（"off" 表示显式关闭） */
    fun rememberSubtitleTrack(trackId: String?) {
        subtitleChoiceTrackId = trackId
    }

    /**
     * 单个写入协程合并快速点击，只保留最新意图，不排队创建多个保存任务。
     * 失败只回滚对应版本；旧失败不能覆盖用户随后选择的新值。
     */
    fun setAutoPlayNextEnabled(value: Boolean) {
        if (!value) cancelPendingAutoNext()
        val previous = _uiState.value.autoPlayNextEnabled
        if (previous == value) return
        autoPlaySettingVersion += 1
        _uiState.update { it.copy(autoPlayNextEnabled = value) }
        if (autoPlaySettingJob?.isActive == true) return
        autoPlaySettingJob = viewModelScope.launch {
            var savedValue = previous
            do {
                val version = autoPlaySettingVersion
                val requestedValue = _uiState.value.autoPlayNextEnabled
                runCatchingCancellable {
                    settingsStore.setAutoPlayNextEnabled(requestedValue)
                    savedValue = requestedValue
                }.onFailure { e ->
                    Logger.w(TAG, "Persist auto-play-next preference failed", e)
                    if (version == autoPlaySettingVersion) {
                        _uiState.update {
                            it.copy(
                                autoPlayNextEnabled = savedValue,
                                playlistNoticeRes = R.string.player_notice_auto_play_setting_failed,
                            )
                        }
                    }
                }
            } while (version != autoPlaySettingVersion)
        }
    }

    /** 当前记忆的字幕选择；无记忆时返回 null */
    fun currentSubtitleChoice(): String? = subtitleChoiceTrackId

    /**
     * 画面比例：状态先行（渲染层立即套用），落盘失败只提示不回滚——
     * 比例是即时可视的偏好，应用已生效的观感比存储一致性对用户更重要。
     */
    fun setDisplayAspectMode(mode: DisplayAspectMode) {
        if (_uiState.value.displayAspectMode == mode) return
        _uiState.update { it.copy(displayAspectMode = mode) }
        aspectModeSettingJob?.cancel()
        aspectModeSettingJob = viewModelScope.launch {
            runCatchingCancellable { settingsStore.setDisplayAspectMode(mode) }
                .onFailure { e ->
                    Logger.w(TAG, "Persist display aspect mode failed", e)
                    _uiState.update {
                        it.copy(playlistNoticeRes = R.string.player_notice_aspect_mode_setting_failed)
                    }
                }
        }
    }

    /**
     * 退出播放页：立即取消在途加载/切集请求。
     * viewModelScope 要等 backstack entry 销毁（退出转场结束）才取消，这个窗口内
     * 晚到的 startPlayback 响应会在 PlaybackPlaylistRegistry.clear() 之后重新写入过期种子。
     */
    fun onPlayerExit() {
        val state = _uiState.value
        if (state.isExitingPlayback) return
        _uiState.value = state.copy(isExitingPlayback = true, isLoading = false, mediaLaunch = null)
        switchToken += 1
        cancelPlaybackLoad()
        switchJob?.cancel()
        metadataJob?.cancel()
        autoNextJob?.cancel()
        autoNextJob = null
        // 弹幕：取消在途请求并释放条目与布局（渲染层在离开播放页时随之销毁）
        danmakuController.resetForMediaChange()
        clearMediaBinding()
        // 未消费的启动指令：退出后不会再有 setMediaItem，未起播的注册表条目即时回收
        state.mediaLaunch?.let { PlaybackSessionRegistry.remove(it.mediaId) }
        pendingOptions = null
    }

    /** 兜底：进程内最后一个持有者销毁时，仍未起播的注册表条目不能留下 */
    override fun onCleared() {
        _uiState.value.mediaLaunch?.let { PlaybackSessionRegistry.remove(it.mediaId) }
        super.onCleared()
    }

    // region 弹幕（委托给 PlayerDanmakuController）

    fun setDanmakuEnabled(enabled: Boolean) = danmakuController.editor.setEnabled(enabled)

    fun previewDanmakuPreferences(change: DanmakuChange) = danmakuController.editor.preview(change)

    fun commitDanmakuPreferences() = danmakuController.editor.commit()

    fun addDanmakuBlockedKeyword(keyword: String) = danmakuController.editor.addBlockedKeyword(keyword)

    fun removeDanmakuBlockedKeyword(keyword: String) = danmakuController.editor.removeBlockedKeyword(keyword)

    // endregion

    private fun loadPlaybackMetadata(
        session: EmbySession,
        playbackSession: PlaybackSession,
        knownItem: BaseItem?,
        resolveSeed: Boolean,
    ) {
        metadataJob?.cancel()
        val itemId = playbackSession.itemId
        metadataJob = viewModelScope.launch {
            val needsItem = knownItem?.name.isNullOrBlank()
            val fetched = if (needsItem) loadPlaybackItem(embyRepository, session, itemId) else null
            ensureActive()
            val active = _uiState.value.session ?: return@launch
            val item = fetched ?: knownItem
            val episode = item?.takeIf { it.type == "Episode" }
            if (needsItem) {
                currentEpisode = episode
                if (item != null) updateDisplayInfo(active, item)
            }
            danmakuController.startLoad(buildDanmakuRequest(item, playbackSession, itemId))

            // 合并请求缺失时，章节补查与标题补查并行。
            if (fetched != null) {
                updateChapters(fetched.chapters)
            } else {
                launch {
                    val chapters = loadItemChapters(embyRepository, active, itemId)
                    ensureActive()
                    updateChapters(chapters)
                }
            }
            if (resolveSeed && episode != null) {
                val seed = loadEpisodePlaylist(embyRepository, active, episode)
                ensureActive()
                if (seed != null) {
                    PlaybackPlaylistRegistry.put(seed)
                    _uiState.update { it.copy(playlistSeed = seed) }
                    if (episode.name.isBlank()) seed.currentEpisode?.let { updateDisplayInfo(active, it) }
                }
            }
            if (_uiState.value.currentItemName.isBlank()) {
                loadMissingTitle(_uiState.value.session ?: return@launch, itemId)
            }
        }
    }

    private fun updateChapters(chapters: List<Chapter>) {
        _uiState.update { it.copy(chapters = chapters, skipMarkers = resolveSkipMarkers(chapters)) }
    }

    private suspend fun loadMissingTitle(session: EmbySession, itemId: String) {
        val item = runCatchingCancellable {
            embyRepository.getUserItem(session, itemId, mapOf("Fields" to DISPLAY_INFO_FIELDS))
        }.onFailure {
            Logger.w(TAG, "Display info unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return
        currentCoroutineContext().ensureActive()
        updateDisplayInfo(session, item)
    }

    private fun updateDisplayInfo(session: EmbySession, item: BaseItem) {
        val (name, subtitle) = displayInfoOf(item)
        val artwork = artworkUrlOf(session, item)
        _uiState.update {
            it.copy(
                currentItemName = name,
                currentItemSubtitle = subtitle,
                currentArtworkUrl = artwork ?: it.currentArtworkUrl,
            )
        }
    }

    private companion object {
        val nextLaunchToken = AtomicLong()
        private const val TAG = "PlayerViewModel"

        /** 季末跨季目录查询上限：超过就放弃本次连播并提示，不把片尾挂在无反馈等待上 */
        private const val AUTO_NEXT_RESOLVE_TIMEOUT_MS = 15_000L
    }
}
