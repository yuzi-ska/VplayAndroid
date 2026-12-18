package com.vplay.android.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HLS 建源接线：默认媒体源工厂遇到 .m3u8 必须产出 HlsMediaSource。
 *
 * 这条覆盖的是「media3-exoplayer-hls 是否真的进了包、能否被反射加载」——历史上出现过
 * ClassNotFoundException 的接线缺陷，纯 JVM 单测无法覆盖（需要真实 Android 运行时）。
 */
class HlsMediaSourceWiringTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun m3u8UriResolvesToHlsMediaSource() {
        val factory = DefaultMediaSourceFactory(context)
        val source = factory.createMediaSource(
            MediaItem.fromUri("https://example.com/videos/1/master.m3u8"),
        )
        assertTrue(
            "m3u8 地址应建 HlsMediaSource，实际是 ${source.javaClass.name}",
            source is HlsMediaSource,
        )
    }

    @Test
    fun explicitHlsMimeTypeResolvesToHlsMediaSource() {
        val factory = DefaultMediaSourceFactory(context)
        val item = MediaItem.Builder()
            .setUri("https://example.com/videos/1/playlist")
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()
        val source = factory.createMediaSource(item)
        assertTrue(
            "显式 application/x-mpegURL 应建 HlsMediaSource，实际是 ${source.javaClass.name}",
            source is HlsMediaSource,
        )
    }
}
