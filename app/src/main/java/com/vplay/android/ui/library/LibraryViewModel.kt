/*
 * 创建时间：2026-06-24 20:00:00
 *
 * 媒体库屏幕 ViewModel：管理媒体库根页（库列表）与库内页（媒体项网格）的加载状态。
 *
 * 状态机：Loading → Success（selectedView 为 null 是根页，非 null 是库内页）/ Error。
 *
 * 缓存策略（2026-07-02 接入）：
 * - 根页冷启动先渲染缓存的库列表（isRefreshing=true），后台拉新替换并写回快照
 * - 进入某库先渲染该库第一页快照，后台拉新第一页整体替换；翻页数据不落盘
 * - 拉新失败保留当前内容并复位刷新态，不整屏跳 Error
 */

package com.vplay.android.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.NoOpContentCacheStore
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.librarySortAccountKey
import com.vplay.android.data.cache.PersistedLibraryPage
import com.vplay.android.data.cache.PersistedLibraryViews
import com.vplay.android.data.cache.snapshotBelongsToSession
import com.vplay.android.data.cache.snapshotServerUrl
import com.vplay.android.data.cache.toDomainItems
import com.vplay.android.data.cache.toDomainViews
import com.vplay.android.data.cache.toPersistedItems
import com.vplay.android.data.cache.toPersistedViews
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.RandomPlaybackQueueSeed
import com.vplay.android.domain.model.View
import com.vplay.android.domain.query.filterDisplayableLibraries
import com.vplay.android.domain.query.libraryItemsByIdsQuery
import com.vplay.android.domain.query.libraryItemsQuery
import com.vplay.android.domain.query.libraryPlayableIndexQuery
import com.vplay.android.domain.query.libraryRandomIndexQuery
import com.vplay.android.domain.random.FisherYatesPermutationEngine
import com.vplay.android.domain.random.RandomPermutationEngine
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.playback.RandomPlaybackQueueRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

enum class LibrarySortMode(val label: String) {
    NAME("名称"),
    RECENT("最近添加"),
    RANDOM("随机"),
    YEAR("年份"),
    RATING("评分"),
    ;

    /** 该模式第一次选中时的默认方向：名称默认升序、其余最新/最高在前 */
    val defaultDirection: LibrarySortDirection
        get() = if (this == NAME) LibrarySortDirection.ASCENDING else LibrarySortDirection.DESCENDING

    /** 只有具体排序字段支持正/倒序切换；随机无方向语义 */
    val supportsDirection: Boolean
        get() = this != RANDOM

    companion object {
        /** 存储恢复入口：未知名字（旧版本 ALL 被移除、脏数据）回退默认名称排序 */
        fun fromName(name: String?): LibrarySortMode =
            entries.firstOrNull { it.name == name } ?: NAME

        private const val DIRECTION_SEPARATOR = ':'

        /** 持久化编码："YEAR:ASC"；方向落盘让恢复后仍停在用户上次的方向 */
        fun encodeWithDirection(mode: LibrarySortMode, direction: LibrarySortDirection): String =
            "${mode.name}$DIRECTION_SEPARATOR${direction.name}"

        /**
         * 解析存储串为 模式+方向：
         * - 无方向后缀（旧版本数据）→ 该模式默认方向，兼容不迁移
         * - 模式未知（如历史 ALL）→ NAME + NAME.defaultDirection（名称升序）
         */
        fun fromStored(raw: String?): Pair<LibrarySortMode, LibrarySortDirection> {
            if (raw.isNullOrBlank()) return NAME to NAME.defaultDirection
            val modePart = raw.substringBefore(DIRECTION_SEPARATOR)
            val directionPart = raw.substringAfter(DIRECTION_SEPARATOR, missingDelimiterValue = "")
            val mode = entries.firstOrNull { it.name == modePart } ?: return NAME to NAME.defaultDirection
            val direction = when {
                !mode.supportsDirection -> mode.defaultDirection
                directionPart == LibrarySortDirection.ASCENDING.name -> LibrarySortDirection.ASCENDING
                directionPart == LibrarySortDirection.DESCENDING.name -> LibrarySortDirection.DESCENDING
                else -> mode.defaultDirection
            }
            return mode to direction
        }
    }
}

enum class LibrarySortDirection(val label: String) {
    ASCENDING("升序"),
    DESCENDING("倒序"),
    ;

    fun flipped(): LibrarySortDirection =
        if (this == ASCENDING) DESCENDING else ASCENDING
}

sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data class Success(
        val views: List<View>,
        val selectedView: View?,
        val items: List<BaseItem>,
        val session: EmbySession,
        /** null = 正在从持久层恢复（切库窗口），UI 菜单不标高亮任何模式 */
        val sortMode: LibrarySortMode? = LibrarySortMode.NAME,
        /** 仅 supportsDirection 的模式有意义；默认与 NAME 对齐为升序 */
        val sortDirection: LibrarySortDirection = LibrarySortDirection.ASCENDING,
        // 排序变化的一次性提示：切模式/翻方向后 UI 弹 Snackbar 后调 consumeSortChanged 清除
        val sortChanged: String? = null,
        // 随机排序会话：seed + 候选 ID 快照。seed 为空时下一次 RANDOM 分页会重新生成；
        // 候选属于当前库，切换库/返回根页时清空重建
        val randomSeed: Long? = null,
        val randomCandidateIds: List<String> = emptyList(),
        val isItemsLoading: Boolean = false,
        val isRefreshing: Boolean = false,
        val totalRecordCount: Int = 0,
        val nextStartIndex: Int = 0,
        val hasMoreItems: Boolean = false,
        val isLoadingMore: Boolean = false,
        // 后台拉新失败的一次性提示：旧内容保留，UI 弹 Snackbar 后调 consumeRefreshError 清除
        val refreshError: String? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 refreshError
        val refreshErrorDetail: String? = null,
        val isShuffleLoading: Boolean = false,
    ) : LibraryUiState
    data class Error(
        val message: String,
        val detail: String? = null,
    ) : LibraryUiState
}

class LibraryViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val contentCache: ContentCacheStore = NoOpContentCacheStore,
    private val randomEngine: RandomPermutationEngine = FisherYatesPermutationEngine(),
    private val settingsStore: SettingsStore = NoOpSettingsStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()
    private var itemsLoadJob: Job? = null
    private var refreshViewsJob: Job? = null
    private var shufflePlayJob: Job? = null
    private var shuffleGeneration = 0L
    private var hasLoadStarted = false
    private var pendingViewId: String? = null
    private var lastExternalRouteKey: String? = null
    private var lastExternalViewId: String? = null
    private var itemsRequestGeneration = 0L

    init {
        loadIfNeeded()
    }

    // tab 切换导致 ViewModel 重建时，若已成功加载过 views 则跳过，避免重复全屏 loading
    fun loadIfNeeded() {
        val currentState = _uiState.value
        if (currentState is LibraryUiState.Success) return
        if (currentState is LibraryUiState.Loading && hasLoadStarted) return
        load()
    }

    fun load() {
        hasLoadStarted = true
        viewModelScope.launch {
            val previousSuccess = _uiState.value as? LibraryUiState.Success
            if (previousSuccess != null) {
                // 内存态回到本屏：只刷新 session 与复位加载标志，不重复拉取
                runCatchingCancellable {
                    val session = sessionRepository.loadSession()
                        ?: throw IllegalStateException("未登录，请先登录")
                    _uiState.value = previousSuccess.copy(
                        session = session,
                        isItemsLoading = false,
                        isRefreshing = false,
                        isLoadingMore = false,
                    )
                    pendingViewId?.let { viewId ->
                        pendingViewId = null
                        selectView(viewId)
                    }
                }.onFailure {
                    _uiState.value = previousSuccess
                }
                return@launch
            }

            runCatchingCancellable {
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")

                // 冷启动先上缓存的库列表，页面立即可点进各库；后台拉新替换。
                // 跨账号快照弃用：残留快照不得渲染给新账号
                val cachedViews = contentCache
                    .get(ContentCacheKeys.LIBRARY_VIEWS, PersistedLibraryViews.serializer())
                    ?.takeIf { snapshot -> snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) }
                    ?.views
                    ?.toDomainViews()
                    ?.filterDisplayableLibraries()
                    .orEmpty()
                if (cachedViews.isNotEmpty()) {
                    _uiState.value = LibraryUiState.Success(
                        views = cachedViews,
                        selectedView = null,
                        items = emptyList(),
                        session = session,
                        isRefreshing = true,
                    )
                    // 缓存里没有目标库时保留 pendingViewId，等 fresh views 到达后再选：
                    // 服务器新增的库不在旧快照里，提前消费会把深链吞掉
                    pendingViewId?.let { viewId ->
                        if (cachedViews.any { it.id == viewId }) {
                            pendingViewId = null
                            selectView(viewId)
                        }
                    }
                } else {
                    _uiState.value = LibraryUiState.Loading
                }

                val views = embyRepository.getUserViews(session).filterDisplayableLibraries()
                persistViews(session, views)

                val latestState = _uiState.value as? LibraryUiState.Success
                if (latestState != null) {
                    val selectedView = latestState.selectedView?.takeIf { selected ->
                        views.any { it.id == selected.id }
                    }
                    if (latestState.selectedView != null && selectedView == null) {
                        itemsLoadJob?.cancel()
                        itemsRequestGeneration++
                    }
                    // 缓存态期间用户可能已进入某库：只替换 views，保留选中与已加载内容；
                    // 已进库时 isRefreshing 归库内页的 fetchItemsPage 管理，这里不越权复位，
                    // 否则会提前打开翻页守卫与在飞的第一页替换并发
                    _uiState.value = latestState.copy(
                        views = views,
                        selectedView = selectedView,
                        items = if (selectedView == null) emptyList() else latestState.items,
                        session = session,
                        isItemsLoading = if (selectedView == null) false else latestState.isItemsLoading,
                        totalRecordCount = if (selectedView == null) 0 else latestState.totalRecordCount,
                        nextStartIndex = if (selectedView == null) 0 else latestState.nextStartIndex,
                        hasMoreItems = if (selectedView == null) false else latestState.hasMoreItems,
                        isLoadingMore = if (selectedView == null) false else latestState.isLoadingMore,
                        isRefreshing = if (selectedView == null) false else latestState.isRefreshing,
                    )
                } else {
                    _uiState.value = LibraryUiState.Success(
                        views = views,
                        selectedView = null,
                        items = emptyList(),
                        session = session,
                    )
                }
                pendingViewId?.let { viewId ->
                    pendingViewId = null
                    if (views.any { it.id == viewId }) {
                        selectView(viewId)
                    }
                }
            }.onFailure { e ->
                val latestState = _uiState.value as? LibraryUiState.Success
                _uiState.value = latestState?.copy(
                    isRefreshing = false,
                    refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已展示缓存内容"),
                    refreshErrorDetail = errorDetail(e),
                )
                    ?: LibraryUiState.Error(
                        message = userFacingErrorMessage(e, fallback = "加载失败，请重试"),
                        detail = errorDetail(e),
                    )
            }
        }
    }

    fun selectViewWhenReady(viewId: String) {
        val currentState = _uiState.value as? LibraryUiState.Success
        if (currentState != null && currentState.views.any { it.id == viewId }) {
            pendingViewId = null
            selectView(viewId)
        } else {
            // 目标库不在当前列表（未加载完 / 缓存旧快照缺新库）：挂起等 fresh views 到达后再选
            pendingViewId = viewId
        }
    }

    fun applyExternalViewId(viewId: String?, externalRouteKey: String? = null) {
        if (externalRouteKey != null && externalRouteKey == lastExternalRouteKey && viewId == lastExternalViewId) {
            return
        }
        lastExternalRouteKey = externalRouteKey
        lastExternalViewId = viewId
        if (viewId.isNullOrBlank()) {
            clearSelectedView()
        } else {
            selectViewWhenReady(viewId)
        }
    }

    fun selectView(viewId: String) {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        val selectedView = currentState.views.firstOrNull { it.id == viewId } ?: return
        if (currentState.selectedView?.id == viewId &&
            (currentState.isItemsLoading || currentState.items.isNotEmpty() || !currentState.hasMoreItems)
        ) {
            return
        }

        cancelShufflePlay()
        itemsRequestGeneration++
        val requestGeneration = itemsRequestGeneration
        itemsLoadJob?.cancel()
        _uiState.value = currentState.copy(
            isShuffleLoading = false,
            selectedView = selectedView,
            items = emptyList(),
            isItemsLoading = true,
            isRefreshing = false,
            totalRecordCount = 0,
            nextStartIndex = 0,
            hasMoreItems = false,
            isLoadingMore = false,
            // 排序待恢复：同步态先清为未定（LoadingMenu），避免磁盘读取窗口内
            // 显示上一库的模式，去重守卫还会因此吞掉用户当下点的相同模式
            sortMode = null,
            // 随机候选绑定当前库，切换库后必须重建，避免用旧库排列切出新库内容
            randomSeed = null,
            randomCandidateIds = emptyList(),
        )
        itemsLoadJob = viewModelScope.launch {
            // 每库排序持久化：进库时恢复该账号在该库上次使用的排序模式与方向；
            // 该库从未存过则回退默认 NAME 升序（而不是沿用上一个库的模式——各库互相独立）。
            // RANDOM 不恢复：randomSeed 不持久化，恢复后是全新排列而非用户上次看到的
            // 顺序（与 fetchRandomItemsPage 的 seed 稳定性语义矛盾），落回默认 NAME 升序。
            // 恢复值决定缓存门——内容快照只对默认排序（NAME 升序）有效，其余模式走正常拉取
            val (restoredSortMode, restoredDirection) = runCatchingCancellable {
                settingsStore.librarySortMode(
                    librarySortAccountKey(currentState.session.serverUrl, currentState.session.userId),
                    viewId,
                )
            }.getOrNull()
                ?.let(LibrarySortMode::fromStored)
                ?.takeIf { it.first != LibrarySortMode.RANDOM }
                ?: (LibrarySortMode.NAME to LibrarySortMode.NAME.defaultDirection)
            val latestState = _uiState.value as? LibraryUiState.Success
            if (latestState?.selectedView?.id == viewId && itemsRequestGeneration == requestGeneration) {
                _uiState.value = latestState.copy(
                    sortMode = restoredSortMode,
                    sortDirection = restoredDirection,
                )
            }
            // 先上该库第一页快照：命中则骨架换成旧内容+刷新态，翻页守卫会挡住刷新期间的加载更多
            val cachedPage = if (
                restoredSortMode == LibrarySortMode.NAME &&
                restoredDirection == LibrarySortDirection.ASCENDING
            ) {
                contentCache.get(
                    ContentCacheKeys.libraryItems(viewId),
                    PersistedLibraryPage.serializer(),
                )?.takeIf { snapshot ->
                    snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, currentState.session)
                }
            } else {
                null
            }
            if (cachedPage != null && cachedPage.items.isNotEmpty()) {
                val latestState = _uiState.value as? LibraryUiState.Success
                if (
                    latestState?.selectedView?.id == viewId &&
                    latestState.sortMode == restoredSortMode &&
                    itemsRequestGeneration == requestGeneration
                ) {
                    _uiState.value = latestState.copy(
                        items = cachedPage.items.toDomainItems(),
                        isItemsLoading = false,
                        isRefreshing = true,
                        totalRecordCount = cachedPage.totalRecordCount,
                        nextStartIndex = cachedPage.nextStartIndex,
                        hasMoreItems = cachedPage.nextStartIndex < cachedPage.totalRecordCount,
                    )
                }
            }
            fetchItemsPage(
                selectedView = selectedView,
                session = currentState.session,
                startIndex = 0,
                append = false,
                sortMode = restoredSortMode,
                direction = restoredDirection,
                requestGeneration = requestGeneration,
            )
        }
    }

    fun selectSortMode(sortMode: LibrarySortMode) {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        val selectedView = currentState.selectedView ?: return
        if (currentState.isRefreshing) {
            return
        }
        // 目标方向：同模式再点 = 正/倒序切换（RANDOM 重复点击 = 换一批，方向不变）；换模式 = 该模式默认方向。
        val currentMode = currentState.sortMode
        val sameMode = currentMode == sortMode
        val direction = when {
            sameMode && sortMode.supportsDirection -> currentState.sortDirection.flipped()
            else -> sortMode.defaultDirection
        }
        val message = when {
            sameMode && sortMode.supportsDirection -> "${sortMode.label}已切换为${direction.label}"
            sortMode.supportsDirection -> "已按${sortMode.label}${direction.label}排序"
            else -> null
        }

        itemsRequestGeneration++
        val requestGeneration = itemsRequestGeneration
        itemsLoadJob?.cancel()
        _uiState.value = currentState.copy(
            sortMode = sortMode,
            sortDirection = direction,
            sortChanged = message,
            // 重新随机时清空 seed（候选沿用已构建的库快照），下一次分页生成新 seed 重建排列
            randomSeed = if (sortMode == LibrarySortMode.RANDOM) null else currentState.randomSeed,
            isItemsLoading = currentState.items.isEmpty(),
            isRefreshing = true,
            nextStartIndex = 0,
            hasMoreItems = false,
            isLoadingMore = false,
            refreshError = null,
        )
        itemsLoadJob = viewModelScope.launch {
            // 每库排序持久化：fire-and-forget，失败静默——下次进库恢复 ALL 可接受，
            // 不值得为落盘失败打断当前排序的加载流程；方向一并落盘
            runCatchingCancellable {
                settingsStore.setLibrarySortMode(
                    librarySortAccountKey(currentState.session.serverUrl, currentState.session.userId),
                    selectedView.id,
                    LibrarySortMode.encodeWithDirection(sortMode, direction),
                )
            }
            fetchItemsPage(
                selectedView = selectedView,
                session = currentState.session,
                startIndex = 0,
                append = false,
                sortMode = sortMode,
                direction = direction,
                requestGeneration = requestGeneration,
            )
        }
    }

    fun loadMoreItems() {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        val selectedView = currentState.selectedView ?: return
        if (currentState.isItemsLoading || currentState.isRefreshing || currentState.isLoadingMore || !currentState.hasMoreItems) {
            return
        }
        _uiState.value = currentState.copy(isLoadingMore = true)
        // 覆盖前先取消：极端时序下若首页替换仍在飞，避免 append 与 replace 交错产生重复条目
        itemsRequestGeneration++
        val requestGeneration = itemsRequestGeneration
        itemsLoadJob?.cancel()
        itemsLoadJob = viewModelScope.launch {
            fetchItemsPage(
                selectedView = selectedView,
                session = currentState.session,
                startIndex = currentState.nextStartIndex,
                append = true,
                // 恢复窗口被 hasMoreItems=false 守卫挡住，到这里 sortMode 必已恢复
                sortMode = currentState.sortMode ?: LibrarySortMode.NAME,
                direction = currentState.sortDirection,
                requestGeneration = requestGeneration,
            )
        }
    }

    /**
     * 随机播放：以当前媒体库为范围生成独立随机队列并进入播放器。
     *
     * 队列与随机排序完全独立：即使排序下拉正停在"随机"，本队列也用新 seed 单独排列，
     * 且一旦创建即冻结，之后媒体库排序切换/刷新都不再影响队列。
     * 候选必须是可播单元（Movie/Episode）：剧集库的展示单元是 Series，直接入队会让
     * 服务端 PlaybackInfo 500（Series 不是 IHasMediaSources），故候选单独查询，
     * 不复用随机排序的展示快照（randomCandidateIds）。
     */
    fun shufflePlay(onShuffleReady: (List<String>) -> Unit) {
        if (shufflePlayJob?.isActive == true) return
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        val selectedView = currentState.selectedView ?: return
        val session = currentState.session
        val generation = ++shuffleGeneration
        _uiState.value = currentState.copy(isShuffleLoading = true, refreshError = null)
        shufflePlayJob = viewModelScope.launch {
            runCatchingCancellable {
                val candidateIds = buildShufflePlayableIds(selectedView.id, session)
                if (candidateIds.isEmpty()) throw IllegalStateException("此媒体库没有可播放内容")
                val latest = _uiState.value as? LibraryUiState.Success ?: return@runCatchingCancellable
                if (generation != shuffleGeneration || latest.selectedView?.id != selectedView.id) return@runCatchingCancellable
                val seed = Random.nextLong()
                val permutation = randomEngine.create(candidateIds.size, seed)
                val queueItemIds = List(permutation.size) { candidateIds[permutation[it]] }
                val firstId = queueItemIds.first()
                RandomPlaybackQueueRegistry.put(
                    RandomPlaybackQueueSeed(
                        userId = session.userId,
                        libraryId = selectedView.id,
                        itemIds = queueItemIds,
                        currentItemId = firstId,
                    ),
                )
                onShuffleReady(queueItemIds)
            }.onFailure { e ->
                Logger.w(TAG, "Shuffle play failed: viewId=${selectedView.id}", e)
                val latest = _uiState.value as? LibraryUiState.Success
                if (latest != null && generation == shuffleGeneration) {
                    _uiState.value = latest.copy(
                        refreshError = userFacingErrorMessage(e, fallback = "随机播放失败，请重试"),
                        refreshErrorDetail = errorDetail(e),
                    )
                }
            }
            val latest = _uiState.value as? LibraryUiState.Success
            if (latest != null && generation == shuffleGeneration) _uiState.value = latest.copy(isShuffleLoading = false)
        }
    }

    fun cancelShufflePlay() {
        ++shuffleGeneration
        shufflePlayJob?.cancel()
        shufflePlayJob = null
        val state = _uiState.value as? LibraryUiState.Success ?: return
        _uiState.value = state.copy(isShuffleLoading = false)
    }

    fun refreshViews() {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        if (currentState.selectedView != null || currentState.isRefreshing) {
            return
        }
        if (refreshViewsJob?.isActive == true) return
        refreshViewsJob = viewModelScope.launch {
            _uiState.value = currentState.copy(isRefreshing = true)
            try {
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                val views = embyRepository.getUserViews(session).filterDisplayableLibraries()
                persistViews(session, views)
                val latestState = _uiState.value as? LibraryUiState.Success ?: return@launch
                if (latestState.selectedView != null) {
                    _uiState.value = latestState.copy(isRefreshing = false)
                    return@launch
                }
                _uiState.value = latestState.copy(
                    views = views,
                    session = session,
                    isRefreshing = false,
                    refreshError = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val latestState = _uiState.value as? LibraryUiState.Success ?: return@launch
                _uiState.value = latestState.copy(
                    isRefreshing = false,
                    refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已展示缓存内容"),
                    refreshErrorDetail = errorDetail(e),
                )
            }
        }
    }

    fun refreshFromBottomTab() {
        when (val currentState = _uiState.value) {
            LibraryUiState.Loading -> if (!hasLoadStarted) load()
            is LibraryUiState.Success -> {
                if (currentState.selectedView != null) {
                    clearSelectedView()
                }
                refreshViews()
            }
            is LibraryUiState.Error -> load()
        }
    }

    fun refreshSelectedView() {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        val selectedView = currentState.selectedView ?: return
        if (currentState.isRefreshing) {
            return
        }
        itemsLoadJob?.cancel()
        itemsRequestGeneration++
        val requestGeneration = itemsRequestGeneration
        // 随机排序下拉刷新：库内容可能已变化，重建候选并换 seed 生成新一轮随机；
        // 普通排序刷新保持既有逻辑
        val resetRandom = currentState.sortMode == LibrarySortMode.RANDOM
        _uiState.value = currentState.copy(
            isRefreshing = true,
            isLoadingMore = false,
            randomSeed = if (resetRandom) null else currentState.randomSeed,
            randomCandidateIds = if (resetRandom) emptyList() else currentState.randomCandidateIds,
        )
        itemsLoadJob = viewModelScope.launch {
            fetchItemsPage(
                selectedView = selectedView,
                session = currentState.session,
                startIndex = 0,
                append = false,
                // 刷新只在已进库后可触发，此时 sortMode 必已恢复
                sortMode = currentState.sortMode ?: LibrarySortMode.NAME,
                direction = currentState.sortDirection,
                requestGeneration = requestGeneration,
            )
        }
    }

    private suspend fun fetchItemsPage(
        selectedView: View,
        session: EmbySession,
        startIndex: Int,
        append: Boolean,
        sortMode: LibrarySortMode,
        direction: LibrarySortDirection,
        requestGeneration: Long,
    ) {
        try {
            if (sortMode == LibrarySortMode.RANDOM) {
                fetchRandomItemsPage(
                    selectedView = selectedView,
                    session = session,
                    startIndex = startIndex,
                    append = append,
                    requestGeneration = requestGeneration,
                )
                return
            }
            // 次级 SortName 只做平局裁决；Emby 单值 SortOrder 会应用到全部层级，
            // 同年/同分的条目次级跟随主排序同向——可感知度低，不值得为它传多级
            // "Descending,Ascending"（旧服务器不支持多级 SortOrder 时有解析风险）
            val sortOrderValue = if (direction == LibrarySortDirection.ASCENDING) {
                "Ascending"
            } else {
                "Descending"
            }
            val itemsPage = embyRepository.getUserItems(
                session = session,
                query = libraryItemsQuery(
                    collectionType = selectedView.collectionType,
                    parentId = selectedView.id,
                    limit = LIBRARY_PAGE_SIZE,
                    startIndex = startIndex,
                    sortBy = when (sortMode) {
                        LibrarySortMode.NAME -> "SortName"
                        LibrarySortMode.RECENT -> "DateCreated"
                        LibrarySortMode.YEAR -> "ProductionYear,SortName"
                        LibrarySortMode.RATING -> "CommunityRating,SortName"
                        LibrarySortMode.RANDOM -> null
                    },
                    sortOrder = if (sortMode.supportsDirection) sortOrderValue else null,
                ),
            )
            val visibleItems = itemsPage.items
                .asSequence()
                .filter { item -> item.type != "Episode" && item.type != "Season" }
                .toList()
            val latestState = _uiState.value as? LibraryUiState.Success ?: return
            if (
                latestState.selectedView?.id == selectedView.id &&
                latestState.sortMode == sortMode &&
                itemsRequestGeneration == requestGeneration
            ) {
                val nextStartIndex = startIndex + itemsPage.items.size
                _uiState.value = latestState.copy(
                    items = if (append) latestState.items + visibleItems else visibleItems,
                    isItemsLoading = false,
                    isRefreshing = false,
                    totalRecordCount = itemsPage.totalRecordCount,
                    nextStartIndex = nextStartIndex,
                    hasMoreItems = itemsPage.items.isNotEmpty() && nextStartIndex < itemsPage.totalRecordCount,
                    isLoadingMore = false,
                    refreshError = null,
                )
                // 只缓存默认排序（名称升序）第一页展示快照；翻页数据量大且回访价值低，不落盘
                if (
                    !append &&
                    startIndex == 0 &&
                    sortMode == LibrarySortMode.NAME &&
                    direction == LibrarySortDirection.ASCENDING
                ) {
                    persistLibraryPage(
                        session = session,
                        viewId = selectedView.id,
                        items = visibleItems,
                        totalRecordCount = itemsPage.totalRecordCount,
                        nextStartIndex = nextStartIndex,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latestState = _uiState.value as? LibraryUiState.Success
            if (
                latestState?.selectedView?.id == selectedView.id &&
                latestState.sortMode == sortMode &&
                itemsRequestGeneration == requestGeneration
            ) {
                _uiState.value = latestState.copy(
                    isItemsLoading = false,
                    isRefreshing = false,
                    isLoadingMore = false,
                    refreshError = userFacingErrorMessage(e, fallback = "刷新失败，已展示缓存内容"),
                    refreshErrorDetail = errorDetail(e),
                )
            }
        }
    }

    /**
     * 随机排序分页：先在确定性排序下全量拉取轻量 ID 作为候选（一轮不重复的基础），
     * 用当前 seed 对候选索引做种子化 Fisher-Yates 得到固定排列，再按页切片经 Ids 回查完整对象。
     *
     * 为什么客户端排列而不直接用服务端 SortBy=Random：Emby/Jellyfin 的 Random 排序每次请求
     * 都重新随机，配 StartIndex 分页必然跨页重复/遗漏。seed 固定在本次随机会话内，保证
     * 返回页面、翻页、刷新（未换 seed 时）顺序稳定；再次点"随机"或下拉刷新才换 seed。
     */
    private suspend fun fetchRandomItemsPage(
        selectedView: View,
        session: EmbySession,
        startIndex: Int,
        append: Boolean,
        requestGeneration: Long,
    ) {
        val (permutation, candidateIds) = ensureRandomSession(
            selectedView = selectedView,
            session = session,
            requestGeneration = requestGeneration,
        )
        val pageIds = randomPageIds(
            permutation = permutation,
            candidateIds = candidateIds,
            startIndex = startIndex,
        )
        val items = if (pageIds.isEmpty()) {
            emptyList()
        } else {
            embyRepository.getUserItems(
                session = session,
                query = libraryItemsByIdsQuery(
                    collectionType = selectedView.collectionType,
                    parentId = selectedView.id,
                    ids = pageIds,
                ),
            ).items
        }
        val latestState = _uiState.value as? LibraryUiState.Success ?: return
        if (
            latestState.selectedView?.id == selectedView.id &&
            latestState.sortMode == LibrarySortMode.RANDOM &&
            itemsRequestGeneration == requestGeneration
        ) {
            val nextStartIndex = startIndex + items.size
            _uiState.value = latestState.copy(
                items = if (append) latestState.items + items else items,
                isItemsLoading = false,
                isRefreshing = false,
                totalRecordCount = permutation.size,
                nextStartIndex = nextStartIndex,
                hasMoreItems = nextStartIndex < permutation.size,
                isLoadingMore = false,
                refreshError = null,
            )
            // 随机排序不写缓存快照：排列绑定 seed，缓存无法复现同一顺序
        }
    }

    /**
     * 确保当前库已具备随机候选与 seed。
     * - 候选为空（首次进入随机/切库后/下拉刷新重建）→ 分页拉全量轻量 ID；
     * - seed 为空（首次或重新随机）→ 生成新 seed 重建排列。
     * 候选构建过程中不增量写 state，全部完成后再统一提交，避免半途取消留下残缺快照。
     */
    private suspend fun ensureRandomSession(
        selectedView: View,
        session: EmbySession,
        requestGeneration: Long,
    ): Pair<IntArray, List<String>> {
        val candidateIds = currentRandomCandidateIds(selectedView.id).takeIf { it.isNotEmpty() }
            ?: buildRandomCandidateIds(selectedView, session)
        if (candidateIds.isEmpty()) {
            writeRandomStateIfCurrent(selectedView, requestGeneration) {
                it.copy(randomCandidateIds = emptyList())
            }
            return IntArray(0) to candidateIds
        }
        writeRandomStateIfCurrent(selectedView, requestGeneration) {
            it.copy(randomCandidateIds = candidateIds)
        }
        val seed = currentRandomSeed(selectedView.id)
            ?: Random.nextLong().also { newSeed ->
                writeRandomStateIfCurrent(selectedView, requestGeneration) {
                    it.copy(randomSeed = newSeed)
                }
            }
        val permutation = randomEngine.create(candidateIds.size, seed)
        return permutation to candidateIds
    }

    private suspend fun buildRandomCandidateIds(
        selectedView: View,
        session: EmbySession,
    ): List<String> = collectRandomIndexIds(
        fetchPage = { startIndex ->
            embyRepository.getUserItems(
                session = session,
                query = libraryRandomIndexQuery(
                    collectionType = selectedView.collectionType,
                    parentId = selectedView.id,
                    limit = RANDOM_INDEX_PAGE_SIZE,
                    startIndex = startIndex,
                ),
            )
        },
        accept = { item -> item.type != "Episode" && item.type != "Season" },
    )

    /**
     * 随机候选的有界抽样（审计 #6）：先拿第一页与总数。
     * 小库（总数 ≤ RANDOM_CANDIDATE_LIMIT）保持整库分页，行为与旧版一致；
     * 大库只抽 RANDOM_CANDIDATE_WINDOWS 个随机 StartIndex 窗口，候选上限 RANDOM_CANDIDATE_LIMIT，
     * 10 万条库约 1+3 次轻量索引请求（旧实现 200 次串行全扫）。
     */
    private suspend fun collectRandomIndexIds(
        fetchPage: suspend (startIndex: Int) -> ItemsPage<BaseItem>,
        accept: (BaseItem) -> Boolean,
    ): List<String> {
        val ids = LinkedHashSet<String>()
        val firstPage = fetchPage(0)
        firstPage.items.filter(accept).forEach { item -> ids += item.id }
        if (firstPage.totalRecordCount <= RANDOM_CANDIDATE_LIMIT) {
            var startIndex = firstPage.items.size
            while (firstPage.items.isNotEmpty()) {
                val page = fetchPage(startIndex)
                page.items.filter(accept).forEach { item -> ids += item.id }
                // 空页即到末尾；startIndex 必须前进，否则服务端异常返回同页会死循环
                if (page.items.isEmpty()) break
                startIndex += page.items.size
            }
        } else {
            repeat(RANDOM_CANDIDATE_WINDOWS) {
                val windowStart = Random.nextInt(firstPage.totalRecordCount - RANDOM_INDEX_PAGE_SIZE + 1)
                fetchPage(windowStart).items.filter(accept).forEach { item -> ids += item.id }
            }
        }
        return ids.toList()
    }

    /**
     * 随机播放队列候选：库内可播单元（电影库 → Movie；剧集库 → 全部 Episode）。
     *
     * 与 buildRandomCandidateIds 的展示单元（剧集库含 Series）分开：Series 不能直接播放，
     * 入队会导致 PlaybackInfo 500。抽样策略与随机索引共用（小库全量、大库有界窗口）。
     */
    private suspend fun buildShufflePlayableIds(
        viewId: String,
        session: EmbySession,
    ): List<String> = collectRandomIndexIds(
        fetchPage = { startIndex ->
            embyRepository.getUserItems(
                session = session,
                query = libraryPlayableIndexQuery(
                    parentId = viewId,
                    limit = RANDOM_INDEX_PAGE_SIZE,
                    startIndex = startIndex,
                ),
            )
        },
        accept = { true },
    )

    private fun randomPageIds(
        permutation: IntArray,
        candidateIds: List<String>,
        startIndex: Int,
    ): List<String> {
        if (startIndex >= permutation.size) return emptyList()
        val to = minOf(startIndex + LIBRARY_PAGE_SIZE, permutation.size)
        return List(to - startIndex) { offset -> candidateIds[permutation[startIndex + offset]] }
    }

    private fun currentRandomCandidateIds(viewId: String): List<String> {
        val state = _uiState.value as? LibraryUiState.Success ?: return emptyList()
        return if (state.selectedView?.id == viewId) state.randomCandidateIds else emptyList()
    }

    private fun currentRandomSeed(viewId: String): Long? {
        val state = _uiState.value as? LibraryUiState.Success ?: return null
        return if (state.selectedView?.id == viewId) state.randomSeed else null
    }

    private suspend fun writeRandomStateIfCurrent(
        selectedView: View,
        requestGeneration: Long,
        transform: (LibraryUiState.Success) -> LibraryUiState.Success,
    ) {
        val latest = _uiState.value as? LibraryUiState.Success ?: return
        if (
            latest.selectedView?.id == selectedView.id &&
            latest.sortMode == LibrarySortMode.RANDOM &&
            itemsRequestGeneration == requestGeneration
        ) {
            _uiState.value = transform(latest)
        }
    }

    /** UI 展示完刷新失败提示后清除，避免配置变更重放 Snackbar */
    fun consumeRefreshError() {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        if (currentState.refreshError != null) {
            _uiState.value = currentState.copy(refreshError = null, refreshErrorDetail = null)
        }
    }

    fun consumeSortChanged() {
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        if (currentState.sortChanged != null) {
            _uiState.value = currentState.copy(sortChanged = null)
        }
    }

    fun clearSelectedView() {
        cancelShufflePlay()
        itemsLoadJob?.cancel()
        pendingViewId = null
        itemsRequestGeneration++
        val currentState = _uiState.value as? LibraryUiState.Success ?: return
        _uiState.value = currentState.copy(
            selectedView = null,
            isShuffleLoading = false,
            items = emptyList(),
            isItemsLoading = false,
            isRefreshing = false,
            totalRecordCount = 0,
            nextStartIndex = 0,
            hasMoreItems = false,
            isLoadingMore = false,
            // 候选绑定库：返回根页后不再保留，避免下次进库误用旧快照
            randomSeed = null,
            randomCandidateIds = emptyList(),
        )
    }

    // region 缓存快照：写盘失败只降级为"下次无缓存"，不影响页面成功状态

    private suspend fun persistViews(session: EmbySession, views: List<View>) {
        runCatchingCancellable {
            contentCache.put(
                ContentCacheKeys.LIBRARY_VIEWS,
                PersistedLibraryViews(
                    userId = session.userId,
                    serverUrl = snapshotServerUrl(session),
                    views = views.toPersistedViews(),
                ),
                PersistedLibraryViews.serializer(),
            )
        }.onFailure { e ->
            Logger.w(TAG, "Persist library views failed", e)
        }
    }

    private suspend fun persistLibraryPage(
        session: EmbySession,
        viewId: String,
        items: List<BaseItem>,
        totalRecordCount: Int,
        nextStartIndex: Int,
    ) {
        runCatchingCancellable {
            contentCache.put(
                ContentCacheKeys.libraryItems(viewId),
                PersistedLibraryPage(
                    userId = session.userId,
                    serverUrl = snapshotServerUrl(session),
                    items = items.toPersistedItems(),
                    totalRecordCount = totalRecordCount,
                    nextStartIndex = nextStartIndex,
                ),
                PersistedLibraryPage.serializer(),
            )
        }.onFailure { e ->
            Logger.w(TAG, "Persist library page failed", e)
        }
    }

    // endregion

    private companion object {
        private const val TAG = "LibraryViewModel"
    }
}

internal const val LIBRARY_PAGE_SIZE = 30

// 随机候选索引分页大小：EnableImages=false/EnableUserData=false 的轻量请求，500/页在传输与
// 请求次数间折中；超过 RANDOM_CANDIDATE_LIMIT 的大库不再全量扫描
internal const val RANDOM_INDEX_PAGE_SIZE = 500

// 随机候选上限：小库保持整库候选（行为不变），大库改为随机窗口抽样
internal const val RANDOM_CANDIDATE_LIMIT = 2000

// 大库抽样窗口数：第一页已取一页，其余窗口补到上限附近
private const val RANDOM_CANDIDATE_WINDOWS = (RANDOM_CANDIDATE_LIMIT / RANDOM_INDEX_PAGE_SIZE) - 1
