/*
 * 创建时间：2026-06-24 12:00:00
 *
 * Vplay 导航主机：Jetpack Compose Navigation 的 NavHost 配置。
 *
 * M5 变更：
 * - Detail 路由使用 DetailViewModel（viewModelFactory DSL 就地注入依赖）
 * - DetailScreen 新增 onNavigateToPerson 参数
 * - Library 路由改为 onNavigateToDetail（跳转到详情而非直接播放）
 * - 移除 Library 的临时测试入口
 * - 添加 Favorites 路由和导航
 * - 添加 Person 路由和导航
 *
 * H3 变更（2026-06-28）：
 * - LibraryScreen 移除 onNavigateToFavorites 参数（底栏导航替代）
 * - FavoritesScreen 移除 onNavigateBack 参数（底栏导航替代）
 * - PlayerScreen 添加 resumeTicks seekTo 逻辑
 *
 * 导航链路（H2）：
 * - Home → Detail → Player
 * - Home → Detail → Person
 * - Library ↔ Favorites（通过底栏）
 * - Library → Detail → Player
 * - Library → Detail → Person
 * - Favorites → Detail → Player
 * - Detail → Player
 * - Detail → Person → Detail
 */

package com.vplay.android.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.vplay.android.core.di.AppContainer
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.resolvePlaybackPositionTicks
import com.vplay.android.playback.PendingPlaybackOptions
import com.vplay.android.playback.PlaybackPlaylistRegistry
import com.vplay.android.playback.clearPlaybackNavigationRegistries
import com.vplay.android.ui.account.AccountViewModel
import com.vplay.android.ui.detail.DetailScreen
import com.vplay.android.ui.detail.DetailViewModel
import com.vplay.android.ui.favorites.FavoritesCategory
import com.vplay.android.ui.favorites.FavoritesCategoryScreen
import com.vplay.android.ui.favorites.FavoritesScreen
import com.vplay.android.ui.favorites.FavoritesViewModel
import com.vplay.android.ui.home.HomeScreen
import com.vplay.android.ui.home.HomeViewModel
import com.vplay.android.ui.library.LibraryScreen
import com.vplay.android.ui.library.LibraryViewModel
import com.vplay.android.ui.login.LoginScreen
import com.vplay.android.ui.login.LoginViewModel
import com.vplay.android.ui.person.PersonScreen
import com.vplay.android.ui.person.PersonViewModel
import com.vplay.android.ui.player.PlayerScreen
import com.vplay.android.ui.player.PlayerViewModel
import com.vplay.android.ui.search.SearchScreen
import com.vplay.android.ui.search.SearchViewModel
import com.vplay.android.ui.settings.ReleaseUpdateViewModel
import com.vplay.android.ui.settings.SettingsScreen
import com.vplay.android.ui.settings.SettingsViewModel
import com.vplay.android.ui.theme.DURATION_MEDIUM
import com.vplay.android.ui.theme.DURATION_SHORT
import com.vplay.android.ui.theme.VplayEmphasizedEasing

