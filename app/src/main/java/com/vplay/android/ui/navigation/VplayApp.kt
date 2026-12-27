/*
 * Compose 根编排：集中管理顶层导航、底栏 settle 刷新和共享过渡，避免 Activity 混入页面业务。
 */

package com.vplay.android.ui.navigation

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.widget.Toast
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil3.compose.setSingletonImageLoaderFactory
import com.google.common.util.concurrent.MoreExecutors
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vplay.android.BuildConfig
import com.vplay.android.ui.settings.ReleaseDialog
import com.vplay.android.ui.settings.ReleaseUpdateViewModel
import com.vplay.android.core.di.AppContainer
import com.vplay.android.core.log.Logger
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.playback.PlaybackService
import com.vplay.android.playback.PlaybackSessionRegistry
import com.vplay.android.playback.clearPlaybackNavigationRegistries
import com.vplay.android.ui.components.currentWindowWidthDp
import com.vplay.android.ui.components.isExpandedWidth
import com.vplay.android.ui.player.stopPlaybackForExit
import com.vplay.android.ui.theme.LocalSharedTransitionScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun VplayApp(
    appContainer: AppContainer,
    startDestination: String,
    navController: NavHostController = rememberNavController(),
) {
    setSingletonImageLoaderFactory { appContainer.imageLoader }
    var libraryRootResetToken by remember { mutableIntStateOf(0) }
    var bottomTabRefreshRequest by remember { mutableStateOf<BottomTabRefreshRequest?>(null) }
    var nextBottomTabRefreshToken by remember { mutableLongStateOf(0L) }
    val refreshScope = rememberCoroutineScope()
    var pendingBottomTabRefreshJob by remember { mutableStateOf<Job?>(null) }
    val navigationScrollState = remember { NavigationScrollState() }
    val context = LocalContext.current

    // 登出唯一通道：账号退出（AccountEvent.LoggedOut）与 401 会话失效共用，
    // 负责清播放注册表、停播放、导航登录页；expiredSession 决定是否提示登录已失效。
    fun endSession(expiredSession: Boolean) {
        clearPlaybackNavigationRegistries()
        // 被踢到登录页时不能让视频/音频继续在前台服务里播
        stopPlaybackForSessionEnd(context)
        if (expiredSession) {
            Toast.makeText(context, "登录已失效，请重新登录", Toast.LENGTH_LONG).show()
        }
        // 幂等：replay=1 的重放事件或重复点击不得二次导航
        if (navController.currentDestination?.route != Routes.LOGIN) {
            navController.navigate(Routes.LOGIN) {
                popUpTo(0) { inclusive = true }
            }
        }
    }

    // 已认证请求 401 = 服务端已吊销 token（Emby 禁用用户时吊销，重新启用后旧 token 仍无效）。
    // 只清理“当前会话仍是这个失效 token”的情况：重新登录后旧请求晚到的 401 不得踢掉新会话
    LaunchedEffect(appContainer) {
        appContainer.authExpiryTokens.collect { expiredToken ->
            handleAuthExpiry(
                expiredToken = expiredToken,
                currentSessionToken = { appContainer.sessionRepository.loadSession()?.accessToken },
                clearSession = { expectedToken ->
                    appContainer.sessionRepository.clearSession(expectedToken)
                },
                endSession = { endSession(expiredSession = true) },
                clearReplayCache = appContainer::consumeAuthExpiryReplay,
            )
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showBottomBar = currentRoute in setOf(Routes.HOME, Routes.FAVORITES, Routes.SETTINGS) ||
        Routes.isLibraryRoute(currentRoute)

    val updates: ReleaseUpdateViewModel = viewModel(factory = viewModelFactory {
        initializer {
            ReleaseUpdateViewModel(appContainer.releaseRepository, appContainer.settingsStore, BuildConfig.VERSION_NAME)
        }
    })
    LaunchedEffect(updates) { updates.check(automatic = true) }
    if (showBottomBar || currentRoute == Routes.LOGIN) ReleaseDialog(updates)

    fun scheduleBottomTabRefresh(targetRoute: String) {
        pendingBottomTabRefreshJob?.cancel()
        val token = ++nextBottomTabRefreshToken
        pendingBottomTabRefreshJob = refreshScope.launch {
            delay(BOTTOM_TAB_REFRESH_SETTLE_MS)
            // settle 复查必须读 NavController 实时路由：组合期捕获的 currentRoute 局部值
            // 在 600ms 窗口内早已过期（用户可能已切走），拿它判断会把 token 误发给已离开的页面
            val liveRoute = navController.currentBackStackEntry?.destination?.route
            val reachedRoute = if (Routes.matchesBottomTabRoute(liveRoute, targetRoute)) {
                liveRoute
            } else {
                withTimeoutOrNull(BOTTOM_TAB_REFRESH_ROUTE_TIMEOUT_MS) {
                    navController.currentBackStackEntryFlow
                        .map { it.destination.route }
                        .first { route -> Routes.matchesBottomTabRoute(route, targetRoute) }
                }
            }
            if (reachedRoute != null && token == nextBottomTabRefreshToken) {
                bottomTabRefreshRequest = BottomTabRefreshRequest(targetRoute, token)
            }
        }
    }

    fun consumeBottomTabRefresh(token: Long) {
        if (bottomTabRefreshRequest?.token == token) {
            bottomTabRefreshRequest = null
        }
    }

    LaunchedEffect(currentRoute, bottomTabRefreshRequest?.token) {
        val request = bottomTabRefreshRequest
        if (request != null && !Routes.matchesBottomTabRoute(currentRoute, request.targetRoute)) {
            bottomTabRefreshRequest = null
        }
    }

    DisposableEffect(Unit) {
        onDispose { pendingBottomTabRefreshJob?.cancel() }
    }

    val useNavigationRail = isExpandedWidth(currentWindowWidthDp())
    val onTabSelect: (String) -> Unit = { route ->
        val isAlreadyOnTargetTab = Routes.matchesBottomTabRoute(currentRoute, route)
        when {
            // Library 特殊：已在 Library 再点 Library tab → 回根页，不导航不刷新
            route == Routes.LIBRARY && isAlreadyOnTargetTab -> {
                libraryRootResetToken++
            }
            // 已在目标 tab 再点（非 Library）→ 调度刷新（滚顶+刷新）
            isAlreadyOnTargetTab -> {
                scheduleBottomTabRefresh(route)
            }
            // 从其他 tab 切过来 → 只导航，不调度刷新（保留 restoreState 恢复滚动位置）；
            // 同时取消遗留的同 tab 刷新任务，否则它 600ms 后到点仍会向切回来的页面误发滚顶+刷新
            Routes.shouldNavigateBottomTab(currentRoute, route) -> {
                pendingBottomTabRefreshJob?.cancel()
                navController.navigate(route) {
                    popUpTo(Routes.HOME) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = Routes.shouldRestoreBottomTabState(route)
                }
            }
        }
    }

    KeepWindowInsetsActive()

    SharedTransitionLayout {
        androidx.compose.runtime.CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (showBottomBar && useNavigationRail) {
                    SideNavRail(
                        currentRoute = currentRoute,
                        onTabSelect = onTabSelect,
                    )
                }
                Scaffold(
                    modifier = Modifier.weight(1f),
                    bottomBar = {
                        if (showBottomBar && !useNavigationRail) {
                            BottomNavBar(
                                currentRoute = currentRoute,
                                onTabSelect = onTabSelect,
                            )
                        }
                    },
                    // 进出场页面共享 NavHost，顶部避让留给各页，避免返回时把退场中的头图推低。
                    contentWindowInsets = if (currentRoute == Routes.PLAYER) {
                        WindowInsets(0, 0, 0, 0)
                    } else {
                        ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                    },
                ) { innerPadding ->
                    VplayNavHost(
                        updates = updates,
                        appContainer = appContainer,
                        navController = navController,
                        startDestination = startDestination,
                        libraryRootResetToken = libraryRootResetToken,
                        bottomTabRefreshRequest = bottomTabRefreshRequest,
                        onBottomTabRefreshConsumed = ::consumeBottomTabRefresh,
                        navigationScrollState = navigationScrollState,
                        onSessionEnded = { expiredSession -> endSession(expiredSession) },
                        modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
                    )
                }
            }
        }
    }
}

