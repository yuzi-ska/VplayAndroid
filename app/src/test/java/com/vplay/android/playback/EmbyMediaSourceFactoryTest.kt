/*
 * 创建时间：2026-06-24 16:30:00
 *
 * EmbyMediaSourceFactory 单测：验证 mediaId 编解码往返的稳定性。
 *
 * 重点验证「MediaItem 重建契约」：MediaController 跨进程会丢 localConfiguration，
 * Service 端靠 mediaId 从 PlaybackSessionRegistry 重建，因此 mediaId 编解码必须可逆稳定。
 *
 * 注：createMediaItem 涉及 android.net.Uri，属 Android 集成层，其 MediaItem 构建正确性
 * 由 androidTest / 真机验证；JVM 单测只覆盖纯逻辑的 mediaId 编解码。
 */

package com.vplay.android.playback

import androidx.media3.common.MimeTypes
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlayMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbyMediaSourceFactoryTest {

    @Test
    fun encodeMediaId_有mediaSourceId_用分隔符拼接() {
        assertEquals("item1|src1", EmbyMediaSourceFactory.encodeMediaId("item1", "src1"))
    }

    @Test
    fun encodeMediaId_无mediaSourceId_仅返回itemId() {
        assertEquals("item1", EmbyMediaSourceFactory.encodeMediaId("item1", null))
        assertEquals("item1", EmbyMediaSourceFactory.encodeMediaId("item1", ""))
    }

    @Test
    fun decodeMediaId_有分隔符_拆出itemId与mediaSourceId() {
        val (itemId, mediaSourceId) = EmbyMediaSourceFactory.decodeMediaId("item1|src1")
        assertEquals("item1", itemId)
        assertEquals("src1", mediaSourceId)
    }

    @Test
    fun decodeMediaId_无分隔符_mediaSourceId为null() {
        val (itemId, mediaSourceId) = EmbyMediaSourceFactory.decodeMediaId("item1")
        assertEquals("item1", itemId)
        assertNull(mediaSourceId)
    }

    @Test
    fun encodeDecode_往返保持一致() {
        // Service 重建 MediaItem 时按 mediaId 反查 PlaybackSession，
        // 编解码必须可逆，否则切集/后台恢复时查不到 session
        val cases = listOf(
            "item1" to "src1",
            "item1" to null,
            "movie-123" to "source_456",
            "episode_7" to ""
        )
        cases.forEach { (itemId, srcId) ->
            val mediaId = EmbyMediaSourceFactory.encodeMediaId(itemId, srcId)
            val (decodedItem, decodedSrc) = EmbyMediaSourceFactory.decodeMediaId(mediaId)
            assertEquals("encode/decode 往返 itemId 不一致", itemId, decodedItem)
            assertEquals("encode/decode 往返 mediaSourceId 不一致",
                srcId?.takeIf { it.isNotEmpty() }, decodedSrc)
        }
    }

    @Test
    fun encodeMediaId_分隔符仅出现一次_避免歧义() {
        // itemId/mediaSourceId 不含分隔符 "|" 时编码无歧义；
        // Emby Id 为纯数字/字母不含该符号，故编码安全
        val mediaId = EmbyMediaSourceFactory.encodeMediaId("123", "456")
        assertEquals(1, mediaId.count { it == '|' })
    }

    @Test
    fun inferMimeType_static无扩展名时用container_不默认MP4() {
        val url = "https://emby.example.com/Videos/1/stream?static=true"
        assertEquals(
            MimeTypes.VIDEO_MATROSKA,
            EmbyMediaSourceFactory.inferMimeType(url, PlayMethod.DirectPlay, "mkv"),
        )
        // 无 container、无后缀：交给嗅探，避免 HEVC/MKV 被当成 MP4
        assertNull(EmbyMediaSourceFactory.inferMimeType(url, PlayMethod.DirectPlay, null))
    }

    @Test
    fun inferMimeType_后缀优先于container() {
        assertEquals(
            MimeTypes.VIDEO_MP4,
            EmbyMediaSourceFactory.inferMimeType(
                "https://emby.example.com/file.mp4",
                PlayMethod.DirectPlay,
                "mkv",
            ),
        )
    }

    @Test
    fun inferMimeType_m3u8_返回HLS_MIME() {
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            EmbyMediaSourceFactory.inferMimeType(
                "https://emby.example.com/Videos/1/master.m3u8?api_key=x",
                PlayMethod.DirectPlay,
                null,
            ),
        )
    }

    @Test
    fun buildPlaybackMediaMetadata_填充标题副标题并保留空值清理() {
        val full = EmbyMediaSourceFactory.buildPlaybackMediaMetadata(
            title = " 毒贩与地下城 ",
            subtitle = " 泰迪熊 · S2E3 ",
            artworkUrl = null,
        )
        assertEquals("毒贩与地下城", full.title)
        assertEquals("毒贩与地下城", full.displayTitle)
        assertEquals("泰迪熊 · S2E3", full.subtitle)
        assertEquals("泰迪熊 · S2E3", full.artist)

        val empty = EmbyMediaSourceFactory.buildPlaybackMediaMetadata(
            title = "   ",
            subtitle = "",
            artworkUrl = " ",
        )
        assertNull(empty.title)
        assertNull(empty.artist)
        assertNull(empty.subtitle)
    }

    @Test
    fun resolveArtworkRequest_信任源注入Token并支持内网Rebase_外域不泄漏凭据() {
        ServerAddressRegistry.clear()
        try {
            val session = EmbySession(
                serverUrl = "https://emby.example.com",
                accessToken = "tok-123",
                userId = "u1",
            )
            ServerAddressRegistry.update("https://emby.example.com", "https://192.168.1.8:8920")

            val trusted = EmbyMediaSourceFactory.resolveArtworkRequest(
                rawUrl = "https://emby.example.com/Items/1/Images/Thumb?tag=a",
                session = session,
            )
            assertEquals("https://192.168.1.8:8920/Items/1/Images/Thumb?tag=a", trusted.url)
            assertEquals("tok-123", trusted.headers[EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN])

            val external = EmbyMediaSourceFactory.resolveArtworkRequest(
                rawUrl = "https://cdn.other.example/poster.jpg",
                session = session,
            )
            assertEquals("https://cdn.other.example/poster.jpg", external.url)
            assertTrue(external.headers.isEmpty())

            // 冷启动 embySession 尚未就绪：同源走兜底 token，异源不注入
            val coldSameOrigin = EmbyMediaSourceFactory.resolveArtworkRequest(
                rawUrl = "http://192.168.31.65:8096/Items/1/Images/Thumb?tag=a",
                session = null,
                fallbackOriginAndToken = "http://192.168.31.65:8096/Videos/1/stream" to "cold-tok",
            )
            assertEquals("cold-tok", coldSameOrigin.headers[EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN])

            val coldForeign = EmbyMediaSourceFactory.resolveArtworkRequest(
                rawUrl = "https://evil.example/a.jpg",
                session = null,
                fallbackOriginAndToken = "http://192.168.31.65:8096/Videos/1/stream" to "cold-tok",
            )
            assertTrue(coldForeign.headers.isEmpty())
        } finally {
            ServerAddressRegistry.clear()
        }
    }

    @Test
    fun hls模块_存在HlsMediaSource工厂() {
        // DefaultMediaSourceFactory 通过反射加载 HlsMediaSource$Factory；依赖缺失时报 Unknown 错误
        Class.forName("androidx.media3.exoplayer.hls.HlsMediaSource\$Factory", false, javaClass.classLoader)
    }

}
