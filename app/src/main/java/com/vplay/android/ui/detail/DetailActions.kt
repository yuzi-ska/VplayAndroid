/*
 * 创建时间：2026-07-26 12:00:00
 *
 * 详情页操作区块：播放/收藏/已播操作行、起播前的视频源与音轨字幕选择、简介折叠卡片，
 * 以及播放进度与 S#E# 文案的格式化辅助。
 */

package com.vplay.android.ui.detail

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.MediaStream
import com.vplay.android.ui.components.VplayElevatedCard
import com.vplay.android.ui.components.formatEpisodeCode
import com.vplay.android.ui.theme.DURATION_MICRO
import com.vplay.android.ui.theme.DURATION_SHORT
import com.vplay.android.ui.theme.VplayEmphasizedEasing

/**
 * 详情操作行（播放 + 收藏 + 已播）
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun DetailActions(
    item: BaseItem,
    playbackTarget: BaseItem?,
    isPlaybackTargetResume: Boolean = false,
    accentColor: Color,
    canPlay: Boolean,
    onPlayClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    onPlayedClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isFavorite = item.userData?.isFavorite == true
    val isPlayed = item.userData?.played == true
    val isSeries = item.type.equals("Series", ignoreCase = true)
    var confirmSeriesToggle by rememberSaveable(item.id, isPlayed) { mutableStateOf(false) }
    val playedLabel = when {
        isSeries && isPlayed -> "标记全剧未看"
        isSeries -> "标记全剧已看"
        isPlayed -> "标记未看"
        else -> "标记已看"
    }
    if (confirmSeriesToggle) {
        AlertDialog(
            onDismissRequest = { confirmSeriesToggle = false },
            title = { Text("$playedLabel？") },
            text = { Text("将修改《${item.name}》所有季、所有集的观看状态，可能影响续播进度。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSeriesToggle = false
                    onPlayedClick()
                }) { Text(playedLabel) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSeriesToggle = false }) { Text("取消") }
            },
        )
    }

    val accentContentColor = contentColorFor(accentColor)
    // 使用中性深炭底叠莫奈/主题强调色，避免回退冷色主题时带出暖褐偏色
    val actionContainerColor = accentColor.copy(alpha = 0.18f).compositeOver(Color(0xFF121316))
    // 剧集详情用 playbackTarget 的进度，避免 Series 自身无 userData 时误显示「播放」
    val progressItem = playbackTarget ?: item
    val hasProgress = hasDetailPlaybackProgress(progressItem)
    val isSeriesZeroProgressResume =
        !hasProgress && isPlaybackTargetResume && item.type.equals("Series", ignoreCase = true)
    val showProgress = hasProgress || isSeriesZeroProgressResume
    val progressPercent = detailPlaybackProgressPercent(progressItem)
    val playLabel = detailPlayButtonLabel(
        item = item,
        playbackTarget = playbackTarget,
        isPlaybackTargetResume = isPlaybackTargetResume,
    )

    Column(modifier = modifier.fillMaxWidth()) {
        if (showProgress) {
            val progressLabel = detailPlaybackProgressLabel(
                item = progressItem,
                includeZeroProgress = isSeriesZeroProgressResume,
            )
            if (progressLabel != null) {
                // 操作区在正文浅/深色表面上，不能用纯白字，否则浅色主题几乎看不见
                Text(
                    text = progressLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            // 有 ticks 但缺时长时 percent 可能为 0，仍显示细条提示有进度；0 进度续播复用同款进度条展示 0%
            val indicatorProgress = if (hasProgress) {
                (progressPercent.coerceAtLeast(1) / 100f).coerceAtMost(1f)
            } else {
                0f
            }
            LinearProgressIndicator(
                progress = { indicatorProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = accentColor,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(actionContainerColor)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 播放按钮
            Button(
                onClick = onPlayClick,
                enabled = canPlay,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = accentContentColor,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = playLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // 收藏按钮
            IconButton(
                onClick = onFavoriteClick,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.12f)),
            ) {
                // 收藏态切换：图标与颜色非线性过渡，跟手不突兀
                val favoriteTint by animateColorAsState(
                    targetValue = if (isFavorite) MaterialTheme.colorScheme.error else Color.White,
                    animationSpec = tween(DURATION_MICRO, easing = VplayEmphasizedEasing),
                    label = "favoriteTint",
                )
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = if (isFavorite) "取消收藏" else "收藏",
                    tint = favoriteTint,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // 已播按钮
            IconButton(
                onClick = {
                    if (isSeries) confirmSeriesToggle = true else onPlayedClick()
                },
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.12f)),
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = playedLabel,
                    tint = if (isPlayed) accentColor else Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

/**
 * 起播前视频源/音轨/字幕快捷选择。
 * 仅在有可切换项时渲染对应入口，单源单轨不占位。
 */
