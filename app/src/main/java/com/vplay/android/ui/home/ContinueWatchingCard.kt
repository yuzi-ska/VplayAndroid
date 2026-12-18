/*
 * 创建时间：2026-06-28 11:00:00
 *
 * 继续观看卡片：首页"继续观看"区的专用卡片。
 *
 * 设计特点：
 * - 16:9 缩略图（优先 Backdrop，其次 Thumb，最后 Primary）
 * - 标题 + 副标题（剧集显示 "SXXEXX"）
 * - 进度条（playedPercentage 或 计算值）
 * - 继续播放按钮（onPlay）
 * - 卡片点击打开详情（onOpenDetail）
 *
 * 进度条计算：
 * - 优先使用 item.userData?.playedPercentage
 * - 无此字段时，计算 (playbackPositionTicks / runTimeTicks) * 100
 * - clamp 到 0-100 范围
 *
 * 为什么不直接复用 MediaItemCard：
 * - 继续观看卡片有进度条、播放按钮等特殊元素
 * - 视觉层级也不同（更突出，带操作）
 */

package com.vplay.android.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.VplayElevatedCard
import kotlin.math.min
import kotlin.math.max

/**
 * 继续观看卡片
 *
 * @param item 媒体项
 * @param serverUrl 服务器地址
 * @param apiKey API Key
 * @param onOpenDetail 点击卡片打开详情
 * @param onPlay 点击播放按钮继续播放
 * @param modifier Modifier
 */
@Composable
fun ContinueWatchingCard(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onOpenDetail: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 计算播放进度百分比
    val playPercentage = calculatePlayPercentage(item)

    VplayElevatedCard(
        modifier = modifier,
        onClick = onOpenDetail,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // 16:9 缩略图
            val imageTag = item.backdropImageTags.firstOrNull()
                ?: item.imageTags["Thumb"]
                ?: item.imageTags["Primary"]
            val imageType = if (item.backdropImageTags.isNotEmpty()) {
                "Backdrop"
            } else if (item.imageTags.containsKey("Thumb")) {
                "Thumb"
            } else {
                "Primary"
            }
            EmbyImage(
                serverUrl = serverUrl,
                apiKey = apiKey,
                itemId = item.id,
                imageType = imageType,
                imageTag = imageTag,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(135.dp),
                maxWidth = 400,
                contentScale = ContentScale.Crop,
                contentDescription = item.name,
            )

            // 进度条
            LinearProgressIndicator(
                progress = { playPercentage / 100f },
                modifier = Modifier.fillMaxWidth(),
            )

            // 内容区：标题 + 副标题 + 播放按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 剧集显示副标题："SeriesName SXXEXX"
                    val subtitle = buildSubtitle(item)
                    if (subtitle != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledIconButton(
                    onClick = onPlay,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "继续播放",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * 计算播放进度百分比（纯函数，可测试）
 *
 * @param playedPercentage 服务端返回的播放百分比（可选）
 * @param playbackPositionTicks 播放位置 tick
 * @param runTimeTicks 总时长 tick
 * @return 0-100 的百分比
 */
fun calculatePlayPercentage(
    playedPercentage: Double?,
    playbackPositionTicks: Long,
    runTimeTicks: Long?,
): Int {
    if (playedPercentage != null) {
        return max(0, min(100, playedPercentage.toInt()))
    }
    val duration = runTimeTicks
    if (playbackPositionTicks <= 0L || duration == null || duration <= 0L) {
        return 0
    }
    val percentage = (playbackPositionTicks.toDouble() / duration.toDouble()) * 100.0
    return max(0, min(100, percentage.toInt()))
}

/**
 * 计算播放进度百分比
 *
 * @param item 媒体项
 * @return 0-100 的百分比
 */
private fun calculatePlayPercentage(item: BaseItem): Int {
    return calculatePlayPercentage(
        playedPercentage = item.userData?.playedPercentage,
        playbackPositionTicks = item.userData?.playbackPositionTicks ?: 0L,
        runTimeTicks = item.runTimeTicks,
    )
}

/**
 * 构建副标题
 *
 * @param item 媒体项
 * @return 副标题字符串，非剧集返回 null
 */
private fun buildSubtitle(item: BaseItem): String? {
    val seriesName = item.seriesName ?: return null
    val season = item.parentIndexNumber
    val episode = item.indexNumber
    return if (season != null && episode != null) {
        "$seriesName S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
    } else {
        seriesName
    }
}
