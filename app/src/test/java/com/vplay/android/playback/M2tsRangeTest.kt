package com.vplay.android.playback

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class M2tsRangeTest {
    private val server = MockWebServer()
    private val framing = M2tsFraming().apply { packetSize = 192 }
    private val client = OkHttpClient.Builder()
        .addNetworkInterceptor(M2tsRangeInterceptor(framing))
        .retryOnConnectionFailure(false)
        .readTimeout(300, TimeUnit.MILLISECONDS)
        .build()

    @Before fun setUp() = server.start()
    @After fun tearDown() {
        client.dispatcher.cancelAll()
        server.shutdown()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdownNow()
    }

    private fun request(range: String = "bytes=40000000000-") = Request.Builder()
        .url(server.url("/original.m2ts")).header("Range", range).build()

    private fun assertRejected(response: MockResponse) {
        // 若检查拖到读取阶段，该响应会触发 read timeout；应只读取头后直接拒绝。
        server.enqueue(response.setBody("body must not be consumed").setBodyDelay(1, TimeUnit.SECONDS))
        try {
            client.newCall(request()).execute().use { fail("Invalid random access response accepted") }
        } catch (error: IOException) {
            assertEquals("M2TS source did not honor the requested byte range", error.message)
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun ignoredRangeIsRejectedBeforeReadingTheBody() {
        assertRejected(MockResponse().setResponseCode(200))
    }

    @Test fun wrongRangeStartIsRejected() {
        assertRejected(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-191/50000000000"))
    }

    @Test fun missingRangeMetadataIsRejected() {
        assertRejected(MockResponse().setResponseCode(206))
    }

    @Test fun rangeBeyondTheDocumentIsRejected() {
        assertRejected(MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes 40000000000-50000000000/50000000000"))
    }

    @Test fun validLargeRangeUsesLongAndPreservesTheResponse() {
        server.enqueue(MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes 40000000000-40000000191/50000000000").setBody("original"))
        client.newCall(request()).execute().use { assertEquals("original", it.body.string()) }
    }

    @Test fun normalTsKeepsItsExistingHttpBehavior() {
        framing.packetSize = 188
        server.enqueue(MockResponse().setResponseCode(200).setBody("original TS"))
        client.newCall(request()).execute().use { assertEquals("original TS", it.body.string()) }
    }

    @Test fun initialProbeAndHttpErrorsKeepMedia3Handling() {
        framing.packetSize = 0
        server.enqueue(MockResponse().setResponseCode(200).setBody("probe"))
        client.newCall(request("bytes=0-959")).execute().use { assertEquals("probe", it.body.string()) }
        framing.packetSize = 192
        server.enqueue(MockResponse().setResponseCode(403))
        client.newCall(request()).execute().use { assertEquals(403, it.code) }
    }
}
