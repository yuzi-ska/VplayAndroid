/*
 * 创建时间：2026-06-22 12:00:00
 *
 * EmbyUrlBuilder 测试 - 验证各种 URL 构建逻辑
 */

package com.vplay.android.emby

import com.vplay.android.BuildConfig
import com.vplay.android.data.emby.EmbyUrlBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbyUrlBuilderTest {

    private val serverUrl = "https://emby.example.com"
    private val apiKey = "test-api-key-123"
    private val itemId = "test-item-id"

    @Test
    fun `buildItemImageUrl - basic case`() {
        val result = EmbyUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = "Primary",
            imageTag = "image-tag-abc"
        )

        assertTrue(result.startsWith("https://emby.example.com/Items/test-item-id/Images/Primary"))
        assertTrue(result.contains("tag=image-tag-abc"))
        assertTrue(result.contains("quality=90"))
        assertFalse(result.contains("api_key="))
    }

    @Test
    fun `buildItemImageUrl - with maxWidth and maxHeight`() {
        val result = EmbyUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = "Primary",
            imageTag = "image-tag-abc",
            maxWidth = 400,
            maxHeight = 300
        )

        assertTrue(result.contains("maxWidth=400"))
        assertTrue(result.contains("maxHeight=300"))
    }

    @Test
    fun `buildItemImageUrl - with imageIndex`() {
        val result = EmbyUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = "Backdrop",
            imageTag = "image-tag-abc",
            imageIndex = 1
        )

        assertTrue(result.contains("Images/Backdrop/1"))
    }

    @Test
    fun `buildItemImageUrl - custom quality`() {
        val result = EmbyUrlBuilder.buildItemImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            imageType = "Primary",
            imageTag = "image-tag-abc",
            quality = 80
        )

        assertTrue(result.contains("quality=80"))
    }

    @Test
    fun `buildItemImageUrl - serverUrl with trailing slash`() {
        val result = EmbyUrlBuilder.buildItemImageUrl(
            serverUrl = "https://emby.example.com/",
            itemId = itemId,
            imageType = "Primary",
            imageTag = "tag"
        )

        assertTrue(result.startsWith("https://emby.example.com/Items/"))
    }

    @Test
    fun `buildChapterImageUrl - basic case`() {
        val result = EmbyUrlBuilder.buildChapterImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            chapterIndex = 0,
            imageTag = "chapter-tag-abc"
        )

        assertTrue(result.startsWith("https://emby.example.com/Items/test-item-id/Images/Chapter/0"))
        assertTrue(result.contains("tag=chapter-tag-abc"))
        assertTrue(result.contains("quality=90"))
        assertTrue(result.contains("maxWidth=480"))
        assertFalse(result.contains("api_key="))
    }

    @Test
    fun `buildChapterImageUrl - custom width`() {
        val result = EmbyUrlBuilder.buildChapterImageUrl(
            serverUrl = serverUrl,
            itemId = itemId,
            chapterIndex = 1,
            imageTag = "tag",
            width = 640
        )

        assertTrue(result.contains("maxWidth=640"))
    }

    @Test
    fun `buildExternalSubtitleStreamUrl - basic case`() {
        val result = EmbyUrlBuilder.buildExternalSubtitleStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            streamIndex = 0,
            format = "vtt"
        )

        assertTrue(result.startsWith("https://emby.example.com/Items/test-item-id/Subtitles/0/Stream.vtt"))
        assertTrue(result.contains("api_key=test-api-key-123"))
    }

    @Test
    fun `buildExternalSubtitleStreamUrl - with mediaSourceId`() {
        val result = EmbyUrlBuilder.buildExternalSubtitleStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSourceId = "source-id",
            streamIndex = 1,
            format = "srt"
        )

        assertTrue(result.startsWith("https://emby.example.com/Items/test-item-id/source-id/Subtitles/1/Stream.srt"))
        assertTrue(result.contains("MediaSourceId=source-id"))
    }

    @Test
    fun `buildExternalSubtitleStreamUrl - with playSessionId`() {
        val result = EmbyUrlBuilder.buildExternalSubtitleStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            streamIndex = 0,
            format = "vtt",
            playSessionId = "session-123"
        )

        assertTrue(result.contains("PlaySessionId=session-123"))
    }

    @Test
    fun `buildStreamUrl - fallback without mediaSource`() {
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/test-item-id/stream"))
        assertTrue(result.contains("static=true"))
        assertTrue(result.contains("api_key=test-api-key-123"))
    }

    @Test
    fun `buildStreamUrl - fallback with mediaSource id`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "media-source-id"
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource
        )

        assertTrue(result.contains("MediaSourceId=media-source-id"))
    }

    @Test
    fun `buildStreamUrl - with playSessionId`() {
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            playSessionId = "play-session-456"
        )

        assertTrue(result.contains("PlaySessionId=play-session-456"))
    }

    @Test
    fun `buildStreamUrl - external absolute directStreamUrl returns original URL`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            directStreamUrl = "https://cdn.example.com/video.mp4",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
            playSessionId = "play-session-456"
        )

        assertEquals("https://cdn.example.com/video.mp4", result)
        assertFalse(result.contains("api_key="))
        assertFalse(result.contains("PlaySessionId="))
        assertFalse(result.contains("MediaSourceId="))
    }

    @Test
    fun `buildStreamUrl - same origin absolute directStreamUrl keeps credentials`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            directStreamUrl = "https://emby.example.com/Videos/stream.mp4",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
            playSessionId = "play-session-456"
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/stream.mp4"))
        assertTrue(result.contains("api_key=test-api-key-123"))
        assertTrue(result.contains("MediaSourceId=source-id"))
        assertTrue(result.contains("PlaySessionId=play-session-456"))
    }

    @Test
    fun `buildStreamUrl - relative directStreamUrl joins server URL and keeps credentials`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            directStreamUrl = "/Videos/stream.mp4",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
            playSessionId = "play-session-456"
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/stream.mp4"))
        assertTrue(result.contains("api_key=test-api-key-123"))
        assertTrue(result.contains("MediaSourceId=source-id"))
        assertTrue(result.contains("PlaySessionId=play-session-456"))
    }

    @Test
    fun `buildStreamUrl - ignores transcodingUrl and falls back to static`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            transcodingUrl = "/Videos/transcode.mp4"
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource
        )

        // 产品禁止转码：即使只有 transcodingUrl 也走 static DirectPlay
        assertTrue(result.startsWith("https://emby.example.com/Videos/test-item-id/stream"))
        assertTrue(result.contains("static=true"))
        assertFalse(result.contains("transcode"))
    }

    @Test
    fun `buildStreamUrl - ignores external absolute transcodingUrl`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            transcodingUrl = "https://cdn.example.com/transcode.m3u8"
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
            playSessionId = "play-session-456"
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/test-item-id/stream"))
        assertTrue(result.contains("static=true"))
        assertFalse(result.contains("cdn.example.com"))
    }

    @Test
    fun `buildStreamUrl - prefers directStreamUrl over static fallback`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            directStreamUrl = "/Videos/source-id/stream.mp4",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
            playSessionId = "play-session-456",
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/source-id/stream.mp4"))
        assertTrue(result.contains("api_key=test-api-key-123"))
        assertTrue(result.contains("MediaSourceId=source-id"))
        assertFalse(result.contains("static=true"))
    }

    @Test
    fun `buildStreamUrl - same origin DirectStream with existing query only adds missing api_key`() {
        // Emby 返回的 original.mp4 已带 DeviceId/MediaSourceId/PlaySessionId，但常缺 api_key；
        // 只补缺失项，避免重复 MediaSourceId 导致 400。
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "source-id",
            directStreamUrl = "/videos/41872/original.mp4?DeviceId=dev-1&MediaSourceId=source-id&PlaySessionId=play-1",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = "http://192.0.2.10:8096",
            apiKey = apiKey,
            itemId = "41872",
            mediaSource = mediaSource,
            playSessionId = "play-1",
        )

        assertTrue(result.startsWith("http://192.0.2.10:8096/videos/41872/original.mp4"))
        assertTrue(result.contains("api_key=test-api-key-123"))
        assertTrue(result.contains("MediaSourceId=source-id"))
        assertTrue(result.contains("PlaySessionId=play-1"))
        assertEquals(1, result.split("MediaSourceId=").size - 1)
        assertEquals(1, result.split("PlaySessionId=").size - 1)
        assertEquals(1, result.split("api_key=").size - 1)
    }

    @Test
    fun `buildStreamUrl - without directStream uses static fallback`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData()
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = serverUrl,
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource
        )

        assertTrue(result.startsWith("https://emby.example.com/Videos/test-item-id/stream"))
        assertTrue(result.contains("static=true"))
        assertTrue(result.contains("api_key=test-api-key-123"))
    }

    @Test
    fun `buildStreamUrl - effective address rebases configured-origin absolute url`() {
        // 内网直连生效：服务器回显配置地址的绝对 DirectStream URL，须 rebase 到内网地址并补凭据
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "ms-1",
            directStreamUrl = "https://emby.example.com/Videos/1/stream.mp4?DeviceId=d1",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = "https://emby.example.com",
            effectiveServerUrl = "http://192.168.1.10:8096",
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
        )

        assertTrue(result.startsWith("http://192.168.1.10:8096/Videos/1/stream.mp4"))
        assertTrue(result.contains("DeviceId=d1"))
        assertTrue(result.contains("api_key=$apiKey"))
    }

    @Test
    fun `buildStreamUrl - effective address joins relative url to effective base`() {
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "ms-1",
            directStreamUrl = "/Videos/1/stream.mp4?DeviceId=d1",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = "https://emby.example.com",
            effectiveServerUrl = "http://192.168.1.10:8096",
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
        )

        assertTrue(result.startsWith("http://192.168.1.10:8096/Videos/1/stream.mp4"))
        assertTrue(result.contains("api_key=$apiKey"))
    }

    @Test
    fun `buildStreamUrl - effective address keeps foreign absolute url credential-free`() {
        // 信任集外的外域地址：既不 rebase 也绝不附加 api_key，安全语义与既有实现一致
        val mediaSource = EmbyUrlBuilder.MediaSourceData(
            id = "ms-1",
            directStreamUrl = "https://cdn.example.com/video.mp4",
        )
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = "https://emby.example.com",
            effectiveServerUrl = "http://192.168.1.10:8096",
            apiKey = apiKey,
            itemId = itemId,
            mediaSource = mediaSource,
        )

        assertEquals("https://cdn.example.com/video.mp4", result)
    }

    @Test
    fun `buildStreamUrl - effective address applies to static fallback`() {
        val result = EmbyUrlBuilder.buildStreamUrl(
            serverUrl = "https://emby.example.com",
            effectiveServerUrl = "http://192.168.1.10:8096",
            apiKey = apiKey,
            itemId = itemId,
        )

        assertTrue(result.startsWith("http://192.168.1.10:8096/Videos/$itemId/stream"))
        assertTrue(result.contains("api_key=$apiKey"))
    }

    @Test
    fun `buildMediaBrowserAuthHeader - without token`() {
        val result = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = "test-device-id",
            appVersion = BuildConfig.VERSION_NAME
        )

        assertEquals("MediaBrowser Client=Vplay, Device=VplayAndroid, DeviceId=test-device-id, Version=${BuildConfig.VERSION_NAME}", result)
    }

    @Test
    fun `buildMediaBrowserAuthHeader - with token`() {
        val result = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = "test-device-id",
            appVersion = BuildConfig.VERSION_NAME,
            token = "access-token-789"
        )

        assertEquals(
            "MediaBrowser Client=Vplay, Device=VplayAndroid, DeviceId=test-device-id, Version=${BuildConfig.VERSION_NAME}, Token=access-token-789",
            result
        )
    }
}
