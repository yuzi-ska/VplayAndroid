package com.vplay.android.playback

import androidx.media3.common.ParserException
import androidx.media3.common.MediaItem
import android.content.ContextWrapper
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.PlayMethod
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class BlurayIsoTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build()
    private val imageSize = 24L * 1024 * 1024 * 1024
    private val readers = mutableListOf<BlurayRangeReader>()
    private val window = 4 * 1024 * 1024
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
        readers.forEach { it.cancel(); it.closeStream() }
        client.dispatcher.cancelAll()
        server.shutdown()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdownNow()
    }
    private fun reader(http: OkHttpClient = client) =
        BlurayRangeReader(http) {
            PlaybackSessionRegistry.MediaRequest(server.url("/original.iso").toString(), mapOf("X-Emby-Token" to "test-token"))
        }.also(readers::add)

    @Test fun staticIsoMarkedAsDirectStreamStillUsesTheNativeDiscSource() {
        for (method in listOf(PlayMethod.DirectPlay, PlayMethod.DirectStream)) {
            val session = PlaybackSession("iso-test", playMethod = method, container = "ISO", streamUrl = "https://example.test/stream?static=true")
            PlaybackSessionRegistry.put("iso-test", session, EmbySession("https://example.com", "test-token", "user"))
            try {
                val item = MediaItem.Builder().setMediaId("iso-test").build()
                val factory = EmbyMediaSourceFactory.createPlaybackMediaSourceFactory(ContextWrapper(null), client)
                val source = factory.createMediaSource(item)
                assertTrue(source is BlurayIsoMediaSource)
                assertSame(item, source.mediaItem)
            } finally { PlaybackSessionRegistry.remove("iso-test") }
        }
    }

    @Test fun newRangesUseRenewedCredentialsWithoutReopeningTheDisc() {
        val account = EmbySession(server.url("/").toString(), "first", "user")
        val url = server.url("/original.iso?api_key=first").toString()
        val media = PlaybackSession("film", playMethod = PlayMethod.DirectPlay, streamUrl = url,
            httpHeaders = mapOf("X-Emby-Token" to account.accessToken))
        PlaybackSessionRegistry.put("disc", media, account)
        try {
            val reader = BlurayRangeReader(client) { PlaybackSessionRegistry.request("disc", url) }.also(readers::add)
            reader.probe()
            assertEquals("first", server.takeRequest().getHeader("X-Emby-Token"))
            PlaybackSessionRegistry.forAccount("disc", account.copy(accessToken = "second"))
            reader.read(655360L, 2048, ByteBuffer.allocate(2048))
            val next = server.takeRequest()
            assertEquals("second", next.getHeader("X-Emby-Token"))
            assertEquals("second", next.requestUrl!!.queryParameter("api_key"))
        } finally {
            PlaybackSessionRegistry.remove("disc")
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
        assertEquals("bytes=${imageSize - 2048}-${imageSize - 1}", server.takeRequest().getHeader("Range"))
    }

    @Test fun smallReadConsumesOnlyTheRequestedPrefixAndReusesIt() {
        var consumed = 0L
        val http = client.newBuilder().addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val body = response.body
            response.newBuilder().body(object : ResponseBody() {
                private val counted = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long) =
                        super.read(sink, byteCount).also { if (it > 0) consumed += it }
                }.buffer()
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = counted
            }).build()
        }.build()
        val reader = reader(http)
        reader.probe()
        server.takeRequest()
        reader.streaming = true
        consumed = 0
        val start = 10L * window + 786432
        val target = ByteBuffer.allocate(48 * 1024)
        reader.read(start, target.capacity(), target)
        assertTrue(consumed in target.capacity().toLong()..65536L)
        assertEquals("bytes=$start-${start + window - 1}", server.takeRequest().getHeader("Range"))
        val before = consumed
        target.clear()
        reader.read(start + 2048, 2048, target)
        assertEquals(before, consumed)
        assertEquals(2, server.requestCount)
        assertEquals(((start + 2048) % 251).toByte(), target.array()[0])
    }

    @Test fun sequentialReadWarmsOneRangeAndReusesItAcrossBoundary() {
        val reader = reader()
        reader.probe()
        server.takeRequest()
        reader.streaming = true
        val first = 8L * window
        reader.read(first, window * 3 / 4, ByteBuffer.allocate(window * 3 / 4))
        server.takeRequest()
        val next = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("bytes=${first + window}-${first + 2 * window - 1}", next.getHeader("Range"))
        assertEquals("test-token", next.getHeader("X-Emby-Token"))
        val bytes = ByteBuffer.allocate(window / 4 + 2048)
        val pos = first + window * 3 / 4
        reader.read(pos, bytes.capacity(), bytes)
        assertEquals(3, server.requestCount)
        assertArrayEquals(ByteArray(bytes.capacity()) { ((pos + it) % 251).toByte() }, bytes.array())
    }

    @Test fun jumpDropsOldPrefetchAndLastFileCloseAllowsReopening() {
        val reader = reader()
        reader.probe()
        reader.streaming = true
        reader.read(0, window * 3 / 4, ByteBuffer.allocate(window * 3 / 4))
        repeat(3) { assertNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
        val dest = imageSize - 2L * window
        val bytes = ByteBuffer.allocate(2048)
        reader.read(dest, 2048, bytes)
        assertEquals("bytes=$dest-${dest + window - 1}", server.takeRequest().getHeader("Range"))
        assertEquals((dest % 251).toByte(), bytes.array()[0])
        reader.closeStream()
        bytes.clear()
        reader.read(window.toLong(), 2048, bytes)
        assertEquals((window % 251).toByte(), bytes.array()[0])
        assertEquals(5, server.requestCount)
    }

    @Test fun truncatedStreamingBodyInvalidatesPreviouslyReadPrefix() {
        val reader = reader()
        reader.probe()
        reader.streaming = true
        val normal = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $window-${2 * window - 1}/$imageSize")
                .setChunkedBody(Buffer().write(ByteArray(2048) { 42 }), 2048)
        }
        val bytes = ByteBuffer.allocate(2048)
        reader.read(window.toLong(), 2048, bytes)
        assertEquals(42.toByte(), bytes.array()[0])
        bytes.clear()
        assertThrows(EOFException::class.java) { reader.read(window + 2048L, 2048, bytes) }
        server.dispatcher = normal
        reader.read(window.toLong(), 2048, bytes)
        assertEquals((window % 251).toByte(), bytes.array()[0])
        assertEquals(3, server.requestCount)
    }

    @Test fun reopeningClipReusesItsDirectoryBlockAfterSeveralMediaWindows() {
        val reader = reader()
        reader.probe()
        val entry = 832L * 1024
        val bytes = ByteBuffer.allocate(2048)
        reader.read(entry, 2048, bytes)
        reader.streaming = true
        bytes.clear()
        reader.read(entry, 2048, bytes)
        assertEquals(2, server.requestCount)
        repeat(2) { server.takeRequest() }
        val first = 5L * window
        val media = ByteBuffer.allocate(window)
        reader.read(first, window, media)
        val capacity = window - 256 * 1024
        assertEquals("bytes=$first-${first + capacity - 1}", server.takeRequest().getHeader("Range"))
        assertEquals("bytes=${first + capacity}-${first + 2 * capacity - 1}", server.takeRequest().getHeader("Range"))
        assertArrayEquals(ByteArray(window) { ((first + it) % 251).toByte() }, media.array())
        reader.closeStream()
        bytes.clear()
        reader.read(entry, 2048, bytes)
        assertArrayEquals(ByteArray(2048) { ((entry + it) % 251).toByte() }, bytes.array())
        assertEquals(4, server.requestCount)
    }

    @Test fun malformedPrefetchCannotSupplyAnyBytes() {
        val reader = reader()
        reader.probe()
        reader.streaming = true
        val normal = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Range")!!.startsWith("bytes=$window-")) {
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $window-${2 * window - 1}/${imageSize + 2048}")
                        .setBody(Buffer().write(ByteArray(window)))
                }
                return normal.dispatch(request)
            }
        }
        val chunk = window / 4
        repeat(4) { reader.read(it.toLong() * chunk, chunk, ByteBuffer.allocate(chunk)) }
        val bytes = ByteBuffer.allocate(2048)
        val error = assertThrows(IOException::class.java) { reader.read(window.toLong(), 2048, bytes) }
        assertEquals("ISO source did not honor the requested byte range", error.message)
        assertEquals(0, bytes.position())
        server.dispatcher = normal
        reader.read(window.toLong(), 2048, bytes)
        assertEquals((window % 251).toByte(), bytes.array()[0])
    }

    private fun withQueuedPrefetch(test: (BlurayRangeReader) -> Unit) {
        client.dispatcher.maxRequestsPerHost = 1
        val occupied = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocker = client.newCall(okhttp3.Request.Builder().url(server.url("/busy"))
            .header("Range", "bytes=0-2047").build())
        blocker.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) = Unit
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.close()
                occupied.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        try {
            assertTrue(occupied.await(2, TimeUnit.SECONDS))
            val reader = reader()
            reader.probe()
            reader.streaming = true
            val chunk = window / 4
            repeat(4) { reader.read(it.toLong() * chunk, chunk, ByteBuffer.allocate(chunk)) }
            assertEquals(1, client.dispatcher.queuedCallsCount())
            test(reader)
        } finally {
            release.countDown()
        }
    }

    @Test fun queuedPrefetchFallsBackToSynchronousRange() = withQueuedPrefetch { reader ->
        val pending = client.dispatcher.queuedCalls().single()
        val target = ByteBuffer.allocate(2048)
        val work = FutureTask { reader.read(window.toLong(), target.capacity(), target) }
        Thread(work).start()
        try {
            work.get(2, TimeUnit.SECONDS)
            assertTrue(pending.isCanceled())
            assertArrayEquals(ByteArray(2048) { ((window + it) % 251).toByte() }, target.array())
            assertEquals(4, server.requestCount)
        } finally {
            reader.cancel()
        }
    }

    @Test fun latePrefetchIsClosedAndCannotReplaceSynchronousData() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val http = client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            if (request.header("Range")?.startsWith("bytes=$window-") != true || entered.count == 0L) {
                return@addInterceptor response
            }
            entered.countDown()
            val body = response.body
            val delayed = object : ResponseBody() {
                private val tracked = object : ForwardingSource(body.source()) {
                    override fun close() {
                        try { super.close() } finally { closed.countDown() }
                    }
                }.buffer()
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = tracked
            }
            release.await(5, TimeUnit.SECONDS)
            response.newBuilder().body(delayed).build()
        }.build()
        val reader = reader(http)
        try {
            reader.probe()
            reader.streaming = true
            repeat(4) { reader.read(it.toLong() * window / 4, window / 4, ByteBuffer.allocate(window / 4)) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val bytes = ByteBuffer.allocate(4096)
            reader.read(window.toLong(), 2048, bytes)
            release.countDown()
            assertTrue(closed.await(2, TimeUnit.SECONDS))
            reader.read(window + 2048L, 2048, bytes)
            assertArrayEquals(ByteArray(4096) { ((window + it) % 251).toByte() }, bytes.array())
            assertEquals(4, server.requestCount)
        } finally {
            release.countDown()
        }
    }

    private fun assertCancelWhileWaiting(reader: BlurayRangeReader) {
        val work = FutureTask {
            assertThrows(IOException::class.java) { reader.read(window.toLong(), 2048, ByteBuffer.allocate(2048)) }
        }
        val worker = Thread(work)
        worker.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            // 该线程只有换块时的 Future.get 会进入限时等待。
            while (worker.state != Thread.State.TIMED_WAITING && !work.isDone &&
                System.nanoTime() < deadline) Thread.sleep(1)
            assertEquals(Thread.State.TIMED_WAITING, worker.state)
            reader.cancel()
            val error = work.get(1, TimeUnit.SECONDS)
            assertTrue("expected exceptional completion, not timeout fallback", error.cause is IOException)
            assertThrows(IOException::class.java) { reader.read(0, 2048, ByteBuffer.allocate(2048)) }
        } finally {
            reader.cancel()
            worker.join(2000)
        }
    }

    @Test fun cancelUnblocksQueuedPrefetchWithoutOpeningAnotherRange() = withQueuedPrefetch { reader ->
        assertCancelWhileWaiting(reader)
        assertEquals(3, server.requestCount)
    }

    @Test fun cancelUnblocksPendingWindowAndPreventsFurtherReads() {
        val reader = reader()
        reader.probe()
        reader.streaming = true
        val normal = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.getHeader("Range")!!.startsWith("bytes=$window-")) {
                    MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE)
                } else normal.dispatch(request)
        }
        val chunk = window / 4
        repeat(4) { reader.read(it.toLong() * chunk, chunk, ByteBuffer.allocate(chunk)) }
        repeat(3) { assertNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
        assertCancelWhileWaiting(reader)
        assertEquals(3, server.requestCount)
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
