package com.vplay.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.resolvePlaybackPositionTicks

internal fun thumbnailProgress(item: BaseItem): Int {
    val ticks = resolvePlaybackPositionTicks(item)
    val duration = item.runTimeTicks
    if (ticks > 0 && duration != null && duration > 0) {
        return (ticks.toDouble() / duration * 100).toInt().coerceIn(1, 99)
    }
    return if (ticks > 0) 1 else 0
}

@Composable
internal fun PlayableThumbnail(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    // 很多库只有单集 Primary 没有 Thumb；若跳过 Primary 会过早落到系列 Backdrop，看起来像剧集海报。
    val thumbTag = item.imageTags["Thumb"]
    val backdropTag = item.backdropImageTags.firstOrNull()
    val primaryTag = item.imageTags["Primary"]
    val parentBackdropTag = item.parentBackdropImageTags.firstOrNull()
    val imageTag = thumbTag ?: backdropTag ?: primaryTag ?: parentBackdropTag
    val useParentBackdrop =
        thumbTag == null && backdropTag == null && primaryTag == null && parentBackdropTag != null
    val imageType = when {
        thumbTag != null -> "Thumb"
        backdropTag != null -> "Backdrop"
        primaryTag != null -> "Primary"
        else -> "Backdrop"
    }
    val isPlayed = item.userData?.played == true
    val isFavorite = item.userData?.isFavorite == true
    val progress = thumbnailProgress(item)

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = item.name }
            .clickable(
                onClickLabel = if (resolvePlaybackPositionTicks(item) > 0) "继续播放" else "播放",
                role = Role.Button,
                onClick = onPlay,
            ),
    ) {
        EmbyImage(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = if (useParentBackdrop) item.parentBackdropItemId ?: item.id else item.id,
            imageType = imageType,
            imageTag = imageTag,
            modifier = Modifier.fillMaxSize(),
            contentDescription = null,
        )
        if (progress > 0) {
            PosterPlaybackProgressBar(progress, accentColor, Modifier.align(Alignment.BottomCenter))
        }
        if (isPlayed) {
            PosterPlaybackStatusBadge(true, Modifier.align(Alignment.TopEnd).padding(5.dp))
        }
        if (isFavorite) {
            Icon(
                Icons.Filled.Favorite, "已收藏",
                modifier = Modifier.align(Alignment.TopStart).padding(5.dp)
                    .background(Color.Black.copy(alpha = 0.62f), CircleShape).padding(4.dp).size(14.dp),
                tint = Color.White,
            )
        }
        Icon(
            Icons.Filled.PlayArrow, null,
            modifier = Modifier.align(Alignment.BottomEnd).padding(7.dp)
                .background(Color.Black.copy(alpha = 0.64f), CircleShape).padding(4.dp).size(19.dp),
            tint = Color.White,
        )
    }
}

@Composable
internal fun DetailLink(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth()
            .then(if (onClick == null) Modifier else Modifier.clickable(
                onClickLabel = "查看详情", role = Role.Button, onClick = onClick,
            ))
            .heightIn(min = 48.dp)
            .wrapContentHeight(contentAlignment),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), content = content)
        if (onClick != null) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

internal fun formatEpisodeCode(item: BaseItem): String? {
    if (item.type?.equals("Episode", ignoreCase = true) != true) {
        return null
    }
    val season = item.parentIndexNumber
    val episode = item.indexNumber
    return when {
        season != null && episode != null -> "S${season}E$episode"
        season != null -> "S$season"
        episode != null -> "E$episode"
        else -> null
    }
}

@Composable
internal fun EpisodeTitle(item: BaseItem) {
    val code = formatEpisodeCode(item)
    val codeColor = MaterialTheme.colorScheme.onSurfaceVariant
    val title = buildAnnotatedString {
        if (code != null) {
            withStyle(SpanStyle(color = codeColor, fontSize = 12.sp, fontWeight = FontWeight.Normal)) {
                append(code)
                if (item.name.isNotBlank()) append(" · ")
            }
        }
        append(item.name)
    }
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(
            letterSpacing = 0.sp,
            lineHeight = 21.sp,
            lineBreak = LineBreak.Heading,
        ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun PlayableEpisodeRow(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onPlay: () -> Unit,
    onDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metadata = listOfNotNull(
        item.seriesName?.takeIf { it.isNotBlank() },
        item.productionYear?.toString(),
        item.communityRating?.let { "%.1f".format(it) },
    ).joinToString(" · ")
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PlayableThumbnail(
            item, serverUrl, apiKey, onPlay,
            Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
        )
        Spacer(Modifier.width(10.dp))
        DetailLink(onDetail, Modifier.weight(1f).heightIn(min = 68.dp)) {
            EpisodeTitle(item)
            if (metadata.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
