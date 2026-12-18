/*
 * 创建时间：2026-06-22 12:00:00
 *
 * EmbyApi 测试 - 使用 MockWebServer 验证 API 请求和响应
 */

package com.vplay.android.emby

import com.vplay.android.BuildConfig
import com.vplay.android.core.network.EmbyAuth
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.EmbyHttpException
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.data.emby.EmbyApiImpl
import com.vplay.android.data.emby.EmbyUrlBuilder
import com.vplay.android.data.emby.MAX_RESPONSE_BYTES
import com.vplay.android.data.repository.EmbyRepositoryImpl
import com.vplay.android.data.emby.dto.AuthenticateUserByNameDto
import com.vplay.android.data.emby.dto.DeviceProfileDto
import com.vplay.android.data.emby.dto.PlaybackInfoRequestDto
import com.vplay.android.data.emby.dto.PlaybackProgressPayloadDto
import com.vplay.android.data.emby.dto.PlayMethodDto
import com.vplay.android.domain.model.EmbySession
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import com.vplay.android.core.network.ServerAddressRegistry
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection.HTTP_INTERNAL_ERROR
import java.net.HttpURLConnection.HTTP_OK

class EmbyApiTest {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var embyApi: EmbyApiImpl
    private lateinit var okHttpClient: OkHttpClient

