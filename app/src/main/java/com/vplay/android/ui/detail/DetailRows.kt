/*
 * 创建时间：2026-07-26 12:00:00
 *
 * 详情页列表区块：区块标题与演职人员、相似推荐、季、集、章节等横向/纵向列表行。
 */

package com.vplay.android.ui.detail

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.Person
import com.vplay.android.ui.components.DECK_DETAIL_POSTER_WIDTH
import com.vplay.android.ui.components.DeckPosterCard
import com.vplay.android.ui.components.DetailLink
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.PlayableThumbnail
import com.vplay.android.ui.components.VplayElevatedCard
import com.vplay.android.ui.components.formatEpisodeCode
import com.vplay.android.ui.components.isPosterItemPlayed
import com.vplay.android.ui.components.posterItemPlaybackProgressPercent

/**
 * 章节标题
 */
// 由 DetailContent（DetailScreen.kt）为各分区渲染标题，跨文件调用故放宽为 internal
@Composable
internal fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    if (onActionClick == null) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = modifier,
        )
    } else {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onActionClick),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (!actionText.isNullOrBlank()) {
                    Text(
                        text = actionText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "查看全部剧集",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 演职人员横向列表
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun PeopleRow(
    people: List<Person>,
    serverUrl: String,
    apiKey: String,
    onPersonClick: (personId: String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(people, key = { it.id ?: it.name }) { person ->
            PersonCard(
                person = person,
                serverUrl = serverUrl,
                apiKey = apiKey,
                onClick = {
                    person.id?.let { onPersonClick(it) }
                },
            )
        }
    }
}

/**
 * 单个演职人员卡片：竖向布局，头像在上、名字与角色在下，避免 SuggestionChip 横向挤压
 */
@Composable
private fun PersonCard(
    person: Person,
    serverUrl: String,
    apiKey: String,
    onClick: () -> Unit,
) {
    val enabled = person.id != null
    Column(
        modifier = Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 72dp 圆形头像，缺失时用占位色块
        if (person.primaryImageTag != null && person.id != null) {
            EmbyImage(
                serverUrl = serverUrl,
                apiKey = apiKey,
                itemId = person.id,
                imageType = "Primary",
                imageTag = person.primaryImageTag,
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape),
                maxWidth = 200,
                contentScale = ContentScale.Crop,
                contentDescription = person.name,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = person.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        person.role?.let { role ->
            Text(
                text = role,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/**
 * 相似推荐横向列表
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun SimilarRow(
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
            DeckPosterCard(
                item = item,
                serverUrl = serverUrl,
                apiKey = apiKey,
                onClick = { onItemClick(item.id) },
                modifier = Modifier.width(DECK_DETAIL_POSTER_WIDTH),
            )
        }
    }
}

@Composable
internal fun DetailEpisodeSection(
    item: BaseItem,
    seasons: List<BaseItem>,
    selectedSeasonId: String?,
    request: SeasonRequest?,
    episodes: List<BaseItem>,
    playbackTarget: BaseItem?,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    onSeasonClick: (String) -> Unit,
    onEpisodeClick: (String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    onOpenPreview: () -> Unit,
) {
    val isSeries = item.type == "Series"
    val loading = request as? SeasonRequest.Loading
    val hasList = episodes.isNotEmpty() && (loading == null || loading.seasonId == selectedSeasonId)
    Column {
        SectionHeader(
            title = when {
                !isSeries -> episodeSeasonSectionTitle(item)
                seasons.size == 1 -> seasons.first().name.ifBlank { "选集" }
                else -> "选集"
            },
            actionText = if (hasList) "全部 ${episodes.size} 集" else null,
            onActionClick = if (hasList) onOpenPreview else null,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        if (isSeries && seasons.size > 1) {
            val initial = seasons.indexOfFirst { it.id == selectedSeasonId }.coerceAtLeast(0)
            LazyRow(
                state = rememberLazyListState(initialFirstVisibleItemIndex = initial),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(seasons, key = { it.id }) { season ->
                    val selected = (loading?.seasonId ?: selectedSeasonId) == season.id
                    val played = isPosterItemPlayed(season)
                    val progress = posterItemPlaybackProgressPercent(season)
                    FilterChip(
                        selected = selected,
                        onClick = { if (!selected || request is SeasonRequest.Failed) onSeasonClick(season.id) },
                        label = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = season.name.ifBlank { "未命名季" },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (played) Icon(Icons.Filled.Check, "已看", Modifier.size(16.dp))
                                else if (progress > 0) Text(" · $progress%")
                            }
                        },
                        modifier = Modifier.widthIn(max = 200.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accentColor,
                            selectedLabelColor = contentColorFor(accentColor),
                        ),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        when (request) {
            is SeasonRequest.Loading -> if (!hasList) LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                color = accentColor,
            )
            is SeasonRequest.Failed -> {
                val name = seasons.firstOrNull { it.id == request.seasonId }?.name.orEmpty()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (name.isBlank()) "剧集加载失败" else "$name 加载失败",
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onSeasonClick(request.seasonId) }) { Text("重试") }
                }
            }
            null -> if (episodes.isEmpty()) {
                Text(
                    "本季暂无剧集",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (hasList) {
            key(selectedSeasonId) {
                SeasonEpisodesRow(
                    episodes = episodes,
                    currentEpisodeId = if (isSeries) playbackTarget?.id else item.id,
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    accentColor = accentColor,
                    onEpisodeClick = onEpisodeClick,
                    onPlayEpisode = onPlayEpisode,
                    showingEpisode = !isSeries,
                )
            }
        }
    }
}

/**
 * 基于海报采样的莫奈强调色派生可读文字色：保持原色相，仅在亮/暗表面对比度不足时轻度压暗或提亮。
 */
internal fun readableAccentOnSurface(
    accentColor: Color,
    surfaceColor: Color,
): Color {
    val isDarkSurface = surfaceColor.luminance() < 0.5f
    val lum = accentColor.luminance()
    return when {
        !isDarkSurface && lum > 0.42f -> accentColor.copy(alpha = 0.72f).compositeOver(Color.Black)
        isDarkSurface && lum < 0.28f -> accentColor.copy(alpha = 0.72f).compositeOver(Color.White)
        else -> accentColor
    }
}

/** 单集页同季剧集分节标题 */
internal fun episodeSeasonSectionTitle(item: BaseItem): String {
    val seasonNumber = item.parentIndexNumber
    return when {
        seasonNumber == 0 -> "特别篇 · 剧集"
        seasonNumber != null && seasonNumber > 0 -> "第 $seasonNumber 季 · 剧集"
        else -> "剧集"
    }
}

/**
 * 单集页横向同季剧集列表：首帧直接定位到当前集，支持横滑切换同季其他剧集，配色随页面莫奈取色统一。
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun SeasonEpisodesRow(
    episodes: List<BaseItem>,
    currentEpisodeId: String?,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    onEpisodeClick: (episodeId: String) -> Unit,
    onPlayEpisode: (BaseItem) -> Unit,
    showingEpisode: Boolean,
    modifier: Modifier = Modifier,
) {
    val initialIndex = episodes.indexOfFirst { it.id == currentEpisodeId }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)

    LazyRow(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(episodes, key = { it.id }) { episode ->
            val isCurrent = showingEpisode && episode.id == currentEpisodeId
            EpisodeHorizontalCard(
                episode = episode,
                isCurrent = isCurrent,
                serverUrl = serverUrl,
                apiKey = apiKey,
                accentColor = accentColor,
                onPlay = { onPlayEpisode(episode) },
                onClick = { onEpisodeClick(episode.id) },
            )
        }
    }
}

@Composable
private fun EpisodeHorizontalCard(
    episode: BaseItem,
    isCurrent: Boolean,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    onPlay: () -> Unit,
    onClick: () -> Unit,
) {
    val epCode = formatEpisodeCode(episode)
    val durationMinutes = episode.runTimeTicks
        ?.let { TicksUtil.ticksToMs(it) / 60000L }
        ?.takeIf { it > 0L }
    val surfaceBase = MaterialTheme.colorScheme.surface
    val cardContainerColor = accentColor.copy(alpha = 0.06f).compositeOver(surfaceBase)

    VplayElevatedCard(
        contentPadding = PaddingValues(0.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = cardContainerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .width(168.dp)
            .semantics { selected = isCurrent }
            .then(
                if (isCurrent) {
                    Modifier.border(2.dp, accentColor, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                },
            ),
    ) {
        PlayableThumbnail(
            item = episode,
            onPlay = onPlay,
            serverUrl = serverUrl,
            apiKey = apiKey,
            accentColor = accentColor,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        )
        DetailLink(
            onClick = if (isCurrent) null else onClick,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                text = listOfNotNull(epCode, durationMinutes?.let { "$it 分钟" }).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episode.name.ifBlank { epCode.orEmpty() },
                style = MaterialTheme.typography.titleSmall.copy(letterSpacing = 0.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 章节列表（横向）
 *
 * 点击章节跳转到该章节起点播放（playerRoute resumeTicks=startPositionTicks）。
 *
 * @param itemId 媒体项 ID（用于构建章节缩略图 URL）
 * @param chapters 章节列表
 * @param onChapterClick 点击章节（参数为章节起点 ticks）
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun ChaptersRow(
    itemId: String,
    chapters: List<Chapter>,
    serverUrl: String,
    apiKey: String,
    accentColor: Color,
    onChapterClick: (ticks: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val surfaceBase = MaterialTheme.colorScheme.surface
    val cardContainerColor = accentColor.copy(alpha = 0.06f).compositeOver(surfaceBase)
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(chapters, key = { it.chapterIndex }) { chapter ->
            VplayElevatedCard(
                onClick = { onChapterClick(chapter.startPositionTicks) },
                colors = CardDefaults.elevatedCardColors(
                    containerColor = cardContainerColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.width(200.dp),
            ) {
                Column {
                    // 章节缩略图：Chapter 图必须带 chapterIndex 才能命中 /Images/Chapter/{index}
                    val tag = chapter.imageTag
                    if (tag != null) {
                        EmbyImage(
                            serverUrl = serverUrl,
                            apiKey = apiKey,
                            itemId = itemId,
                            imageType = "Chapter",
                            imageTag = tag,
                            imageIndex = chapter.chapterIndex,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = chapter.name ?: "第 ${chapter.chapterIndex + 1} 章",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}
