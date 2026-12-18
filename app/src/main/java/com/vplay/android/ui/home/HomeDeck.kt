/*
 * 创建时间：2026-07-01 14:45:00
 *
 * 首页 Deck 布局：用真实 Emby 数据组织焦点海报、继续观看、最近添加和推荐。
 */

package com.vplay.android.ui.home

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.resolvePlaybackPositionTicks
import com.vplay.android.ui.components.AccountAvatar
import com.vplay.android.ui.components.DECK_CONTINUE_CARD_WIDTH
import com.vplay.android.ui.components.DECK_HOME_POSTER_WIDTH
import com.vplay.android.ui.components.DECK_SCREEN_HORIZONTAL_PADDING
import com.vplay.android.ui.components.DeckContinueWatchingCard
import com.vplay.android.ui.components.DeckHeroCard
import com.vplay.android.ui.components.DeckPosterCard
import com.vplay.android.ui.components.DeckSectionHeader
import com.vplay.android.ui.components.DetailLink
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.EpisodeTitle
import com.vplay.android.ui.components.PlayableThumbnail
import com.vplay.android.ui.components.VplayBrand
import com.vplay.android.ui.components.currentWindowWidthDp
import com.vplay.android.ui.components.isExpandedWidth
import com.vplay.android.ui.navigation.HOME_SCROLL_KEY
import com.vplay.android.ui.navigation.NavigationScrollState
import com.vplay.android.ui.navigation.resolveInitialScrollPosition
import kotlinx.coroutines.delay

private const val FEATURED_AUTOPLAY_INTERVAL_MILLIS = 5_000L
private const val HOME_ROW_PREVIEW_LIMIT = 10

