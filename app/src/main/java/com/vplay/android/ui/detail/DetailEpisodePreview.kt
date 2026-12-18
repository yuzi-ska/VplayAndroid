/*
 * 创建时间：2026-11-22 15:33:00
 *
 * 单集详情页的「同季剧集预览页」：展示所属剧集/当前季信息与完整单集列表，
 * 提供正序/倒序筛选器（默认正序）及并排的页内单集搜索器（不跳转独立搜索页）。
 */

package com.vplay.android.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.components.DetailLink
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.EpisodeTitle
import com.vplay.android.ui.components.PlayableThumbnail
import com.vplay.android.ui.components.VplayElevatedCard
import com.vplay.android.ui.components.formatEpisodeCode
import com.vplay.android.ui.theme.DURATION_MEDIUM
import com.vplay.android.ui.theme.DURATION_MICRO
import com.vplay.android.ui.theme.DURATION_SHORT
import com.vplay.android.ui.theme.VplayEmphasizedEasing
import kotlinx.coroutines.launch

/** 单集预览页排序方向：默认正序 */
internal enum class EpisodePreviewSortOrder(val label: String) {
    ASCENDING("正序"),
    DESCENDING("倒序"),
}

/**
 * 单集预览页的过滤与排序纯函数：
 * - 搜索范围仅限当前季单集列表（标题、集号如 S2E3/E3/第3集/3、单集简介），不触发独立搜索页；
 * - 排序支持正序（默认，按季/集号升序）与倒序（按季/集号降序）。
 */
internal fun filterAndSortSeasonEpisodes(
    episodes: List<BaseItem>,
    query: String,
    sortOrder: EpisodePreviewSortOrder = EpisodePreviewSortOrder.ASCENDING,
): List<BaseItem> {
    val trimmed = query.trim()
    val filtered = if (trimmed.isEmpty()) {
        episodes
    } else {
        val tokens = trimmed
            .lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        episodes.filter { episode ->
            tokens.all { token -> matchesEpisodeQueryToken(episode, token) }
        }
    }
    val ascending = filtered.sortedWith(
        compareBy<BaseItem> { it.parentIndexNumber ?: Int.MAX_VALUE }
            .thenBy { it.indexNumber ?: Int.MAX_VALUE }
            .thenBy { it.sortName.ifBlank { it.name } }
            .thenBy { it.id },
    )
    return when (sortOrder) {
        EpisodePreviewSortOrder.ASCENDING -> ascending
        EpisodePreviewSortOrder.DESCENDING -> ascending.asReversed()
    }
}

