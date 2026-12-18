/*
 * 创建时间：2026-06-29 00:00:00
 *
 * 首页 ViewModel：加载继续观看、全局最近添加，以及每个媒体库各自的最近添加一排，
 * 让首页既给"接着看/有什么新内容"的主信息，也给"我有哪些库"的概览。
 *
 * 缓存策略（2026-07-02 接入）：冷启动先渲染上次快照（isRefreshing=true），后台全量拉新，
 * 新数据完整取回后一次性替换并写回快照；拉新失败保留旧内容。缓存恢复的数据视为可能过期，
 * 不享受内存态"跳过重拉 views"的捷径。
 */

package com.vplay.android.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.NoOpContentCacheStore
import com.vplay.android.data.cache.PersistedHomeSnapshot
import com.vplay.android.data.cache.snapshotBelongsToSession
import com.vplay.android.data.cache.snapshotServerUrl
import com.vplay.android.data.cache.toDomainItems
import com.vplay.android.data.cache.toDomainViews
import com.vplay.android.data.cache.toPersistedItems
import com.vplay.android.data.cache.toPersistedViews
import com.vplay.android.data.home.HomeBadgeStore
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View
import com.vplay.android.domain.query.filterDisplayableLibraries
import com.vplay.android.domain.query.libraryItemsQuery
import com.vplay.android.domain.query.libraryLatestQuery
import com.vplay.android.domain.query.resumeItemsQuery
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.playback.PlaybackStateStaleness
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.max
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface LatestByViewState {
    data object Idle : LatestByViewState
    data object Loading : LatestByViewState
    data class Loaded(val items: List<BaseItem>) : LatestByViewState
    data class Error(val message: String) : LatestByViewState
}

data class HomeUiData(
    /**
     * 参与首页每库分区的媒体库，已按「最新媒体来源」筛选裁剪（空筛选=全部可展示库）。
     * 行渲染、懒加载、刷新与快照都以它为准；精选轮播来源另取自完整库列表，不受此裁剪影响。
     */
    val views: List<View>,
    val continueWatching: List<BaseItem>,
    val latestItems: List<BaseItem>,
    val featuredItems: List<BaseItem>,
    val latestByView: Map<String, LatestByViewState>,
    val newBadgeIdsByView: Map<String, Set<String>>,
    val session: EmbySession,
)

internal fun HomeUiData.resumeLead(): BaseItem? =
    continueWatching.firstOrNull { it.type == "Episode" } ?: continueWatching.firstOrNull()

internal fun HomeUiData.seriesPosterTag(seriesId: String): String? =
    (featuredItems.asSequence() + latestItems.asSequence() +
        latestByView.values.asSequence().filterIsInstance<LatestByViewState.Loaded>().flatMap { it.items })
        .firstNotNullOfOrNull { item ->
            item.imageTags["Primary"]?.takeIf { item.id == seriesId && it.isNotBlank() }
        }

private fun HomeUiData.withPoster(lead: BaseItem, tag: String): HomeUiData =
    copy(continueWatching = continueWatching.map {
        if (it.id == lead.id) it.copy(seriesPrimaryImageTag = tag) else it
    })

sealed interface HomeUiState {
    data object Loading : HomeUiState
    data class Success(
        val data: HomeUiData,
        val isRefreshing: Boolean = false,
        // 后台拉新失败的一次性提示：旧内容保留，UI 弹 Snackbar 后调 consumeRefreshError 清除
        val refreshError: String? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 refreshError
        val refreshErrorDetail: String? = null,
    ) : HomeUiState
    data class Error(val message: String, val detail: String? = null) : HomeUiState
}

class HomeViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val homeBadgeStore: HomeBadgeStore = NoOpHomeBadgeStore,
    private val contentCache: ContentCacheStore = NoOpContentCacheStore,
    private val settingsStore: SettingsStore = NoOpSettingsStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    // 播放状态脏版本：默认接进程内单例，测试注入自己的 MutableStateFlow 以免用例互相污染
    private val playbackStaleness: StateFlow<Long> = PlaybackStateStaleness.version,
) : ViewModel() {

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()
    // 底栏再点首页：先滚顶再刷新，由 Screen 消费
    private val _scrollToTopEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val scrollToTopEvents: SharedFlow<Unit> = _scrollToTopEvents.asSharedFlow()
    private var hasLoadStarted = false
    private var loadJob: Job? = null

    // 本进程内是否完成过一次网络加载：只有真网络数据才允许刷新时跳过重拉 views，
    // 缓存恢复的 views 可能过期（服务器新增/删除媒体库），必须重拉
    private var hasFreshLoad = false
    // 最近一次网络拉取的完整可展示库列表（不受来源筛选裁剪），null=本进程尚未拉取过。
    // 刷新复用它避免重复请求；不能用 data.views 代替——后者已被「最新媒体来源」裁剪，
    // 收窄后放宽会把库永久丢掉。空列表是合法结果（账号确实没有影视库），必须与"未拉取"区分
    private var lastFetchedViews: List<View>? = null
    private val renderedItemIdsByView = mutableMapOf<String, List<String>>()
    private var accountGeneration = 0
    // 上次完成 load 时使用的三处来源筛选：loadIfNeeded 据此判断设置是否已变化；null=尚未加载过
    private var loadedSourceSelections: HomeSourceSelections? = null
    // 已见过的播放脏版本：用当前值播种（不是 0/-1），冷启动与构造前已发生的打标都不会触发多余加载
    private var seenPlaybackStaleness = playbackStaleness.value
    // 刷新在途期间收到的最高版本：StateFlow 不会重复发射同一个值，必须显式补发
    private var pendingPlaybackStalenessVersion: Long? = null

    fun resetForAccount() {
        loadJob?.cancel()
        accountGeneration += 1
        hasLoadStarted = false
        hasFreshLoad = false
        lastFetchedViews = null
        renderedItemIdsByView.clear()
        loadedSourceSelections = null
        // 切号本身就要整页重拉，旧脏版本不再补一次刷新
        seenPlaybackStaleness = playbackStaleness.value
        pendingPlaybackStalenessVersion = null
        _uiState.value = HomeUiState.Loading
    }

    fun updateCurrentSession(session: EmbySession) {
        val state = _uiState.value
        if (state is HomeUiState.Success) {
            if (state.data.session.userId == session.userId) {
                _uiState.value = state.copy(data = state.data.copy(session = session))
            }
            return
        }
        // 非 Success（Error/Loading）时不能在保存后什么都不做：用户编辑当前账户点保存，
        // 期望的就是重新认证后真重试一次。已有内容的 Success 仍走上面的低成本替换
        resetForAccount()
        load()
    }

    fun loadIfNeeded() {
        val currentState = _uiState.value
        if (currentState is HomeUiState.Success) {
            // 已有内容时仍要核对三处来源筛选：用户可能刚在设置页改过再切回首页。
            // 变化则走 load() 的缓存优先刷新（旧内容保留、顶部转刷新态），兑现
            // "设置切换后下次回到首页生效"的文档承诺；未变化则零网络开销直接返回
            viewModelScope.launch {
                val selections = runCatchingCancellable { readHomeSourceSelections() }
                    .getOrNull() ?: return@launch
                if (loadedSourceSelections != null && selections != loadedSourceSelections) {
                    load(refreshViews = false)
                }
            }
            return
        }
        if (currentState is HomeUiState.Loading && hasLoadStarted) return
        load()
    }

    /**
     * 订阅播放脏版本：只在首页可交互期间被收集（HomeScreen 用 LaunchedEffect(viewModel) 承载，
     * 进详情/播放页时首页组合被销毁，订阅随之停止），因此不存在后台轮询或热更新。
     */
    suspend fun watchPlaybackStaleness() {
        playbackStaleness.collect { version -> onPlaybackStaleness(version) }
    }

    /**
     * 版本只前进才刷一次；重复投递与旧版本被 seen 去重，连播产生的多次打标也归并成一次。
     *
     * 刷新在途时保存最高版本，当前 load 完成后再补一次；不能依赖 StateFlow 重放，
     * 因为同一个版本不会重复发射。
     */
    internal fun onPlaybackStaleness(version: Long) {
        if (version <= seenPlaybackStaleness) return
        if (isReloadInFlight()) {
            pendingPlaybackStalenessVersion = maxOf(pendingPlaybackStalenessVersion ?: version, version)
            return
        }
        seenPlaybackStaleness = version
        // 用 load() 而不是 loadIfNeeded()：后者的 Success 短路正是"看完回来卡片还是旧的"的成因。
        // load() 的 Success 分支保留旧内容并置 isRefreshing，滚动位置不动，也不发滚顶事件。
        load(refreshViews = false)
    }

    private fun isReloadInFlight(): Boolean = loadJob?.isActive == true

    private fun drainPendingPlaybackStaleness() {
        val pendingVersion = pendingPlaybackStalenessVersion ?: return
        pendingPlaybackStalenessVersion = null
        if (pendingVersion <= seenPlaybackStaleness) return
        seenPlaybackStaleness = pendingVersion
        load(refreshViews = false)
    }

    fun refreshFromBottomTab() {
        // 已在首页时再点底栏：通知 UI 滚到顶部，并触发刷新
        _scrollToTopEvents.tryEmit(Unit)
        when (val currentState = _uiState.value) {
            HomeUiState.Loading -> if (!hasLoadStarted) load()
            is HomeUiState.Success -> if (!currentState.isRefreshing) load()
            is HomeUiState.Error -> load()
        }
    }

    fun load(refreshViews: Boolean = true) {
        if (isReloadInFlight()) return
        hasLoadStarted = true
        val generation = accountGeneration
        val currentLoadJob = viewModelScope.launch {
            var previousSuccess = _uiState.value as? HomeUiState.Success
            try {
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                val persistedBadges = homeBadgeStore.loadActiveBadges(clock())
                // 三处来源筛选要在缓存恢复前读到：冷启动首帧就得按「最新媒体来源」裁掉未选中的行
                val sourceSelections = readHomeSourceSelections()
                loadedSourceSelections = sourceSelections

                // 冷启动（无内存态）先上缓存旧内容：页面立即可交互，顶部保持刷新态
                if (previousSuccess == null) {
                    val restored = restoreFromCache(session, persistedBadges, sourceSelections.latestMediaViewIds)
                    if (restored != null) {
                        previousSuccess = restored
                        _uiState.value = restored
                    } else {
                        _uiState.value = HomeUiState.Loading
                    }
                } else {
                    _uiState.value = previousSuccess.copy(isRefreshing = true, refreshError = null)
                }

                // allViews=完整可展示库（精选来源与继续观看按库筛选都基于它）；
                // views=参与首页每库分区的库，受「最新媒体来源」裁剪，未选中的库不请求也不渲染
                val fetchedViews = lastFetchedViews
                val allViews = if (!refreshViews && hasFreshLoad && fetchedViews != null) {
                    fetchedViews
                } else {
                    embyRepository.getUserViews(session).filterDisplayableLibraries()
                        .also { lastFetchedViews = it }
                }
                val views = resolveSourceViews(allViews, sourceSelections.latestMediaViewIds)
                val featuredSourceViews = resolveSourceViews(allViews, sourceSelections.featuredViewIds)
                // 退出参与集合的库丢掉 NEW 基线：否则重新勾选时它的整排海报会被判成"新内容"全标 NEW
                renderedItemIdsByView.keys.retainAll(views.mapTo(mutableSetOf()) { it.id })

                // 与最新 views 对齐：缓存/上一轮缺失的分区补 Idle，保证新库的懒加载能触发
                val previousLatestByView = previousSuccess?.data?.latestByView ?: emptyMap()
                val baseLatestByView = views.associate { view ->
                    view.id to (previousLatestByView[view.id] ?: LatestByViewState.Idle)
                }
                val nextBadgeIdsByView = views.associate { view ->
                    view.id to (persistedBadges[view.id] ?: emptySet())
                }.toMutableMap()

                // 首页首屏数据并发拉取；继续观看只消费 Resume 条目，收窄来源时每库一次并行请求
                val (resumeItems, latestItems, featuredItems, latestByView) = coroutineScope {
                    val resumeItemsDeferred = async {
                        loadResumeItems(session, allViews, sourceSelections.continueWatchingViewIds)
                    }
                    val latestItemsDeferred = async {
                        embyRepository.getLatestItems(
                            session = session,
                            query = mapOf(
                                "Limit" to 20,
                                "Recursive" to true,
                                "MediaTypes" to "Video",
                                "IncludeItemTypes" to "Movie,Series",
                                "EnableUserData" to true,
                                "Fields" to "Overview,RunTimeTicks,ProductionYear,UserData,SeriesName,ParentIndexNumber,IndexNumber,DateCreated,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentBackdropItemId",
                            ),
                        )
                    }
                    val featuredItemsDeferred = async {
                        loadFeaturedItems(session, featuredSourceViews)
                    }
                    val latestByViewDeferred = async {
                        refreshLoadedLatestSections(
                            session = session,
                            views = views,
                            latestByView = baseLatestByView,
                            newBadgeIdsByView = nextBadgeIdsByView,
                        )
                    }
                    HomeLoadResult(
                        resumeItemsDeferred.await(),
                        latestItemsDeferred.await(),
                        featuredItemsDeferred.await(),
                        latestByViewDeferred.await(),
                    )
                }

                val continueWatching = buildContinueWatchingItems(resumeItems)

                val freshData = HomeUiData(
                    views = views,
                    continueWatching = continueWatching,
                    latestItems = enrichSeriesPlaybackFromContinueWatching(latestItems, continueWatching),
                    featuredItems = enrichSeriesPlaybackFromContinueWatching(featuredItems, continueWatching),
                    latestByView = latestByView.mapValues { (_, state) ->
                        if (state is LatestByViewState.Loaded) {
                            LatestByViewState.Loaded(
                                enrichSeriesPlaybackFromContinueWatching(state.items, continueWatching),
                            )
                        } else {
                            state
                        }
                    },
                    newBadgeIdsByView = nextBadgeIdsByView,
                    session = session,
                )
                if (generation != accountGeneration) {
                    return@launch
                }
                val lead = freshData.resumeLead()
                val cached = previousSuccess?.data?.takeIf { it.session == session }?.resumeLead()
                val ready = if (lead?.seriesId != null && lead.seriesPrimaryImageTag.isNullOrBlank()) {
                    val tag = freshData.seriesPosterTag(lead.seriesId)
                        ?: cached?.takeIf { it.seriesId == lead.seriesId }?.seriesPrimaryImageTag
                    if (tag.isNullOrBlank()) freshData else freshData.withPoster(lead, tag)
                } else freshData
                _uiState.value = HomeUiState.Success(ready)
                hasFreshLoad = true
                persistSnapshot(ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != accountGeneration) {
                    return@launch
                }
                // 异常原文只进日志：UI 上是中文文案
                Logger.w(TAG, "Load home failed", e)
                // 保留旧内容 + 一次性失败提示；无旧内容才整屏 Error
                _uiState.value = previousSuccess?.copy(
                    isRefreshing = false,
                    refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已展示缓存内容"),
                    refreshErrorDetail = errorDetail(e),
                )
                    ?: HomeUiState.Error(
                        message = userFacingErrorMessage(e, fallback = "加载失败，请重试"),
                        detail = errorDetail(e),
                    )
            }
        }
        loadJob = currentLoadJob
        currentLoadJob.invokeOnCompletion {
            viewModelScope.launch {
                if (loadJob === currentLoadJob) {
                    drainPendingPlaybackStaleness()
                }
            }
        }
    }

    /** UI 展示完刷新失败提示后清除，避免配置变更重放 Snackbar */
    fun consumeRefreshError() {
        val currentState = _uiState.value as? HomeUiState.Success ?: return
        if (currentState.refreshError != null) {
            _uiState.value = currentState.copy(refreshError = null, refreshErrorDetail = null)
        }
    }

    /** 仅手机主位需要整剧海报，补图不阻塞首页或影响当前账号之外的快照。 */
    internal suspend fun loadLeadPoster() {
        val state = _uiState.value as? HomeUiState.Success ?: return
        val lead = state.data.resumeLead() ?: return
        if (state.isRefreshing || lead.type != "Episode" || !lead.seriesPrimaryImageTag.isNullOrBlank()) return
        val seriesId = lead.seriesId?.takeIf { it.isNotBlank() } ?: return
        val generation = accountGeneration
        val tag = state.data.seriesPosterTag(seriesId) ?: runCatchingCancellable {
            embyRepository.getUserItem(
                session = state.data.session,
                itemId = seriesId,
                query = mapOf("Fields" to "ImageTags", "EnableImageTypes" to "Primary"),
            )?.takeIf { it.id == seriesId }?.imageTags?.get("Primary")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val latest = _uiState.value as? HomeUiState.Success ?: return
        if (generation != accountGeneration || latest.isRefreshing || latest.data.session != state.data.session ||
            latest.data.resumeLead() != lead
        ) return
        val next = latest.data.withPoster(lead, tag)
        _uiState.value = latest.copy(data = next)
        persistSnapshot(next)
    }

    fun loadLatestForView(viewId: String) {
        val currentState = _uiState.value as? HomeUiState.Success ?: return
        val generation = accountGeneration
        val currentPreviewState = currentState.data.latestByView[viewId]
        if (currentPreviewState is LatestByViewState.Loading || currentPreviewState is LatestByViewState.Loaded) {
            return
        }
        val view = currentState.data.views.firstOrNull { it.id == viewId } ?: return
        _uiState.value = currentState.copy(
            data = currentState.data.copy(
                latestByView = currentState.data.latestByView + (viewId to LatestByViewState.Loading),
            ),
        )

        viewModelScope.launch {
            val loadedState = runCatchingCancellable {
                val items = embyRepository.getLatestItems(
                    session = currentState.data.session,
                    query = libraryLatestQuery(view.collectionType, view.id, 8),
                )
                LatestByViewState.Loaded(items)
            }.getOrElse { e ->
                Logger.w(TAG, "Load latest section failed: viewId=$viewId", e)
                LatestByViewState.Error(userFacingErrorMessage(e, fallback = "加载失败"))
            }
            val latestState = _uiState.value as? HomeUiState.Success ?: return@launch
            if (generation != accountGeneration) {
                return@launch
            }
            if (latestState.data.views.any { it.id == viewId }) {
                val nextBadgeIds = if (loadedState is LatestByViewState.Loaded) {
                    resolveNewBadgeIds(
                        viewId = viewId,
                        items = loadedState.items,
                        existingBadges = latestState.data.newBadgeIdsByView[viewId].orEmpty(),
                    )
                } else {
                    latestState.data.newBadgeIdsByView[viewId].orEmpty()
                }
                val nextData = latestState.data.copy(
                    latestByView = latestState.data.latestByView + (
                        viewId to if (loadedState is LatestByViewState.Loaded) {
                            LatestByViewState.Loaded(
                                enrichSeriesPlaybackFromContinueWatching(
                                    loadedState.items,
                                    latestState.data.continueWatching,
                                ),
                            )
                        } else {
                            loadedState
                        }
                        ),
                    newBadgeIdsByView = latestState.data.newBadgeIdsByView + (viewId to nextBadgeIds),
                )
                _uiState.value = latestState.copy(data = nextData)
                // 懒加载的分区数据也进快照，冷启动时该分区能直接展示
                if (loadedState is LatestByViewState.Loaded) {
                    persistSnapshot(nextData)
                }
            }
        }
    }

    // region 缓存快照

    private suspend fun restoreFromCache(
        session: EmbySession,
        persistedBadges: Map<String, Set<String>>,
        latestMediaViewIds: List<String>,
    ): HomeUiState.Success? {
        val snapshot = contentCache.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer())
            ?: return null
        // 跨账号快照弃用：登出清缓存与懒加载写入存在竞态，残留快照不得渲染给新账号
        if (!snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) || snapshot.views.isEmpty()) {
            return null
        }
        val allCachedViews = snapshot.views.toDomainViews().filterDisplayableLibraries()
        // 快照只含上次参与的库。与本次选择无交集时，等待服务端返回所选媒体库。
        val selectedIds = latestMediaViewIds.toSet()
        val views = allCachedViews.filter { selectedIds.isEmpty() || it.id in selectedIds }
        if (views.isEmpty()) {
            return null
        }
        val cachedContinueWatching = buildContinueWatchingItems(snapshot.continueWatching.toDomainItems())
        val data = HomeUiData(
            views = views,
            // Resume 包含服务端选定的零进度下一集；缓存与网络沿用相同的条目身份和顺序。
            continueWatching = cachedContinueWatching,
            latestItems = enrichSeriesPlaybackFromContinueWatching(
                snapshot.latestItems.toDomainItems(),
                cachedContinueWatching,
            ),
            featuredItems = enrichSeriesPlaybackFromContinueWatching(
                snapshot.featuredItems.toDomainItems(),
                cachedContinueWatching,
            ),
            latestByView = views.associate { view ->
                val cachedItems = snapshot.latestByView[view.id]
                view.id to if (cachedItems != null) {
                    LatestByViewState.Loaded(
                        enrichSeriesPlaybackFromContinueWatching(
                            cachedItems.toDomainItems(),
                            cachedContinueWatching,
                        ),
                    )
                } else {
                    LatestByViewState.Idle
                }
            },
            newBadgeIdsByView = views.associate { view ->
                view.id to (persistedBadges[view.id] ?: emptySet())
            },
            session = session,
        )
        return HomeUiState.Success(data, isRefreshing = true)
    }

    /**
     * 快照写盘失败只降级为"下次无缓存"，不能把已成功的页面状态改判为失败，
     * 与播放上报同属 fire-and-forget 类容错。
     */
    private suspend fun persistSnapshot(data: HomeUiData) {
        runCatchingCancellable {
            val snapshot = PersistedHomeSnapshot(
                userId = data.session.userId,
                serverUrl = snapshotServerUrl(data.session),
                views = data.views.toPersistedViews(),
                continueWatching = data.continueWatching.toPersistedItems(),
                latestItems = data.latestItems.toPersistedItems(),
                featuredItems = data.featuredItems.toPersistedItems(),
                latestByView = data.latestByView.mapNotNull { (viewId, state) ->
                    (state as? LatestByViewState.Loaded)?.let { viewId to it.items.toPersistedItems() }
                }.toMap(),
            )
            contentCache.put(ContentCacheKeys.HOME_SNAPSHOT, snapshot, PersistedHomeSnapshot.serializer())
        }.onFailure { e ->
            Logger.w(TAG, "Persist home snapshot failed", e)
        }
    }

    // endregion

    private suspend fun refreshLoadedLatestSections(
        session: EmbySession,
        views: List<View>,
        latestByView: Map<String, LatestByViewState>,
        newBadgeIdsByView: MutableMap<String, Set<String>>,
    ): Map<String, LatestByViewState> = coroutineScope {
        // 只并行拉网；徽章与 renderedItemIds 写回串行，避免并发改共享状态
        data class SectionFetch(
            val viewId: String,
            val previous: LatestByViewState,
            val items: List<BaseItem>?,
        )
        val fetches = views.mapNotNull { view ->
            val previous = latestByView[view.id]
            if (previous !is LatestByViewState.Loaded && previous !is LatestByViewState.Error) {
                return@mapNotNull null
            }
            async {
                val items = runCatchingCancellable {
                    embyRepository.getLatestItems(
                        session = session,
                        query = libraryLatestQuery(view.collectionType, view.id, 8),
                    )
                }.onFailure { e ->
                    // 单库刷新失败保留旧数据继续展示，但必须留痕，否则该库"永远是旧内容"无法排查
                    Logger.w(TAG, "Refresh latest section failed: viewId=${view.id}", e)
                }.getOrNull()
                SectionFetch(view.id, previous, items)
            }
        }.map { it.await() }

        val nextLatestByView = latestByView.toMutableMap()
        for (fetch in fetches) {
            val loadedState = if (fetch.items != null) {
                val nextBadgeIds = resolveNewBadgeIds(
                    viewId = fetch.viewId,
                    items = fetch.items,
                    existingBadges = newBadgeIdsByView[fetch.viewId].orEmpty(),
                )
                newBadgeIdsByView[fetch.viewId] = nextBadgeIds
                LatestByViewState.Loaded(fetch.items)
            } else {
                fetch.previous
            }
            nextLatestByView[fetch.viewId] = loadedState
        }
        nextLatestByView
    }

    private suspend fun loadFeaturedItems(session: EmbySession, views: List<View>): List<BaseItem> =
        coroutineScope {
            if (views.isEmpty()) return@coroutineScope emptyList()
            // 每个库独立取候选，并行避免 N 个库串行打满开屏等待
            val pages = views.map { view ->
                async {
                    getFeaturedItemsPage(session, view, randomSort = true)
                        ?: getFeaturedItemsPage(session, view, randomSort = false)
                }
            }.mapNotNull { it.await()?.items }
            shuffleFeaturedCandidates(pages.flatten())
        }

    /** 空列表=全部库；非空=仅所选库（过滤后为空回退全部，兜住库被删除的陈旧选择） */
    private fun resolveSourceViews(views: List<View>, sourceViewIds: List<String>): List<View> {
        if (sourceViewIds.isEmpty()) return views
        val idSet = sourceViewIds.toSet()
        return views.filter { it.id in idSet }.ifEmpty { views }
    }

    private suspend fun readHomeSourceSelections(): HomeSourceSelections = HomeSourceSelections(
        featuredViewIds = settingsStore.featuredSourceViewIds(),
        continueWatchingViewIds = settingsStore.continueWatchingViewIds(),
        latestMediaViewIds = settingsStore.latestMediaViewIds(),
    )

    /**
     * 继续观看按来源取数：全选（或筛选恰好覆盖全部库）保持一次无 ParentId 请求，与历史行为一致；
     * 收窄时每个选中库各一次带 ParentId 的并行请求。单库失败丢该页并留痕，全部失败向上抛，
     * 由 load() 统一走"保留旧内容 + 一次性提示"。
     */
    private suspend fun loadResumeItems(
        session: EmbySession,
        allViews: List<View>,
        sourceViewIds: List<String>,
    ): List<BaseItem> {
        val selectedViews = resolveSourceViews(allViews, sourceViewIds)
        if (sourceViewIds.isEmpty() || selectedViews.size == allViews.size) {
            return embyRepository.getResumeItems(session, resumeItemsQuery())
        }
        val pages = coroutineScope {
            selectedViews.map { view ->
                async {
                    runCatchingCancellable {
                        embyRepository.getResumeItems(session, resumeItemsQuery(parentId = view.id))
                    }.onFailure { e ->
                        Logger.w(TAG, "Load resume items for library failed: viewId=${view.id}", e)
                    }.getOrNull()
                }
            }.map { it.await() }
        }
        val succeeded = pages.filterNotNull()
        if (succeeded.isEmpty()) {
            // 一个库都没回来时不能静默显示空续看排：让上层走 refreshError 路径提示一次
            throw IllegalStateException("继续观看加载失败，请重试")
        }
        return if (succeeded.size == 1) succeeded.first() else mergeResumeItems(succeeded)
    }

    private suspend fun getFeaturedItemsPage(
        session: EmbySession,
        view: View,
        randomSort: Boolean,
    ): ItemsPage<BaseItem>? {
        return runCatchingCancellable {
            val query = libraryItemsQuery(
                collectionType = view.collectionType,
                parentId = view.id,
                limit = FEATURED_SOURCE_LIMIT_PER_VIEW,
            ).toMutableMap()
            query["Fields"] = FEATURED_FIELDS
            if (randomSort) {
                query["SortBy"] = "Random"
                query.remove("SortOrder")
            }
            embyRepository.getUserItems(session, query)
        }.getOrNull()
    }

    private suspend fun resolveNewBadgeIds(
        viewId: String,
        items: List<BaseItem>,
        existingBadges: Set<String>,
    ): Set<String> {
        val currentIds = items.map { it.id }.distinct()
        val currentIdSet = currentIds.toSet()
        val previousIds = renderedItemIdsByView[viewId]
        renderedItemIdsByView[viewId] = currentIds
        if (previousIds == null) {
            val visibleBadges = existingBadges.intersect(currentIdSet)
            if (visibleBadges != existingBadges) {
                homeBadgeStore.replaceBadges(viewId, visibleBadges, clock())
            }
            return visibleBadges
        }
        val newBadgeIds = currentIds
            .filterNot { previousIds.contains(it) }
            .toSet()
        homeBadgeStore.replaceBadges(viewId, newBadgeIds, clock())
        return newBadgeIds
    }

    private companion object {
        private const val TAG = "HomeViewModel"
    }
}

