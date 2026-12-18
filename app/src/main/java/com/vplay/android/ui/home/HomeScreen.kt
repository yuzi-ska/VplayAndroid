/*
 * 创建时间：2026-06-29 00:00:00
 *
 * 首页屏幕：主信息为继续观看 + 焦点轮播，次信息为每个媒体库各自的最近添加一排，
 * 每排标题带"查看全部"可直达对应媒体库内容。实际内容布局由 HomeDeckContent 渲染。
 */

package com.vplay.android.ui.home

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.ui.account.AccountEvent
import com.vplay.android.ui.account.AccountSheet
import com.vplay.android.ui.account.AccountViewModel
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.LoadingState
import com.vplay.android.ui.components.currentWindowWidthDp
import com.vplay.android.ui.components.isExpandedWidth
import com.vplay.android.ui.navigation.HOME_SCROLL_KEY
import com.vplay.android.ui.navigation.NavigationScrollState
import com.vplay.android.ui.navigation.resolveInitialScrollPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    accountViewModel: AccountViewModel,
    navigationScrollState: NavigationScrollState,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToPlayer: (String, Long) -> Unit,
    onNavigateToLibrary: (viewId: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onAccountChanged: () -> Unit,
    onLoggedOut: () -> Unit,
    bottomTabRefreshToken: Long? = null,
    onBottomTabRefreshConsumed: (Long) -> Unit = {},
    // NavHost composable 的可见性作用域，启用海报 hero 共享元素过渡
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showAccountSheet by remember { mutableStateOf(false) }
    val successData = (uiState as? HomeUiState.Success)?.data
    val wide = isExpandedWidth(currentWindowWidthDp())
    val lead = successData?.resumeLead()
    val refreshing = (uiState as? HomeUiState.Success)?.isRefreshing == true
    LaunchedEffect(wide, successData?.session, lead?.id, lead?.seriesId, refreshing) {
        if (!wide && !refreshing) viewModel.loadLeadPoster()
    }
    val initialScrollPosition = resolveInitialScrollPosition(
        savedPosition = navigationScrollState.snapshotFor(HOME_SCROLL_KEY),
        itemCount = successData?.let { homeListItemCount(it, wide) } ?: 1,
    )
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialScrollPosition.index,
        initialFirstVisibleItemScrollOffset = initialScrollPosition.offset,
    )

    // Loading 阶段只能按占位条数创建 listState（initial 被夹到 0），rememberLazyListState 不会
    // 因数据到达而重建——仅在"创建时数据未就绪"这一次补位；重进组合（数据已就绪）一律以
    // saveable 恢复的真实位置为准，禁止再用快照覆盖：过期快照会把位置从顶部拉走（搜索返回下移）
    val hadDataAtFirstComposition = remember { successData != null }
    LaunchedEffect(successData != null) {
        if (
            !hadDataAtFirstComposition &&
            successData != null &&
            (initialScrollPosition.index > 0 || initialScrollPosition.offset > 0)
        ) {
            listState.scrollToItem(initialScrollPosition.index, initialScrollPosition.offset)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.loadIfNeeded()
    }

    // 看完或中途退出后，Emby 的进度/已观看要等 Stop 上报落库才变；这里只在首页可交互期间
    // 订阅脏版本，版本前进时定向刷一次，不新增刷新按钮、不加定时器
    LaunchedEffect(viewModel) {
        viewModel.watchPlaybackStaleness()
    }

    // 收集器先于 token 效应声明：同帧内 refreshFromBottomTab 发出的滚顶事件才不会丢
    LaunchedEffect(viewModel) {
        viewModel.scrollToTopEvents.collect {
            navigationScrollState.save(HOME_SCROLL_KEY, 0, 0)
            try {
                listState.animateScrollToItem(0)
            } catch (e: CancellationException) {
                // 用户触摸打断滚顶动画只该终止动画本身，不能连收集器一起杀死；
                // 收集器自身被取消（离开组合）时 ensureActive 会原样抛出退出
                currentCoroutineContext().ensureActive()
            }
        }
    }

    LaunchedEffect(bottomTabRefreshToken) {
        bottomTabRefreshToken?.let { token ->
            // 刷新与 token 消费必须先行：滚顶动画可被用户触摸打断（抛 CancellationException），
            // 排在前面会把刷新一起带走；滚顶统一由 refreshFromBottomTab 发出的 scrollToTopEvents 处理
            viewModel.refreshFromBottomTab()
            onBottomTabRefreshConsumed(token)
        }
    }

    LaunchedEffect(accountViewModel) {
        accountViewModel.events.collect { event ->
            when (event) {
                AccountEvent.AccountChanged -> {
                    viewModel.resetForAccount()
                    viewModel.load()
                    onAccountChanged()
                }
                is AccountEvent.AccountUpdated -> {
                    if (event.isCurrent) {
                        viewModel.updateCurrentSession(event.account)
                    }
                }
                AccountEvent.LoggedOut -> {
                    showAccountSheet = false
                    onLoggedOut()
                }
            }
        }
    }

    // 后台拉新失败：旧内容已保留，用 Snackbar 提示一次而非整屏 Error；原文走「查看详细」弹窗
    var detailDialog by remember { mutableStateOf<String?>(null) }
    val refreshError = (uiState as? HomeUiState.Success)?.refreshError
    val refreshErrorDetail = (uiState as? HomeUiState.Success)?.refreshErrorDetail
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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier.statusBarsPadding(),
    ) { innerPadding ->
        when (val state = uiState) {
            HomeUiState.Loading -> {
                LoadingState(
                    modifier = Modifier.padding(innerPadding),
                )
            }
            is HomeUiState.Error -> {
                ErrorState(
                    modifier = Modifier.padding(innerPadding),
                    message = state.message,
                    detail = state.detail,
                    onRetry = viewModel::load,
                    // 账号入口不能只挂在 Success 内容里：会话失效/网络错误时仍要能切号或退出
                    secondaryText = "账号管理",
                    onSecondaryAction = { showAccountSheet = true },
                )
            }
            is HomeUiState.Success -> {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = viewModel::load,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    HomeDeckContent(
                        data = state.data,
                        navigationScrollState = navigationScrollState,
                        onNavigateToDetail = onNavigateToDetail,
                        onNavigateToPlayer = onNavigateToPlayer,
                        onNavigateToLibrary = onNavigateToLibrary,
                        onNavigateToSearch = onNavigateToSearch,
                        onAccountClick = { showAccountSheet = true },
                        onLoadLatestForView = viewModel::loadLatestForView,
                        listState = listState,
                        animatedVisibilityScope = animatedVisibilityScope,
                        contentPadding = innerPadding,
                    )
                }
            }
        }
    }

    if (showAccountSheet) {
        AccountSheet(
            viewModel = accountViewModel,
            onDismiss = { showAccountSheet = false },
        )
    }

    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }
}
