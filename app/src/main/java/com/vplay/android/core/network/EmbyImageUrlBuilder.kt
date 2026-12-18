/*
 * 创建时间：2026-06-27 16:00:00
 *
 * Emby 图片 URL 构建器：只负责图片资源路径和尺寸参数，不携带认证凭据。
 */

package com.vplay.android.core.network

import com.vplay.android.core.util.UrlUtil

object EmbyImageUrlBuilder {

    private const val DEFAULT_CHAPTER_IMAGE_WIDTH = 480

    fun buildSeekThumbnailUrl(
        serverUrl: String,
        itemId: String,
        mediaSourceId: String?,
        positionTicks: Long,
        imageTag: String,
    ): String = UrlUtil.appendQueryParams(
        "${UrlUtil.normalizeServerUrl(serverUrl)}/Items/${UrlUtil.encodeUriComponent(itemId)}/Images/Thumbnail",
        mapOf(
            "MediaSourceId" to mediaSourceId,
            "PositionTicks" to positionTicks,
            "tag" to imageTag,
            "maxWidth" to 320,
            "quality" to 80,
        ),
    )

    fun buildItemImageUrl(
        serverUrl: String,
        itemId: String,
        imageType: String,
        imageTag: String,
        imageIndex: Int? = null,
        quality: Int = 90,
        maxWidth: Int? = null,
        maxHeight: Int? = null,
    ): String {
        val normalizedServerUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val imageIndexPath = if (imageIndex != null) "/$imageIndex" else ""
        val path = "$normalizedServerUrl/Items/${UrlUtil.encodeUriComponent(itemId)}/Images/$imageType$imageIndexPath"

        val query = buildMap {
            put("tag", imageTag)
            put("quality", quality)
            maxWidth?.let { put("maxWidth", it) }
            maxHeight?.let { put("maxHeight", it) }
        }

        return UrlUtil.appendQueryParams(path, query)
    }

    fun buildChapterImageUrl(
        serverUrl: String,
        itemId: String,
        chapterIndex: Int,
        imageTag: String,
        width: Int = DEFAULT_CHAPTER_IMAGE_WIDTH,
    ): String {
        val normalizedServerUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val path = "$normalizedServerUrl/Items/${UrlUtil.encodeUriComponent(itemId)}/Images/Chapter/$chapterIndex"

        val query = mapOf(
            "tag" to imageTag,
            "quality" to 90,
            "maxWidth" to width,
        )

        return UrlUtil.appendQueryParams(path, query)
    }

    fun buildUserImageUrl(
        serverUrl: String,
        userId: String,
        maxWidth: Int = 96,
    ): String {
        val normalizedServerUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val path = "$normalizedServerUrl/Users/${UrlUtil.encodeUriComponent(userId)}/Images/Primary"
        return UrlUtil.appendQueryParams(
            path,
            mapOf("quality" to 90, "maxWidth" to maxWidth),
        )
    }
}