    @Before
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
        okHttpClient = OkHttpClient.Builder()
            .addInterceptor(EmbyAuthInterceptor())
            .build()
        embyApi = EmbyApiImpl(
            okHttpClient = okHttpClient,
            appJson = AppJson,
            deviceId = "test-device",
            appVersion = BuildConfig.VERSION_NAME
        )
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
        ServerAddressRegistry.clear()
    }

    private fun getServerUrl(): String = mockWebServer.url("/").toString()

    @Test
    fun `getSystemInfo - sends authenticated GET and parses addresses`() = runTest {
        val responseBody = """
            {
                "Id": "server-1",
                "LocalAddress": "http://192.168.1.10:8096",
                "LocalAddresses": ["http://192.168.1.10:8096"],
                "ServerName": "Test"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val result = embyApi.getSystemInfo(
            EmbyAuth(serverUrl = getServerUrl(), accessToken = "test-token"),
        )

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("GET", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/System/Info"))
        assertTrue(recordedRequest.getHeader("X-Emby-Authorization")!!.contains("Token=test-token"))
        assertEquals("server-1", result.Id)
        assertEquals("http://192.168.1.10:8096", result.preferredLocalAddress())
    }

    @Test
    fun `getSystemInfo - falls back to plural addresses when singular absent`() = runTest {
        // Emby 4.8+ 只返回复数数组字段
        val responseBody = """
            {"Id": "server-1", "LocalAddresses": ["http://192.168.1.10:8096", "http://10.0.0.2:8096"]}
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val result = embyApi.getSystemInfo(
            EmbyAuth(serverUrl = getServerUrl(), accessToken = "test-token"),
        )

        assertEquals("http://192.168.1.10:8096", result.preferredLocalAddress())
    }

    @Test
    fun `probePublicSystemInfo - unauthenticated GET returns server id`() = runTest {
        val responseBody = """
            {"Id": "server-1", "ServerName": "Test", "Version": "4.8.10.0"}
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val result = embyApi.probePublicSystemInfo(getServerUrl())

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("GET", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/System/Info/Public"))
        // 免认证探测不得携带任何凭据
        assertEquals(null, recordedRequest.getHeader("X-Emby-Authorization"))
        assertEquals(null, recordedRequest.getHeader("X-Emby-Token"))
        assertEquals("server-1", result.Id)
    }

    @Test
    fun `probePublicSystemInfo - does not follow redirects to another origin`() = runTest {
        val redirectedServer = MockWebServer()
        redirectedServer.start()
        try {
            redirectedServer.enqueue(
                MockResponse().setResponseCode(HTTP_OK).setBody("""{"Id":"server-1"}"""),
            )
            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", redirectedServer.url("/System/Info/Public").toString()),
            )

            try {
                embyApi.probePublicSystemInfo(getServerUrl())
                fail("A redirect response must not be treated as a successful probe")
            } catch (e: EmbyHttpException) {
                assertEquals(302, e.statusCode)
            }

            assertEquals(0, redirectedServer.requestCount)
        } finally {
            redirectedServer.shutdown()
        }
    }

    @Test
    fun `registry mapping - api request lands on effective address`() = runTest {
        // 端到端验证 18 个认证方法共用的 resolvedBaseUrl：映射生效后请求落到内网 server
        val lanServer = MockWebServer()
        lanServer.start()
        try {
            lanServer.enqueue(
                MockResponse().setResponseCode(HTTP_OK).setBody("""{"Items": [], "TotalRecordCount": 0}"""),
            )
            val configured = getServerUrl()
            ServerAddressRegistry.update(configured, lanServer.url("/").toString())

            embyApi.getUserViews(EmbyAuth(serverUrl = configured, accessToken = "t"), "user-123")

            // 请求应落在内网 server，配置地址 server 不收到任何请求
            val lanRequest = lanServer.takeRequest()
            assertTrue(lanRequest.path!!.contains("/Users/user-123/Views"))
            assertEquals(0, mockWebServer.requestCount)
        } finally {
            lanServer.shutdown()
        }
    }

    @Test
    fun `getUserViews - sends correct request with headers`() = runTest {
        val responseBody = """
            {
                "Items": [
                    {
                        "Id": "view-1",
                        "Name": "Movies",
                        "CollectionType": "movies",
                        "ImageTags": {
                            "Primary": "primary-tag"
                        },
                        "BackdropImageTags": ["backdrop-tag"],
                        "PrimaryImageTag": "primary-tag"
                    }
                ],
                "TotalRecordCount": 1
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val result = embyApi.getUserViews(auth, "user-123")

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("GET", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Users/user-123/Views"))

        val authHeader = recordedRequest.getHeader("X-Emby-Authorization")
        assertNotNull(authHeader)
        assertTrue(authHeader!!.contains("Client=Vplay"))
        assertTrue(authHeader.contains("Device=VplayAndroid"))
        assertTrue(authHeader.contains("DeviceId=test-device"))
        assertTrue(authHeader.contains("Version=${BuildConfig.VERSION_NAME}"))
        assertTrue(authHeader.contains("Token=test-token"))

        assertNotNull(result.Items)
        assertEquals(1, result.Items!!.size)
        assertEquals("Movies", result.Items!![0].Name)
        assertEquals("primary-tag", result.Items!![0].ImageTags!!["Primary"])
        assertEquals(listOf("backdrop-tag"), result.Items!![0].BackdropImageTags)
        assertEquals("primary-tag", result.Items!![0].PrimaryImageTag)
    }

    @Test
    fun `authenticateByName - sends POST with correct body`() = runTest {
        val responseBody = """
            {
                "AccessToken": "new-access-token",
                "User": {
                    "Id": "user-1",
                    "Name": "Test User"
                }
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val authHeader = EmbyUrlBuilder.buildMediaBrowserAuthHeader(
            deviceId = "test-device",
            appVersion = BuildConfig.VERSION_NAME
        )
        val payload = AuthenticateUserByNameDto(
            Username = "testuser",
            Pw = "testpass"
        )
        val result = embyApi.authenticateByName(getServerUrl(), authHeader, payload)

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("POST", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Users/AuthenticateByName"))

        val requestBody = recordedRequest.body.readUtf8()
        assertTrue(requestBody.contains("testuser"))
        assertTrue(requestBody.contains("testpass"))

        val requestAuthHeader = recordedRequest.getHeader("X-Emby-Authorization")
        assertNotNull(requestAuthHeader)
        assertTrue(requestAuthHeader!!.contains("Client=Vplay"))
        assertTrue(requestAuthHeader.contains("Device=VplayAndroid"))
        assertTrue(requestAuthHeader.contains("DeviceId=test-device"))
        assertTrue(requestAuthHeader.contains("Version=${BuildConfig.VERSION_NAME}"))

        assertEquals("new-access-token", result.AccessToken)
        assertEquals("Test User", result.User?.Name)
    }

    @Test
    fun `reportPlaybackProgress - sends POST with progress data`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(204))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val payload = PlaybackProgressPayloadDto(
            ItemId = "item-123",
            PositionTicks = 10_000_000_000L,
            IsPaused = false,
            PlayMethod = PlayMethodDto.DirectPlay
        )
        embyApi.reportPlaybackProgress(auth, payload)

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("POST", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Sessions/Playing/Progress"))

        val requestBody = recordedRequest.body.readUtf8()
        assertTrue(requestBody.contains("item-123"))
        assertTrue(requestBody.contains("10000000000"))
        assertTrue(requestBody.contains("DirectPlay"))
    }

    @Test
    fun `reportPlaybackStarted - sends POST to correct endpoint`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(204))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val payload = PlaybackProgressPayloadDto(
            ItemId = "item-123"
        )
        embyApi.reportPlaybackStarted(auth, payload)

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("POST", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Sessions/Playing"))
    }

    @Test
    fun `reportPlaybackStopped - sends POST to correct endpoint`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(204))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val payload = PlaybackProgressPayloadDto(
            ItemId = "item-123"
        )
        embyApi.reportPlaybackStopped(auth, payload)

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("POST", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Sessions/Playing/Stopped"))
    }

    @Test
    fun `HTTP error - throws EmbyHttpException`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_INTERNAL_ERROR).setBody("Server Error"))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )

        var exception: EmbyHttpException? = null
        try {
            embyApi.getUserViews(auth, "user-123")
        } catch (e: EmbyHttpException) {
            exception = e
        }

        assertNotNull(exception)
        assertEquals(HTTP_INTERNAL_ERROR, exception!!.statusCode)
        assertTrue(exception.path.contains("Views"))
        assertEquals("Server Error", exception.bodySummary)
    }

    @Test
    fun `getUserItem - 404 returns null`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(404))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val result = embyApi.getUserItem(auth, "user-123", "item-404", emptyMap())

        assertEquals(null, result)
    }

    @Test
    fun `getLatestItems - envelope response parses Items`() = runTest {
        // 部分 Emby 服务端/代理对 Latest 返回 {Items,TotalRecordCount} 信封
        val responseBody = """
            {
                "Items": [
                    {
                        "Id": "item-1",
                        "Name": "Latest Movie"
                    }
                ],
                "TotalRecordCount": 1
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val result = embyApi.getLatestItems(auth, "user-123", mapOf("Limit" to 10))

        val recordedRequest = mockWebServer.takeRequest()
        assertTrue(recordedRequest.path!!.contains("/Users/user-123/Items/Latest"))
        assertTrue(recordedRequest.requestUrl!!.queryParameter("Limit") == "10")

        assertEquals(1, result.Items?.size)
        assertEquals("Latest Movie", result.Items?.get(0)?.Name)
    }

    @Test
    fun `getLatestItems - bare array response wraps into Items`() = runTest {
        // 标准 Emby/Jellyfin Latest 端点返回裸数组 [{...}]，需兼容否则期望 { 却遇 [ 崩溃
        val responseBody = """
            [
                {
                    "Id": "item-1",
                    "Name": "夜·店"
                }
            ]
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody(responseBody))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val result = embyApi.getLatestItems(auth, "user-123", mapOf("Limit" to 10))

        assertEquals(1, result.Items?.size)
        assertEquals("夜·店", result.Items?.get(0)?.Name)
        assertEquals(1, result.TotalRecordCount)
    }


    @Test
    fun `getPlaybackInfo - sends official request body`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody("""{"MediaSources":[]}"""))

        val auth = EmbyAuth(
            serverUrl = getServerUrl(),
            accessToken = "test-token"
        )
        val payload = PlaybackInfoRequestDto(
            Id = "item-123",
            UserId = "user-123",
            MaxStreamingBitrate = 120_000_000L,
            StartTimeTicks = 0L,
            DeviceProfile = DeviceProfileDto(Name = "Vplay Android Media3"),
            EnableDirectPlay = true,
            EnableDirectStream = true,
            EnableTranscoding = true,
            AllowInterlacedVideoStreamCopy = true,
            AllowVideoStreamCopy = true,
            AllowAudioStreamCopy = true,
            IsPlayback = true,
            AutoOpenLiveStream = true
        )
        embyApi.getPlaybackInfo(auth, "item-123", payload)

        val recordedRequest = mockWebServer.takeRequest()
        assertEquals("POST", recordedRequest.method)
        assertTrue(recordedRequest.path!!.contains("/Items/item-123/PlaybackInfo"))

        val requestBody = recordedRequest.body.readUtf8()
        assertTrue(requestBody.contains("\"Id\":\"item-123\""))
        assertTrue(requestBody.contains("\"UserId\":\"user-123\""))
        assertTrue(requestBody.contains("\"MaxStreamingBitrate\":120000000"))
        assertTrue(requestBody.contains("\"StartTimeTicks\":0"))
        // DeviceProfile 是单个对象（设备能力），数组形式会被服务端忽略导致协商失败
        assertTrue(requestBody.contains("\"DeviceProfile\":{"))
        assertTrue(requestBody.contains("\"EnableDirectPlay\":true"))
        assertTrue(requestBody.contains("\"EnableDirectStream\":true"))
        assertTrue(requestBody.contains("\"EnableTranscoding\":true"))
        assertTrue(requestBody.contains("\"AllowVideoStreamCopy\":true"))
        assertTrue(requestBody.contains("\"AllowAudioStreamCopy\":true"))
        assertTrue(requestBody.contains("\"AllowInterlacedVideoStreamCopy\":true"))
        assertTrue(requestBody.contains("\"IsPlayback\":true"))
        assertTrue(requestBody.contains("\"AutoOpenLiveStream\":true"))
    }

    @Test
    fun `startPlayback - disables transcoding without routing attachment metadata`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setResponseCode(HTTP_OK).setBody(
                """
                {
                    "PlaySessionId": "play-session-1",
                    "MediaSources": [
                        {
                            "Id": "source-1",
                            "DirectStreamUrl": "/Videos/item-123/stream.mkv",
                            "SupportsDirectPlay": false,
                            "SupportsDirectStream": true,
                            "MediaStreams": [
                                {
                                    "Index": 7,
                                    "Type": "Attachment",
                                    "AttachmentSize": 4096
                                }
                            ]
                        }
                    ]
                }
                """.trimIndent()
            )
        )
        val repository = EmbyRepositoryImpl(
            embyApi = embyApi,
            deviceId = "test-device",
            appVersion = BuildConfig.VERSION_NAME,
        )
        val playbackSession = repository.startPlayback(
            session = EmbySession(
                serverUrl = getServerUrl(),
                accessToken = "test-token",
                userId = "user-123",
            ),
            itemId = "item-123",
        )

        val requestBody = mockWebServer.takeRequest().body.readUtf8()
        assertTrue(requestBody.contains("\"EnableDirectPlay\":true"))
        assertTrue(requestBody.contains("\"EnableDirectStream\":true"))
        assertTrue(requestBody.contains("\"EnableTranscoding\":false"))
        assertTrue(playbackSession.subtitleStreams.isEmpty())
    }

    @Test
    fun `oversized response body fails with IOException before decoding`() = runTest {
        // 上限 + 1 字节：超限必须先失败，而不是先整段读成 String 再截断
        val oversized = "x".repeat((MAX_RESPONSE_BYTES + 1).toInt())
        for (code in listOf(HTTP_OK, HTTP_INTERNAL_ERROR)) {
            mockWebServer.enqueue(MockResponse().setResponseCode(code).setBody(oversized))

            val error = runCatching {
                embyApi.getSystemInfo(EmbyAuth(serverUrl = getServerUrl(), accessToken = "test-token"))
            }.exceptionOrNull()

            assertTrue("expected IOException for HTTP $code, got $error", error is IOException)
            assertTrue(error!!.message.orEmpty().contains("exceeds"))
        }
    }
}
