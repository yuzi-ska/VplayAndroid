/*
 * 创建时间：2026-07-26 12:00:00
 *
 * 详情页头部区块：Backdrop 背景 + 标题/所属剧集入口 + 元信息行，以及从海报采样的主题强调色。
 */

package com.vplay.android.ui.detail

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.ui.components.EmbyImage
import com.vplay.android.ui.components.formatEpisodeCode
import com.vplay.android.ui.components.mediaTypeLabel
import com.vplay.android.ui.theme.LocalMonetColorEnabled

/**
 * 详情头部（Backdrop + 海报 + 元信息）
 */
// 强调色由 DetailContent（DetailScreen.kt）取好后向下传，跨文件调用故放宽为 internal
@Composable
internal fun rememberDetailAccentColor(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    enabled: Boolean = LocalMonetColorEnabled.current,
): Color {
    val fallbackColor = MaterialTheme.colorScheme.primary
    if (!enabled) {
        return fallbackColor
    }
    val context = LocalPlatformContext.current
    val mappingVersion by ServerAddressRegistry.mappingVersion.collectAsState()
    val accentColor by produceState(
        fallbackColor,
        item.id,
        item.imageTags["Primary"],
        item.backdropImageTags.firstOrNull(),
        serverUrl,
        apiKey,
        mappingVersion,
        fallbackColor,
    ) {
        value = resolveDetailAccentColor(
            item = item,
            serverUrl = serverUrl,
            apiKey = apiKey,
            fallbackColor = fallbackColor,
            context = context,
        )
    }
    return accentColor
}

private suspend fun resolveDetailAccentColor(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    fallbackColor: Color,
    context: android.content.Context,
): Color {
    val primaryTag = item.imageTags["Primary"]
    val backdropTag = item.backdropImageTags.firstOrNull()
    val imageTag = primaryTag ?: backdropTag ?: return fallbackColor
    val imageType = if (primaryTag != null) "Primary" else "Backdrop"
    val imageUrl = EmbyImageUrlBuilder.buildItemImageUrl(
        serverUrl = serverUrl,
        itemId = item.id,
        imageType = imageType,
        imageTag = imageTag,
        maxWidth = 320,
        maxHeight = 480,
    )
    return runCatchingCancellable {
        val request = ImageRequest.Builder(context)
            // 取色请求同样走内网映射；缓存 key 固定配置地址版本，与 EmbyImage 共享缓存条目
            .data(ServerAddressRegistry.rebaseUrl(imageUrl, serverUrl))
            .memoryCacheKey(imageUrl)
            .diskCacheKey(imageUrl)
            .httpHeaders(buildDetailImageHeaders(apiKey))
            .allowHardware(false)
            .size(320, 480)
            .build()
        val result = SingletonImageLoader.get(context).execute(request)
        val bitmap = ((result as? SuccessResult)?.image).toBitmapOrNull()
        resolveDetailAccentColorFallback(
            enabled = true,
            sampledColor = bitmap?.let(::sampleAccentColor),
            fallbackColor = fallbackColor,
        )
    }.getOrElse { fallbackColor }
}

/** 莫奈取色最终落色决策：关闭或采样失效（无图/加载失败/纯灰黑白图）统一回退当前应用主题色 */
internal fun resolveDetailAccentColorFallback(
    enabled: Boolean,
    sampledColor: Color?,
    fallbackColor: Color,
): Color = if (enabled && sampledColor != null) sampledColor else fallbackColor

private fun buildDetailImageHeaders(accessToken: String): NetworkHeaders {
    return NetworkHeaders.Builder()
        .apply {
            if (accessToken.isNotBlank()) {
                set(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN, accessToken)
            }
        }
        .build()
}

private fun coil3.Image?.toBitmapOrNull(): Bitmap? {
    return when (this) {
        is BitmapImage -> bitmap
        is DrawableImage -> drawable.toBitmap()
        else -> null
    }
}

private fun sampleAccentColor(bitmap: Bitmap): Color? {
    val sampleSize = 28
    val sampledBitmap = if (bitmap.width > sampleSize || bitmap.height > sampleSize) {
        Bitmap.createScaledBitmap(bitmap, sampleSize, sampleSize, true)
    } else {
        bitmap
    }
    return try {
        val width = sampledBitmap.width
        val height = sampledBitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        sampledBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        sampleAccentColorArgb(pixels)?.let(::Color)
    } finally {
        if (sampledBitmap !== bitmap) {
            sampledBitmap.recycle()
        }
    }
}

/** 从 ARGB 像素数组中采样高饱和且亮度适中的强调色；全透明或灰白黑图返回 null 触发主题色回退 */
internal fun sampleAccentColorArgb(pixels: IntArray): Int? {
    var bestColor: Int? = null
    var bestScore = 0f
    for (argb in pixels) {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha < 220) {
            continue
        }
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val value = maxC
        val saturation = if (maxC <= 0f) 0f else (maxC - minC) / maxC
        if (saturation < 0.24f || value < 0.24f || value > 0.92f) {
            continue
        }
        val score = saturation * 0.8f + value * 0.2f
        if (score > bestScore && isUsableAccentColor(argb, saturation)) {
            bestColor = argb
            bestScore = score
        }
    }
    return bestColor
}