@Composable
fun HomeDeckContent(
    data: HomeUiData,
    navigationScrollState: NavigationScrollState,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToPlayer: (String, Long) -> Unit,
    onNavigateToLibrary: (viewId: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onAccountClick: () -> Unit,
    onLoadLatestForView: (viewId: String) -> Unit,
    listState: LazyListState? = null,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    contentPadding: PaddingValues,
) {
    val wide = isExpandedWidth(currentWindowWidthDp())
    val lead = if (wide) null else data.resumeLead()
    val remaining = data.continueWatching.filterNot { it.id == lead?.id }
    val initialPosition = resolveInitialScrollPosition(
        savedPosition = navigationScrollState.snapshotFor(HOME_SCROLL_KEY),
        itemCount = homeListItemCount(data, wide),
    )
    val resolvedListState = listState ?: rememberLazyListState(
        initialFirstVisibleItemIndex = initialPosition.index,
        initialFirstVisibleItemScrollOffset = initialPosition.offset,
    )
    val saveScrollPosition = {
        navigationScrollState.save(
            routeKey = HOME_SCROLL_KEY,
            index = resolvedListState.firstVisibleItemIndex,
            offset = resolvedListState.firstVisibleItemScrollOffset,
        )
    }
    val openDetail: (String) -> Unit = { itemId ->
        saveScrollPosition()
        onNavigateToDetail(itemId)
    }
    val openPlayer: (String, Long) -> Unit = { itemId, resumeTicks ->
        saveScrollPosition()
        onNavigateToPlayer(itemId, resumeTicks)
    }
    // 搜索同样属于"离开首页"：不存快照会让 HOME_SCROLL_KEY 残留更早的旧位置，
    // 返回时旧快照会覆盖 saveable 恢复的真实位置（顶部被拉移）
    val openSearch: () -> Unit = {
        saveScrollPosition()
        onNavigateToSearch()
    }
    val featuredItems = data.featuredItems

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = resolvedListState,
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 14.dp,
            bottom = contentPadding.calculateBottomPadding() + 18.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            HomeDeckTopBar(
                onSearchClick = openSearch,
                account = data.session,
                onAccountClick = onAccountClick,
            )
        }

        if (lead != null) {
            item(key = "resume-lead") {
                HomeResumeLead(
                    item = lead,
                    session = data.session,
                    onDetail = openDetail,
                    onPlay = { openPlayer(lead.id, resolvePlaybackPositionTicks(lead)) },
                )
            }
        } else if (featuredItems.isNotEmpty()) {
            item(key = "home-featured") {
                if (wide) {
                    FeaturedCarousel(
                        items = featuredItems,
                        serverUrl = data.session.serverUrl,
                        apiKey = data.session.accessToken,
                        onNavigateToDetail = openDetail,
                    )
                } else {
                    val featured = featuredItems.first()
                    DeckHeroCard(
                        item = featured,
                        serverUrl = data.session.serverUrl,
                        apiKey = data.session.accessToken,
                        onClick = { openDetail(featured.id) },
                        modifier = Modifier.padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
                    )
                }
            }
        }

        if (remaining.isNotEmpty()) {
            item {
                DeckSectionHeader(title = "继续观看")
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(if (wide) remaining.take(HOME_ROW_PREVIEW_LIMIT) else remaining, key = { it.id }) { item ->
                        DeckContinueWatchingCard(
                            item = item,
                            serverUrl = data.session.serverUrl,
                            apiKey = data.session.accessToken,
                            onOpenDetail = { openDetail(item.id) },
                            onPlay = {
                                openPlayer(
                                    item.id,
                                    resolvePlaybackPositionTicks(item),
                                )
                            },
                            modifier = Modifier.width(if (wide) DECK_CONTINUE_CARD_WIDTH else 150.dp),
                        )
                    }
                }
            }
        }

        items(data.views, key = { it.id }) { view ->
            val latestState = data.latestByView[view.id]
            LaunchedEffect(view.id, latestState) {
                if (latestState is LatestByViewState.Idle) {
                    onLoadLatestForView(view.id)
                }
            }
            if (latestState is LatestByViewState.Loaded && latestState.items.isNotEmpty()) {
                DeckSectionHeader(
                    title = view.name,
                    onAction = {
                        saveScrollPosition()
                        onNavigateToLibrary(view.id)
                    },
                )
                PosterRow(
                    items = latestState.items,
                    serverUrl = data.session.serverUrl,
                    apiKey = data.session.accessToken,
                    onNavigateToDetail = openDetail,
                    animatedVisibilityScope = null,
                    newBadgeIds = data.newBadgeIdsByView[view.id].orEmpty(),
                )
            }
        }
    }
}

@Composable
private fun FeaturedCarousel(
    items: List<BaseItem>,
    serverUrl: String,
    apiKey: String,
    onNavigateToDetail: (String) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { items.size })
    var isAnimating by remember(items) { mutableStateOf(false) }
    var pressedPage by remember { mutableStateOf<Int?>(null) }
    val pressed = pressedPage != null
    val dragged by pagerState.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(items.size, pagerState.settledPage, pressed, dragged) {
        if (items.size < 2 || pressed || dragged) {
            return@LaunchedEffect
        }
        delay(FEATURED_AUTOPLAY_INTERVAL_MILLIS)
        val targetPage = advanceCarouselIndex(
            currentIndex = pagerState.settledPage,
            total = items.size,
            delta = 1,
            isAnimating = isAnimating || pagerState.isScrollInProgress,
        ) ?: return@LaunchedEffect
        isAnimating = true
        try {
            pagerState.animateScrollToPage(targetPage)
        } finally {
            isAnimating = false
        }
    }

    HorizontalPager(
        state = pagerState,
        pageSize = PageSize.Fixed(440.dp),
        contentPadding = PaddingValues(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
        pageSpacing = 14.dp,
        beyondViewportPageCount = 1,
        modifier = Modifier.fillMaxWidth(),
    ) { page ->
        val item = items[page]
        val interactionSource = remember(item.id) { MutableInteractionSource() }
        val pagePressed by interactionSource.collectIsPressedAsState()
        LaunchedEffect(pagePressed) {
            if (pagePressed) {
                pressedPage = page
                if (!dragged) pagerState.scrollToPage(page)
            } else if (pressedPage == page) {
                pressedPage = null
            }
        }
        DeckHeroCard(
            item = item,
            serverUrl = serverUrl,
            apiKey = apiKey,
            onClick = { onNavigateToDetail(item.id) },
            interactionSource = interactionSource,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp)),
        )
    }
}

