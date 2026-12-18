/*
 * 创建时间：2026-07-01 14:40:00
 *
 * Deck 风格媒体组件：复刻参考图中的轻量海报、继续观看与分区标题。
 */

package com.vplay.android.ui.components

import androidx.compose.ui.text.TextStyle
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.theme.DURATION_LONG
import com.vplay.android.ui.theme.LocalSharedTransitionScope
import com.vplay.android.ui.theme.VplayEmphasizedEasing

internal val DECK_SCREEN_HORIZONTAL_PADDING = 18.dp
internal val DECK_HOME_POSTER_WIDTH = 92.dp
internal val DECK_CONTINUE_CARD_WIDTH = 128.dp
internal val DECK_DETAIL_POSTER_WIDTH = 112.dp
internal val DECK_GRID_SPACING = 10.dp

@Composable
fun VplayBrand(
    modifier: Modifier = Modifier,
) {
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) {
                append("V")
            }
            append("play")
        },
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Black,
        modifier = modifier,
    )
}

@Composable
fun DeckSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        if (onAction != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "查看更多",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(24.dp)
                    .clickable(onClick = onAction),
            )
        }
    }
}

@Composable
internal fun PosterTitle(
    title: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = color.copy(alpha = 0.75f),
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
fun DeckPosterCard(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    sharedKey: String? = null,
    showRatingBadge: Boolean = false,
    showNewBadge: Boolean = false,
    showFavoriteBadge: Boolean = false,
) {
    Column(modifier = modifier.clickable(onClick = onClick)) {
        PosterImage(
            item = item,
            serverUrl = serverUrl,
            apiKey = apiKey,
            animatedVisibilityScope = animatedVisibilityScope,
            sharedKey = sharedKey,
            showRatingBadge = showRatingBadge,
            showNewBadge = showNewBadge,
            showFavoriteBadge = showFavoriteBadge,
        )
        PosterTitle(
            item.name,
            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(top = 8.dp),
        )
        val secondaryText = item.productionYear?.toString()
            ?: item.communityRating?.let { "%.1f".format(it) }
        if (secondaryText != null) {
            Text(
                text = secondaryText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun DeckContinueWatchingCard(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onOpenDetail: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = thumbnailProgress(item)
    Column(modifier = modifier) {
        PlayableThumbnail(
            item, serverUrl, apiKey, onPlay,
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
        )
        DetailLink(onOpenDetail) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            continueSubtitle(item, progress)?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun DeckHeroCard(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interactionSource, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val imageTag = item.backdropImageTags.firstOrNull()
            ?: item.imageTags["Thumb"]
            ?: item.imageTags["Primary"]
        val imageType = when {
            item.backdropImageTags.isNotEmpty() -> "Backdrop"
            item.imageTags.containsKey("Thumb") -> "Thumb"
            else -> "Primary"
        }
        EmbyImage(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = item.id,
            imageType = imageType,
            imageTag = imageTag,
            modifier = Modifier.matchParentSize(),
            maxWidth = 760,
            contentScale = ContentScale.Crop,
            contentDescription = item.name,
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(18.dp),
        ) {
            PosterTitle(
                item.name,
                MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                color = Color.White,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = heroMeta(item),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.overview.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = item.overview,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.88f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.78f),
                )
            }
        }
    }
}

@Composable
private fun PosterImage(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    sharedKey: String?,
    showRatingBadge: Boolean,
    showNewBadge: Boolean,
    showFavoriteBadge: Boolean,
) {
    val imageTag = item.imageTags["Primary"]
        ?: item.backdropImageTags.firstOrNull()
        ?: item.imageTags["Thumb"]
    val imageType = when {
        item.imageTags.containsKey("Primary") -> "Primary"
        item.backdropImageTags.isNotEmpty() -> "Backdrop"
        item.imageTags.containsKey("Thumb") -> "Thumb"
        else -> "Primary"
    }
    val shape = RoundedCornerShape(10.dp)
    val sharedScope = LocalSharedTransitionScope.current
    val posterModifier = if (sharedScope != null && animatedVisibilityScope != null && sharedKey != null) {
        with(sharedScope) {
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(shape)
                .sharedElement(
                    sharedContentState = rememberSharedContentState(key = sharedKey),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = { _, _ -> tween(durationMillis = DURATION_LONG, easing = VplayEmphasizedEasing) },
                )
        }
    } else {
        Modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f)
            .clip(shape)
    }

    val isPlayed = isPosterItemPlayed(item)
    val progressPercent = posterItemPlaybackProgressPercent(item)
    val hasProgress = !isPlayed && progressPercent > 0

    Box(
        modifier = posterModifier.background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        EmbyImage(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = item.id,
            imageType = imageType,
            imageTag = imageTag,
            modifier = Modifier.matchParentSize(),
            maxWidth = 220,
            contentScale = ContentScale.Crop,
            contentDescription = item.name,
        )
        if (showNewBadge) {
            DeckBadge(
                text = "NEW",
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp),
            )
        }
        if (showRatingBadge) {
            item.communityRating?.let { rating ->
                DeckBadge(
                    text = "%.1f".format(rating),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp),
                )
            }
        }
        if (showFavoriteBadge || isPlayed || hasProgress) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showFavoriteBadge) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = "已收藏",
                        tint = Color.White,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f))
                            .padding(4.dp),
                    )
                }
                if (isPlayed) {
                    PosterPlaybackStatusBadge(
                        isPlayed = true,
                    )
                } else if (hasProgress) {
                    PosterPlaybackStatusBadge(
                        isPlayed = false,
                    )
                }
            }
        }
        if (hasProgress) {
            PosterPlaybackProgressBar(
                progressPercent = progressPercent,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * 海报右上角播放状态角标：
 * - 已播完（isPlayed = true）：对勾图标（已看）
 * - 部分已播 / 观看中（isPlayed = false）：播放三角图标（观看中）
 */
@Composable
internal fun PosterPlaybackStatusBadge(
    isPlayed: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.58f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isPlayed) Icons.Filled.Check else Icons.Filled.PlayArrow,
            contentDescription = if (isPlayed) "已看" else "观看中",
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
    }
}

