/*
 * 创建时间：2026-06-27 14:30:00
 *
 * 演职人员屏幕：显示人员详情和相关作品列表。
 *
 * 设计原则：
 * - Scaffold + LargeTopAppBar（返回按钮 + 人员名字）
 * - LazyColumn 可滚动布局
 * - Material 3 Expressive 大圆角设计
 *
 * UI 结构（从上到下）：
 * - 头像（圆形 120dp）+ 名字 + 类型 + 出生年份
 * - 简介（如有）
 * - 出生地（如有）
 * - 电影作品 section（如有）
 * - 剧集作品 section（如有）
 * - 单集作品 section（如有）
 *
 * 空 section 移除：
 * - 某类作品为空时，该 section 不显示（对齐桌面端）
 *
 * 作品卡片：
 * - 电影/剧集：MediaItemCard 竖海报 + LazyRow
 * - 单集：16:9 横条（对齐收藏页 FavoriteEpisodeRow），不用竖海报
 *
 * 触摸目标：
 * - 所有可点击元素至少 48dp
 */

package com.vplay.android.ui.person

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.ErrorState
import com.vplay.android.ui.components.LoadingState
import com.vplay.android.ui.components.MediaItemCard
import com.vplay.android.ui.components.PlayableEpisodeRow
import com.vplay.android.ui.components.VplayElevatedCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(
    viewModel: PersonViewModel,
    personId: String,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    // 触发加载
    androidx.compose.runtime.LaunchedEffect(personId) {
        viewModel.load(personId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    when (uiState) {
                        is PersonUiState.Success -> {
                            Text(
                                text = (uiState as PersonUiState.Success).data.detail.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        else -> Text("人员详情")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        modifier = modifier,
    ) { innerPadding ->
        when (uiState) {
            is PersonUiState.Loading -> {
                LoadingState(
                    modifier = Modifier.padding(innerPadding),
                    message = "加载中...",
                )
            }
            is PersonUiState.Error -> {
                ErrorState(
                    modifier = Modifier.padding(innerPadding),
                    message = (uiState as PersonUiState.Error).message,
                    detail = (uiState as PersonUiState.Error).detail,
                    onRetry = { viewModel.retry() },
                )
            }
            is PersonUiState.Success -> {
                val successState = uiState as PersonUiState.Success
                PersonContent(
                    data = successState.data,
                    listState = listState,
                    onNavigateToDetail = onNavigateToDetail,
                    onPlayEpisode = onPlayEpisode,
                    contentPadding = innerPadding,
                )
            }
        }
    }
}

/**
 * Person 页内容（无状态 UI）
 *
 * @param data PersonUiData
 * @param onNavigateToDetail 作品点击回调
 * @param contentPadding Scaffold 的 innerPadding
 */
@Composable
private fun PersonContent(
    data: PersonUiData,
    listState: LazyListState,
    onNavigateToDetail: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    contentPadding: PaddingValues,
) {
    val serverUrl = data.session.serverUrl
    val apiKey = data.session.accessToken

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
    ) {
        // 头部：头像 + 名字 + 类型 + 出生年份
        item {
            PersonHeader(
                detail = data.detail,
                serverUrl = serverUrl,
                apiKey = apiKey,
            )
        }

        // 简介
        if (data.detail.overview.isNotEmpty()) {
            item {
                PersonOverview(
                    overview = data.detail.overview,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // 出生地
        if (data.detail.productionLocations.isNotEmpty()) {
            item {
                PersonLocations(
                    locations = data.detail.productionLocations,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        // 电影作品 section（如有）
        if (data.movieWorks.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "电影",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item {
                WorksRow(
                    items = data.movieWorks,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    onItemClick = onNavigateToDetail,
                )
            }
        }

        // 剧集作品 section（如有）
        if (data.seriesWorks.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "剧集",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item {
                WorksRow(
                    items = data.seriesWorks,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    onItemClick = onNavigateToDetail,
                )
            }
        }

        // 单集：整行横条，不用竖海报 LazyRow（对齐收藏页）
        if (data.episodeWorks.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "单集",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(data.episodeWorks, key = { it.id }) { episode ->
                PlayableEpisodeRow(
                    item = episode,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    onDetail = { onNavigateToDetail(episode.id) },
                    onPlay = { onPlayEpisode(episode) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/**
 * Person 页头部（头像 + 名字 + 类型 + 出生年份）
 */
@Composable
private fun PersonHeader(
    detail: PersonDetail,
    serverUrl: String,
    apiKey: String,
) {
    val primaryImageTag = detail.primaryImageTag ?: detail.imageTags["Primary"]

    Box(
        modifier = Modifier.fillMaxWidth(),
    ) {
        // 背景图片层
        if (primaryImageTag != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp),
            ) {
                EmbyImage(
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    itemId = detail.id,
                    imageType = "Primary",
                    imageTag = primaryImageTag,
                    modifier = Modifier.fillMaxSize(),
                    maxWidth = 400,
                    contentScale = ContentScale.Crop,
                    contentDescription = null,
                )
                // 半透明遮罩
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)),
                )
                // 渐变遮罩
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.surface,
                                ),
                            )
                        ),
                )
            }
        }

        // 头像 + 信息
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 头像（圆形）
            if (primaryImageTag != null) {
                EmbyImage(
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    itemId = detail.id,
                    imageType = "Primary",
                    imageTag = primaryImageTag,
                    modifier = Modifier
                        .size(120.dp)
                        .clip(CircleShape),
                    maxWidth = 400,
                    contentScale = ContentScale.Crop,
                    contentDescription = detail.name,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 名字
            Text(
                text = detail.name,
                style = MaterialTheme.typography.headlineMedium,
            )

            Spacer(modifier = Modifier.height(8.dp))

            // 类型 + 出生年份
            val metaParts = mutableListOf<String>()
            detail.type?.let { metaParts.add(it) }
            detail.productionYear?.let { metaParts.add(it.toString()) }

            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Person 页简介
 */
@Composable
private fun PersonOverview(
    overview: String,
    modifier: Modifier = Modifier,
) {
    VplayElevatedCard(modifier = modifier) {
        Column(
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                text = "简介",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = overview,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Person 页出生地
 */
@Composable
private fun PersonLocations(
    locations: List<String>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "出生地：",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = locations.joinToString(", "),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * Section 标题
 */
@Composable
private fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier,
    )
}

/**
 * 电影/剧集横向列表（竖海报）
 */
@Composable
private fun WorksRow(
    items: List<BaseItem>,
    serverUrl: String,
    apiKey: String,
    onItemClick: (itemId: String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items, key = { it.id }) { item ->
            MediaItemCard(
                item = item,
                serverUrl = serverUrl,
                apiKey = apiKey,
                onClick = { onItemClick(item.id) },
                modifier = Modifier.width(160.dp),
            )
        }
    }
}