private fun isUsableAccentColor(argb: Int, saturation: Float): Boolean {
    val color = Color(argb)
    return color.alpha > 0.9f &&
        saturation >= 0.24f &&
        color.luminance() in 0.18f..0.82f
}

// 黑白前景对同一底色的对比度在相对亮度约 0.179 时相等。
internal fun contentColorFor(color: Color): Color {
    return if (color.luminance() > 0.179f) {
        Color.Black
    } else {
        Color.White
    }
}

internal fun usePortraitPoster(imageType: String, aspectRatio: Double?, itemType: String?): Boolean =
    imageType == "Primary" && (aspectRatio?.let { it < 1.0 } ?: (itemType != "Episode"))

@Composable
internal fun DetailHeader(
    item: BaseItem,
    serverUrl: String,
    apiKey: String,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    accentColor: Color,
    parentSeriesId: String? = null,
    parentSeriesName: String? = null,
    onParentSeriesClick: (() -> Unit)? = null,
) {
    val backdropTag = item.backdropImageTags.firstOrNull()
    val parentBackdropTag = item.parentBackdropImageTags.firstOrNull()
    val primaryTag = item.imageTags["Primary"]
    val episodeStill = primaryTag?.takeIf { item.type == "Episode" && (item.primaryImageAspectRatio ?: 1.0) >= 1.0 }
    val backgroundTag = backdropTag ?: episodeStill ?: parentBackdropTag ?: primaryTag
    val useParent = backdropTag == null && episodeStill == null && parentBackdropTag != null
    val backgroundType = if (backdropTag != null || useParent) "Backdrop" else "Primary"
    val backgroundItemId = if (useParent) item.parentBackdropItemId ?: item.id else item.id

    val portrait = usePortraitPoster(backgroundType, item.primaryImageAspectRatio, item.type)
    val baseColor = accentColor.copy(alpha = 0.14f).compositeOver(Color(0xFF101114))

    Column(modifier = Modifier.fillMaxWidth().background(baseColor)) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            if (backgroundTag != null) {
                EmbyImage(
                    serverUrl = serverUrl,
                    apiKey = apiKey,
                    itemId = backgroundItemId,
                    imageType = backgroundType,
                    imageTag = backgroundTag,
                    modifier = Modifier.matchParentSize().then(if (portrait) Modifier.blur(24.dp) else Modifier),
                    maxWidth = 1280,
                    contentScale = ContentScale.Crop,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.32f),
                    modifier = Modifier.align(Alignment.Center).size(48.dp),
                )
            }
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to if (portrait) Color.Black.copy(alpha = 0.52f) else Color.Transparent,
                        0.48f to Color.Black.copy(alpha = if (portrait) 0.58f else 0.06f),
                        0.85f to baseColor.copy(alpha = 0.88f),
                        1f to baseColor,
                    ),
                ),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 64.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (portrait && primaryTag != null) {
                    EmbyImage(
                        serverUrl = serverUrl,
                        apiKey = apiKey,
                        itemId = item.id,
                        imageType = "Primary",
                        imageTag = primaryTag,
                        modifier = Modifier.width(88.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                        contentScale = ContentScale.Fit,
                    )
                    Spacer(Modifier.width(14.dp))
                }
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading),
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            // 单集详情：所属剧集是一级导航，放在标题下可见位置，不只藏在 ⋮
            if (parentSeriesId != null && onParentSeriesClick != null) {
                val seriesLabel = parentSeriesName?.takeIf { it.isNotBlank() } ?: "查看所属剧集"
                Text(
                    text = if (parentSeriesName.isNullOrBlank()) seriesLabel else "所属剧集 · $seriesLabel",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onParentSeriesClick)
                        .padding(vertical = 8.dp),
                )
            }
            DetailMetaRow(
                item = item,
                accentColor = accentColor,
            )
        }
    }
}

/**
 * 详情元信息行（年份、评分、时长、分级、类型）
 */
@Composable
private fun DetailMetaRow(
    item: BaseItem,
    accentColor: Color,
) {
    val metaParts = mutableListOf<String>()

    formatEpisodeCode(item)?.let { metaParts.add(it) }
    item.productionYear?.let { metaParts.add(it.toString()) }
    item.runTimeTicks?.let { ticks ->
        val minutes = TicksUtil.ticksToMs(ticks) / 60000
        if (minutes > 0) {
            metaParts.add("${minutes} 分钟")
        }
    }
    item.officialRating?.let { metaParts.add(it) }
    if (item.type != "Episode") mediaTypeLabel(item.type)?.let { metaParts.add(it) }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item.communityRating?.let { rating ->
            DetailInfoChip(
                text = "%.1f".format(rating),
                color = accentColor,
                contentColor = contentColorFor(accentColor),
            )
        }
        metaParts.take(4).forEach { part ->
            DetailInfoChip(text = part)
        }
    }

    if (item.genres.isNotEmpty()) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.genres.take(3).joinToString(" / "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.76f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    if (item.studios.isNotEmpty()) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "制作: " + item.studios.take(3).joinToString(", "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.66f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetailInfoChip(
    text: String,
    color: Color = Color.White.copy(alpha = 0.14f),
    contentColor: Color = Color.White,
) {
    Surface(
        color = color,
        contentColor = contentColor,
        shape = RoundedCornerShape(9.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}
