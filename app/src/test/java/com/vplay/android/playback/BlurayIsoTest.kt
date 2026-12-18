package com.vplay.android.playback

import androidx.media3.common.ParserException
import androidx.media3.common.MediaItem
import android.content.ContextWrapper
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.PlayMethod
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BlurayIsoTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build()
    private val imageSize = 24L * 1024 * 1024 * 1024
    @Before fun start() {
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val numbers = request.getHeader("Range")!!.removePrefix("bytes=").split('-').map(String::toLong)
                val bytes = ByteArray((numbers[1] - numbers[0] + 1).toInt()) { ((numbers[0] + it) % 251).toByte() }
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes ${numbers[0]}-${numbers[1]}/$imageSize")
                    .setBody(Buffer().write(bytes))
            }
        }
    }
    @After fun stop() {
        client.dispatcher.cancelAll()
        server.shutdown()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdownNow()
    }
    private fun reader() = BlurayRangeReader(client, server.url("/original.iso").toString(), mapOf("X-Emby-Token" to "test-token"))

    @Test fun staticIsoMarkedAsDirectStreamStillUsesTheNativeDiscSource() {
        for (method in listOf(PlayMethod.DirectPlay, PlayMethod.DirectStream)) {
            val session = PlaybackSession("iso-test", playMethod = method, container = "ISO", streamUrl = "https://example.test/stream?static=true")
            PlaybackSessionRegistry.put("iso-test", session)
            try {
                val item = MediaItem.Builder().setMediaId("iso-test").build()
                val factory = EmbyMediaSourceFactory.createPlaybackMediaSourceFactory(ContextWrapper(null), client) { "iso-test" }
                val source = factory.createMediaSource(item)
                assertTrue(source is BlurayIsoMediaSource)
                assertSame(item, source.mediaItem)
            } finally { PlaybackSessionRegistry.remove("iso-test") }
        }
    }

    @Test fun metadataIsBatchedAndSharesTheExistingAuthentication() {
        val reader = reader()
        reader.probe()
        val target = ByteBuffer.allocate(2048)
        reader.read(16L * 2048, 2048, target)
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("bytes=0-262143", request.getHeader("Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
        assertEquals("test-token", request.getHeader("X-Emby-Token"))
        assertEquals((16L * 2048 % 251).toByte(), target.array()[0])
    }

    @Test fun repeatedDirectoryAndClipInfoReadsReuseTheBoundedMetadataSlots() {
        val reader = reader()
        reader.probe()
        repeat(20) {
            for (position in listOf(655360L, 1114112L, imageSize - 2048)) {
                val bytes = ByteBuffer.allocate(2048)
                reader.read(position, 2048, bytes)
                assertEquals((position % 251).toByte(), bytes.array()[0])
            }
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun metadataCacheEvictsAfter16SlotsAndNeverGrows() {
        val reader = reader()
        reader.probe()
        for (line in 1..16) reader.read(line * 262144L, 2048, ByteBuffer.allocate(2048))
        reader.read(0, 2048, ByteBuffer.allocate(2048))
        assertEquals(18, server.requestCount)
    }

    @Test fun streamingCrossesCacheBoundariesWithLongOffsetsAndFourMiBLimit() {
        val reader = reader()
        reader.probe()
        server.takeRequest()
        reader.streaming = true
        val position = 20L * 1024 * 1024 * 1024 + 3L * 1024 * 1024
        val bytes = ByteBuffer.allocate(2 * 1024 * 1024)
        reader.read(position, bytes.capacity(), bytes)
        // 一个块回调可以跨窗口，仍按批量请求，不按 2048 字节扇区发请求。
        assertEquals(2, server.requestCount)
        val request = server.takeRequest()
        assertEquals("bytes=$position-${position + 4L * 1024 * 1024 - 1}", request.getHeader("Range"))
        bytes.array().forEachIndexed { index, byte -> assertEquals(((position + index) % 251).toByte(), byte) }
        reader.read(position + 2L * 1024 * 1024, 2048, ByteBuffer.allocate(2048))
        assertEquals(2, server.requestCount)
    }

    @Test fun largeBlockReadSpansMultipleBoundedWindows() {
        val reader = reader()
        reader.probe()
        reader.streaming = true
        reader.read(64L * 1024 * 1024, 5 * 1024 * 1024, ByteBuffer.allocate(5 * 1024 * 1024))
        assertEquals(3, server.requestCount)
    }

    @Test fun tailRangeIsClampedToTheImage() {
        val reader = reader()
        reader.probe()
        server.takeRequest()
        reader.streaming = true
        reader.read(imageSize - 2048, 2048, ByteBuffer.allocate(2048))
        assertEquals("bytes=${imageSize - 1024 * 1024}-${imageSize - 1}", server.takeRequest().getHeader("Range"))
    }

    @Test(expected = EOFException::class) fun blockReadPastTheImageFails() {
        reader().apply { probe(); read(imageSize - 1024, 2048, ByteBuffer.allocate(2048)) }
    }

    @Test fun ignoredRangeIsRejectedBeforeSlowBodyRead() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(200).setBody("ignored")
                .setBodyDelay(3, TimeUnit.SECONDS)
        }
        try { reader().probe(); fail("Ignored Range accepted") } catch (error: IOException) {
            assertEquals("ISO source did not honor the requested byte range", error.message)
        }
    }

    @Test(expected = EOFException::class) fun truncatedResponseFails() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-262143/$imageSize").setBody("short")
        }
        reader().probe()
    }

    @Test fun cancelStopsAnInFlightReadAndPreventsLaterRequests() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-262143/$imageSize")
                .setBody(Buffer().write(ByteArray(262144))).setBodyDelay(3, TimeUnit.SECONDS)
        }
        val reader = reader()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val work = executor.submit<Boolean> { try { reader.probe(); false } catch (_: IOException) { true } }
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            reader.cancel()
            assertTrue(work.get(1, TimeUnit.SECONDS))
            try { reader.probe(); fail("Cancelled reader restarted") } catch (_: IOException) { }
            assertEquals(1, server.requestCount)
        } finally { executor.shutdownNow() }
    }

    @Test fun playlistUsesInOutDurationsAndRetainsChapterClockAcrossClips() {
        val clips = listOf(
            BlurayClipInfo("00003", 54_000_000, 81_000_000, 0, 2_000_000, emptyList()),
            BlurayClipInfo("00004", 45_000_000, 90_000_000, 1_000_000, 8_000_000, emptyList()))
        val title = BlurayTitleInfo(1, 72_000_000, clips, listOf(0, 27_000_000, 63_000_000))
        title.validate()
        assertEquals(800_000_000L, ticksToUs(title.duration90k))
        assertEquals(listOf(0L, 300_000_000L, 700_000_000L), title.chapters90k.map(::ticksToUs))
        assertEquals(1_316_000_000L, clips[1].length)
    }

    @Test(expected = ParserException::class) fun inconsistentPlaylistDurationIsRejected() {
        BlurayTitleInfo(1, 100, listOf(BlurayClipInfo("00001", 0, 90, 0, 100, emptyList())), emptyList()).validate()
    }

    @Test(expected = ParserException::class) fun reversedClipOrChapterIsRejected() {
        BlurayTitleInfo(1, 90, listOf(BlurayClipInfo("00001", 0, 90, 0, 100, emptyList())), listOf(40, 10)).validate()
    }
}
