/*
 * 创建时间：2026-06-26 10:00:00
 *
 * Emby 图片组件：统一封装 Emby 媒体项图片加载。
 *
 * 设计原则：
 * - 使用 coil AsyncImage 加载网络图片
 * - 通过 EmbyImageUrlBuilder 统一构建不含凭据的图片 URL
 * - 通过 X-Emby-Token 请求头携带认证信息
 * - imageTag 为 null/空时显示占位符
 * - 占位符使用 surfaceVariant 色块 + 图标
 *
 * 为什么封装单独的 EmbyImage 而不直接用 AsyncImage：
 * - coil 只在 ui/components 层使用，不渗透到 domain/data 层
 * - 认证通过统一 OkHttp/Coil ImageLoader 发送，避免 token 出现在图片 URL
 * - 统一占位/错误样式
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.domain.model.EmbySession

/**
 * Emby 图片组件
 *
 * @param serverUrl 服务器地址
 * @param apiKey API Key（accessToken）
 * @param itemId 媒体项 ID
 * @param imageType 图片类型（Primary、Backdrop、Thumb、Logo、Chapter 等）
 * @param imageTag 图片 Tag，null/空时显示占位符
 * @param imageIndex 图片索引，章节图（Chapter）需传 chapterIndex 以生成 /Images/Chapter/{index} 路径
 * @param modifier Modifier
 * @param maxWidth 最大宽度，默认 400
 * @param contentScale 内容缩放模式，默认 Crop
 * @param contentDescription 内容描述
 */
@Composable
fun EmbyImage(
    serverUrl: String,
    apiKey: String,
    itemId: String,
    imageType: String,
    imageTag: String?,
    modifier: Modifier = Modifier,
    maxWidth: Int = 400,
    imageIndex: Int? = null,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
) {
    if (imageTag.isNullOrEmpty()) {
        EmbyImagePlaceholder(
            modifier = modifier,
        )
    } else {
        val imageUrl = EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = imageType,
            imageTag = imageTag,
            imageIndex = imageIndex,
            maxWidth = maxWidth,
        )
        val context = LocalPlatformContext.current
        val mappingVersion by ServerAddressRegistry.mappingVersion.collectAsState()
        val imageRequest = remember(context, imageUrl, apiKey, mappingVersion) {
            ImageRequest.Builder(context)
                // 实际请求经内网直连映射；缓存 key 固定用配置地址 URL，切换地址不作废图片缓存
                .data(ServerAddressRegistry.rebaseUrl(imageUrl, serverUrl))
                .memoryCacheKey(imageUrl)
                .diskCacheKey(imageUrl)
                .httpHeaders(buildImageHeaders(apiKey))
                .build()
        }
        AsyncImage(
            model = imageRequest,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
            placeholder = null,
            error = null,
        )
    }
}

@Composable
fun EmbyUserImage(
    session: EmbySession,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val imageUrl = remember(session.serverUrl, session.userId) {
        EmbyImageUrlBuilder.buildUserImageUrl(
            serverUrl = session.serverUrl,
            userId = session.userId,
        )
    }
    val context = LocalPlatformContext.current
    val mappingVersion by ServerAddressRegistry.mappingVersion.collectAsState()
    val imageRequest = remember(context, imageUrl, session.accessToken, mappingVersion) {
        ImageRequest.Builder(context)
            // 同 EmbyImage：请求走内网映射，缓存 key 固定配置地址版本
            .data(ServerAddressRegistry.rebaseUrl(imageUrl, session.serverUrl))
            .memoryCacheKey(imageUrl)
            .diskCacheKey(imageUrl)
            .httpHeaders(buildImageHeaders(session.accessToken))
            .build()
    }
    AsyncImage(
        model = imageRequest,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Crop,
        placeholder = null,
        error = null,
    )
}

private fun buildImageHeaders(accessToken: String): NetworkHeaders {
    return NetworkHeaders.Builder()
        .apply {
            if (accessToken.isNotBlank()) {
                set(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN, accessToken)
            }
        }
        .build()
}

/**
 * Emby 图片占位符
 *
 * @param modifier Modifier
 */
@Composable
private fun EmbyImagePlaceholder(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Image,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(32.dp),
        )
    }
}
