package com.vplay.android.emby

import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.EmbyImageUrlBuilder
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.emby.EmbyApiImpl
import com.vplay.android.data.repository.EmbyRepositoryImpl
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.SeekThumbnail
import com.vplay.android.domain.model.SeekThumbnails
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SeekThumbnailsTest {
    @Test fun cancelMetadataRequestClosesTheNetworkCall() = runBlocking {
        val server = MockWebServer()
        val failed = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun callFailed(call: Call, ioe: IOException) { failed.countDown() }
        }).build()
        server.start()
        try {
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val api = EmbyApiImpl(client, AppJson, "device", "test")
            val job = launch(Dispatchers.IO) { api.getThumbnailSet(EmbyAuth(server.url("/").toString()), "item", null) }
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("Gesture cancellation must close HTTP", failed.await(3, TimeUnit.SECONDS))
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
    @Test fun floorLookupHandlesExactBoundariesMissingStartsAndOverflow() {
        val a = SeekThumbnail(100_000_000, "same-tag")
        val b = SeekThumbnail(200_000_000, "same-tag")
        val index = SeekThumbnails("item", "source", listOf(a, b))
        assertNull(index.frameAt(-1))
        assertNull(index.frameAt(9_999))
        assertEquals(a, index.frameAt(10_000))
        assertEquals(a, index.frameAt(19_999))
        assertEquals(b, index.frameAt(20_000))
        assertEquals(b, index.frameAt(99_000))
        assertNull(index.frameAt(Long.MAX_VALUE))
        assertNull(index.copy(frames = emptyList()).frameAt(20_000))
    }

    @Test fun imageUrlIncludesExactTicksAndSelectedSourceWithoutCredentials() {
        val url = EmbyImageUrlBuilder.buildSeekThumbnailUrl("https://example.com/emby/", "a/b", "s & 2", 123_450_000, "tag")
        val parsed = url.toHttpUrl()
        assertEquals("/emby/Items/a%2Fb/Images/Thumbnail", parsed.encodedPath)
        assertEquals("123450000", parsed.queryParameter("PositionTicks"))
        assertEquals("s & 2", parsed.queryParameter("MediaSourceId"))
        assertEquals("320", parsed.queryParameter("maxWidth"))
        assertNull(parsed.queryParameter("api_key"))
    }

    @Test fun metadataUsesHeaderAuthSourceAndNormalizesFrames() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"AspectRatio":1.77,"Thumbnails":[
                {"PositionTicks":200000000,"ImageTag":"same"},
                {"PositionTicks":100000000,"ImageTag":"same"},
                {"PositionTicks":100000000,"ImageTag":"duplicate"},
                {"PositionTicks":-1,"ImageTag":"bad"},{"PositionTicks":0,"ImageTag":""}]}"""))
            val api = EmbyApiImpl(OkHttpClient.Builder().addInterceptor(EmbyAuthInterceptor()).build(), AppJson, "device", "test")
            val repository = EmbyRepositoryImpl(api, "device", "test")
            val result = repository.getSeekThumbnails(EmbySession(server.url("/emby").toString(), "secret", "u"), "a/b", "s1")
            val request = server.takeRequest()
            assertEquals("/emby/Items/a%2Fb/ThumbnailSet", request.requestUrl!!.encodedPath)
            assertEquals("s1", request.requestUrl!!.queryParameter("MediaSourceId"))
            assertEquals("320", request.requestUrl!!.queryParameter("Width"))
            assertEquals("secret", request.getHeader("X-Emby-Token"))
            assertFalse(request.path!!.contains("secret"))
            assertEquals(listOf(100_000_000L, 200_000_000L), result!!.frames.map { it.positionTicks })
            assertEquals("s1", result.mediaSourceId)
        } finally { server.shutdown() }
    }

    @Test fun emptyUnsupportedAndOversizedResponsesHaveBoundedBehavior() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val api = EmbyApiImpl(OkHttpClient(), AppJson, "device", "test")
            val auth = EmbyAuth(server.url("/").toString())
            for (code in listOf(204, 404)) {
                server.enqueue(MockResponse().setResponseCode(code))
                // 无索引必须是可区分的终态（null），不能是「空列表 = 还没数据」
                assertNull(api.getThumbnailSet(auth, "item", null))
            }
            // 200 + 空数组同样是「没有索引」
            server.enqueue(MockResponse().setBody("""{"Thumbnails":[]}"""))
            assertNull(api.getThumbnailSet(auth, "item", null))
            server.enqueue(MockResponse().setBody("x".repeat(1_048_577)))
            try {
                api.getThumbnailSet(auth, "item", null)
                fail("Oversized metadata must be rejected")
            } catch (expected: IOException) { assertTrue(expected.message!!.contains("1 MiB")) }
        } finally { server.shutdown() }
    }
}