/**
 * 只有失效 token 仍是当前会话的 token 时才清会话；
 * 重新登录后到达的旧 401（或已无会话时的重放事件）必须忽略。
 */
internal fun shouldExpireSession(currentSessionToken: String?, expiredToken: String): Boolean =
    currentSessionToken != null && currentSessionToken == expiredToken

/**
 * 401 收口：只有失效 token 仍是当前会话的 token 时才清会话并走登出通道。
 * 清会话必须先于登出，重复事件（replay=1、并发的多个 401）到达时当前会话已是 null，
 * 被 [shouldExpireSession] 直接丢弃，因此不会二次 Toast 或二次导航。
 *
 * 整个函数体都必须吞异常（取消除外）：`currentSessionToken()`（DataStore 损坏）或 `endSession()`
 * （停播放/导航）抛错会打断 VplayApp 里的 `authExpiryTokens.collect`，此后所有 401 事件都无人处理。
 * 无论处理结果如何都要清重放缓存，否则旧 token 会跟着 Activity 重建反复投放。
 */
internal suspend fun handleAuthExpiry(
    expiredToken: String,
    currentSessionToken: suspend () -> String?,
    clearSession: suspend (expectedToken: String) -> Boolean,
    endSession: () -> Unit,
    clearReplayCache: () -> Unit,
) {
    try {
        if (!shouldExpireSession(currentSessionToken(), expiredToken)) return
        val cleared = try {
            // 条件清：比对与落盘在同一次 DataStore 写入内完成，用户在此刻切号时不会误清新会话
            clearSession(expiredToken)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // 清会话失败也必须登出：失效 token 留在本地只会让后续每个请求继续 401
            Logger.w(TAG, "clear session on auth expiry failed", e)
            true
        }
        // 落盘时 token 已换成新会话（用户刚切号）：那是新会话的登录，不能踢
        if (cleared) endSession()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Logger.w(TAG, "handle auth expiry failed", e)
    } finally {
        clearReplayCache()
    }
}