@Composable
internal fun HomeResumeLead(
    item: BaseItem,
    session: EmbySession,
    onDetail: (String) -> Unit,
    onPlay: () -> Unit,
) {
    val episode = item.type == "Episode"
    val posterId = item.seriesId?.takeIf { episode && it.isNotBlank() } ?: item.id
    val title = item.seriesName?.takeIf { episode && it.isNotBlank() } ?: item.name
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING, vertical = 4.dp)
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 海报跟随右栏高度，图片加载和标题换行都不改变两列的对齐方式。
        Box(
            modifier = Modifier.weight(0.40f).fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics { contentDescription = title }
                .clickable(onClickLabel = "查看详情") { onDetail(posterId) },
        ) {
            EmbyImage(
                serverUrl = session.serverUrl,
                apiKey = session.accessToken,
                itemId = posterId,
                imageType = "Primary",
                imageTag = if (episode) item.seriesPrimaryImageTag else item.imageTags["Primary"],
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
            )
        }
        Column(modifier = Modifier.weight(0.60f)) {
            DetailLink(onClick = { onDetail(posterId) }, contentAlignment = Alignment.Top) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Heading),
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PlayableThumbnail(
                item, session.serverUrl, session.accessToken, onPlay,
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
            )
            DetailLink(onClick = { onDetail(item.id) }, contentAlignment = Alignment.Bottom) {
                if (episode) {
                    EpisodeTitle(item)
                } else {
                    val remaining = (item.runTimeTicks ?: 0L) - resolvePlaybackPositionTicks(item)
                    Text(
                        text = if (remaining > 0L) "剩余 ${(remaining + 599_999_999L) / 600_000_000L} 分钟" else "继续观看",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeDeckTopBar(
    onSearchClick: () -> Unit,
    account: EmbySession,
    onAccountClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VplayBrand(modifier = Modifier.weight(1f))
        IconButton(onClick = onSearchClick) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = "搜索",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = onAccountClick) {
            AccountAvatar(
                session = account,
                size = 34.dp,
            )
        }
    }
}

@Composable
private fun PosterRow(
    items: List<BaseItem>,
    serverUrl: String,
    apiKey: String,
    onNavigateToDetail: (String) -> Unit,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    newBadgeIds: Set<String> = emptySet(),
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items.take(HOME_ROW_PREVIEW_LIMIT), key = { it.id }) { item ->
            DeckPosterCard(
                item = item,
                serverUrl = serverUrl,
                apiKey = apiKey,
                onClick = { onNavigateToDetail(item.id) },
                animatedVisibilityScope = animatedVisibilityScope,
                sharedKey = if (animatedVisibilityScope != null) "poster-${item.id}" else null,
                showNewBadge = item.id in newBadgeIds,
                modifier = Modifier.width(DECK_HOME_POSTER_WIDTH),
            )
        }
    }
}

private fun advanceCarouselIndex(
    currentIndex: Int,
    total: Int,
    delta: Int,
    isAnimating: Boolean,
): Int? {
    if (isAnimating || total < 2) {
        return null
    }
    return ((currentIndex + delta) % total + total) % total
}

// HomeScreen 初始化滚动位置也要按同一公式换算 itemCount，跨文件复用故放宽为 internal；
// 列表分区结构调整时只改这一处
internal fun homeListItemCount(data: HomeUiData, wide: Boolean): Int {
    val lead = !wide && data.resumeLead() != null
    val hasRow = data.continueWatching.size > (if (lead) 1 else 0)
    return 1 + (if (lead || data.featuredItems.isNotEmpty()) 1 else 0) +
        (if (hasRow) 2 else 0) + data.views.size
}
