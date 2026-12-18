/*
 * 创建时间：2026-07-03 18:00:00
 *
 * 搜索 ViewModel：本地即时层 + 远程补充层的双层搜索。
 *
 * 搜索规范见 docs/spec/backend/index.md。
 * 1. 输入变化 → 本地已知条目（缓存快照聚合）立即打分出结果，零等待
 * 2. 500ms 尾随防抖后发 Emby SearchTerm 远程查询（长度 ≥2 且不在 backoff 期）
 * 3. 远程返回与本地按 itemId 去重合并、统一重打分，一次性整表替换（不增量插入防列表跳动）
 * 4. 远程失败：保留当前结果 + 行内错误提示，进入 30s backoff，不整屏 Error
 *
 * 本地层数据源：home/favorites/每库第一页快照聚合（详情快照 key 含 itemId 无法枚举，不参与）。
 * 快照在 init 读一次：搜索会话期间快照不会变化，逐键重读浪费 IO。
 */

package com.vplay.android.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.log.Logger
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.ContentCacheStore
import com.vplay.android.data.cache.NoOpContentCacheStore
import com.vplay.android.data.cache.PersistedFavoritesSnapshot
import com.vplay.android.data.cache.PersistedHomeSnapshot
import com.vplay.android.data.cache.PersistedLibraryPage
import com.vplay.android.data.cache.PersistedLibraryViews
import com.vplay.android.data.cache.snapshotBelongsToSession
import com.vplay.android.data.cache.toDomainItems
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.query.librarySearchQuery
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.domain.search.DEFAULT_LIBRARY_SEARCH_ITEM_TYPES
import com.vplay.android.domain.search.LibrarySearchItemType
import com.vplay.android.domain.search.LibrarySearchResult
import com.vplay.android.domain.search.SEARCH_MIN_QUERY_LENGTH
import com.vplay.android.domain.search.SEARCH_REMOTE_BACKOFF_MS
import com.vplay.android.domain.search.SEARCH_REMOTE_DEBOUNCE_MS
import com.vplay.android.domain.search.normalizeSearchText
import com.vplay.android.domain.search.searchLibraryItems
import com.vplay.android.domain.search.shouldRequestRemoteSearch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val itemTypes: List<LibrarySearchItemType> = DEFAULT_LIBRARY_SEARCH_ITEM_TYPES,
    val results: List<LibrarySearchResult> = emptyList(),
    // 远程查询进行中：输入框尾部小指示器，不整屏 loading
    val isRemoteSearching: Boolean = false,
    // 远程失败的行内提示：本地结果仍然可用
    val remoteError: String? = null,
    // 「查看详细」用的原始报错，只进详情弹窗，不拼进 remoteError
    val remoteErrorDetail: String? = null,
    // 已执行过至少一次有效搜索：区分"未输入"与"确无结果"两种空态
    val hasSearched: Boolean = false,
    // 图片渲染所需会话；未登录时为 null，结果图片降级为占位
    val session: EmbySession? = null,
)

class SearchViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val contentCache: ContentCacheStore = NoOpContentCacheStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    // 本地即时层的候选集：init 聚合一次
    private var localItems: List<BaseItem> = emptyList()

    // 远程结果按查询词保留：合并层的第二来源，切换类型范围时无需重新请求即可重过滤
    private var remoteItems: List<BaseItem> = emptyList()
    private var remoteItemsQuery: String = ""

    private var remoteJob: Job? = null
    private var remoteBackoffUntil: Long? = null

    init {
        viewModelScope.launch {
            // 会话读取失败不阻断搜索页：本地层仍可用，远程层报"未登录"
            val session = runCatchingCancellable {
                sessionRepository.loadSession()
            }.onFailure { e ->
                // 会话读取失败对用户只表现为"远程搜索未登录"，日志是唯一的排查线索
                Logger.w(TAG, "Load session failed, remote search disabled", e)
            }.getOrNull()
            _uiState.update { it.copy(session = session) }

            localItems = collectLocalItems(session)
            // 聚合完成前用户已输入：补一次本地打分
            val current = _uiState.value
            if (normalizeSearchText(current.query).length >= SEARCH_MIN_QUERY_LENGTH) {
                refreshResults(current.query, current.itemTypes)
            }
        }
    }

    fun onQueryChange(query: String) {
        _uiState.update { it.copy(query = query, remoteError = null) }
        remoteJob?.cancel()

        val normalized = normalizeSearchText(query)
        if (normalized.length < SEARCH_MIN_QUERY_LENGTH) {
            _uiState.update {
                it.copy(results = emptyList(), isRemoteSearching = false, hasSearched = false)
            }
            return
        }

        // 本地层零等待出结果
        refreshResults(query, _uiState.value.itemTypes)

        // 远程层尾随防抖：连续输入只保留最后一次
        remoteJob = viewModelScope.launch {
            delay(SEARCH_REMOTE_DEBOUNCE_MS)
            performRemoteSearch(query, _uiState.value.itemTypes)
        }
    }

    fun toggleItemType(itemType: LibrarySearchItemType) {
        val current = _uiState.value.itemTypes
        val next = if (itemType in current) {
            // 至少保留一个类型：全部取消等于无结果，没有用户价值
            if (current.size == 1) return
            current - itemType
        } else {
            current + itemType
        }
        _uiState.update { it.copy(itemTypes = next) }

        val query = _uiState.value.query
        if (normalizeSearchText(query).length < SEARCH_MIN_QUERY_LENGTH) {
            return
        }
        // 范围切换是显式动作：本地立即重过滤，远程立即补查（不防抖）
        refreshResults(query, next)
        remoteJob?.cancel()
        remoteJob = viewModelScope.launch {
            performRemoteSearch(query, next)
        }
    }

    fun retryRemote() {
        val query = _uiState.value.query
        if (normalizeSearchText(query).length < SEARCH_MIN_QUERY_LENGTH) {
            return
        }
        // 手动重试清除 backoff：用户显式要求再试
        remoteBackoffUntil = null
        remoteJob?.cancel()
        remoteJob = viewModelScope.launch {
            performRemoteSearch(query, _uiState.value.itemTypes)
        }
    }

    private suspend fun performRemoteSearch(query: String, itemTypes: List<LibrarySearchItemType>) {
        if (!shouldRequestRemoteSearch(
                query = query,
                remoteBackoffUntil = remoteBackoffUntil,
                lastRemoteQueryAt = null,
                now = clock(),
            )
        ) {
            return
        }
        val activeSession = _uiState.value.session
        if (activeSession == null) {
            _uiState.update { it.copy(remoteError = "未登录，无法搜索服务器内容") }
            return
        }

        _uiState.update { it.copy(isRemoteSearching = true, remoteError = null) }
        runCatchingCancellable {
            val page = embyRepository.getUserItems(
                session = activeSession,
                query = librarySearchQuery(searchTerm = query, itemTypes = itemTypes),
            )
            remoteItems = page.items
            remoteItemsQuery = normalizeSearchText(query)

            // 过期守卫：返回时输入已变则丢弃，防旧结果覆盖新输入
            val latest = _uiState.value
            if (normalizeSearchText(latest.query) == remoteItemsQuery) {
                refreshResults(latest.query, latest.itemTypes)
                _uiState.update { it.copy(isRemoteSearching = false) }
            } else {
                _uiState.update { it.copy(isRemoteSearching = false) }
            }
        }.onFailure { e ->
            remoteBackoffUntil = clock() + SEARCH_REMOTE_BACKOFF_MS
            _uiState.update { state ->
                state.copy(
                    isRemoteSearching = false,
                    remoteError = userFacingErrorMessage(e, fallback = "服务器搜索失败"),
                    remoteErrorDetail = errorDetail(e),
                )
            }
        }
    }

    /** 本地候选 + 当前词的远程结果按 itemId 去重合并，统一重打分后整表替换 */
    private fun refreshResults(query: String, itemTypes: List<LibrarySearchItemType>) {
        val normalized = normalizeSearchText(query)
        val remoteForQuery = if (remoteItemsQuery.isNotEmpty() && normalized == remoteItemsQuery) {
            remoteItems
        } else {
            emptyList()
        }
        // 远程结果优先：同 id 时远程字段更全（Fields 带 People/Overview）
        val merged = (remoteForQuery + localItems).distinctBy { it.id }
        val results = searchLibraryItems(items = merged, query = query, itemTypes = itemTypes)
        _uiState.update { it.copy(results = results, hasSearched = true) }
    }

    private suspend fun collectLocalItems(session: EmbySession?): List<BaseItem> {
        // 无会话不聚合：本地层不能把残留快照渲染给未登录/新账号
        if (session == null) {
            return emptyList()
        }
        return runCatchingCancellable {
            val collected = mutableListOf<BaseItem>()
            contentCache.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer())
                ?.takeIf { snapshot -> snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) }
                ?.let { home ->
                    collected += home.continueWatching.toDomainItems()
                    collected += home.latestItems.toDomainItems()
                    collected += home.featuredItems.toDomainItems()
                    home.latestByView.values.forEach { items -> collected += items.toDomainItems() }
                }
            contentCache.get(ContentCacheKeys.FAVORITES_SNAPSHOT, PersistedFavoritesSnapshot.serializer())
                ?.takeIf { snapshot -> snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) }
                ?.let { favorites -> collected += favorites.items.toDomainItems() }
            contentCache.get(ContentCacheKeys.LIBRARY_VIEWS, PersistedLibraryViews.serializer())
                ?.takeIf { snapshot -> snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) }
                ?.let { views ->
                    for (view in views.views) {
                        contentCache.get(
                            ContentCacheKeys.libraryItems(view.id),
                            PersistedLibraryPage.serializer(),
                        )?.takeIf { snapshot ->
                            snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session)
                        }
                            ?.let { page -> collected += page.items.toDomainItems() }
                    }
                }
            collected.distinctBy { it.id }
        }.onFailure { e ->
            // 本地层缺失只是少了即时结果，远程层仍可用
            Logger.w(TAG, "Collect local search items failed", e)
        }.getOrElse { emptyList() }
    }

    private companion object {
        private const val TAG = "SearchViewModel"
    }
}
