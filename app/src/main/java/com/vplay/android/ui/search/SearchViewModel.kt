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
import com.vplay.android.domain.search.SEARCH_REMOTE_BACKOFF_MS
import com.vplay.android.domain.search.SEARCH_REMOTE_DEBOUNCE_MS
import com.vplay.android.domain.search.SearchTerm
import com.vplay.android.domain.search.searchLibraryItems
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val term: SearchTerm = SearchTerm(""),
    val itemTypes: List<LibrarySearchItemType> = DEFAULT_LIBRARY_SEARCH_ITEM_TYPES,
    val results: List<LibrarySearchResult> = emptyList(),
    // 远程查询进行中：输入框尾部小指示器，不整屏 loading
    val isRemoteSearching: Boolean = false,
    // 远程失败的行内提示：本地结果仍然可用
    val remoteError: String? = null,
    // 「查看详细」用的原始报错，只进详情弹窗，不拼进 remoteError
    val remoteErrorDetail: String? = null,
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

    private var localItems: List<BaseItem> = emptyList()
    private var remoteItems: List<BaseItem> = emptyList()
    private var remoteItemsQuery = ""
    private var remoteJob: Job? = null
    private var remoteBackoffUntil = 0L

    // 会话读取和输入防抖并行，改词只取消对应的搜索。
    private val session = viewModelScope.async {
        runCatchingCancellable { sessionRepository.loadSession() }
            .onFailure { Logger.w(TAG, "Load session failed", it) }
            .getOrNull()
    }

    init {
        viewModelScope.launch {
            val active = session.await()
            _uiState.update { it.copy(session = active) }
            localItems = collectLocalItems(active)
            if (!_uiState.value.term.tooShort) refreshResults()
        }
    }

    fun onQueryChange(query: String) {
        val term = SearchTerm(query)
        _uiState.update {
            it.copy(
                term = term, remoteError = null, remoteErrorDetail = null,
                isRemoteSearching = false,
                results = if (term.tooShort) emptyList() else it.results,
            )
        }
        if (term.tooShort) {
            remoteJob?.cancel()
            return
        }
        refreshResults()
        requestRemote(debounce = true)
    }

    fun toggleItemType(itemType: LibrarySearchItemType) {
        val current = _uiState.value.itemTypes
        val next = if (itemType in current) {
            if (current.size == 1) return
            current - itemType
        } else {
            current + itemType
        }
        _uiState.update { it.copy(itemTypes = next) }
        if (_uiState.value.term.tooShort) return
        refreshResults()
        requestRemote()
    }

    fun retryRemote() {
        if (_uiState.value.term.tooShort) return
        remoteBackoffUntil = 0L
        requestRemote()
    }

    private fun requestRemote(debounce: Boolean = false) {
        remoteJob?.cancel()
        remoteJob = viewModelScope.launch {
            if (debounce) delay(SEARCH_REMOTE_DEBOUNCE_MS)
            if (clock() < remoteBackoffUntil) return@launch
            _uiState.update { it.copy(isRemoteSearching = true, remoteError = null, remoteErrorDetail = null) }
            val active = session.await()
            if (active == null) {
                _uiState.update { it.copy(isRemoteSearching = false, remoteError = "未登录，无法搜索服务器内容") }
                return@launch
            }

            val state = _uiState.value
            val result = runCatchingCancellable {
                embyRepository.getUserItems(active, librarySearchQuery(state.term, state.itemTypes))
            }
            ensureActive()
            result.onSuccess { page ->
                remoteItems = page.items
                remoteItemsQuery = state.term.normalized
                refreshResults()
                _uiState.update { it.copy(isRemoteSearching = false) }
            }.onFailure { error ->
                remoteBackoffUntil = clock() + SEARCH_REMOTE_BACKOFF_MS
                _uiState.update {
                    it.copy(
                        isRemoteSearching = false,
                        remoteError = userFacingErrorMessage(error, fallback = "服务器搜索失败"),
                        remoteErrorDetail = errorDetail(error),
                    )
                }
            }
        }
    }

    private fun refreshResults() {
        val state = _uiState.value
        // 同 ID 优先使用远程的完整字段。本地快照在聚合时已经去重。
        val items = if (remoteItemsQuery == state.term.normalized && remoteItems.isNotEmpty()) {
            (remoteItems + localItems).distinctBy { it.id }
        } else localItems
        val results = searchLibraryItems(items, state.term, state.itemTypes)
        _uiState.update { it.copy(results = results) }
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
