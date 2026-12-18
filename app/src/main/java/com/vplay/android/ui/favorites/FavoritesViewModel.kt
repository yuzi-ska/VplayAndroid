/*
 * 创建时间：2026-06-27 14:30:00
 *
 * 收藏屏 ViewModel：管理用户收藏的媒体内容。
 *
 * 状态机设计：
 * - Loading：正在加载中
 * - Success：加载成功，持有收藏项列表（isRefreshing=true 表示正在后台拉新）
 * - Error：加载失败，持有错误消息
 *
 * 缓存策略（2026-07-02 接入）：
 * - 进入收藏页先渲染上次快照（isRefreshing=true），后台拉新第一页后替换并写回
 * - 拉新失败保留快照内容；无快照才进 Error
 * - 刷新成功同步快照，失败保留内容并提示
 *
 * 分页（审计 #1）：
 * - 每页 FAVORITES_PAGE_SIZE 条，StartIndex 增量请求；hasMore 由响应 TotalRecordCount 判定
 * - 快照只存第一页：整表快照会顶穿内容缓存上限，冷启动首屏也不需要全量
 *
 * 实现说明：
 * - 通过 EmbyRepository.getUserItems + Filters=IsFavorite 获取收藏
 * - 收藏操作由详情页负责；确认变化后，列表在可见时定向刷新
 */

package com.vplay.android.ui.favorites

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
import com.vplay.android.data.cache.snapshotBelongsToSession
import com.vplay.android.data.cache.snapshotServerUrl
import com.vplay.android.data.cache.toDomainItems
import com.vplay.android.data.cache.toPersistedItems
import com.vplay.android.domain.model.FavoriteStateChanges
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface FavoritesUiState {
    data object Loading : FavoritesUiState
    data class Success(
        val items: List<BaseItem>,
        val session: EmbySession,
        val isRefreshing: Boolean = false,
        val refreshError: String? = null,
        // 「查看详细」用的原始报错，只进详情弹窗，不拼进 refreshError
        val refreshErrorDetail: String? = null,
        val hasMore: Boolean = false,
        val isLoadingMore: Boolean = false,
    ) : FavoritesUiState
    data class Error(
        val message: String,
        val detail: String? = null,
    ) : FavoritesUiState
}

class FavoritesViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
    private val contentCache: ContentCacheStore = NoOpContentCacheStore,
    private val favoriteChanges: StateFlow<Long> = FavoriteStateChanges.version,
) : ViewModel() {

    private val _uiState = MutableStateFlow<FavoritesUiState>(FavoritesUiState.Loading)
    val uiState: StateFlow<FavoritesUiState> = _uiState.asStateFlow()

    private var seenFavoriteVersion = favoriteChanges.value
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    // 首屏 load 的代次：晚到的 loadMore 结果不得拼到已重置的新列表上
    private var loadGeneration = 0L

    init {
        load()
    }

    fun load() {
        if (loadJob?.isActive == true) return
        ++loadGeneration
        loadMoreJob?.cancel()
        loadJob = viewModelScope.launch {
            var restoredSuccess = _uiState.value as? FavoritesUiState.Success
            runCatchingCancellable {
                if (restoredSuccess == null) {
                    _uiState.value = FavoritesUiState.Loading
                } else {
                    // 刷新重置列表：在途的 loadMore 已被取消，必须同步清掉加载态，否则失败回退会卡在"加载中"
                    restoredSuccess?.let {
                        _uiState.value = it.copy(isRefreshing = true, isLoadingMore = false, refreshError = null)
                    }
                }
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")

                // 冷启动先上快照：列表立即可浏览，后台拉新替换；跨账号快照弃用
                if (restoredSuccess == null) {
                    val snapshot = contentCache.get(
                        ContentCacheKeys.FAVORITES_SNAPSHOT,
                        PersistedFavoritesSnapshot.serializer(),
                    )
                    if (
                        snapshot != null &&
                        snapshotBelongsToSession(snapshot.userId, snapshot.serverUrl, session) &&
                        snapshot.items.isNotEmpty()
                    ) {
                        restoredSuccess = FavoritesUiState.Success(
                            items = snapshot.items.toDomainItems(),
                            session = session,
                            isRefreshing = true,
                            // 快照只含第一页：满页才可能有后续；真实总数在后台拉新后校正
                            hasMore = snapshot.items.size >= FAVORITES_PAGE_SIZE,
                        )
                        _uiState.value = restoredSuccess
                    }
                }

                // 获取收藏项第一页：Filters=IsFavorite + Recursive=true + IncludeItemTypes
                val itemsPage = requestPage(session, startIndex = 0)

                _uiState.value = FavoritesUiState.Success(
                    items = itemsPage.items,
                    session = session,
                    hasMore = itemsPage.items.isNotEmpty() &&
                        itemsPage.items.size < itemsPage.totalRecordCount,
                )
                // 快照只写第一页：整表快照会顶穿内容缓存上限，冷启动也只需要首页
                persistSnapshot(session, itemsPage.items)
            }.onFailure { e ->
                // 失败回退用当前 state（含刷新窗口内已确认的取消收藏），而非 load 开始时的旧快照
                val currentSuccess = _uiState.value as? FavoritesUiState.Success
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
                    ?: FavoritesUiState.Error(
                        message = userFacingErrorMessage(e, fallback = "加载失败，请重试"),
                        detail = errorDetail(e),
                    )
            }
        }
    }

    fun refreshFromBottomTab() {
        load()
    }

    /** 触底加载下一页；在途/无更多/非成功态/刷新在途时幂等返回 */
    fun loadMore() {
        val state = _uiState.value as? FavoritesUiState.Success ?: return
        if (!state.hasMore || state.isLoadingMore || state.isRefreshing) return
        if (loadJob?.isActive == true || loadMoreJob?.isActive == true) return
        val generation = loadGeneration
        val startIndex = state.items.size
        _uiState.value = state.copy(isLoadingMore = true, refreshError = null, refreshErrorDetail = null)
        loadMoreJob = viewModelScope.launch {
            runCatchingCancellable {
                val page = requestPage(state.session, startIndex = startIndex)
                // 期间发生过 load()（重置到第一页）时丢弃本页，避免拼接错位
                if (generation != loadGeneration) return@runCatchingCancellable
                val latest = _uiState.value as? FavoritesUiState.Success ?: return@runCatchingCancellable
                val loadedIds = latest.items.mapTo(HashSet()) { it.id }
                val merged = latest.items + page.items.filter { it.id !in loadedIds }
                _uiState.value = latest.copy(
                    items = merged,
                    isLoadingMore = false,
                    hasMore = page.items.isNotEmpty() && merged.size < page.totalRecordCount,
                )
            }.onFailure { e ->
                if (generation == loadGeneration) {
                    val latest = _uiState.value as? FavoritesUiState.Success ?: return@onFailure
                    _uiState.value = latest.copy(
                        isLoadingMore = false,
                        refreshError = userFacingErrorMessage(e, fallback = "加载更多失败"),
                        refreshErrorDetail = errorDetail(e),
                    )
                }
            }
        }
    }

    /**
     * 收藏列表唯一分页入口：Filters=IsFavorite + Recursive=true + IncludeItemTypes。
     * SeriesId/ParentIndexNumber/IndexNumber 供单集分组与 SxxEyy 展示，服务端可能默认不返回。
     */
    private suspend fun requestPage(session: EmbySession, startIndex: Int): ItemsPage<BaseItem> {
        return embyRepository.getUserItems(
            session = session,
            query = mapOf(
                "Recursive" to "true",
                "IncludeItemTypes" to "Movie,Series,Episode",
                "Filters" to "IsFavorite",
                "SortBy" to "SortName",
                "SortOrder" to "Ascending",
                "EnableUserData" to "true",
                "Limit" to FAVORITES_PAGE_SIZE,
                "StartIndex" to startIndex,
                "Fields" to "Overview,People,Genres,Studios,SortName,RunTimeTicks,SeriesId,SeasonId,SeriesName,ParentIndexNumber,IndexNumber,ProductionYear,ImageTags,BackdropImageTags,ParentBackdropImageTags,ParentLogoImageTag,UserData",
            ),
        )
    }

    suspend fun watchFavoriteChanges() {
        favoriteChanges.collect {
            // 刷新在途的版本不能提前记账；等请求结束后补一次并保留列表位置。
            loadJob?.join()
            val version = favoriteChanges.value
            if (version > seenFavoriteVersion) {
                load()
                seenFavoriteVersion = version
            }
        }
    }

    fun consumeRefreshError() {
        val state = _uiState.value as? FavoritesUiState.Success ?: return
        _uiState.value = state.copy(refreshError = null, refreshErrorDetail = null)
    }

    /** 快照写盘失败只降级为"下次无缓存"，不影响页面成功状态 */
    private suspend fun persistSnapshot(session: EmbySession, items: List<BaseItem>) {
        runCatchingCancellable {
            contentCache.put(
                ContentCacheKeys.FAVORITES_SNAPSHOT,
                PersistedFavoritesSnapshot(
                    userId = session.userId,
                    serverUrl = snapshotServerUrl(session),
                    items = items.toPersistedItems(),
                ),
                PersistedFavoritesSnapshot.serializer(),
            )
        }.onFailure { e ->
            Logger.w(TAG, "Persist favorites snapshot failed", e)
        }
    }

    private companion object {
        private const val TAG = "FavoritesViewModel"
    }
}

/** 收藏分页大小：单页 100 条，在首屏时延与翻页次数间折中 */
internal const val FAVORITES_PAGE_SIZE = 100