private data class HomeLoadResult(
    val resumeItems: List<BaseItem>,
    val latestItems: List<BaseItem>,
    val featuredItems: List<BaseItem>,
    val latestByView: Map<String, LatestByViewState>,
)

/** 首页三处来源筛选的读取快照：loadIfNeeded 靠 data class 相等性一次比对三项设置 */
private data class HomeSourceSelections(
    val featuredViewIds: List<String>,
    val continueWatchingViewIds: List<String>,
    val latestMediaViewIds: List<String>,
)

private object NoOpHomeBadgeStore : HomeBadgeStore {
    override suspend fun loadActiveBadges(nowMillis: Long): Map<String, Set<String>> = emptyMap()

    override suspend fun replaceBadges(viewId: String, itemIds: Set<String>, nowMillis: Long) = Unit
}

/**
 * 继续观看条目身份：按 Emby itemId 区分。
 * 同剧集/同电影的不同版本是不同条目，不得按季集号或片名合并。
 */
internal fun continueWatchingDedupeKey(item: BaseItem): String = "id:${item.id}"

internal fun buildContinueWatchingItems(
    resumeItems: List<BaseItem>,
    limit: Int = 20,
): List<BaseItem> =
    // 保留 Items/Resume 返回的零进度下一集。
    resumeItems.asSequence().distinctBy(::continueWatchingDedupeKey).take(limit).toList()

