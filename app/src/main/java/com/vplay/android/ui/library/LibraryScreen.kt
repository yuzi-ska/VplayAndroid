/*
 * 创建时间：2026-07-01 18:40:00
 *
 * 媒体库屏幕：根页与库内页共用一个 destination，返回和刷新都只改本地状态。
 */

package com.vplay.android.ui.library

import com.vplay.android.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.VplayElevatedCard
import com.vplay.android.ui.navigation.NavigationScrollState
import com.vplay.android.ui.navigation.libraryScrollKey
import com.vplay.android.ui.navigation.resolveInitialScrollPosition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    navigationScrollState: NavigationScrollState,
    onNavigateToDetail: (itemId: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onShufflePlay: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    viewId: String? = null,
    externalRouteKey: String? = null,
    externalRootResetToken: Int = 0,
    bottomTabRefreshToken: Long? = null,
    onBottomTabRefreshConsumed: (Long) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val successState = uiState as? LibraryUiState.Success
    val selectedView = successState?.selectedView
    val snackbarHostState = remember { SnackbarHostState() }
    val preparingShuffle = stringResource(R.string.library_shuffle_preparing)
    DisposableEffect(viewModel) { onDispose { viewModel.cancelShufflePlay() } }
    var showSortMenu by remember { mutableStateOf(false) }
    LaunchedEffect(externalRouteKey, viewId) {
        viewModel.applyExternalViewId(viewId, externalRouteKey)
    }

    LaunchedEffect(externalRootResetToken) {
        if (externalRootResetToken > 0) {
            viewModel.clearSelectedView()
        }
    }

    LaunchedEffect(bottomTabRefreshToken) {
        bottomTabRefreshToken?.let { token ->
            viewModel.refreshFromBottomTab()
            onBottomTabRefreshConsumed(token)
        }
    }

    // 后台拉新失败：旧内容已保留，用 Snackbar 提示一次而非整屏 Error；原文走「查看详细」弹窗
    val refreshError = successState?.refreshError
    val refreshErrorDetail = successState?.refreshErrorDetail
    var detailDialog by remember { mutableStateOf<String?>(null) }
    // 先消费状态再展示：离开/重进页面不会重放同一条提示。
    // 展示由局部快照驱动，避免消费引发的重组（key 变 null）取消正在显示的 Snackbar
    var pendingRefreshError by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(refreshError) {
        if (refreshError != null) {
            pendingRefreshError = refreshError to refreshErrorDetail
            viewModel.consumeRefreshError()
        }
    }
    LaunchedEffect(pendingRefreshError) {
        val pending = pendingRefreshError ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = pending.first,
            actionLabel = "查看详细".takeIf { pending.second != null },
            withDismissAction = pending.second != null,
        )
        pendingRefreshError = null
        if (result == SnackbarResult.ActionPerformed) {
            detailDialog = pending.second
        }
    }
    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }

    // 排序变化提示：切模式/翻方向后必须让用户知道当前排序状态，不能毫无反馈
    val sortChanged = successState?.sortChanged
    LaunchedEffect(sortChanged) {
        sortChanged?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.consumeSortChanged()
        }
    }

    BackHandler(enabled = selectedView != null) {
        viewModel.clearSelectedView()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(selectedView?.name ?: "媒体库") },
                navigationIcon = {
                    if (selectedView != null) {
                        IconButton(onClick = { viewModel.clearSelectedView() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回媒体库",
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onNavigateToSearch) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "搜索",
                        )
                    }
                    // 随机播放：以当前媒体库为范围生成独立随机队列并进入播放器；
                    // 与下方排序下拉的"随机排序"各自持有独立 seed 与排列
                    if (selectedView != null) {
                        IconButton(
                            onClick = {
                                viewModel.shufflePlay(
                                    onShuffleReady = onShufflePlay,
                                )
                            },
                            enabled = !successState.isShuffleLoading,
                        ) {
                            if (successState.isShuffleLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp).semantics { contentDescription = preparingShuffle },
                                    strokeWidth = 2.dp,
                                )
                            } else Icon(
                                imageVector = Icons.Filled.Shuffle,
                                contentDescription = "随机播放",
                            )
                        }
                    }
                    // 排序放进更多：仅库内页有意义；selectedView 非空时 successState 必非空
                    val inLibrarySuccess = successState?.takeIf { it.selectedView != null }
                    if (inLibrarySuccess != null) {
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "更多",
                                )
                            }
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false },
                                containerColor = Color(0xFF1C1C1E),
                            ) {
                                LibrarySortMode.entries.forEach { mode ->
                                    // 当前选中的可翻转模式在菜单里用箭头图标暴露方向，
                                    // 用户打开菜单即可预判二次点击的行为（翻向而非无响应）
                                    val isActive = inLibrarySuccess.sortMode == mode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                mode.label,
                                                color = Color.White,
                                            )
                                        },
                                        onClick = {
                                            showSortMenu = false
                                            viewModel.selectSortMode(mode)
                                        },
                                        trailingIcon = {
                                            if (isActive) {
                                                // 方向箭头在选中勾之前，一眼区分"当前模式"与"当前方向"
                                                Row {
                                                    if (mode.supportsDirection) {
                                                        Icon(
                                                            imageVector = when (inLibrarySuccess.sortDirection) {
                                                                LibrarySortDirection.ASCENDING -> Icons.Filled.ArrowUpward
                                                                LibrarySortDirection.DESCENDING -> Icons.Filled.ArrowDownward
                                                            },
                                                            contentDescription = inLibrarySuccess.sortDirection.label,
                                                            tint = Color.White,
                                                        )
                                                    }
                                                    Icon(
                                                        imageVector = Icons.Filled.Check,
                                                        contentDescription = null,
                                                        tint = Color.White,
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier,
    ) { innerPadding ->
        when (val state = uiState) {
            LibraryUiState.Loading -> {
                LibraryViewsGridSkeleton(
                    contentPadding = innerPadding,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is LibraryUiState.Error -> {
                ErrorState(
                    modifier = Modifier.padding(innerPadding),
                    message = state.message,
                    detail = state.detail,
                    onRetry = viewModel::load,
                )
            }

            is LibraryUiState.Success -> {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = {
                        if (state.selectedView == null) {
                            viewModel.refreshViews()
                        } else {
                            viewModel.refreshSelectedView()
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (state.selectedView == null) {
                        if (state.views.isEmpty()) {
                            LibraryEmptyState(
                                text = "暂无媒体库",
                                contentPadding = innerPadding,
                            )
                        } else {
                            val rootScrollKey = libraryScrollKey(null)
                            val rootInitial = resolveInitialScrollPosition(
                                savedPosition = navigationScrollState.snapshotFor(rootScrollKey),
                                itemCount = state.views.size,
                            )
                            val rootListState = rememberLazyListState(
                                initialFirstVisibleItemIndex = rootInitial.index,
                                initialFirstVisibleItemScrollOffset = rootInitial.offset,
                            )
                            LibraryDeckRoot(
                                views = state.views,
                                onViewClick = { view ->
                                    navigationScrollState.save(
                                        routeKey = rootScrollKey,
                                        index = rootListState.firstVisibleItemIndex,
                                        offset = rootListState.firstVisibleItemScrollOffset,
                                    )
                                    viewModel.selectView(view.id)
                                },
                                contentPadding = innerPadding,
                                listState = rootListState,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else if (state.isItemsLoading && state.items.isEmpty()) {
                        // 库内首次进入才显示骨架，手动刷新保留已渲染内容避免整屏闪烁。
                        LibraryGridSkeleton(
                            contentPadding = innerPadding,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        val selectedViewId = state.selectedView.id
                        val scrollKey = libraryScrollKey(selectedViewId)
                        key(scrollKey) {
                            val initialPosition = resolveInitialScrollPosition(
                                savedPosition = navigationScrollState.snapshotFor(scrollKey),
                                itemCount = state.items.size +
                                    if (state.items.isEmpty()) 2 else 1,
                            )
                            val itemsGridState = rememberLazyGridState(
                                initialFirstVisibleItemIndex = initialPosition.index,
                                initialFirstVisibleItemScrollOffset = initialPosition.offset,
                            )
                            LibraryDeckGrid(
                                items = state.items,
                                serverUrl = state.session.serverUrl,
                                apiKey = state.session.accessToken,
                                onItemClick = { itemId ->
                                    navigationScrollState.save(
                                        routeKey = scrollKey,
                                        index = itemsGridState.firstVisibleItemIndex,
                                        offset = itemsGridState.firstVisibleItemScrollOffset,
                                    )
                                    onNavigateToDetail(itemId)
                                },
                                onLoadMore = viewModel::loadMoreItems,
                                gridState = itemsGridState,
                                hasMoreItems = state.hasMoreItems,
                                isLoadingMore = state.isLoadingMore,
                                contentPadding = innerPadding,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal const val LIBRARY_VIEW_CARD_ASPECT_RATIO = 16f / 9f
private const val LIBRARY_ITEM_CARD_ASPECT_RATIO = 2f / 3f

@Composable
private fun SkeletonCard(
    aspectRatio: Float,
    showCaption: Boolean,
    modifier: Modifier = Modifier,
) {
    val placeholderColor = MaterialTheme.colorScheme.surfaceVariant
    VplayElevatedCard(
        modifier = modifier,
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .clip(RoundedCornerShape(8.dp))
                    .background(placeholderColor),
            )
            if (showCaption) {
                Box(
                    modifier = Modifier
                        .padding(12.dp)
                        .fillMaxWidth(0.7f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(placeholderColor),
                )
            }
        }
    }
}

@Composable
private fun LibraryViewsGridSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 16.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
            start = 16.dp,
            end = 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        items(List(8) { it }) {
            SkeletonCard(
                aspectRatio = LIBRARY_VIEW_CARD_ASPECT_RATIO,
                showCaption = true,
            )
        }
    }
}

@Composable
private fun LibraryGridSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 16.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
            start = 16.dp,
            end = 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        items(List(12) { it }) {
            SkeletonCard(
                aspectRatio = LIBRARY_ITEM_CARD_ASPECT_RATIO,
                showCaption = true,
            )
        }
    }
}

@Composable
private fun LibraryEmptyState(
    text: String,
    contentPadding: PaddingValues,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = 18.dp,
                end = 18.dp,
                top = contentPadding.calculateTopPadding() + 12.dp,
                bottom = contentPadding.calculateBottomPadding() + 18.dp,
            ),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(18.dp),
        )
    }
}