private fun matchesEpisodeQueryToken(episode: BaseItem, token: String): Boolean {
    if (episode.name.lowercase().contains(token)) return true
    if (episode.overview.lowercase().contains(token)) return true
    val code = formatEpisodeCode(episode)?.lowercase()
    if (code != null && code.contains(token)) return true
    val index = episode.indexNumber
    if (index != null) {
        if ("e$index".contains(token) || "第${index}集".contains(token) || index.toString() == token) {
            return true
        }
    }
    return false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeSeasonPreviewPage(
    currentEpisode: BaseItem,
    seasonName: String? = null,
    episodes: List<BaseItem>,
    parentSeriesName: String?,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    sortOrder: EpisodePreviewSortOrder,
    onSortOrderChange: (EpisodePreviewSortOrder) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onEpisodeClick: (episodeId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    onParentSeriesClick: (() -> Unit)?,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = backHandlerEnabled, onBack = onDismiss)

    val focusManager = LocalFocusManager.current
    val surfaceBase = MaterialTheme.colorScheme.surface
    val accentOnSurface = readableAccentOnSurface(accentColor, surfaceBase)
    val visibleEpisodes = remember(episodes, searchQuery, sortOrder) {
        filterAndSortSeasonEpisodes(
            episodes = episodes,
            query = searchQuery,
            sortOrder = sortOrder,
        )
    }
    val seasonTitle = seasonName?.let { "$it · 剧集" } ?: episodeSeasonSectionTitle(currentEpisode)
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = seasonTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaceBase,
                ),
            )
        },
        modifier = modifier.fillMaxSize(),
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // 1. 剧集与当前季信息头部卡片
            item(key = "preview-series-header") {
                EpisodePreviewSeriesInfoCard(
                    currentEpisode = currentEpisode,
                    seasonName = seasonName,
                    totalEpisodesCount = episodes.size,
                    parentSeriesName = parentSeriesName,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    accentColor = accentColor,
                    accentOnSurface = accentOnSurface,
                    onParentSeriesClick = onParentSeriesClick,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            // 2. 筛选器（正序/倒序，默认正序）+ 并排的本页单集搜索器
            item(key = "preview-filter-search-bar") {
                EpisodePreviewFilterAndSearchBar(
                    sortOrder = sortOrder,
                    onSortOrderChange = { nextOrder ->
                        onSortOrderChange(nextOrder)
                        coroutineScope.launch {
                            listState.scrollToItem(0)
                        }
                    },
                    searchQuery = searchQuery,
                    onSearchQueryChange = onSearchQueryChange,
                    onSearchDone = { focusManager.clearFocus() },
                    accentColor = accentColor,
                    accentOnSurface = accentOnSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            // 3. 剧集列表或搜索空状态
            if (visibleEpisodes.isEmpty()) {
                item(key = "preview-empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (searchQuery.isNotBlank()) {
                                "未找到匹配「${searchQuery.trim()}」的单集"
                            } else {
                                "暂无单集"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(visibleEpisodes, key = { it.id }) { episode ->
                    EpisodePreviewItemRow(
                        episode = episode,
                        isCurrent = episode.id == currentEpisode.id,
                        serverUrl = serverUrl,
                        apiKey = apiKey,
                        accentColor = accentColor,
                        onPlay = { onPlayEpisode(episode) },
                        onClick = {
                            if (episode.id == currentEpisode.id) {
                                onDismiss()
                            } else {
                                onEpisodeClick(episode.id)
                            }
                        },
                        modifier = Modifier.animateItem(
                            fadeInSpec = tween(durationMillis = DURATION_SHORT, easing = VplayEmphasizedEasing),
                            fadeOutSpec = tween(durationMillis = DURATION_MICRO, easing = VplayEmphasizedEasing),
                            placementSpec = tween(durationMillis = DURATION_MEDIUM, easing = VplayEmphasizedEasing),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodePreviewSeriesInfoCard(
    currentEpisode: BaseItem,
    seasonName: String? = null,
    totalEpisodesCount: Int,
    parentSeriesName: String?,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    accentOnSurface: Color,
    onParentSeriesClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val surfaceBase = MaterialTheme.colorScheme.surface
    val cardContainerColor = accentColor.copy(alpha = 0.08f).compositeOver(surfaceBase)
    val seriesTitle = parentSeriesName?.takeIf { it.isNotBlank() }
        ?: currentEpisode.seriesName?.takeIf { it.isNotBlank() }
        ?: currentEpisode.name
    val seasonLabel = seasonName ?: when (val seasonNumber = currentEpisode.parentIndexNumber) {
        0 -> "特别篇"
        null -> "当前季"
        else -> "第 $seasonNumber 季"
    }
    val metaParts = buildList {
        add("$seasonLabel · 共 $totalEpisodesCount 集")
        currentEpisode.productionYear?.let { add(it.toString()) }
        currentEpisode.officialRating?.takeIf { it.isNotBlank() }?.let { add(it) }
        currentEpisode.communityRating?.let { add("%.1f 分".format(it)) }
    }
    val subMetaParts = buildList {
        if (currentEpisode.genres.isNotEmpty()) {
            add(currentEpisode.genres.take(3).joinToString(" / "))
        }
        if (currentEpisode.studios.isNotEmpty()) {
            add(currentEpisode.studios.take(2).joinToString(", "))
        }
    }

    val thumbTag = currentEpisode.imageTags["Thumb"]
    val backdropTag = currentEpisode.backdropImageTags.firstOrNull()
    val primaryTag = currentEpisode.imageTags["Primary"]
    val parentBackdropTag = currentEpisode.parentBackdropImageTags.firstOrNull()
    val imageTag = thumbTag ?: backdropTag ?: primaryTag ?: parentBackdropTag
    val useParentBackdrop =
        thumbTag == null && backdropTag == null && primaryTag == null && parentBackdropTag != null
    val imageItemId = if (useParentBackdrop) {
        currentEpisode.parentBackdropItemId ?: currentEpisode.id
    } else {
        currentEpisode.id
    }
    val imageType = when {
        thumbTag != null -> "Thumb"
        backdropTag != null -> "Backdrop"
        primaryTag != null -> "Primary"
        else -> "Backdrop"
    }

    VplayElevatedCard(
        onClick = onParentSeriesClick,
        colors = CardDefaults.elevatedCardColors(
            containerColor = cardContainerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (imageTag != null) {
                EmbyImage(
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    itemId = imageItemId,
                    imageType = imageType,
                    imageTag = imageTag,
                    contentScale = ContentScale.Crop,
                    contentDescription = seriesTitle,
                    modifier = Modifier
                        .width(120.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = seriesTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (onParentSeriesClick != null) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "查看所属剧集",
                            tint = accentOnSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = accentOnSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subMetaParts.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subMetaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodePreviewFilterAndSearchBar(
    sortOrder: EpisodePreviewSortOrder,
    onSortOrderChange: (EpisodePreviewSortOrder) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchDone: () -> Unit,
    accentColor: Color,
    accentOnSurface: Color,
    modifier: Modifier = Modifier,
) {
    var showSortMenu by remember { mutableStateOf(false) }
    val surfaceBase = MaterialTheme.colorScheme.surface
    val controlBg = accentColor.copy(alpha = 0.10f).compositeOver(surfaceBase)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧：正序/倒序筛选器（默认正序）
        Box {
            Surface(
                color = controlBg,
                contentColor = accentOnSurface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable { showSortMenu = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = when (sortOrder) {
                            EpisodePreviewSortOrder.ASCENDING -> Icons.Filled.ArrowUpward
                            EpisodePreviewSortOrder.DESCENDING -> Icons.Filled.ArrowDownward
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = sortOrder.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            DropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { showSortMenu = false },
                containerColor = Color(0xFF1C1C1E),
            ) {
                EpisodePreviewSortOrder.entries.forEach { option ->
                    val isSelected = option == sortOrder
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = option.label,
                                color = Color.White,
                            )
                        },
                        onClick = {
                            showSortMenu = false
                            onSortOrderChange(option)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = when (option) {
                                    EpisodePreviewSortOrder.ASCENDING -> Icons.Filled.ArrowUpward
                                    EpisodePreviewSortOrder.DESCENDING -> Icons.Filled.ArrowDownward
                                },
                                contentDescription = null,
                                tint = Color.White,
                            )
                        },
                        trailingIcon = {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                )
                            }
                        },
                    )
                }
            }
        }

        // 右侧并排：专门搜索本季单集内容的页内搜索器（不跳转独立搜索页）
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            singleLine = true,
            placeholder = {
                Text(
                    text = "搜索单集标题、集号或简介",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = "搜索单集",
                    tint = accentOnSurface,
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "清空搜索",
                        )
                    }
                }
            },
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Search,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(
                onSearch = { onSearchDone() },
            ),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accentColor,
                unfocusedBorderColor = accentColor.copy(alpha = 0.35f),
                cursorColor = accentColor,
            ),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EpisodePreviewItemRow(
    episode: BaseItem,
    isCurrent: Boolean,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    onPlay: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surfaceBase = MaterialTheme.colorScheme.surface
    val cardContainerColor = accentColor.copy(alpha = 0.06f).compositeOver(surfaceBase)
    val durationMinutes = episode.runTimeTicks
        ?.let { TicksUtil.ticksToMs(it) / 60000L }
        ?.takeIf { it > 0L }

    VplayElevatedCard(
        contentPadding = PaddingValues(0.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = cardContainerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { selected = isCurrent }
            .then(
                if (isCurrent) {
                    Modifier.border(2.dp, accentColor, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
        ) {
            PlayableThumbnail(
                item = episode,
                onPlay = onPlay,
                serverUrl = serverUrl,
                apiKey = apiKey,
                accentColor = accentColor,
                modifier = Modifier
                    .width(132.dp).aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Spacer(modifier = Modifier.width(12.dp))
            DetailLink(onClick, Modifier.weight(1f).align(Alignment.CenterVertically)) {
                EpisodeTitle(episode)
                if (durationMinutes != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${durationMinutes} 分钟",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (episode.overview.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = episode.overview,
                        style = MaterialTheme.typography.bodySmall.copy(
                            letterSpacing = 0.sp,
                            lineHeight = 18.sp,
                            lineBreak = LineBreak.Paragraph,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