@Composable
fun VplayNavHost(
    updates: ReleaseUpdateViewModel,
    appContainer: AppContainer,
    navController: NavHostController,
    startDestination: String = Routes.LOGIN,
    libraryRootResetToken: Int = 0,
    bottomTabRefreshRequest: BottomTabRefreshRequest? = null,
    onBottomTabRefreshConsumed: (Long) -> Unit = {},
    navigationScrollState: NavigationScrollState,
    onSessionEnded: (expiredSession: Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val playFromList: (BaseItem) -> Unit = { item ->
        PendingPlaybackOptions.set()
        navController.navigate(Routes.playerRoute(item.id, resolvePlaybackPositionTicks(item)))
    }
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        // 全局默认过渡：进入从右滑入+淡入（下钻语义），返回左滑出+淡出，统一非线性缓动
        enterTransition = {
            slideInHorizontally(
                animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                initialOffsetX = { it / 3 },
            ) + fadeIn(animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing))
        },
        exitTransition = {
            fadeOut(animationSpec = tween(durationMillis = DURATION_SHORT, easing = VplayEmphasizedEasing))
        },
        popEnterTransition = {
            fadeIn(animationSpec = tween(durationMillis = DURATION_SHORT, easing = VplayEmphasizedEasing))
        },
        popExitTransition = {
            slideOutHorizontally(
                animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                targetOffsetX = { it / 3 },
            ) + fadeOut(animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing))
        },
    ) {
        composable(Routes.LOGIN) {
            val loginViewModel: LoginViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LoginViewModel(appContainer.embyRepository, appContainer.sessionRepository)
                    }
                },
            )
            LoginScreen(
                viewModel = loginViewModel,
                onLoginSuccess = {
                    // 登录后进首页 Home（非 Library），Home 成为底栏根
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.LOGIN) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.HOME) {
            val homeViewModel: HomeViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        HomeViewModel(
                            embyRepository = appContainer.embyRepository,
                            sessionRepository = appContainer.sessionRepository,
                            homeBadgeStore = appContainer.homeBadgeStore,
                            contentCache = appContainer.contentCacheStore,
                            settingsStore = appContainer.settingsStore,
                        )
                    }
                },
            )
            val accountViewModel: AccountViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        AccountViewModel(
                            embyRepository = appContainer.embyRepository,
                            sessionRepository = appContainer.sessionRepository,
                            contentCache = appContainer.contentCacheStore,
                            imageCacheManager = appContainer.imageCacheManager,
                        )
                    }
                },
            )
            val context = LocalContext.current
            HomeScreen(
                viewModel = homeViewModel,
                accountViewModel = accountViewModel,
                navigationScrollState = navigationScrollState,
                onNavigateToDetail = { itemId ->
                    navController.navigate(Routes.detailRoute(itemId))
                },
                onNavigateToPlayer = { itemId, resumeTicks ->
                    PendingPlaybackOptions.set()
                    navController.navigate(Routes.playerRoute(itemId, resumeTicks))
                },
                animatedVisibilityScope = this,
                onNavigateToLibrary = { viewId ->
                    navController.navigate(Routes.libraryRoute(viewId)) {
                        popUpTo(Routes.HOME) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = false
                    }
                },
                onNavigateToSearch = {
                    navController.navigate(Routes.SEARCH)
                },
                onAccountChanged = {
                    clearPlaybackNavigationRegistries()
                    // 切号后旧会话的音频不能继续放：与登出共用同一份停播实现
                    stopPlaybackForSessionEnd(context)
                    navController.clearBackStack(Routes.FAVORITES)
                    navController.clearBackStack(Routes.SETTINGS)
                    navController.clearBackStack(Routes.LIBRARY)
                    navController.clearBackStack(Routes.LIBRARY_ROUTE)
                },
                // 登出不走本地清理+导航，统一走 VplayApp 的单条登出通道（账号退出与 401 共用）
                onLoggedOut = { onSessionEnded(false) },
                bottomTabRefreshToken = bottomTabRefreshRequest
                    ?.takeIf { it.targetRoute == Routes.HOME }
                    ?.token,
                onBottomTabRefreshConsumed = onBottomTabRefreshConsumed,
            )
        }
        composable(
            Routes.LIBRARY_ROUTE,
            arguments = listOf(
                navArgument("viewId") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { backStackEntry ->
            val viewId = backStackEntry.arguments?.getString("viewId")
            val libraryViewModel: LibraryViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LibraryViewModel(
                            appContainer.embyRepository,
                            appContainer.sessionRepository,
                            appContainer.contentCacheStore,
                            settingsStore = appContainer.settingsStore,
                        )
                    }
                },
            )
            LibraryScreen(
                viewModel = libraryViewModel,
                onNavigateToDetail = { itemId ->
                    navController.navigate(Routes.detailRoute(itemId))
                },
                onNavigateToSearch = {
                    navController.navigate(Routes.SEARCH)
                },
                // 随机播放：队列已由 LibraryViewModel 写入注册表，这里只带首个 ID 进入播放器
                onShufflePlay = { queueItemIds ->
                    val firstId = queueItemIds.firstOrNull() ?: return@LibraryScreen
                    navController.navigate(Routes.playerRoute(firstId))
                },
                viewId = viewId,
                navigationScrollState = navigationScrollState,
                externalRouteKey = backStackEntry.id,
                externalRootResetToken = libraryRootResetToken,
                bottomTabRefreshToken = bottomTabRefreshRequest
                    ?.takeIf { it.targetRoute == Routes.LIBRARY }
                    ?.token,
                onBottomTabRefreshConsumed = onBottomTabRefreshConsumed,
            )
        }
        composable(
            Routes.DETAIL,
            arguments = listOf(navArgument("itemId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val itemId = backStackEntry.arguments?.getString("itemId") ?: ""
            val detailViewModel: DetailViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        DetailViewModel(
                            appContainer.embyRepository,
                            appContainer.sessionRepository,
                            appContainer.contentCacheStore,
                            appContainer.settingsStore,
                        )
                    }
                },
            )

            // LaunchedEffect 触发加载
            androidx.compose.runtime.LaunchedEffect(itemId) {
                detailViewModel.load(itemId)
            }

            DetailScreen(
                viewModel = detailViewModel,
                itemId = itemId,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToPlayer = { playerItemId, resumeTicks, playlistSeed ->
                    playlistSeed?.let(PlaybackPlaylistRegistry::put)
                    navController.navigate(Routes.playerRoute(playerItemId, resumeTicks))
                },
                onNavigateToPerson = { personId ->
                    navController.navigate(Routes.personRoute(personId))
                },
                // 详情内下钻需要保留返回链路：剧集/单集进入其他单集（含进入错误页）后返回应回到来源详情页，
                // 禁止用 popUpTo(detailRoute){ inclusive = true }，否则同路由模板会连带弹空上层详情栈直接退回主页
                onNavigateToDetail = { targetItemId ->
                    if (targetItemId != itemId) {
                        navController.navigate(Routes.detailRoute(targetItemId))
                    }
                },
                onSwitchEpisode = { targetEpisodeId ->
                    if (targetEpisodeId != itemId) {
                        navController.navigate(Routes.detailRoute(targetEpisodeId))
                    }
                },
                // 所属剧集：栈内已有该 Series 时 pop 回去，保留滚动；否则再 push
                onNavigateToParentSeries = { seriesId ->
                    val seriesRoute = Routes.detailRoute(seriesId)
                    val popped = navController.popBackStack(seriesRoute, inclusive = false)
                    if (!popped && seriesId != itemId) {
                        navController.navigate(seriesRoute)
                    }
                },
                onNavigateToHome = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                },
                navigationScrollState = navigationScrollState,
                animatedVisibilityScope = this,
            )
        }
        composable(
            Routes.PERSON,
            arguments = listOf(navArgument("personId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val personId = backStackEntry.arguments?.getString("personId") ?: ""
            val personViewModel: PersonViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        PersonViewModel(appContainer.embyRepository, appContainer.sessionRepository)
                    }
                },
            )
            PersonScreen(
                onPlayEpisode = playFromList,
                viewModel = personViewModel,
                personId = personId,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToDetail = { itemId ->
                    navController.navigate(Routes.detailRoute(itemId))
                },
            )
        }
        composable(Routes.FAVORITES) {
            val favoritesViewModel: FavoritesViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        FavoritesViewModel(
                            appContainer.embyRepository,
                            appContainer.sessionRepository,
                            appContainer.contentCacheStore,
                        )
                    }
                },
            )
            FavoritesScreen(
                onPlayEpisode = playFromList,
                viewModel = favoritesViewModel,
                navigationScrollState = navigationScrollState,
                onNavigateToDetail = { itemId ->
                    navController.navigate(Routes.detailRoute(itemId))
                },
                onNavigateToCategory = { category ->
                    navController.navigate(Routes.favoritesCategoryRoute(category.routeKey))
                },
                bottomTabRefreshToken = bottomTabRefreshRequest
                    ?.takeIf { it.targetRoute == Routes.FAVORITES }
                    ?.token,
                onBottomTabRefreshConsumed = onBottomTabRefreshConsumed,
            )
        }
        composable(
            route = Routes.FAVORITES_CATEGORY,
            arguments = listOf(
                navArgument("category") { type = NavType.StringType },
            ),
        ) { entry ->
            val categoryKey = entry.arguments?.getString("category").orEmpty()
            val category = FavoritesCategory.fromRouteKey(categoryKey)
            if (category == null) {
                // 非法分类直接回根收藏，避免空白二级页
                LaunchedEffect(categoryKey) {
                    navController.popBackStack()
                }
            } else {
                // 复用收藏根页的 ViewModel：二级页只是同一份收藏数据的分类视图，
                // 新建实例会把根页刚拉完的全量收藏再重复请求一次
                val favoritesEntry = remember(entry) {
                    navController.getBackStackEntry(Routes.FAVORITES)
                }
                val favoritesViewModel: FavoritesViewModel = viewModel(
                    viewModelStoreOwner = favoritesEntry,
                    factory = viewModelFactory {
                        initializer {
                            FavoritesViewModel(
                                appContainer.embyRepository,
                                appContainer.sessionRepository,
                                appContainer.contentCacheStore,
                            )
                        }
                    },
                )
                FavoritesCategoryScreen(
                    onPlayEpisode = playFromList,
                    viewModel = favoritesViewModel,
                    category = category,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToDetail = { itemId ->
                        navController.navigate(Routes.detailRoute(itemId))
                    },
                )
            }
        }
        composable(Routes.SEARCH) {
            val searchViewModel: SearchViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        SearchViewModel(
                            appContainer.embyRepository,
                            appContainer.sessionRepository,
                            appContainer.contentCacheStore,
                        )
                    }
                },
            )
            SearchScreen(
                onPlayEpisode = playFromList,
                viewModel = searchViewModel,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToDetail = { itemId ->
                    navController.navigate(Routes.detailRoute(itemId))
                },
            )
        }
        composable(Routes.SETTINGS) {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        SettingsViewModel(
                            settingsStore = appContainer.settingsStore,
                            contentCache = appContainer.contentCacheStore,
                            imageCacheManager = appContainer.imageCacheManager,
                            // 精选轮播来源多选需要拉取媒体库列表
                            embyRepository = appContainer.embyRepository,
                            sessionRepository = appContainer.sessionRepository,
                        )
                    }
                },
            )
            SettingsScreen(
                updates = updates,
                viewModel = settingsViewModel,
                bottomTabRefreshToken = bottomTabRefreshRequest
                    ?.takeIf { it.targetRoute == Routes.SETTINGS }
                    ?.token,
                onBottomTabRefreshConsumed = onBottomTabRefreshConsumed,
            )
        }
        composable(
            Routes.PLAYER,
            arguments = listOf(
                navArgument("itemId") { type = NavType.StringType },
                // resumeTicks 可选 query：继续观看"继续播放"按钮携带，0 表示从头播
                navArgument("resumeTicks") { type = NavType.LongType; defaultValue = 0L },
            )
        ) { backStackEntry ->
            val resumeTicks = backStackEntry.arguments?.getLong("resumeTicks") ?: 0L
            val playerViewModel: PlayerViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        PlayerViewModel(
                            embyRepository = appContainer.embyRepository,
                            sessionRepository = appContainer.sessionRepository,
                            settingsStore = appContainer.settingsStore,
                            danmakuSource = appContainer.danmakuSource,
                        )
                    }
                },
            )
            PlayerScreen(
                itemId = backStackEntry.arguments?.getString("itemId") ?: "",
                viewModel = playerViewModel,
                resumeTicks = resumeTicks.takeIf { it > 0 },
                onNavigateBack = {
                    navController.popBackStack()
                },
            )
        }
    }
}
