package com.vplay.android.emby

import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.OkHttpFactory
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.emby.EmbyApiImpl
import com.vplay.android.data.repository.EmbyRepositoryImpl
import com.vplay.android.domain.model.EmbySession
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class EmbyNetworkSafetyTest {
    private fun api(client: OkHttpClient) = EmbyApiImpl(client, AppJson, "test-device", "test")

    @Test fun loginRedirect_doesNotForwardPasswordBodyToForeignOrigin() = runBlocking {
        val source = MockWebServer()
        val target = MockWebServer()
        val client = OkHttpFactory.create()
        source.start()
        target.start()
        try {
            // 同 origin 的另一个配置项不能替当前登录会话授权外站。
            com.vplay.android.core.network.ServerAddressRegistry.update(source.url("/unrelated").toString(), target.url("/").toString())
            for (status in listOf(302, 307, 308)) {
                source.enqueue(MockResponse().setResponseCode(status).addHeader("Location", target.url("/login")))
                target.enqueue(MockResponse().setBody("{\"AccessToken\":\"test-token\",\"User\":{\"Id\":\"user\"}}"))
                try {
                    api(client).authenticateByName(source.url("/").toString(), "MediaBrowser Client=Vplay",
                        com.vplay.android.data.emby.dto.AuthenticateUserByNameDto(Username = "user", Pw = "synthetic-password"))
                    fail("Cross-origin login body must be rejected")
                } catch (expected: java.net.ProtocolException) {
                    assertEquals("Authenticated Emby requests must not redirect across origins", expected.message)
                }
                assertEquals(0, target.requestCount)
                assertTrue(source.takeRequest().body.readUtf8().contains("synthetic-password"))
            }
        } finally {
            com.vplay.android.core.network.ServerAddressRegistry.clear()
            source.shutdown()
            target.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun verifiedAddressRedirect_keepsMediaAuth_withoutAllowingHttpsDowngrade() {
        val source = MockWebServer()
        val target = MockWebServer()
        val client = OkHttpFactory.create()
        source.start()
        target.start()
        try {
            com.vplay.android.core.network.ServerAddressRegistry.update(source.url("/").toString(), target.url("/").toString())
            source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target.url("/media")))
            target.enqueue(MockResponse().setBody("media"))
            client.newCall(Request.Builder().url(source.url("/media")).header("X-Emby-Token", "test-token").build())
                .execute().use { assertEquals("media", it.body.string()) }
            assertEquals("test-token", target.takeRequest().getHeader("X-Emby-Token"))
            val secure = source.url("/").newBuilder().scheme("https").build()
            com.vplay.android.core.network.ServerAddressRegistry.update(secure.toString(), target.url("/").toString())
            assertFalse(com.vplay.android.core.network.ServerAddressRegistry.isTrustedRedirect(secure, target.url("/media")))
        } finally {
            com.vplay.android.core.network.ServerAddressRegistry.clear()
            source.shutdown()
            target.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun mediaRequests_withoutAuthTag_stripHeadersAndCopiedQueryOnRedirect() {
        val source = MockWebServer()
        val target = MockWebServer()
        val client = OkHttpFactory.create()
        source.start()
        target.start()
        try {
            source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target.url("/video?api_key=media-token&signature=cdn")))
            target.enqueue(MockResponse().setBody("media"))
            val request = Request.Builder().url(source.url("/video?api_key=media-token"))
                .header("X-Emby-Token", "media-token").header("X-Emby-Authorization", "Token=media-token").build()
            client.newCall(request).execute().use { assertEquals("media", it.body.string()) }
            val foreign = target.takeRequest()
            assertNull(foreign.getHeader("X-Emby-Token"))
            assertNull(foreign.getHeader("X-Emby-Authorization"))
            assertEquals("/video?signature=cdn", foreign.path)
        } finally {
            source.shutdown()
            target.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun mediaRedirect_stripsCopiedQueryEvenWhenHeaderWasRenewed() {
        MockWebServer().use { source ->
            MockWebServer().use { target ->
                val client = OkHttpFactory.create()
                val redirected = target.url("/video?api_key=old-token&signature=cdn")
                source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", redirected))
                target.enqueue(MockResponse().setBody("media"))
                val request = Request.Builder().url(source.url("/video?api_key=old-token"))
                    .header("X-Emby-Token", "new-token").build()
                client.newCall(request).execute().use { assertEquals("media", it.body.string()) }
                val received = target.takeRequest()
                assertNull(received.getHeader("X-Emby-Token"))
                assertEquals("/video?signature=cdn", received.path)
            }
        }
    }

    @Test fun redirects_keepSameOriginAuth_butStripForeignCredentials() = runBlocking {
        val source = MockWebServer()
        val target = MockWebServer()
        val client = OkHttpFactory.create()
        source.start()
        target.start()
        try {
            source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", source.url("/same")))
            source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target.url("/foreign?api_key=test-token")))
            target.enqueue(MockResponse().setBody("{\"Items\":[],\"TotalRecordCount\":0}"))
            api(client).getUserViews(EmbyAuth(source.url("/").toString(), "test-token"), "user")
            assertEquals("test-token", source.takeRequest().getHeader("X-Emby-Token"))
            assertEquals("test-token", source.takeRequest().getHeader("X-Emby-Token"))
            val foreign = target.takeRequest()
            assertNull(foreign.getHeader("X-Emby-Token"))
            assertNull(foreign.getHeader("X-Emby-Authorization"))
            assertFalse(foreign.path!!.contains("api_key"))
        } finally {
            source.shutdown()
            target.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun externalPlayback_keepsRequiredHeaders_withoutEmbyToken() = runBlocking {
        val server = MockWebServer()
        val client = OkHttpFactory.create()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"MediaSources":[{"Id":"source","DirectStreamUrl":"https://cdn.example/movie.mp4","SupportsDirectStream":true,"RequiredHttpHeaders":{"Referer":"https://cdn.example","X-Emby-Token":"test-token"}}]}"""))
            val playback = EmbyRepositoryImpl(api(client), "test-device", "test").startPlayback(
                EmbySession(server.url("/").toString(), "test-token", "user"), "movie",
            )
            assertEquals("https://cdn.example", playback.httpHeaders["Referer"])
            assertFalse(playback.httpHeaders.keys.any { it.equals("X-Emby-Token", true) })
            assertFalse(playback.streamUrl.contains("test-token"))
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun authenticatedRequest401_reportsExpiredToken() = runBlocking {
        val server = MockWebServer()
        val client = OkHttpFactory.create()
        val expired = AtomicReference<String?>()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"Error":"Access token is invalid or expired"}"""))
            val api = EmbyApiImpl(client, AppJson, "test-device", "test", onAuthExpired = { expired.set(it) })
            try {
                api.getUserViews(EmbyAuth(server.url("/").toString(), "dead-token"), "user")
                fail("401 must throw")
            } catch (expected: com.vplay.android.core.network.EmbyHttpException) {
                assertEquals(401, expected.statusCode)
            }
            assertEquals("dead-token", expired.get())
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun login401_doesNotReportSessionExpiry() = runBlocking {
        val server = MockWebServer()
        val client = OkHttpFactory.create()
        val expired = AtomicReference<String?>()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"Error":"Invalid username or password"}"""))
            val api = EmbyApiImpl(client, AppJson, "test-device", "test", onAuthExpired = { expired.set(it) })
            try {
                api.authenticateByName(
                    server.url("/").toString(),
                    "MediaBrowser Client=Vplay",
                    com.vplay.android.data.emby.dto.AuthenticateUserByNameDto(Username = "user", Pw = "synthetic-password"),
                )
                fail("401 must throw")
            } catch (expected: com.vplay.android.core.network.EmbyHttpException) {
                assertEquals(401, expected.statusCode)
            }
            // 登录探针没有 token：401 是凭据错误，不能当成会话失效去清会话
            assertNull(expired.get())
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun cancellation_closesCall_duringHeadersAndBody() = runBlocking {
        for (duringBody in listOf(false, true)) {
            val server = MockWebServer()
            val activeCall = AtomicReference<Call>()
            val client = OkHttpFactory.create().newBuilder().eventListener(object : EventListener() {
                override fun callStart(call: Call) { activeCall.set(call) }
            }).build()
            server.start()
            try {
                val response = MockResponse().setBody("{\"Items\":[],\"TotalRecordCount\":0}")
                if (duringBody) response.setBodyDelay(2, TimeUnit.SECONDS)
                else response.setHeadersDelay(2, TimeUnit.SECONDS)
                server.enqueue(response)
                val job = launch(Dispatchers.Default) {
                    api(client).getUserViews(EmbyAuth(server.url("/").toString(), "test-token"), "user")
                }
                withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
                if (duringBody) delay(100)
                withTimeout(1000) { job.cancelAndJoin() }
                assertTrue(activeCall.get().isCanceled())
            } finally {
                server.shutdown()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }
    }
}