/** 会话结束时停掉媒体服务里的播放：复用播放器退出语义，清空播放项后服务自行 stopSelf。 */
internal fun stopPlaybackForSessionEnd(context: Context, remaining: EmbySession? = null) {
    val targets = PlaybackSessionRegistry.mediaIdsToStop(remaining)
    if (targets.isEmpty()) return
    val future = MediaController.Builder(
        context,
        SessionToken(context, ComponentName(context, PlaybackService::class.java)),
    ).buildAsync()
    // 控制器回调可能在任意线程完成，Player 只能在本线程调用，统一切回主线程再停
    val mainHandler = Handler(context.mainLooper)
    future.addListener(
        {
            mainHandler.post {
                try {
                    val player = future.get()
                    val id = player.currentMediaItem?.mediaId
                    if (id in targets) stopPlaybackForExit(player)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Logger.w(TAG, "stop playback on session end failed", e)
                } finally {
                    MediaController.releaseFuture(future)
                }
            }
        },
        MoreExecutors.directExecutor(),
    )
}

private const val TAG = "VplayApp"
private const val BOTTOM_TAB_REFRESH_SETTLE_MS = 600L
private const val BOTTOM_TAB_REFRESH_ROUTE_TIMEOUT_MS = 2_000L

/**
 * 保持 Compose WindowInsetsHolder 始终处于订阅态（accessors >= 1）：
 * 进入播放页时 Scaffold 切到 WindowInsets(0) 且初始控条隐藏，若引用计数在 hide(systemBars) 动画中途
 * 跌回 0，InsetsListener 会提前反注册动画回调导致 runningAnimation 永久卡死，后续按键旋转后
 * displayCutout/statusBars 停留在竖屏旧值（顶栏向下偏移 106px）。
 */
@Composable
private fun KeepWindowInsetsActive() {
    WindowInsets.displayCutout
}
