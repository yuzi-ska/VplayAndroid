/*
 * 创建时间：2026-09-25 12:26:00
 *
 * 弹幕数据源测试（MockWebServer）：未配置零请求、自建零凭证、官方签名头与签名值、
 * 两级匹配回退、错误分类、shift 生效、响应超限保护。
 */

package com.vplay.android.data.danmaku

import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.DanmakuMode
import com.vplay.android.domain.model.DanmakuRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DandanplayDanmakuSourceTest {

    private lateinit var server: MockWebServer
    private val okHttpClient = OkHttpClient.Builder().build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        okHttpClient.dispatcher.cancelAll()
        server.shutdown()
        okHttpClient.connectionPool.evictAll()
        okHttpClient.dispatcher.executorService.shutdownNow()
    }

    @Test
    fun blankBaseUrl_returnsNotConfiguredWithoutAnyRequest() = runTest {
        val source = DandanplayDanmakuSource(
            okHttpClient = okHttpClient,
            config = DanmakuSourceConfig.from(baseUrl = "", appId = "", appSecret = ""),
        )

        assertEquals(DanmakuLoadResult.NotConfigured, source.load(request()))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun separateDandanTokenAndLegacyUrlUseTheSameMatchSearchAndCommentPaths() = runTest {
        for ((prefix, token) in listOf(
            "/proxy" to "user-token",
            "/proxy/api/v2/" to "user-token",
            "/proxy/user-token/api/v2/match" to "",
        )) {
            server.enqueue(json("""{"isMatched":false,"matches":[]}"""))
            server.enqueue(json(searchResponse()))
            server.enqueue(json(commentResponse()))

            val api = server.url(prefix).toString()
            val result = newSource(baseUrl = api, token = token).load(request(seriesTitle = "棋魂", episodeNumber = 5))

            assertTrue(result is DanmakuLoadResult.Matched)
            for (endpoint in listOf("match", "search/episodes", "comment/777")) {
                val sent = server.takeRequest()
                assertEquals("/proxy/user-token/api/v2/$endpoint", sent.requestUrl!!.encodedPath)
                assertNull(sent.getHeader("Authorization"))
                assertNull(sent.getHeader("X-Emby-Token"))
                assertNull(sent.getHeader("X-Emby-Authorization"))
            }
        }
    }

    @Test
    fun pathTokenStaysOutOfFailureDetailsAndConfigurationText() = runTest {
        val token = "sample-token"
        server.enqueue(MockResponse().setResponseCode(401).setBody("rejected $token"))
        val result = newSource(token = token).load(request()) as DanmakuLoadResult.Failed
        assertEquals("/sample-token/api/v2/match", server.takeRequest().path)
        assertEquals("弹幕服务返回 HTTP 401", result.detail)
        assertFalse(DanmakuSourceConfig.from("https://example.com", token = token).toString().contains(token))
    }

    @Test
    fun customServiceWithoutCredentials_omitsSignatureHeaders() = runTest {
        server.enqueue(json(matchResponse()))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(request())

        assertTrue(result is DanmakuLoadResult.Matched)
        val matched = result as DanmakuLoadResult.Matched
        assertEquals(176170001L, matched.episode.episodeId)
        assertEquals(listOf(10_000L, 12_500L, 15_000L), matched.items.map { it.timeMs })
        assertEquals(DanmakuMode.Top, matched.items[1].mode)

        val matchRequest = server.takeRequest()
        assertEquals("/api/v2/match", matchRequest.path)
        assertNull(matchRequest.getHeader("X-AppId"))
        assertNull(matchRequest.getHeader("X-Signature"))
        assertTrue(matchRequest.body.readUtf8().contains("\"matchMode\":\"fileNameOnly\""))

        val commentRequest = server.takeRequest()
        assertTrue(commentRequest.path!!.startsWith("/api/v2/comment/176170001"))
        assertTrue(commentRequest.path!!.contains("format=json"))
    }

    @Test
    fun credentialsPresent_sendsXSignatureHeadersWithDocumentedAlgorithm() = runTest {
        server.enqueue(json(matchResponse()))
        server.enqueue(json(commentResponse()))

        newSource(appId = "test-app", appSecret = "test-secret").load(request())

        val matchRequest = server.takeRequest()
        assertEquals("test-app", matchRequest.getHeader("X-AppId"))
        assertEquals("1700000000", matchRequest.getHeader("X-Timestamp"))
        // 与独立实现（python hashlib/base64）算出的期望值一致
        assertEquals(
            "ldJK7o1GwPG8gwwvZCJc8f8woif9BmrLsK9TtPSyg8c=",
            matchRequest.getHeader("X-Signature"),
        )
    }

    @Test
    fun matchMiss_fallsBackToTitleSearchAndUsesEpisodeNumber() = runTest {
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponse()))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 5),
        )

        val matched = result as DanmakuLoadResult.Matched
        assertEquals(777L, matched.episode.episodeId)
        assertEquals("棋魂", matched.episode.animeTitle)

        // 三级调用顺序：先按文件名 match（未命中）→ search/episodes（带剧名与集号）→ comment
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        val search = server.takeRequest()
        assertTrue(search.path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(search.path!!.contains("episode=5"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/777"))
    }

    @Test
    fun titleSearch_secondSeason_doesNotPreferExactTitleOfFirstSeason() = runTest {
        server.enqueue(json("""{"animes":[
            {"animeTitle":"Example Show","episodes":[{"episodeId":101,"episodeTitle":"Episode 1"}]},
            {"animeTitle":"Example Show Season 2","episodes":[{"episodeId":201,"episodeTitle":"Episode 1"}]}
        ]}"""))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(
            request(fileName = null, seriesTitle = "Example Show", seasonNumber = 2, episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(201L, result.episode.episodeId)
        assertEquals("Example Show", server.takeRequest().requestUrl?.queryParameter("anime"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/201"))
    }

    @Test
    fun titleSearch_missingRequestedSeason_returnsNoMatchWithoutFetchingOtherSeasons() = runTest {
        server.enqueue(json("""{"animes":[
            {"animeTitle":"Example Show","episodes":[{"episodeId":101,"episodeTitle":"Episode 1"}]},
            {"animeTitle":"Example Show 第三季","episodes":[{"episodeId":301,"episodeTitle":"Episode 1"}]}
        ]}"""))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(
            request(fileName = null, seriesTitle = "Example Show", seasonNumber = 2, episodeNumber = 1),
        )

        assertEquals(DanmakuLoadResult.NoMatch, result)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun titleSearch_emptyFirstSeason_doesNotFallThroughToSecondSeason() = runTest {
        server.enqueue(json("""{"animes":[
            {"animeTitle":"Example Show","episodes":[{"episodeId":101,"episodeTitle":"Episode 1"}]},
            {"animeTitle":"Example Show S02","episodes":[{"episodeId":201,"episodeTitle":"Episode 1"}]}
        ]}"""))
        server.enqueue(json("""{"comments":[]}"""))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(
            request(fileName = null, seriesTitle = "Example Show", seasonNumber = 1, episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(101L, result.episode.episodeId)
        assertTrue(result.items.isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun titleSearch_withoutSeason_keepsExistingTitleRanking() = runTest {
        server.enqueue(json("""{"animes":[
            {"animeTitle":"Example Show Season 2","episodes":[{"episodeId":201,"episodeTitle":"Episode 1"}]}
        ]}"""))
        server.enqueue(json(commentResponse()))

        val result = newSource().load(
            request(fileName = null, seriesTitle = "Example Show", seasonNumber = null, episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(201L, result.episode.episodeId)
    }

    @Test
    fun cancellation_beforeResponseHeaders_cancelsCallAndCompletesPromptly() = runBlocking {
        val callCancelled = AtomicBoolean(false)
        val client = okHttpClient.newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                callCancelled.set(true)
            }
        }).build()
        server.enqueue(json("""{"animes":[]}""").setHeadersDelay(3, TimeUnit.SECONDS))
        val source = DandanplayDanmakuSource(
            client,
            DanmakuSourceConfig.from(baseUrl = server.url("/").toString(), appId = "", appSecret = ""),
        )
        val job = launch(Dispatchers.Default) { source.load(request(fileName = null)) }
        try {
            assertTrue(server.takeRequest(5, TimeUnit.SECONDS) != null)
            job.cancel()
            val completed = withTimeoutOrNull(1_000) { job.join(); true } == true

            assertTrue("等待响应头时取消必须触发 Call.cancel()", callCancelled.get())
            assertTrue("取消不能等待延迟的响应头", completed)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun cancellation_duringResponseBodyRead_cancelsCallAndCompletesPromptly() = runBlocking {
        val bodyStarted = CompletableDeferred<Unit>()
        val callCancelled = AtomicBoolean(false)
        val client = okHttpClient.newBuilder().eventListener(object : EventListener() {
            override fun responseBodyStart(call: Call) {
                bodyStarted.complete(Unit)
            }

            override fun canceled(call: Call) {
                callCancelled.set(true)
            }
        }).build()
        // 每 200ms 只吐 1 字节：读响应体是真实持续数秒的阶段，取消必然落在读取中段。
        // 不能用 setBodyDelay：十几字节的小响应体在首个字节到达的同一瞬间就被读完，
        // 取消只能赌「协程 resume 派发」与「cancel 到达」谁先，测试变成调度掷硬币。
        server.enqueue(
            json("""{"animes":[]}""").throttleBody(1, 200, TimeUnit.MILLISECONDS),
        )
        val source = DandanplayDanmakuSource(
            client,
            DanmakuSourceConfig.from(baseUrl = server.url("/").toString(), appId = "", appSecret = ""),
        )
        val job = launch(Dispatchers.Default) { source.load(request(fileName = null)) }
        try {
            withTimeout(5_000) { bodyStarted.await() }
            job.cancel()
            val completed = withTimeoutOrNull(1_000) { job.join(); true } == true

            assertTrue("响应体读取时取消必须触发 Call.cancel()", callCancelled.get())
            assertTrue("取消不能等待延迟的响应体", completed)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun titleSearch_prefersWorkMatchingSeriesTitleOverFirstCandidate() = runTest {
        // 实测：搜「棋魂」时兼容服务先返回另一部同名前缀的作品（其弹幕为空），
        // 取首个作品会显示"该集暂无弹幕"，必须选到真正同名的那部
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithCollidingTitles()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(777L, matched.episode.episodeId)
        assertEquals("棋魂(2020)【国产剧】from iqiyi", matched.episode.animeTitle)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        // 该候选带源站链接 → 走 comment?url=（不依赖兼容服务缓存里的数值集 ID）
        val comment = server.takeRequest()
        assertTrue(comment.path!!.startsWith("/api/v2/comment?"))
        assertTrue(comment.path!!.contains("url=https%3A%2F%2Fwww.iqiyi.com%2Fy"))
    }

    @Test
    fun invalidEpisodeUrl_fallsBackToEpisodeIdEndpoint() = runTest {
        // 链接不合法（非 http/https）时按"没有链接"处理，仍用集 ID 取
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithUnsafeUrl()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(777L, matched.episode.episodeId)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/777"))
    }

    @Test
    fun titleSearch_prefersShortestTitleAmongPrefixMatches() = runTest {
        // 没有完全同名时，取以剧名开头且标题最短的作品
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithPrefixMatches()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(222L, matched.episode.episodeId)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/222"))
    }

    @Test
    fun titleSearch_keepsFirstCandidateWhenNoTitleMatchesKeyword() = runTest {
        // 剧名与候选都不匹配（例如剧名被改名）时保持旧行为：取首个含分集的作品
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithoutTitleMatch()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(555L, matched.episode.episodeId)
    }

    @Test
    fun emptyCandidate_fallsThroughToNextCandidateWithDanmaku() = runTest {
        // "有没有弹幕"只看实际条目：首个候选为空时继续试下一个候选
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoSources()))
        server.enqueue(json("""{"count":0,"comments":[]}"""))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        // 首个候选 101 为空 → 顺延到有数据的 202
        assertEquals(202L, matched.episode.episodeId)
        assertTrue(matched.items.isNotEmpty())
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/101"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/202"))
    }

    @Test
    fun allCandidatesEmpty_returnsEmptyMatched() = runTest {
        // 两个候选都为空时保留首个候选。
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoSources()))
        server.enqueue(json("""{"count":0,"comments":[]}"""))
        server.enqueue(json("""{"count":0,"comments":[]}"""))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(101L, matched.episode.episodeId)
        assertTrue(matched.items.isEmpty())
    }

    @Test
    fun emptyCommentResponseTakesPrecedenceOverMissingCandidateInEitherOrder() = runTest {
        for (missingFirst in listOf(true, false)) {
            server.enqueue(json("""{"isMatched":false,"matches":[]}"""))
            server.enqueue(json(searchResponseWithTwoSources()))
            val empty = json("""{"count":0,"comments":[]}""")
            val missing = MockResponse().setResponseCode(404)
            server.enqueue(if (missingFirst) missing else empty)
            server.enqueue(if (missingFirst) empty else missing)

            val matched = newSource().load(
                request(seriesTitle = "棋魂", episodeNumber = 1),
            ) as DanmakuLoadResult.Matched

            assertEquals(if (missingFirst) 202L else 101L, matched.episode.episodeId)
            assertTrue(matched.items.isEmpty())
        }
    }

    @Test
    fun staleFileNameHit_fallsBackToTitleCandidates() = runTest {
        // 文件名匹配命中的 id 已失效（404）时不能直接判失败，要继续试剧名搜索的候选
        server.enqueue(json(matchResponse()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"count":0,"comments":[]}"""))
        server.enqueue(json(searchResponse()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 5),
        ) as DanmakuLoadResult.Matched

        assertEquals(777L, matched.episode.episodeId)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/176170001"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/777"))
    }

    @Test
    fun sameTitledCandidates_preferEpisodeTitleMatchingItemName() = runTest {
        // 同名不同版本（棋魂 2020 剧 vs 2001 动画）靠"集标题含本集条目名"区分，不依赖服务端顺序
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoVersions()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1, itemTitle = "时光褚嬴初遇"),
        ) as DanmakuLoadResult.Matched

        assertEquals(777L, matched.episode.episodeId)
        assertEquals("棋魂(2020)【国产剧】from iqiyi", matched.episode.animeTitle)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/comment/777"))
    }

    @Test
    fun sameTitledCandidates_preferMatchingProductionYearForMovies() = runTest {
        // 电影条目名等于作品名，不能拿它当集名信号：靠年份选 2012 版而不是 2024 剧集
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoYears()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "泰迪熊", episodeNumber = 1, itemTitle = "泰迪熊", productionYear = 2012),
        ) as DanmakuLoadResult.Matched

        assertEquals(777L, matched.episode.episodeId)
        assertEquals("泰迪熊(2012)【外语电影】from tencent", matched.episode.animeTitle)
    }

    @Test
    fun sameTitledCandidates_withoutYearOrNameHit_keepServerOrder() = runTest {
        // 年份与条目名都用不上时退回服务端顺序（降级但不报错）
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoVersions()))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1, itemTitle = "棋魂"),
        ) as DanmakuLoadResult.Matched

        assertEquals(900L, matched.episode.episodeId)
    }

    @Test
    fun commentAttempts_areBoundedWhenEveryCandidateIsEmpty() = runTest {
        // 候选再多也最多试 MAX_COMMENT_ATTEMPTS(5) 次 comment，避免无限放大请求
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithManySources()))
        repeat(5) { server.enqueue(json("""{"count":0,"comments":[]}""")) }

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertTrue(matched.items.isEmpty())
        // match + search + 5 次 comment = 7 个请求；第 6 个候选不会被请求
        assertEquals(7, server.requestCount)
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/match"))
        assertTrue(server.takeRequest().path!!.startsWith("/api/v2/search/episodes"))
        assertEquals(
            listOf("/api/v2/comment/101", "/api/v2/comment/202", "/api/v2/comment/303", "/api/v2/comment/404", "/api/v2/comment/505"),
            (1..5).map { server.takeRequest().path!!.substringBefore('?') },
        )
    }

    @Test
    fun invalidBaseUrl_failsWithoutLeakingAddressIntoDetail() = runTest {
        // 地址非法时 OkHttp 抛的 message 会带完整 base URL（含路径令牌）：
        // 详情行会显示在屏幕上，因此只允许透出类名
        val result = newSource(baseUrl = "not-a-url").load(request())

        val failed = result as DanmakuLoadResult.Failed
        assertEquals("IllegalArgumentException", failed.detail)
        assertFalse(failed.detail.contains("not-a-url"))
    }

    @Test
    fun urlCommentNotFound_fallsThroughToNextCandidate() = runTest {
        // URL 路径返回 404 与 ID 路径同语义：换下一个候选
        server.enqueue(json("""{"isMatched":false,"matches":[],"errorCode":0,"success":true}"""))
        server.enqueue(json(searchResponseWithTwoUrlSources()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(
            request(seriesTitle = "棋魂", episodeNumber = 1),
        ) as DanmakuLoadResult.Matched

        assertEquals(202L, matched.episode.episodeId)
        assertTrue(matched.items.isNotEmpty())
    }

    @Test
    fun httpError_returnsFailedWithCodeAndKeepsPlaying() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val result = newSource().load(request())

        assertTrue(result is DanmakuLoadResult.Failed)
        assertTrue((result as DanmakuLoadResult.Failed).detail.contains("500"))
    }

    @Test
    fun malformedResponse_returnsFailedInsteadOfLeavingCoroutineSuspended() = runTest {
        server.enqueue(json("not-json"))

        val result = newSource().load(request(fileName = null))

        assertTrue(result is DanmakuLoadResult.Failed)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun allCandidatesMissing_returnsFailed() = runTest {
        // 候选全部 404（弹幕库不存在/已失效）时才判加载失败
        server.enqueue(json(matchResponse()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"count":0,"comments":[]}"""))
        server.enqueue(json("""{"animes":[],"errorCode":0,"success":true}"""))

        val result = newSource().load(request())

        assertTrue(result is DanmakuLoadResult.Failed)
        assertTrue((result as DanmakuLoadResult.Failed).detail.contains("404"))
    }

    @Test
    fun shiftFromMatch_isAppliedToCommentTimes() = runTest {
        server.enqueue(json(matchResponse(shift = -1.5)))
        server.enqueue(json(commentResponse()))

        val matched = newSource().load(request()) as DanmakuLoadResult.Matched

        assertEquals(8_500L, matched.items.first().timeMs)
    }

    @Test
    fun readBoundedUtf8_rejectsResponseOverLimit() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(2048)))
        val response = okHttpClient.newCall(Request.Builder().url(server.url("/big")).build()).execute()

        response.use {
            val error = runCatching { readBoundedUtf8(it, maxBytes = 1024L) }.exceptionOrNull()
            assertTrue(error is IOException)
        }
    }

    @Test
    fun readBoundedUtf8_returnsBodyUnderLimit() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello"))
        val response = okHttpClient.newCall(Request.Builder().url(server.url("/small")).build()).execute()

        response.use {
            assertEquals("hello", readBoundedUtf8(it, maxBytes = 1024L))
        }
    }

    private fun newSource(
        appId: String = "",
        appSecret: String = "",
        baseUrl: String = server.url("/").toString(),
        token: String = "",
    ): DandanplayDanmakuSource =
        DandanplayDanmakuSource(
            okHttpClient = okHttpClient,
            config = DanmakuSourceConfig.from(
                baseUrl = baseUrl,
                appId = appId,
                appSecret = appSecret,
                token = token,
            ),
            // 固定时间戳：签名期望值是按该时间算出来的
            clock = { 1_700_000_000_000L },
        )

    private fun request(
        fileName: String? = "[SubGroup] Frieren - 01 [1080p].mkv",
        seriesTitle: String? = null,
        episodeNumber: Int? = null,
        itemTitle: String = "葬送的芙莉莲",
        productionYear: Int? = null,
        seasonNumber: Int? = 1,
    ) = DanmakuRequest(
        itemId = "item-1",
        fileName = fileName,
        fileSizeBytes = 1_234_567_890L,
        durationSeconds = 1440L,
        title = itemTitle,
        seriesTitle = seriesTitle,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        productionYear = productionYear,
    )

    private fun json(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun matchResponse(shift: Double = 0.0) = """
        {
          "isMatched": true,
          "matches": [
            {
              "animeId": 1,
              "animeTitle": "葬送的芙莉莲",
              "episodeId": 176170001,
              "episodeTitle": "第 1 集",
              "shift": $shift,
              "type": "tvseries"
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    private fun searchResponse() = """
        {
          "animes": [
            {
              "animeId": 9,
              "animeTitle": "棋魂",
              "episodes": [
                { "episodeId": 777, "episodeTitle": "第 5 集", "episodeNumber": "5" }
              ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 实测形态：同名前缀的另一部作品排在前，真正同名的那部排在后 */
    private fun searchResponseWithCollidingTitles() = """
        {
          "animes": [
            {
              "animeId": 1,
              "animeTitle": "棋魂：盲女棋后(2026)【动漫】from 360",
              "episodes": [
                { "episodeId": 111, "episodeTitle": "【youku】 第1集", "url": "https://v.youku.com/x" }
              ]
            },
            {
              "animeId": 2,
              "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [
                { "episodeId": 777, "episodeTitle": "【qiyi】 棋魂第1集 时光褚嬴初遇", "url": "https://www.iqiyi.com/y" }
              ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 两部都以剧名开头、都不完全同名：应取标题更短的那部 */
    private fun searchResponseWithPrefixMatches() = """
        {
          "animes": [
            {
              "animeId": 3,
              "animeTitle": "棋魂：盲女棋后(2026)【动漫】from 360",
              "episodes": [ { "episodeId": 111, "episodeTitle": "第1集" } ]
            },
            {
              "animeId": 4,
              "animeTitle": "棋魂 动画版【动漫】from iqiyi",
              "episodes": [ { "episodeId": 222, "episodeTitle": "第1集" } ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 剧名与候选完全不匹配（例如剧集被改名）：保持旧行为，取首个含分集的作品 */
    private fun searchResponseWithoutTitleMatch() = """
        {
          "animes": [
            {
              "animeId": 5,
              "animeTitle": "葬送的芙莉莲【动漫】from 360",
              "episodes": [ { "episodeId": 555, "episodeTitle": "第1集" } ]
            },
            {
              "animeId": 6,
              "animeTitle": "葬送的芙莉莲 第二季【动漫】from iqiyi",
              "episodes": [ { "episodeId": 666, "episodeTitle": "第1集" } ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 同名不同源的两个候选（归一化后都等于剧名，按服务端顺序依次尝试） */
    private fun searchResponseWithTwoSources() = """
        {
          "animes": [
            {
              "animeId": 11,
              "animeTitle": "棋魂(2020)【国产剧】from bilibili",
              "episodes": [ { "episodeId": 101, "episodeTitle": "【bilibili1】 第1集" } ]
            },
            {
              "animeId": 12,
              "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [ { "episodeId": 202, "episodeTitle": "【qiyi】 第1集" } ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 同名不同版本，且**错误版本排在前**：靠"集标题含本集条目名"挑出正确版本 */
    private fun searchResponseWithTwoVersions() = """
        {
          "animes": [
            {
              "animeId": 21,
              "animeTitle": "棋魂(2001)【动画】from renren",
              "episodes": [ { "episodeId": 900, "episodeTitle": "第1集" } ]
            },
            {
              "animeId": 22,
              "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [ { "episodeId": 777, "episodeTitle": "【qiyi】 棋魂第1集 时光褚嬴初遇" } ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 电影场景：条目名等于作品名（不能当集名信号），错误年份排在前，靠年份挑对 */
    private fun searchResponseWithTwoYears() = """
        {
          "animes": [
            {
              "animeId": 31,
              "animeTitle": "泰迪熊(2024)【电视剧】from renren",
              "episodes": [ { "episodeId": 900, "episodeTitle": "【renren】 泰迪熊 第1集" } ]
            },
            {
              "animeId": 32,
              "animeTitle": "泰迪熊(2012)【外语电影】from tencent",
              "episodes": [ { "episodeId": 777, "episodeTitle": "【tencent】 正片" } ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 带非法链接（非 http/https）的候选：应回退到集 ID 取弹幕 */
    private fun searchResponseWithUnsafeUrl() = """
        {
          "animes": [
            {
              "animeId": 41,
              "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [
                { "episodeId": 777, "episodeTitle": "【qiyi】 棋魂第1集 时光褚嬴初遇", "url": "javascript:alert(1)" }
              ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 两个都带源站链接的候选：用于验证 URL 路径 404 时也会顺延 */
    private fun searchResponseWithTwoUrlSources() = """
        {
          "animes": [
            {
              "animeId": 51,
              "animeTitle": "棋魂(2020)【国产剧】from bilibili",
              "episodes": [
                { "episodeId": 101, "episodeTitle": "第1集", "url": "https://www.bilibili.com/x" }
              ]
            },
            {
              "animeId": 52,
              "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [
                { "episodeId": 202, "episodeTitle": "第1集", "url": "https://www.iqiyi.com/y" }
              ]
            }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    /** 同名不同源的六个候选，用于验证尝试次数上限 */
    private fun searchResponseWithManySources() = """
        {
          "animes": [
            { "animeId": 11, "animeTitle": "棋魂(2020)【国产剧】from bilibili",
              "episodes": [ { "episodeId": 101, "episodeTitle": "第1集" } ] },
            { "animeId": 12, "animeTitle": "棋魂(2020)【国产剧】from iqiyi",
              "episodes": [ { "episodeId": 202, "episodeTitle": "第1集" } ] },
            { "animeId": 13, "animeTitle": "棋魂(2020)【国产剧】from youku",
              "episodes": [ { "episodeId": 303, "episodeTitle": "第1集" } ] },
            { "animeId": 14, "animeTitle": "棋魂(2020)【国产剧】from 360",
              "episodes": [ { "episodeId": 404, "episodeTitle": "第1集" } ] },
            { "animeId": 15, "animeTitle": "棋魂(2020)【国产剧】from tencent",
              "episodes": [ { "episodeId": 505, "episodeTitle": "第1集" } ] },
            { "animeId": 16, "animeTitle": "棋魂(2020)【国产剧】from migu",
              "episodes": [ { "episodeId": 606, "episodeTitle": "第1集" } ] }
          ],
          "errorCode": 0,
          "success": true
        }
    """.trimIndent()

    private fun commentResponse() = """
        {
          "count": 3,
          "comments": [
            { "cid": 1, "p": "10.0,1,16777215,u1", "m": "哈哈" },
            { "cid": 2, "p": "12.5,5,16711680,u2", "m": "前方高能" },
            { "cid": 3, "p": "15.0,4,255,u3", "m": "完结撒花" }
          ]
        }
    """.trimIndent()
}