/**
 * 多库续看合并顺序：按 UserData.LastPlayedDate 降序，稳定排序保证同时间戳保留各库页内服务端顺序，
 * 缺失或无法解析的条目垫底。展示顺序不得依赖库顺序或响应到达顺序。
 */
internal fun mergeResumeItems(pages: List<List<BaseItem>>): List<BaseItem> =
    pages.flatten().sortedByDescending { resumeLastPlayedEpochMillis(it) ?: Long.MIN_VALUE }

/** Emby 的 LastPlayedDate 为 ISO 8601；无偏移的历史值按 UTC 解释，解析失败返回 null */
internal fun resumeLastPlayedEpochMillis(item: BaseItem): Long? {
    val raw = item.userData?.lastPlayedDate?.trim().orEmpty()
    if (raw.isEmpty()) return null
    return runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .recoverCatching { LocalDateTime.parse(raw).atOffset(ZoneOffset.UTC).toInstant().toEpochMilli() }
        .getOrNull()
}

private fun shuffleFeaturedCandidates(items: List<BaseItem>): List<BaseItem> {
    val candidates = items
        .asSequence()
        .filter { it.type == "Movie" || it.type == "Series" }
        .filter(::hasFeaturedArtwork)
        .distinctBy { it.id }
        .toMutableList()
    for (index in candidates.lastIndex downTo 1) {
        val swapIndex = Random.nextInt(index + 1)
        val current = candidates[index]
        candidates[index] = candidates[swapIndex]
        candidates[swapIndex] = current
    }
    return candidates.take(FEATURED_CANDIDATE_LIMIT)
}

