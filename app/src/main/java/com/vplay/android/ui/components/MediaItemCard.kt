/*
 * 创建时间：2026-06-26 10:00:00
 *
 * 媒体项卡片组件：媒体库网格中显示的单个媒体项卡片。
 *
 * 设计原则：
 * - 使用 VplayElevatedCard 统一卡片样式
 * - 16:9 海报高度（160dp）
 * - 显示标题 + 年份
 * - 使用 EmbyImage 加载海报
 *
 * 为什么从 LibraryScreen 抽出公共组件：
 * - Detail 相似推荐、Person 作品列表等多处复用
 * - 统一卡片视觉风格
 */

package com.vplay.android.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.theme.DURATION_LONG
import com.vplay.android.ui.theme.LocalSharedTransitionScope
import com.vplay.android.ui.theme.VplayEmphasizedEasing

// 海报比例 2:3（宽:高），Emby/TMDB 标准电影海报比例；9:16 过瘦在手机端难看
internal const val POSTER_ASPECT_RATIO = 2f / 3f

/**
 * 媒体项卡片
 *
 * @param item 媒体项
 * @param serverUrl 服务器地址
 * @param apiKey API Key（accessToken）
 * @param onClick 点击回调
 * @param animatedVisibilityScope 调用方所在 NavHost composable 的可见性作用域，非空时启用海报 hero 共享元素
 * @param sharedKey 共享元素 key，非空且 scope 可用时海报参与跨屏 hero 过渡
 * @param modifier Modifier
 */
@Composable
fun MediaItemCard(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    sharedKey: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    VplayElevatedCard(
        modifier = modifier,
        onClick = onClick,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // 竖海报优先 Primary；缺失回退 Backdrop/Thumb，避免占位空白（裁剪横图好过无图）
            val imageTag = item.imageTags["Primary"]
                ?: item.backdropImageTags.firstOrNull()
                ?: item.imageTags["Thumb"]
            val imageType = when {
                item.imageTags.containsKey("Primary") -> "Primary"
                item.backdropImageTags.isNotEmpty() -> "Backdrop"
                item.imageTags.containsKey("Thumb") -> "Thumb"
                else -> "Primary"
            }
            // 海报区固定 2:3；外层 Box 自带 clip 圆角，保证底边进度条与图片圆角齐平不露直角
            val posterShape = RoundedCornerShape(12.dp)
            val sharedScope = LocalSharedTransitionScope.current
            val posterModifier = if (sharedScope != null && animatedVisibilityScope != null && sharedKey != null) {
                with(sharedScope) {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(POSTER_ASPECT_RATIO)
                        .clip(posterShape)
                        .sharedElement(
                            sharedContentState = rememberSharedContentState(key = sharedKey),
                            animatedVisibilityScope = animatedVisibilityScope,
                            boundsTransform = { _, _ -> tween(durationMillis = DURATION_LONG, easing = VplayEmphasizedEasing) },
                        )
                }
            } else {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(POSTER_ASPECT_RATIO)
                    .clip(posterShape)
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
                    maxWidth = 400,
                    contentScale = ContentScale.Crop,
                    contentDescription = item.name,
                )
                if (isPlayed || hasProgress) {
                    PosterPlaybackStatusBadge(
                        isPlayed = isPlayed,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp),
                    )
                }
                if (hasProgress) {
                    PosterPlaybackProgressBar(
                        progressPercent = progressPercent,
                        color = accentColor,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            ) {
                PosterTitle(item.name, MaterialTheme.typography.titleSmall)
                if (item.productionYear != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.productionYear.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