@Composable
internal fun DetailStreamOptions(
    mediaSources: List<MediaSource>,
    selectedMediaSourceId: String?,
    selectedAudioIndex: Int?,
    selectedSubtitleIndex: Int?,
    onSelectMediaSource: (String) -> Unit,
    onSelectAudioIndex: (Int) -> Unit,
    onSelectSubtitleIndex: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedSource = mediaSources.firstOrNull { it.id == selectedMediaSourceId }
        ?: mediaSources.firstOrNull()
        ?: return
    val audioStreams = selectedSource.mediaStreams.filter {
        it.type.equals("Audio", ignoreCase = true)
    }
    val subtitleStreams = selectedSource.mediaStreams.filter {
        it.type.equals("Subtitle", ignoreCase = true)
    }
    val showVideo = shouldShowVideoTrackSelector(mediaSources)
    val showAudio = shouldShowAudioTrackSelector(audioStreams)
    val showSubtitle = shouldShowSubtitleTrackSelector(subtitleStreams)
    if (!showVideo && !showAudio && !showSubtitle) {
        return
    }

    var videoMenu by remember { mutableStateOf(false) }
    var audioMenu by remember { mutableStateOf(false) }
    var subtitleMenu by remember { mutableStateOf(false) }
    val menuColor = Color(0xFF1C1C1E)
    val chipContent = MaterialTheme.colorScheme.onSurface

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showVideo) {
            Box(Modifier.weight(1f, fill = false)) {
                TextButton(
                    onClick = { videoMenu = true },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = chipContent),
                ) {
                    val label = selectedSource.name.ifBlank { selectedSource.id }
                    Text(
                        "视频 · $label",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = videoMenu,
                    onDismissRequest = { videoMenu = false },
                    containerColor = menuColor,
                ) {
                    mediaSources.forEach { source ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    source.name.ifBlank { source.id },
                                    color = Color.White,
                                )
                            },
                            onClick = {
                                videoMenu = false
                                onSelectMediaSource(source.id)
                            },
                            trailingIcon = {
                                if (source.id == selectedSource.id) {
                                    Icon(Icons.Filled.Check, null, tint = Color.White)
                                }
                            },
                        )
                    }
                }
            }
        }
        if (showAudio) {
            Box(Modifier.weight(1f, fill = false)) {
                val currentAudio = audioStreams.firstOrNull { it.index == selectedAudioIndex }
                    ?: audioStreams.firstOrNull()
                TextButton(
                    onClick = { audioMenu = true },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = chipContent),
                ) {
                    Text(
                        "音轨 · ${streamLabel(currentAudio, "音轨")}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = audioMenu,
                    onDismissRequest = { audioMenu = false },
                    containerColor = menuColor,
                ) {
                    audioStreams.forEach { stream ->
                        DropdownMenuItem(
                            text = {
                                Text(streamLabel(stream, "音轨"), color = Color.White)
                            },
                            onClick = {
                                audioMenu = false
                                onSelectAudioIndex(stream.index)
                            },
                            trailingIcon = {
                                if (stream.index == selectedAudioIndex) {
                                    Icon(Icons.Filled.Check, null, tint = Color.White)
                                }
                            },
                        )
                    }
                }
            }
        }
        if (showSubtitle) {
            Box(Modifier.weight(1f, fill = false)) {
                val currentSub = subtitleStreams.firstOrNull { it.index == selectedSubtitleIndex }
                TextButton(
                    onClick = { subtitleMenu = true },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = chipContent),
                ) {
                    Text(
                        if (currentSub == null) "字幕 · 关" else "字幕 · ${streamLabel(currentSub, "字幕")}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = subtitleMenu,
                    onDismissRequest = { subtitleMenu = false },
                    containerColor = menuColor,
                ) {
                    DropdownMenuItem(
                        text = { Text("关闭字幕", color = Color.White) },
                        onClick = {
                            subtitleMenu = false
                            onSelectSubtitleIndex(null)
                        },
                        trailingIcon = {
                            if (selectedSubtitleIndex == null) {
                                Icon(Icons.Filled.Check, null, tint = Color.White)
                            }
                        },
                    )
                    subtitleStreams.forEach { stream ->
                        DropdownMenuItem(
                            text = {
                                Text(streamLabel(stream, "字幕"), color = Color.White)
                            },
                            onClick = {
                                subtitleMenu = false
                                onSelectSubtitleIndex(stream.index)
                            },
                            trailingIcon = {
                                if (stream.index == selectedSubtitleIndex) {
                                    Icon(Icons.Filled.Check, null, tint = Color.White)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun streamLabel(stream: MediaStream?, fallback: String): String {
    if (stream == null) return fallback
    val title = stream.displayTitle?.takeIf { it.isNotBlank() }
    val language = stream.language?.takeIf { it.isNotBlank() }
    return when {
        title != null && language != null -> "$title ($language)"
        title != null -> title
        language != null -> language
        else -> "$fallback ${stream.index}"
    }
}

internal fun shouldShowVideoTrackSelector(mediaSources: List<MediaSource>): Boolean =
    mediaSources.size >= 2

internal fun shouldShowAudioTrackSelector(audioStreams: List<MediaStream>): Boolean =
    audioStreams.size >= 2

internal fun shouldShowSubtitleTrackSelector(subtitleStreams: List<MediaStream>): Boolean =
    subtitleStreams.isNotEmpty()

/** 详情主播放按钮文案：剧集总详情续播（含 0 进度下一集）点明具体 S#E# */
internal fun detailPlayButtonLabel(
    item: BaseItem,
    playbackTarget: BaseItem?,
    isPlaybackTargetResume: Boolean,
): String {
    val target = playbackTarget ?: item
    val hasProgress = hasDetailPlaybackProgress(target)
    val isSeries = item.type.equals("Series", ignoreCase = true)
    return when {
        isSeries && (hasProgress || isPlaybackTargetResume) -> {
            val code = formatEpisodeCode(target)
            if (code != null) "继续播放 $code" else "继续播放"
        }
        !isSeries && hasProgress -> "继续播放"
        else -> "播放"
    }
}

/** 是否有可续播进度：委托给单源判定 BaseItem.hasPlaybackProgress */
internal fun hasDetailPlaybackProgress(item: BaseItem): Boolean =
    item.hasPlaybackProgress()

/** 详情进度百分比 0-100；有 ticks 无总时长时返回 0，但 hasDetailPlaybackProgress 仍为 true */
internal fun detailPlaybackProgressPercent(item: BaseItem): Int {
    val userData = item.userData
    val playedPercentage = userData?.playedPercentage
    if (playedPercentage != null && playedPercentage > 0.0) {
        return playedPercentage.toInt().coerceIn(0, 100)
    }
    val position = userData?.playbackPositionTicks ?: 0L
    val duration = item.runTimeTicks
    if (position <= 0L || duration == null || duration <= 0L) {
        return 0
    }
    return ((position.toDouble() / duration.toDouble()) * 100.0).toInt().coerceIn(0, 100)
}

/**
 * 进度时间文案：优先已播/总长；缺总长时只显示已播时间；再退百分比。
 * 当 includeZeroProgress=true（剧集 0 进度续播）时复用同一格式输出 `S#E# · 0:00 / 总长`（缺总长时 `S#E# · 0:00`）。
 */
internal fun detailPlaybackProgressLabel(
    item: BaseItem,
    includeZeroProgress: Boolean = false,
): String? {
    val positionTicks = item.userData?.playbackPositionTicks ?: 0L
    val durationTicks = item.runTimeTicks
    val episodeCode = formatEpisodeCode(item)
    val prefix = episodeCode?.let { "$it · " } ?: ""
    if (positionTicks > 0L) {
        val played = formatClock(TicksUtil.ticksToMs(positionTicks))
        if (durationTicks != null && durationTicks > 0L) {
            val total = formatClock(TicksUtil.ticksToMs(durationTicks))
            return "${prefix}$played / $total"
        }
        return "${prefix}已播 $played"
    }
    val percent = detailPlaybackProgressPercent(item)
    if (percent > 0) {
        return "${prefix}已看 $percent%"
    }
    if (includeZeroProgress) {
        if (durationTicks != null && durationTicks > 0L) {
            val total = formatClock(TicksUtil.ticksToMs(durationTicks))
            return "${prefix}0:00 / $total"
        }
        return "${prefix}0:00"
    }
    return null
}

private fun formatClock(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/**
 * 详情简介（可点击展开/收起）
 */
// 由 DetailContent（DetailScreen.kt）作为 LazyColumn item 渲染，跨文件调用故放宽为 internal
@Composable
internal fun DetailOverview(
    overview: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(overview) { mutableStateOf(false) }
    var canExpand by remember(overview) { mutableStateOf(false) }
    val surfaceBase = MaterialTheme.colorScheme.surface
    val cardContainerColor = accentColor.copy(alpha = 0.06f).compositeOver(surfaceBase)
    val accentOnSurface = readableAccentOnSurface(accentColor, surfaceBase)

    VplayElevatedCard(
        modifier = modifier,
        contentPadding = PaddingValues(0.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = cardContainerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .animateContentSize(animationSpec = tween(DURATION_SHORT, easing = VplayEmphasizedEasing)),
        ) {
            Text(
                text = "简介",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = overview,
                style = MaterialTheme.typography.bodyMedium.copy(
                    letterSpacing = 0.sp,
                    lineHeight = 24.sp,
                    lineBreak = LineBreak.Paragraph,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = if (expanded) TextOverflow.Visible else TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) canExpand = it.didOverflowHeight },
            )
            if (canExpand || expanded) {
                TextButton(
                    onClick = { expanded = !expanded },
                    colors = ButtonDefaults.textButtonColors(contentColor = accentOnSurface),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(text = if (expanded) "收起" else "查看全部")
                }
            }
        }
    }
}