private fun hasFeaturedArtwork(item: BaseItem): Boolean {
    return item.backdropImageTags.isNotEmpty() ||
        item.imageTags["Thumb"] != null ||
        item.imageTags["Primary"] != null
}

/**
 * 当某部剧集只有正在观看的单集（如第 1 集看到 12%，尚无完整播完的单集）时，
 * Emby 的 Series.UserData.PlayedPercentage 可能为空/0；用继续观看中的单集进度回填到对应剧集海报，
 * 避免用户必须点进剧集详情才能确认该剧是否已开始播放。
 */
internal fun enrichSeriesPlaybackFromContinueWatching(
    items: List<BaseItem>,
    continueWatching: List<BaseItem>,
): List<BaseItem> {
    if (items.isEmpty() || continueWatching.isEmpty()) return items
    val progressBySeriesId = mutableMapOf<String, Double>()
    val progressBySeriesName = mutableMapOf<String, Double>()
    for (resumeItem in continueWatching) {
        if (!resumeItem.type.equals("Episode", ignoreCase = true)) continue
        if (resumeItem.userData?.played == true) continue
        val pct = resolveEpisodeResumePercent(resumeItem)
        resumeItem.seriesId?.takeIf { it.isNotBlank() }?.let { seriesId ->
            progressBySeriesId[seriesId] = max(progressBySeriesId[seriesId] ?: 0.0, pct)
        }
        resumeItem.seriesName?.takeIf { it.isNotBlank() }?.let { seriesName ->
            progressBySeriesName[seriesName] = max(progressBySeriesName[seriesName] ?: 0.0, pct)
        }
    }
    if (progressBySeriesId.isEmpty() && progressBySeriesName.isEmpty()) return items
    return items.map { item ->
        if (!item.type.equals("Series", ignoreCase = true)) return@map item
        val userData = item.userData
        if (userData?.played == true || (userData?.playedPercentage ?: 0.0) > 0.0) {
            return@map item
        }
        val resumablePct = progressBySeriesId[item.id]
            ?: item.name.takeIf { it.isNotBlank() }?.let { progressBySeriesName[it] }
            ?: return@map item
        item.copy(
            userData = (userData ?: UserItemData()).copy(
                playedPercentage = resumablePct,
            ),
        )
    }
}

private fun resolveEpisodeResumePercent(episode: BaseItem): Double {
    val userData = episode.userData ?: return 1.0
    val pct = userData.playedPercentage
    if (pct != null && pct > 0.0) {
        return pct.coerceIn(1.0, 100.0)
    }
    val ticks = userData.playbackPositionTicks
    val duration = episode.runTimeTicks
    if (ticks > 0L && duration != null && duration > 0L) {
        return ((ticks.toDouble() / duration.toDouble()) * 100.0).coerceIn(1.0, 100.0)
    }
    return 1.0
}

private const val FEATURED_CANDIDATE_LIMIT = 8
private const val FEATURED_SOURCE_LIMIT_PER_VIEW = 12
private const val FEATURED_FIELDS =
    "Overview,Genres,PrimaryImageAspectRatio,SortName,ParentId,ProductionYear,RunTimeTicks," +
        "CommunityRating,OfficialRating,Studios,UserData,ImageTags,BackdropImageTags," +
        "ParentBackdropImageTags,ParentBackdropItemId"
