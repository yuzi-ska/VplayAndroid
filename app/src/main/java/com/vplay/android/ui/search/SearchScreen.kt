/*
 * 创建时间：2026-07-03 18:20:00
 *
 * 搜索屏幕：顶部输入框 + 类型过滤 chips + 混合形态结果列表。
 *
 * 混合形态（用户选定）：电影/剧集用 3 列竖海报（DeckPosterCard），单集用整行横条
 * （缩略图 + SxxExx·标题 + 剧名）——同一 LazyVerticalGrid 内用 GridItemSpan 混排，
 * 顺序保持打分排序（单集有 -100 降权天然靠后）。
 *
 * 状态呈现：
 * - 远程查询中只在输入框尾部转小圈，不整屏 loading（防 CLS 抖动）
 * - 远程失败显示行内提示条 + 重试，本地结果保留
 * - 空态区分"输入至少 2 个字符"与"未找到相关内容"
 */

package com.vplay.android.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.search.ALL_LIBRARY_SEARCH_ITEM_TYPES
import com.vplay.android.domain.search.LibrarySearchItemType
import com.vplay.android.domain.search.SEARCH_MIN_QUERY_LENGTH
import com.vplay.android.domain.search.normalizeSearchText
import com.vplay.android.ui.components.DECK_GRID_SPACING
import com.vplay.android.ui.components.DECK_SCREEN_HORIZONTAL_PADDING
import com.vplay.android.ui.components.DeckPosterCard
import com.vplay.android.ui.components.ErrorDetailDialog
import com.vplay.android.ui.components.PlayableEpisodeRow
import com.vplay.android.ui.components.adaptivePosterGridColumns
import com.vplay.android.ui.components.currentWindowWidthDp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // 会话缺失时图片降级为占位块，搜索文本功能不受影响
    val serverUrl = uiState.session?.serverUrl ?: ""
    val apiKey = uiState.session?.accessToken ?: ""
    val isQueryTooShort = remember(uiState.query) {
        isSearchQueryTooShort(uiState.query)
    }

    var hasFocusedSearch by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!hasFocusedSearch) {
            focusRequester.requestFocus()
            hasFocusedSearch = true
        }
    }

    // 「查看详细」弹窗：远程搜索失败的原文走这里，不进行内提示
    var detailDialog by remember { mutableStateOf<String?>(null) }
    detailDialog?.let { detail ->
        ErrorDetailDialog(detail = detail, onDismiss = { detailDialog = null })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = uiState.query,
                        onValueChange = viewModel::onQueryChange,
                        placeholder = { Text("搜索电影、剧集、演员...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (uiState.isRemoteSearching) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                    )
                                }
                                if (uiState.query.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.onQueryChange("") }) {
                                        Icon(
                                            imageVector = Icons.Filled.Clear,
                                            contentDescription = "清空",
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                    )
                },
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            // 类型过滤 chips：至少保留一个（ViewModel 侧兜底）
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING, vertical = 8.dp),
            ) {
                ALL_LIBRARY_SEARCH_ITEM_TYPES.forEach { itemType ->
                    FilterChip(
                        selected = itemType in uiState.itemTypes,
                        onClick = { viewModel.toggleItemType(itemType) },
                        label = { Text(itemType.displayLabel()) },
                    )
                }
            }

            uiState.remoteError?.let { error ->
                RemoteErrorBanner(
                    message = error,
                    detail = uiState.remoteErrorDetail,
                    onShowDetail = { detailDialog = it },
                    onRetry = viewModel::retryRemote,
                )
            }

            when {
                isQueryTooShort -> {
                    SearchHint(text = "输入至少 $SEARCH_MIN_QUERY_LENGTH 个字符开始搜索")
                }
                uiState.results.isEmpty() && uiState.hasSearched && !uiState.isRemoteSearching -> {
                    SearchHint(text = "未找到相关内容")
                }
                else -> {
                    SearchResultsGrid(
                        results = uiState.results.map { it.item },
                        serverUrl = serverUrl,
                        apiKey = apiKey,
                        bottomPadding = innerPadding.calculateBottomPadding(),
                        onItemClick = onNavigateToDetail,
                        onPlayEpisode = onPlayEpisode,
                    )
                }
            }
        }
    }
}

internal fun isSearchQueryTooShort(query: String): Boolean =
    normalizeSearchText(query).length < SEARCH_MIN_QUERY_LENGTH

private fun LibrarySearchItemType.displayLabel(): String = when (this) {
    LibrarySearchItemType.Movie -> "电影"
    LibrarySearchItemType.Series -> "剧集"
    LibrarySearchItemType.Episode -> "单集"
}

@Composable
private fun RemoteErrorBanner(
    message: String,
    detail: String?,
    onShowDetail: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (detail != null) {
                TextButton(onClick = { onShowDetail(detail) }) {
                    Text("查看详细")
                }
            }
            TextButton(onClick = onRetry) {
                Text("重试")
            }
        }
    }
}

@Composable
private fun SearchHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = DECK_SCREEN_HORIZONTAL_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 混合形态结果：电影/剧集占 1 格竖海报，单集占整行横条；同一网格保持打分顺序混排。
 */
@Composable
private fun SearchResultsGrid(
    results: List<BaseItem>,
    serverUrl: String,
    apiKey: String,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onItemClick: (itemId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
) {
    val gridColumns = adaptivePosterGridColumns(currentWindowWidthDp())
    LazyVerticalGrid(
        columns = GridCells.Fixed(gridColumns),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = DECK_SCREEN_HORIZONTAL_PADDING,
            end = DECK_SCREEN_HORIZONTAL_PADDING,
            top = 4.dp,
            bottom = bottomPadding + 18.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(DECK_GRID_SPACING),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(
            items = results,
            key = { it.id },
            span = { item ->
                if (item.type == "Episode") GridItemSpan(maxLineSpan) else GridItemSpan(1)
            },
        ) { item ->
            if (item.type == "Episode") {
                PlayableEpisodeRow(
                    item = item,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    onDetail = { onItemClick(item.id) },
                    onPlay = { onPlayEpisode(item) },
                )
            } else {
                DeckPosterCard(
                    item = item,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    onClick = { onItemClick(item.id) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
