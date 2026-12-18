/*
 * 创建时间：2026-06-27 14:00:00
 *
 * 媒体详情屏幕：展示单个媒体项的详细信息。
 */

package com.vplay.android.ui.detail

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.createPlaybackPlaylistSeed
import com.vplay.android.domain.model.resolvePlaybackPositionTicks
import com.vplay.android.playback.PendingPlaybackOptions
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.LoadingState
import com.vplay.android.ui.navigation.NavigationScrollState
import com.vplay.android.ui.navigation.detailScrollKey
import com.vplay.android.ui.navigation.resolveInitialScrollPosition
import com.vplay.android.ui.theme.DURATION_MEDIUM
import com.vplay.android.ui.theme.DURATION_SHORT
import com.vplay.android.ui.theme.VplayEmphasizedEasing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    viewModel: DetailViewModel,
    // 本 entry 的媒体项 id：滚动语义需在 Success 之前就能算出滚动键
    itemId: String,
    onNavigateBack: () -> Unit,
    onNavigateToPlayer: (itemId: String, resumeTicks: Long?, playlistSeed: PlaybackPlaylistSeed?) -> Unit,
    onNavigateToPerson: (personId: String) -> Unit,
    // 详情内下钻（相似项、单集）走路由导航，保持 NavBackStackEntry 与屏幕内容一致
    onNavigateToDetail: (itemId: String) -> Unit,
    // 保留来源页，切集后可返回原来的选集位置
    onSwitchEpisode: (episodeId: String) -> Unit = onNavigateToDetail,
    // 所属剧集：优先 pop 回栈内 Series，避免叠两层同一剧集
    onNavigateToParentSeries: (seriesId: String) -> Unit,
    onNavigateToHome: () -> Unit,
    navigationScrollState: NavigationScrollState,
    // NavHost composable 可见性作用域，详情头海报与列表卡片做 hero 共享元素
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var detailDialog by remember { mutableStateOf<String?>(null) }
    // 先消费状态再展示：离开/重进页面不会重放同一条提示。
    // 收集式 effect 用稳定 key，消费清空 refreshError 不会取消正在显示的 Snackbar；
    // 展示由消费前的局部快照驱动，「查看详细」用的也是消费前捕获的原文
    var pendingRefreshError by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { state ->
            val success = state as? DetailUiState.Success ?: return@collect
            val message = success.refreshError ?: return@collect
            pendingRefreshError = message to success.refreshErrorDetail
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

    val successState = uiState as? DetailUiState.Success
    fun playItem(state: DetailUiState.Success, target: BaseItem) {
        // 切换到另一集时不能沿用顶部续播目标的源和轨道。
        if (target.id == state.playbackTarget?.id) {
            PendingPlaybackOptions.set(
                mediaSourceId = state.selectedMediaSourceId,
                audioIndex = state.selectedAudioIndex,
                subtitleIndex = state.selectedSubtitleIndex,
            )
        } else {
            PendingPlaybackOptions.set()
        }
        onNavigateToPlayer(
            target.id,
            resolvePlaybackPositionTicks(target).takeIf { it > 0 },
            buildDetailPlaybackPlaylistSeed(state, target),
        )
    }

    val parentSeriesId = successState?.parentSeriesId
    var showOverflowMenu by remember { mutableStateOf(false) }

    // 滚动语义（首帧就位，不做渲染后纠正）：
    // - 外部新进入（收藏/首页/媒体库）→ 首帧显示顶部；
    // - 页内下钻（单集/播放/演职/相似/所属剧集）返回同一 entry → 首帧返回原位置。
    // rememberSaveable 在返回栈恢复时保持 true，新 backstack entry 首次组合恒为 false；
    // 新进入同时清掉进程级旧快照，避免 Error→重试→Success 之类的分支重组误用过期位置。
    var hasShownContent by rememberSaveable { mutableStateOf(false) }
    val isFreshDetailEntry = !hasShownContent
    LaunchedEffect(itemId) {
        if (isFreshDetailEntry) navigationScrollState.clear(detailScrollKey(itemId))
    }

    // 剧集总页和单集页共用同季预览。
    // 从预览页下钻后，返回同一季的检索与排序。
    var showEpisodePreview by rememberSaveable(itemId) { mutableStateOf(false) }
    var previewSortOrder by rememberSaveable(itemId) { mutableStateOf(EpisodePreviewSortOrder.ASCENDING) }
    var previewSearchQuery by rememberSaveable(itemId) { mutableStateOf("") }
    val isEpisodePreviewVisible = showEpisodePreview &&
        successState != null && successState.episodes.isNotEmpty()
    val activity = LocalActivity.current
    if (activity != null && successState != null && !isEpisodePreviewVisible) {
        LifecycleResumeEffect(activity) {
            val window = activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val previous = controller.isAppearanceLightStatusBars
            controller.isAppearanceLightStatusBars = false
            onPauseOrDispose { controller.isAppearanceLightStatusBars = previous }
        }
    }
    // 海报莫奈强调色提升到 AnimatedContent 外部共享一份，避免进入/退出预览页过渡首帧闪回默认主题色及重复采样
    val detailAccentColor = if (successState != null) {
        rememberDetailAccentColor(
            item = successState.item,
            serverUrl = successState.session.serverUrl,
            apiKey = successState.session.accessToken,
        )
    } else {
        androidx.compose.material3.MaterialTheme.colorScheme.primary
    }

    // 剧集预览二级页过渡动画：与 VplayNavHost 下钻/返回全局过渡对齐（进入右滑入+淡入，返回右滑出+淡出）
    AnimatedContent(
        targetState = isEpisodePreviewVisible,
        transitionSpec = {
            if (targetState) {
                (
                    slideInHorizontally(
                        animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                        initialOffsetX = { it / 3 },
                    ) + fadeIn(
                        animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                    )
                    ).togetherWith(
                    fadeOut(
                        animationSpec = tween(durationMillis = DURATION_SHORT, easing = VplayEmphasizedEasing),
                    ),
                ).apply {
                    targetContentZIndex = 1f
                }
            } else {
                fadeIn(
                    animationSpec = tween(durationMillis = DURATION_SHORT, easing = VplayEmphasizedEasing),
                ).togetherWith(
                    slideOutHorizontally(
                        animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                        targetOffsetX = { it / 3 },
                    ) + fadeOut(
                        animationSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                    ),
                ).apply {
                    targetContentZIndex = 0f
                }
            }
        },
        label = "EpisodeSeasonPreviewTransition",
        modifier = modifier.fillMaxSize(),
    ) { showPreview ->
        if (showPreview && successState != null) {
            EpisodeSeasonPreviewPage(
                currentEpisode = successState.item,
                seasonName = successState.seasons?.firstOrNull { it.id == successState.selectedSeasonId }?.name,
                episodes = successState.episodes,
                parentSeriesName = successState.parentSeriesName,
                serverUrl = successState.session.serverUrl,
                apiKey = successState.session.accessToken,
                accentColor = detailAccentColor,
                sortOrder = previewSortOrder,
                onSortOrderChange = { previewSortOrder = it },
                searchQuery = previewSearchQuery,
                onSearchQueryChange = { previewSearchQuery = it },
                onPlayEpisode = { playItem(successState, it) },
                onEpisodeClick = { episodeId ->
                    if (episodeId != successState.item.id) {
                        onSwitchEpisode(episodeId)
                    } else {
                        showEpisodePreview = false
                    }
                },
                onParentSeriesClick = successState.parentSeriesId?.let { seriesId ->
                    { onNavigateToParentSeries(seriesId) }
                },
                onDismiss = { showEpisodePreview = false },
                backHandlerEnabled = showEpisodePreview,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val scrollKey = detailScrollKey(itemId)
            val listState = successState?.let { success ->
                val itemCount = detailListItemCount(
                    item = success.item,
                    people = success.people,
                    similar = success.similar,
                    seasons = success.seasons,
                    episodes = success.episodes,
                )
                val initialPosition = resolveInitialScrollPosition(
                    // 仅下钻返回（hasShownContent 由返回栈恢复）使用快照；新进入恒为 null → 首帧顶部
                    savedPosition = navigationScrollState.snapshotFor(scrollKey)
                        .takeIf { hasShownContent },
                    itemCount = itemCount,
                )
                rememberLazyListState(
                    initialFirstVisibleItemIndex = initialPosition.index,
                    initialFirstVisibleItemScrollOffset = initialPosition.offset,
                )
            }
            val threshold = with(LocalDensity.current) { 96.dp.roundToPx() }
            val collapsed by remember(listState, threshold) {
                derivedStateOf {
                    listState != null && (listState.firstVisibleItemIndex > 0 ||
                        listState.firstVisibleItemScrollOffset > threshold)
                }
            }
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        title = {
                            if (collapsed) {
                                Text(
                                    text = successState?.item?.name.orEmpty(),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        modifier = Modifier.background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.74f), Color.Transparent),
                            ),
                        ),
                        navigationIcon = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 4.dp),
                            ) {
                                IconButton(
                                    onClick = onNavigateBack,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.28f)),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "返回",
                                        tint = Color.White,
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                // 回首页是高频操作，与返回同风格圆钮放在旁边，不埋进更多
                                IconButton(
                                    onClick = onNavigateToHome,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.28f)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Home,
                                        contentDescription = "回首页",
                                        tint = Color.White,
                                    )
                                }
                            }
                        },
                        actions = {
                            if (parentSeriesId != null) {
                                Box {
                                    IconButton(
                                        onClick = { showOverflowMenu = true },
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.28f)),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.MoreVert,
                                            contentDescription = "更多",
                                            tint = Color.White,
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showOverflowMenu,
                                        onDismissRequest = { showOverflowMenu = false },
                                        containerColor = Color(0xFF1C1C1E),
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "查看所属剧集",
                                                    color = Color.White,
                                                )
                                            },
                                            onClick = {
                                                showOverflowMenu = false
                                                onNavigateToParentSeries(parentSeriesId)
                                            },
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = if (collapsed) Color(0xFF17171A) else Color.Transparent,
                        ),
                    )
                },
                modifier = Modifier.fillMaxSize(),
            ) { innerPadding ->
                when (uiState) {
                    is DetailUiState.Loading -> {
                        LoadingState(
                            modifier = Modifier.padding(innerPadding),
                            message = "加载中...",
                        )
                    }
                    is DetailUiState.Error -> {
                        ErrorState(
                            modifier = Modifier.padding(innerPadding),
                            message = (uiState as DetailUiState.Error).message,
                            detail = (uiState as DetailUiState.Error).detail,
                            onRetry = { viewModel.retry() },
                        )
                    }
                    is DetailUiState.Success -> {
                        val success = uiState as DetailUiState.Success
                        checkNotNull(listState)
                        // 内容已渲染过：此后同一 entry 的返回才允许快照恢复（不影响当前帧定位）
                        LaunchedEffect(success.item.id) { hasShownContent = true }
                        // 下钻前写滚动快照，返回时 LazyList 用 initial 恢复，避免剧集详情滚回顶部
                        val saveScroll = {
                            navigationScrollState.save(
                                routeKey = scrollKey,
                                index = listState.firstVisibleItemIndex,
                                offset = listState.firstVisibleItemScrollOffset,
                            )
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            DetailContent(
                                item = success.item,
                                people = success.people,
                                similar = success.similar,
                                seasons = success.seasons,
                                episodes = success.episodes,
                                selectedSeasonId = success.selectedSeasonId,
                                seasonRequest = success.seasonRequest,
                                parentSeriesId = success.parentSeriesId,
                                parentSeriesName = success.parentSeriesName,
                                sessionServerUrl = success.session.serverUrl,
                                sessionApiKey = success.session.accessToken,
                                accentColor = detailAccentColor,
                                animatedVisibilityScope = animatedVisibilityScope,
                                canPlay = success.playbackTarget != null,
                                playbackTarget = success.playbackTarget,
                                isPlaybackTargetResume = success.isPlaybackTargetResume,
                                streamsLoading = success.streamsLoading || (success.isRefreshing && success.mediaSources.isEmpty()),
                                mediaSources = success.mediaSources,
                                selectedMediaSourceId = success.selectedMediaSourceId,
                                selectedAudioIndex = success.selectedAudioIndex,
                                selectedSubtitleIndex = success.selectedSubtitleIndex,
                                listState = listState,
                                onPlayClick = {
                                    success.playbackTarget?.let { target ->
                                        saveScroll()
                                        playItem(success, target)
                                    }
                                },
                                onPlayEpisode = { episode ->
                                    saveScroll()
                                    playItem(success, episode)
                                },
                                onFavoriteClick = { viewModel.toggleFavorite() },
                                onPlayedClick = { viewModel.togglePlayed() },
                                onPersonClick = { personId ->
                                    saveScroll()
                                    onNavigateToPerson(personId)
                                },
                                onSimilarItemClick = { itemId ->
                                    saveScroll()
                                    onNavigateToDetail(itemId)
                                },
                                onSeasonClick = { seasonId ->
                                    if (seasonId != success.selectedSeasonId) previewSearchQuery = ""
                                    viewModel.loadEpisodes(seasonId)
                                },
                                onChapterClick = { ticks ->
                                    success.playbackTarget?.let { target ->
                                        saveScroll()
                                        PendingPlaybackOptions.set(
                                            mediaSourceId = success.selectedMediaSourceId,
                                            audioIndex = success.selectedAudioIndex,
                                            subtitleIndex = success.selectedSubtitleIndex,
                                        )
                                        onNavigateToPlayer(target.id, ticks, buildDetailPlaybackPlaylistSeed(success))
                                    }
                                },
                                onEpisodeClick = { episodeId ->
                                    saveScroll()
                                    onNavigateToDetail(episodeId)
                                },
                                onSwitchEpisode = { episodeId ->
                                    if (episodeId != success.item.id) {
                                        saveScroll()
                                        onSwitchEpisode(episodeId)
                                    }
                                },
                                onOpenEpisodePreview = {
                                    saveScroll()
                                    showEpisodePreview = true
                                },
                                onParentSeriesClick = success.parentSeriesId?.let { seriesId ->
                                    {
                                        saveScroll()
                                        onNavigateToParentSeries(seriesId)
                                    }
                                },
                                onSelectMediaSource = viewModel::selectMediaSource,
                                onSelectAudioIndex = viewModel::selectAudioIndex,
                                onSelectSubtitleIndex = viewModel::selectSubtitleIndex,
                                contentPadding = innerPadding,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 详情内容（无状态 UI）
 *
 * @param item 媒体项
 * @param people 演职人员列表
 * @param similar 相似推荐列表
 * @param seasons 季列表（仅 Series）
 * @param sessionServerUrl 服务器地址（用于图片加载）
 * @param sessionApiKey API Key（用于图片加载）
 * @param onPlayClick 播放按钮点击
 * @param onFavoriteClick 收藏按钮点击
 * @param onPlayedClick 已播按钮点击
 * @param onPersonClick 演职人员点击
 * @param onSimilarItemClick 相似项点击
 * @param contentPadding 内容内边距
 */
@Composable
private fun DetailContent(
    item: BaseItem,
    people: List<Person>,
    similar: List<BaseItem>,
    seasons: List<BaseItem>?,
    episodes: List<BaseItem>,
    selectedSeasonId: String?,
    seasonRequest: SeasonRequest?,
    parentSeriesId: String?,
    parentSeriesName: String?,
    sessionServerUrl: String,
    sessionApiKey: String,
    accentColor: Color,
    canPlay: Boolean,
    playbackTarget: BaseItem?,
    isPlaybackTargetResume: Boolean,
    streamsLoading: Boolean,
    mediaSources: List<MediaSource>,
    selectedMediaSourceId: String?,
    selectedAudioIndex: Int?,
    selectedSubtitleIndex: Int?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onPlayClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    onPlayedClick: () -> Unit,
    onPersonClick: (personId: String) -> Unit,
    onSimilarItemClick: (itemId: String) -> Unit,
    onSeasonClick: (seasonId: String) -> Unit,
    onChapterClick: (ticks: Long) -> Unit,
    onEpisodeClick: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    onSwitchEpisode: (itemId: String) -> Unit,
    onOpenEpisodePreview: () -> Unit,
    onParentSeriesClick: (() -> Unit)?,
    onSelectMediaSource: (String) -> Unit,
    onSelectAudioIndex: (Int) -> Unit,
    onSelectSubtitleIndex: (Int?) -> Unit,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    contentPadding: PaddingValues,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                bottom = contentPadding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            // 头图与媒体信息
            item {
                DetailHeader(
                    item = item,
                    serverUrl = sessionServerUrl,
                    apiKey = sessionApiKey,
                    animatedVisibilityScope = animatedVisibilityScope,
                    accentColor = accentColor,
                    parentSeriesId = parentSeriesId,
                    parentSeriesName = parentSeriesName,
                    onParentSeriesClick = onParentSeriesClick,
                )
            }

            // 进度跟随播放目标，允许跨季续播。
            item {
                DetailActions(
                    item = item,
                    playbackTarget = playbackTarget,
                    isPlaybackTargetResume = isPlaybackTargetResume,
                    accentColor = accentColor,
                    canPlay = canPlay,
                    onPlayClick = onPlayClick,
                    onFavoriteClick = onFavoriteClick,
                    onPlayedClick = onPlayedClick,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                )
                // 异步轨道放在播控下方，避免将播放按钮推离手指。
                if (streamsLoading) {
                    Spacer(Modifier.height(48.dp))
                } else {
                    DetailStreamOptions(
                        mediaSources = mediaSources,
                        selectedMediaSourceId = selectedMediaSourceId,
                        selectedAudioIndex = selectedAudioIndex,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        onSelectMediaSource = onSelectMediaSource,
                        onSelectAudioIndex = onSelectAudioIndex,
                        onSelectSubtitleIndex = onSelectSubtitleIndex,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }

            if (hasDetailEpisodeSection(item, seasons, episodes)) {
                item(key = "episode-section") {
                    DetailEpisodeSection(
                        item = item,
                        seasons = seasons.orEmpty(),
                        selectedSeasonId = selectedSeasonId,
                        request = seasonRequest,
                        episodes = episodes,
                        playbackTarget = playbackTarget,
                        serverUrl = sessionServerUrl,
                        apiKey = sessionApiKey,
                        accentColor = accentColor,
                        onSeasonClick = onSeasonClick,
                        onPlayEpisode = onPlayEpisode,
                        onEpisodeClick = if (item.type == "Series") onEpisodeClick else onSwitchEpisode,
                        onOpenPreview = onOpenEpisodePreview,
                    )
                }
            }

            if (item.overview.isNotEmpty()) {
                item {
                    DetailOverview(
                        overview = item.overview,
                        accentColor = accentColor,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            if (people.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = "演职人员",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                item {
                    PeopleRow(
                        people = people,
                        serverUrl = sessionServerUrl,
                        apiKey = sessionApiKey,
                        onPersonClick = onPersonClick,
                    )
                }
            }

            if (item.type?.equals("Series", ignoreCase = true) != true && item.chapters.size > 1) {
                item {
                    SectionHeader(
                        title = "章节",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                item {
                    ChaptersRow(
                        itemId = item.id,
                        chapters = item.chapters,
                        serverUrl = sessionServerUrl,
                        apiKey = sessionApiKey,
                        accentColor = accentColor,
                        onChapterClick = onChapterClick,
                    )
                }
            }

            // 相似推荐固定在最后。
            if (similar.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = "相似推荐",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                item {
                    SimilarRow(
                        items = similar,
                        serverUrl = sessionServerUrl,
                        apiKey = sessionApiKey,
                        onItemClick = onSimilarItemClick,
                    )
                }
            }
        }
    }
}

/**
 * 构建详情起播的播放列表种子：仅当被点条目归属当前已加载季时才复用当前 episodes，
 * 避免剧集页浏览其他季时把跨季续播目标混进错误季的播放列表。
 */
internal fun buildDetailPlaybackPlaylistSeed(
    success: DetailUiState.Success,
    target: BaseItem? = success.playbackTarget,
): PlaybackPlaylistSeed? {
    target ?: return null
    val targetMatchesLoadedSeason =
        success.episodes.any { it.id == target.id } &&
            (target.seasonId == null || success.selectedSeasonId == null || target.seasonId == success.selectedSeasonId)
    return createPlaybackPlaylistSeed(
        userId = success.session.userId,
        currentItem = target,
        episodes = if (targetMatchesLoadedSeason) success.episodes else emptyList(),
        seriesIdOverride = success.item.id.takeIf { success.item.type == "Series" } ?: success.parentSeriesId,
        seasonIdOverride = if (targetMatchesLoadedSeason) success.selectedSeasonId else target.seasonId,
    )
}

private fun hasDetailEpisodeSection(item: BaseItem, seasons: List<BaseItem>?, episodes: List<BaseItem>): Boolean =
    when (item.type) {
        "Series" -> !seasons.isNullOrEmpty()
        "Episode" -> episodes.isNotEmpty() || (!item.seasonId.isNullOrBlank() && !item.seriesId.isNullOrBlank())
        else -> false
    }

/** 与 LazyColumn 真实 item 数对齐，供返回时 clamp 滚动快照 */
internal fun detailListItemCount(
    item: BaseItem,
    people: List<Person>,
    similar: List<BaseItem>,
    seasons: List<BaseItem>?,
    episodes: List<BaseItem>,
): Int {
    var count = 2 // header + actions
    if (item.overview.isNotEmpty()) count++
    if (hasDetailEpisodeSection(item, seasons, episodes)) count++
    if (people.isNotEmpty()) count += 2
    if (similar.isNotEmpty()) count += 2
    if (item.type?.equals("Series", ignoreCase = true) != true && item.chapters.size > 1) {
        count += 2
    }
    return count.coerceAtLeast(1)
}