/**
 * 海报底边播放进度条：小进度保底渲染 8% 宽度，避免在竖版窄海报上接近不可见。
 */
@Composable
internal fun PosterPlaybackProgressBar(
    progressPercent: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    LinearProgressIndicator(
        progress = { (progressPercent.coerceAtLeast(8) / 100f).coerceAtMost(1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp),
        color = color,
        trackColor = Color.White.copy(alpha = 0.30f),
    )
}

/**
 * 媒体项是否已播完（或手动标记已播放）：
 * - userData.played == true，或剧集/季的 unplayedItemCount == 0 且总集数（recursiveItemCount/childCount）> 0
 */
internal fun isPosterItemPlayed(item: BaseItem): Boolean {
    val userData = item.userData ?: return false
    if (userData.played) return true
    val totalCount = item.recursiveItemCount ?: item.childCount
    val unplayedCount = userData.unplayedItemCount
    if (totalCount != null && totalCount > 0 && unplayedCount != null && unplayedCount <= 0) {
        return true
    }
    return false
}

/**
 * 媒体项部分播放进度百分比（0 = 未播放或已播完；1..100 = 观看中/部分已播）：
 * 1. 优先使用服务端返回的 userData.playedPercentage（Movie 播放进度或 Series/Season 已看集数占比）
 * 2. 次选 playbackPositionTicks / runTimeTicks（存在 ticks 但无时长时保底返回 1）
 * 3. 剧集/季兜底：若存在 totalCount 与 unplayedItemCount 且 0 < unplayed < total，按已看集数占比计算
 * 4. 播放次数 > 0 但未标已看时保底返回 1
 */
internal fun posterItemPlaybackProgressPercent(item: BaseItem): Int {
    if (isPosterItemPlayed(item)) return 0
    val userData = item.userData ?: return 0
    val playedPercentage = userData.playedPercentage
    if (playedPercentage != null && playedPercentage > 0.0) {
        return playedPercentage.toInt().coerceIn(1, 100)
    }
    val ticks = userData.playbackPositionTicks
    if (ticks > 0L) {
        val duration = item.runTimeTicks
        return if (duration != null && duration > 0L) {
            ((ticks.toDouble() / duration.toDouble()) * 100.0).toInt().coerceIn(1, 100)
        } else {
            1
        }
    }
    val totalCount = item.recursiveItemCount ?: item.childCount
    val unplayedCount = userData.unplayedItemCount
    if (totalCount != null && totalCount > 0 && unplayedCount != null && unplayedCount in 1 until totalCount) {
        val watchedCount = totalCount - unplayedCount
        return ((watchedCount.toDouble() / totalCount.toDouble()) * 100.0).toInt().coerceIn(1, 100)
    }
    if (userData.playCount > 0) {
        return 1
    }
    return 0
}

@Composable
private fun DeckBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = RoundedCornerShape(4.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(PaddingValues(horizontal = 5.dp, vertical = 2.dp)),
        )
    }
}

private fun continueSubtitle(item: BaseItem, playPercentage: Int): String? {
    val episode = formatEpisodeCode(item)
    return when {
        episode != null && playPercentage > 0 -> "$episode · $playPercentage%"
        episode != null -> episode
        playPercentage > 0 -> "$playPercentage%"
        else -> null
    }
}

private fun heroMeta(item: BaseItem): String {
    val parts = mutableListOf<String>()
    item.productionYear?.let { parts.add(it.toString()) }
    item.runTimeTicks?.let { ticks ->
        val minutes = TicksUtil.ticksToMs(ticks) / 60000
        if (minutes > 0) parts.add("${minutes} 分钟")
    }
    if (item.genres.isNotEmpty()) {
        parts.add(item.genres.take(2).joinToString(" / "))
    }
    return parts.joinToString(" · ").ifBlank { item.type ?: "影片" }
}
