/*
 * 创建时间：2026-07-10 00:00:00
 *
 * 收藏根页：电影/剧集/单集分区入口（横向预览 + 查看更多），风格对齐首页继续观看区。
 * 完整列表在 FavoritesCategoryScreen 二级页。
 */

package com.vplay.android.ui.favorites

import com.vplay.android.ui.navigation.pendingFavoritesPosition
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.components.DECK_HOME_POSTER_WIDTH
import com.vplay.android.ui.components.DECK_SCREEN_HORIZONTAL_PADDING
import com.vplay.android.ui.components.DeckPosterCard
import com.vplay.android.ui.components.DeckSectionHeader
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.LoadingState
import com.vplay.android.ui.components.PlayableEpisodeRow
import com.vplay.android.ui.navigation.FAVORITES_SCROLL_KEY
import com.vplay.android.ui.navigation.NavigationScrollState
import com.vplay.android.ui.navigation.resolveInitialScrollPosition
import java.text.Collator
import java.util.Locale

private const val FAVORITES_PREVIEW_LIMIT = 10

// 分组标题按中文 Collator 拼音序排序，与媒体库列表观感一致（码点序会把中文剧名排乱）
private val groupTitleCollator = Collator.getInstance(Locale.CHINESE)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
    viewModel: FavoritesViewModel,
    navigationScrollState: NavigationScrollState,
    onNavigateToDetail: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    onNavigateToCategory: (FavoritesCategory) -> Unit,
    modifier: Modifier = Modifier,
    bottomTabRefreshToken: Long? = null,
    onBottomTabRefreshConsumed: (Long) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var detailDialog by remember { mutableStateOf<String?>(null) }
    // 先消费再展示：配置变更/离开页面后不得重放同一条错误。
    // key 固定在 viewModel 上，消费导致的 state 更新不会取消正在展示的 Snackbar。
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { state ->
            val success = state as? FavoritesUiState.Success ?: return@collect
            val message = success.refreshError ?: return@collect
            val detail = success.refreshErrorDetail
            viewModel.consumeRefreshError()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = "查看详细".takeIf { detail != null },
                withDismissAction = detail != null,
            )
            if (result == SnackbarResult.ActionPerformed) {
                detailDialog = detail
            }
        }
    }
    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }
    LaunchedEffect(viewModel) { viewModel.watchFavoriteChanges() }

    val topAppBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(topAppBarState)

    // 返回根页时恢复 LargeTopAppBar 折叠状态，避免 listState 恢复到折叠时位置但 TopAppBar 全展开产生视觉跳动。
    // 消费一次即清除：底栏 tab 切回时 rememberSaveable 已恢复真实状态，过期快照不得再覆盖
    LaunchedEffect(Unit) {
        navigationScrollState.consumeHeightOffset(FAVORITES_SCROLL_KEY)?.let { saved ->
            topAppBarState.heightOffset = saved
        }
    }

    LaunchedEffect(bottomTabRefreshToken) {
        bottomTabRefreshToken?.let { token ->
            viewModel.refreshFromBottomTab()
            onBottomTabRefreshConsumed(token)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                title = { Text("我的收藏") },
                scrollBehavior = scrollBehavior,
            )
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        when (val state = uiState) {
            FavoritesUiState.Loading -> {
                LoadingState(
                    modifier = Modifier.padding(innerPadding),
                    message = "加载中...",
                )
            }
            is FavoritesUiState.Error -> {
                ErrorState(
                    modifier = Modifier.padding(innerPadding),
                    message = state.message,
                    detail = state.detail,
                    onRetry = viewModel::load,
                )
            }
            is FavoritesUiState.Success -> {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = viewModel::load,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    FavoritesRootContent(
                        state = state,
                        navigationScrollState = navigationScrollState,
                        topAppBarState = topAppBarState,
                        onItemClick = onNavigateToDetail,
                        onPlayEpisode = onPlayEpisode,
                        onOpenCategory = onNavigateToCategory,
                        onLoadMore = viewModel::loadMore,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/**
 * 收藏分类二级页：展示单一类型的完整列表。
 * 电影/剧集用海报网格，单集横图播放、文字进详情。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesCategoryScreen(
    viewModel: FavoritesViewModel,
    category: FavoritesCategory,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var detailDialog by remember { mutableStateOf<String?>(null) }
    // 先消费再展示：配置变更/离开页面后不得重放同一条错误。
    // key 固定在 viewModel 上，消费导致的 state 更新不会取消正在展示的 Snackbar。
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { state ->
            val success = state as? FavoritesUiState.Success ?: return@collect
            val message = success.refreshError ?: return@collect
            val detail = success.refreshErrorDetail
            viewModel.consumeRefreshError()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = "查看详细".takeIf { detail != null },
                withDismissAction = detail != null,
            )
            if (result == SnackbarResult.ActionPerformed) {
                detailDialog = detail
            }
        }
    }
    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }
    LaunchedEffect(viewModel) { viewModel.watchFavoriteChanges() }


    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(category.title) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
            )
        },
        modifier = modifier,
    ) { innerPadding ->
        when (val state = uiState) {
            FavoritesUiState.Loading -> {
                LoadingState(
                    modifier = Modifier.padding(innerPadding),
                    message = "加载中...",
                )
            }
            is FavoritesUiState.Error -> {
                ErrorState(
                    modifier = Modifier.padding(innerPadding),
                    message = state.message,
                    detail = state.detail,
                    onRetry = viewModel::load,
                )
            }
            is FavoritesUiState.Success -> {
                // 组合期全量过滤/分组：items 引用不变时不重复算（大收藏量下每次重组都全扫代价可观）
                val items = remember(state.items, category) { state.items.filter(category::matches) }
                // 还有下一页时不判定"暂无"：该分类可能落在后续页里，先由末尾触发器继续加载
                if (items.isEmpty() && !state.hasMore) {
                    FavoritesEmptyState(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(vertical = 48.dp),
                        message = "暂无${category.title}收藏",
                    )
                } else if (category == FavoritesCategory.Episode) {
                    // 单集按所属剧集分组：剧名作分组标题，组内按季/集号升序（用户要求剧集层面的分类）
                    val episodeGroups = remember(items) { groupFavoriteEpisodes(items) }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        episodeGroups.forEach { group ->
                            item(key = "ep-header-${group.key}") {
                                DeckSectionHeader(title = group.title)
                            }
                            items(group.episodes, key = { it.id }) { item ->
                                PlayableEpisodeRow(
                                    item = item,
                                    serverUrl = state.session.serverUrl,
                                    apiKey = state.session.accessToken,
                                    onDetail = { onNavigateToDetail(item.id) },
                                    onPlay = { onPlayEpisode(item) },
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                        item(key = "favorites-load-more") {
                            FavoritesLoadMoreFooter(
                                hasMore = state.hasMore,
                                isLoadingMore = state.isLoadingMore,
                                onLoadMore = viewModel::loadMore,
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 156.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        gridItems(items, key = { it.id }) { item ->
                            DeckPosterCard(
                                item = item,
                                serverUrl = state.session.serverUrl,
                                apiKey = state.session.accessToken,
                                onClick = { onNavigateToDetail(item.id) },
                                showFavoriteBadge = true,
                            )
                        }
                        item(key = "favorites-load-more", span = { GridItemSpan(maxLineSpan) }) {
                            FavoritesLoadMoreFooter(
                                hasMore = state.hasMore,
                                isLoadingMore = state.isLoadingMore,
                                onLoadMore = viewModel::loadMore,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesRootContent(
    state: FavoritesUiState.Success,
    navigationScrollState: NavigationScrollState,
    topAppBarState: androidx.compose.material3.TopAppBarState,
    onItemClick: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    onOpenCategory: (FavoritesCategory) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 组合期全量过滤：items 引用不变时不重复算（大收藏量下每次重组都全扫代价可观）
    val movieItems = remember(state.items) { state.items.filter(FavoritesCategory.Movie::matches) }
    val seriesItems = remember(state.items) { state.items.filter(FavoritesCategory.Series::matches) }
    val episodeItems = remember(state.items) { state.items.filter(FavoritesCategory.Episode::matches) }
    val totalCount = movieItems.size + seriesItems.size + episodeItems.size
    val sectionCount =
        1 +
            (if (movieItems.isNotEmpty()) 2 else 0) +
            (if (seriesItems.isNotEmpty()) 2 else 0) +
            (if (episodeItems.isNotEmpty()) 2 else 0) +
            (if (totalCount == 0) 1 else 0)
    val initialPosition = resolveInitialScrollPosition(
        savedPosition = navigationScrollState.snapshotFor(FAVORITES_SCROLL_KEY),
        itemCount = sectionCount,
    )
    val listState = rememberSaveable(
        saver = listSaver<LazyListState, Int>(
            save = { list ->
                // 导航转场会扩大离场页的可见区域，优先保留点击瞬间的列表位置。
                val pending = navigationScrollState.pendingFavoritesPosition()
                listOf(
                    pending?.index ?: list.firstVisibleItemIndex,
                    pending?.offset ?: list.firstVisibleItemScrollOffset,
                )
            },
            restore = { LazyListState(it[0], it[1]) },
        ),
    ) { LazyListState(initialPosition.index, initialPosition.offset) }
    // 进入二级页/详情前消除 TopAppBar 中间状态：立即 snap 到目标，避免 fadeOut 转场期间
    // enterAlwaysScrollBehavior 的 snap 协程继续运行导致 LargeTopAppBar 高度变化、内容位移。
    // heightOffset 是负值区间（0=展开，limit=折叠）：低于中点=折叠过半，就近吸到 limit，反之吸到 0
    val snapTopAppBar: () -> Unit = {
        val limit = topAppBarState.heightOffsetLimit
        if (topAppBarState.heightOffset != 0f && topAppBarState.heightOffset != limit) {
            topAppBarState.heightOffset = if (topAppBarState.heightOffset < limit / 2) limit else 0f
        }
    }
    fun savePosition() {
        snapTopAppBar()
        navigationScrollState.save(
            routeKey = FAVORITES_SCROLL_KEY,
            index = listState.firstVisibleItemIndex,
            offset = listState.firstVisibleItemScrollOffset,
            heightOffset = topAppBarState.heightOffset,
        )
    }
    val openDetail: (String) -> Unit = { itemId ->
        savePosition()
        onItemClick(itemId)
    }
    val openCategory: (FavoritesCategory) -> Unit = { category ->
        savePosition()
        onOpenCategory(category)
    }

    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            FavoritesHeader(totalCount = totalCount)
        }

        if (movieItems.isNotEmpty()) {
            item {
                DeckSectionHeader(
                    title = "电影",
                    onAction = { openCategory(FavoritesCategory.Movie) },
                )
            }
            item {
                FavoritePosterPreviewRow(
                    items = movieItems,
                    serverUrl = state.session.serverUrl,
                    apiKey = state.session.accessToken,
                    onItemClick = openDetail,
                )
            }
        }

        if (seriesItems.isNotEmpty()) {
            item {
                DeckSectionHeader(
                    title = "剧集",
                    onAction = { openCategory(FavoritesCategory.Series) },
                )
            }
            item {
                FavoritePosterPreviewRow(
                    items = seriesItems,
                    serverUrl = state.session.serverUrl,
                    apiKey = state.session.accessToken,
                    onItemClick = openDetail,
                )
            }
        }

        if (episodeItems.isNotEmpty()) {
            item {
                DeckSectionHeader(
                    title = "单集",
                    onAction = { openCategory(FavoritesCategory.Episode) },
                )
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(episodeItems.take(FAVORITES_PREVIEW_LIMIT), key = { it.id }) { item ->
                        PlayableEpisodeRow(
                            item = item,
                            serverUrl = state.session.serverUrl,
                            apiKey = state.session.accessToken,
                            onDetail = { openDetail(item.id) },
                            onPlay = {
                                savePosition()
                                onPlayEpisode(item)
                            },
                            modifier = Modifier.width(300.dp),
                        )
                    }
                }
            }
        }

        if (totalCount == 0) {
            item {
                FavoritesEmptyState(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                )
            }
        }

        item(key = "favorites-load-more") {
            FavoritesLoadMoreFooter(
                hasMore = state.hasMore,
                isLoadingMore = state.isLoadingMore,
                onLoadMore = onLoadMore,
            )
        }
    }
}

@Composable
private fun FavoritePosterPreviewRow(
    items: List<BaseItem>,
    serverUrl: String,
    apiKey: String,
    onItemClick: (String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items.take(FAVORITES_PREVIEW_LIMIT), key = { it.id }) { item ->
            DeckPosterCard(
                item = item,
                serverUrl = serverUrl,
                apiKey = apiKey,
                onClick = { onItemClick(item.id) },
                showFavoriteBadge = true,
                modifier = Modifier.width(DECK_HOME_POSTER_WIDTH),
            )
        }
    }
}

@Composable
private fun FavoritesHeader(totalCount: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = "你收藏的内容都在这里",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = totalCount.toString() + " 项",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 收藏单集的一个剧集分组：key 为分组键（seriesId/seriesName 降级），title 为展示标题 */
internal data class FavoriteEpisodeGroup(
    val key: String,
    val title: String,
    val episodes: List<BaseItem>,
)

/**
 * 收藏单集按剧集分组：键缺失（seriesId/seriesName 都为空）的个例归「其他单集」并置底；
 * 组内按季/集号升序（对齐详情页集列表排序）。
 */
internal fun groupFavoriteEpisodes(items: List<BaseItem>): List<FavoriteEpisodeGroup> {
    if (items.isEmpty()) return emptyList()
    return items
        .groupBy { it.seriesId ?: it.seriesName?.takeIf(String::isNotBlank) ?: "" }
        .map { (key, episodes) ->
            FavoriteEpisodeGroup(
                key = key,
                title = episodes.firstNotNullOfOrNull { it.seriesName?.takeIf(String::isNotBlank) }
                    ?: "其他单集",
                episodes = episodes.sortedWith(
                    compareBy<BaseItem> { it.parentIndexNumber ?: Int.MAX_VALUE }
                        .thenBy { it.indexNumber ?: Int.MAX_VALUE }
                        .thenBy { it.sortName.ifBlank { it.name } }
                        .thenBy { it.id },
                ),
            )
        }
        .sortedWith(
            compareBy<FavoriteEpisodeGroup> { it.key.isEmpty() }
                .thenComparator { a, b -> groupTitleCollator.compare(a.title, b.title) },
        )
}

/**
 * 列表触底加载：放在列表末尾，进入可见区即请求下一页。
 * 失败由 Snackbar 提示并保留当前内容，不静默截断；无更多时整行不占位。
 */
@Composable
private fun FavoritesLoadMoreFooter(
    hasMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
) {
    if (!hasMore && !isLoadingMore) return
    LaunchedEffect(Unit) { onLoadMore() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isLoadingMore, onClick = onLoadMore)
            .padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isLoadingMore) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = if (isLoadingMore) "加载中…" else "加载更多",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FavoritesEmptyState(
    modifier: Modifier = Modifier,
    message: String = "还没有收藏内容",
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.FavoriteBorder,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
