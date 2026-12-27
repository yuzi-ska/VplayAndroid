/*
 * Emby URL 构建器：统一产出流/图片/章节/字幕 URL。
 *
 * 迁移自桌面 main.ts 的 URL builders：
 * - buildItemImageUrl → main.ts buildItemImageUrl
 * - buildChapterImageUrl → main.ts buildChapterImageUrl
 * - buildExternalSubtitleStreamUrl → main.ts buildExternalSubtitleStreamUrl
 * - buildStreamUrl → main.ts resolveMediaSourcePlaybackUrl
 *
 * 简化说明：
 * - 图片 URL 只描述资源和尺寸，认证交给统一 OkHttp 请求头处理
 * - Android 端不做 trusted-url 校验（那是 Electron 边界，Android 用 NSS）
 * - 使用 UrlUtil 工具类处理 URL 拼接和查询参数
 */

package com.vplay.android.data.emby

import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.util.UrlUtil
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object EmbyUrlBuilder {

    /**
     * 构建媒体项图片 URL
     *
     * @param serverUrl 服务器地址
     * @param itemId 媒体项 ID
     * @param imageType 图片类型（Primary、Backdrop、Thumb、Logo 等）
     * @param imageTag 图片 Tag
     * @param imageIndex 图片索引（可选，用于多 Backdrop）
     * @param quality 图片质量（默认 90）
     * @param maxWidth 最大宽度（可选）
     * @param maxHeight 最大高度（可选）
     * @return 完整的图片 URL
     */
    fun buildItemImageUrl(
        serverUrl: String,
        itemId: String,
        imageType: String,
        imageTag: String,
        imageIndex: Int? = null,
        quality: Int = 90,
        maxWidth: Int? = null,
        maxHeight: Int? = null
    ): String {
        return EmbyImageUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = imageType,
            imageTag = imageTag,
            imageIndex = imageIndex,
            quality = quality,
            maxWidth = maxWidth,
            maxHeight = maxHeight,
        )
    }

    /**
     * 构建章节图片 URL
     *
     * @param serverUrl 服务器地址
     * @param itemId 媒体项 ID
     * @param chapterIndex 章节索引
     * @param imageTag 图片 Tag
     * @param width 图片宽度（默认 480）
     * @return 完整的章节图片 URL
     */
    fun buildChapterImageUrl(
        serverUrl: String,
        itemId: String,
        chapterIndex: Int,
        imageTag: String,
        width: Int = 480
    ): String {
        return EmbyImageUrlBuilder.buildChapterImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            chapterIndex = chapterIndex,
            imageTag = imageTag,
            width = width,
        )
    }

    /**
     * 构建外部字幕流 URL
     *
     * @param serverUrl 服务器地址
     * @param apiKey API Key（accessToken）
     * @param itemId 媒体项 ID
     * @param mediaSourceId 媒体源 ID（可选）
     * @param streamIndex 字幕流索引
     * @param format 字幕格式（ass、srt、vtt）
     * @param playSessionId 播放会话 ID（可选）
     * @return 完整的字幕流 URL
     */
    fun buildExternalSubtitleStreamUrl(
        serverUrl: String,
        apiKey: String,
        itemId: String,
        mediaSourceId: String? = null,
        streamIndex: Int,
        format: String,
        playSessionId: String? = null
    ): String {
        val normalizedServerUrl = UrlUtil.normalizeServerUrl(serverUrl)
        val mediaSourcePath = if (mediaSourceId != null) "/${UrlUtil.encodeUriComponent(mediaSourceId)}" else ""
        val path = "$normalizedServerUrl/Items/${UrlUtil.encodeUriComponent(itemId)}$mediaSourcePath/Subtitles/$streamIndex/Stream.$format"

        val query = buildMap {
            put("api_key", apiKey)
            mediaSourceId?.let { put("MediaSourceId", it) }
            playSessionId?.let { put("PlaySessionId", it) }
        }

        return UrlUtil.appendQueryParams(path, query)
    }

    /**
     * 构建播放流 URL
     *
     * 产品禁止转码：只使用 DirectStreamUrl 或 static DirectPlay，永不选用 transcodingUrl。
     *
     * @param serverUrl 服务器地址
     * @param apiKey API Key（accessToken）
     * @param itemId 媒体项 ID
     * @param mediaSource 媒体源（可选，不传时用兜底 /Videos/{itemId}/stream）
     * @param playSessionId 播放会话 ID（可选）
     * @return 完整的播放流 URL
     */
    fun buildStreamUrl(
        serverUrl: String,
        apiKey: String,
        itemId: String,
        mediaSource: MediaSourceData? = null,
        playSessionId: String? = null,
        // 内网直连生效地址：与 serverUrl（配置地址）构成凭据信任集，默认与配置地址一致
        effectiveServerUrl: String = serverUrl,
    ): String {
        val configuredBase = UrlUtil.normalizeServerUrl(serverUrl)
        val effectiveBase = UrlUtil.normalizeServerUrl(effectiveServerUrl)
        // 信任集 = {配置地址, 生效地址}：生效地址已过服务器 Id 校验，与配置地址同属一台服务器；
        // 凭据（api_key）只允许附加到信任集内的地址，外域语义与既有实现完全一致
        val trustedBases = listOf(configuredBase, effectiveBase).distinct()

        // DirectStream（含 STRM 与普通 remux 直出）：无重编码，优先于 static 原片
        val directStreamUrl = mediaSource?.directStreamUrl?.trim()
        if (!directStreamUrl.isNullOrEmpty()) {
            // 外域绝对地址原样返回，不附加 Emby 凭据
            if (!isRelativeOrTrustedOrigin(trustedBases, directStreamUrl)) {
                return resolvePlaybackUrl(effectiveBase, directStreamUrl)
            }
            // 信任集内：相对路径挂生效地址；绝对地址若挂在配置地址上则 rebase 到生效地址，
            // 否则内网场景下流量仍会绕公网回环
            val fullUrl = rebaseToBase(resolvePlaybackUrl(effectiveBase, directStreamUrl), effectiveBase)
            // 同源 DirectStream 常已带 DeviceId/MediaSourceId/PlaySessionId，但缺 api_key；
            // 仅补缺失参数，避免重复 query 触发 Emby HTTP 400。
            val existing = fullUrl.toHttpUrlOrNull()
            val query = buildMap {
                val hasApiKey = !existing?.queryParameter("api_key").isNullOrEmpty()
                if (!hasApiKey && apiKey.isNotBlank()) {
                    put("api_key", apiKey)
                }
                if (existing?.queryParameter("MediaSourceId").isNullOrEmpty()) {
                    mediaSource.id?.takeIf { it.isNotBlank() }?.let { put("MediaSourceId", it) }
                }
                if (existing?.queryParameter("PlaySessionId").isNullOrEmpty()) {
                    playSessionId?.takeIf { it.isNotBlank() }?.let { put("PlaySessionId", it) }
                }
            }
            return if (query.isEmpty()) fullUrl else UrlUtil.appendQueryParams(fullUrl, query)
        }

        // DirectPlay static 原片；明确忽略 transcodingUrl
        val path = "$effectiveBase/Videos/${UrlUtil.encodeUriComponent(itemId)}/stream"
        val query = buildMap {
            put("static", "true")
            put("api_key", apiKey)
            mediaSource?.id?.let { put("MediaSourceId", it) }
            playSessionId?.let { put("PlaySessionId", it) }
        }

        return UrlUtil.appendQueryParams(path, query)
    }

    /**
     * 构建 MediaBrowser 认证头
     *
     * @param deviceId 设备 ID
     * @param appVersion 应用版本
     * @param token Access Token（可选）
     * @return MediaBrowser 认证头字符串
     */
    fun buildMediaBrowserAuthHeader(
        deviceId: String,
        appVersion: String,
        token: String? = null
    ): String {
        val baseHeader = "MediaBrowser Client=Vplay, Device=VplayAndroid, DeviceId=$deviceId, Version=$appVersion"
        return if (!token.isNullOrEmpty()) {
            "$baseHeader, Token=$token"
        } else {
            baseHeader
        }
    }

    // 内部辅助

    private fun resolvePlaybackUrl(normalizedServerUrl: String, playbackUrl: String): String {
        return if (UrlUtil.isAbsoluteHttpUrl(playbackUrl)) {
            playbackUrl
        } else if (playbackUrl.startsWith("/")) {
            "$normalizedServerUrl$playbackUrl"
        } else {
            "$normalizedServerUrl/$playbackUrl"
        }
    }

    /** 仅处理本次播放使用过的 Emby 凭据，保留媒体服务自己的签名参数。 */
    internal fun resolvePlaybackCredentials(
        url: HttpUrl,
        token: String,
        previousTokens: Set<String>,
        trusted: Boolean,
    ): String? {
        val keys = url.queryParameterValues("api_key")
        if (keys.none { it in previousTokens || (!trusted && it == token) }) return null
        val builder = url.newBuilder().removeAllQueryParameters("api_key")
        for (key in keys) {
            when {
                key != token && key !in previousTokens -> builder.addQueryParameter("api_key", key)
                trusted -> builder.addQueryParameter("api_key", token)
            }
        }
        return builder.build().toString()
    }

    internal fun isRelativeOrTrustedOrigin(trustedBases: List<String>, playbackUrl: String): Boolean {
        if (!UrlUtil.isAbsoluteHttpUrl(playbackUrl)) {
            return true
        }
        val target = playbackUrl.toHttpUrlOrNull() ?: return false
        return trustedBases.any { base ->
            val server = base.toHttpUrlOrNull() ?: return@any false
            server.scheme == target.scheme &&
                server.host == target.host &&
                server.port == target.port
        }
    }

    // 信任集内的绝对 URL 统一换到目标 base 的 scheme/host/port（路径与 query 原样保留）；
    // 已在目标 base 上的 URL 此操作为恒等
    private fun rebaseToBase(url: String, base: String): String {
        val target = url.toHttpUrlOrNull() ?: return url
        val baseUrl = base.toHttpUrlOrNull() ?: return url
        if (target.scheme == baseUrl.scheme && target.host == baseUrl.host && target.port == baseUrl.port) {
            return url
        }
        return target.newBuilder()
            .scheme(baseUrl.scheme)
            .host(baseUrl.host)
            .port(baseUrl.port)
            .build()
            .toString()
    }

    /**
     * 媒体源数据（用于 buildStreamUrl 的轻量级 DTO）
     */
    data class MediaSourceData(
        val id: String? = null,
        val directStreamUrl: String? = null,
        val transcodingUrl: String? = null
    )
}
