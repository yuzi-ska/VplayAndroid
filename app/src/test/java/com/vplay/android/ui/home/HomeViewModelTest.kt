/*
 * 创建时间：2026-06-29 00:00:00
 *
 * HomeViewModel 测试：确认首页加载继续观看、全局最近添加，以及每个媒体库各自的最近添加一排。
 */

package com.vplay.android.ui.home

import com.vplay.android.data.home.HomeBadgeStore
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.domain.model.View
import com.vplay.android.domain.model.resolvePlaybackPositionTicks
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeHomeSourceSettingsStore
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun load_withSavedSession_loadsShellWithoutPerViewLatest() = runTest(testDispatcher) {
        val globalLatest = BaseItem(id = "latest-1", name = "Latest Movie", type = "Movie")
        val testResumeItems = listOf(
            BaseItem(
                id = "resume-1",
                name = "In Progress Movie",
                userData = UserItemData(playbackPositionTicks = 500000000L, playedPercentage = 50.0)
            ),
            BaseItem(
                id = "resume-2",
                name = "Next Episode",
                type = "Episode",
                userData = UserItemData(playbackPositionTicks = 0L)
            ),
        )
        val views = listOf(
            View(id = "view-m", name = "电影", collectionType = "movies"),
            View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            View(id = "view-empty", name = "空库", collectionType = "boxsets"),
            View(id = "view-mu", name = "音乐", collectionType = "music"),
        )
        val embyRepository = HomeFakeEmbyRepository(
            resumeItems = testResumeItems,
            latestItems = listOf(globalLatest),
            views = views,
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Success)
        val data = (uiState as HomeUiState.Success).data

        // 继续观看：保留服务端选定的零进度下一集及已有进度条目。
        assertEquals(testResumeItems, data.continueWatching)
        assertEquals("resume-1", data.continueWatching[0].id)
        // 全局最近添加保留
        assertEquals(listOf(globalLatest), data.latestItems)

        // 首屏只保留可展示媒体库的壳，具体每库最近添加等 section 可见时再拉
        assertEquals(listOf("view-m", "view-s"), data.views.map { it.id })
        assertEquals(
            setOf("view-m", "view-s"),
            data.latestByView.keys,
        )
        assertTrue(data.latestByView.values.all { it is LatestByViewState.Idle })

        // 一次 getUserViews；getLatestItems 只拉全局最近添加，不再首屏拉每个库
        assertEquals(1, embyRepository.getUserViewsCallCount)
        assertEquals(1, embyRepository.getLatestItemsCallCount)

        // 全局最近添加调用不带 ParentId，且仍按 Movie,Series 过滤
        val globalLatestQuery = embyRepository.latestItemsQueries.first { it["ParentId"] == null }
        assertEquals("Movie,Series", globalLatestQuery["IncludeItemTypes"])
        assertEquals("Movie,Episode", embyRepository.lastResumeItemsQuery["IncludeItemTypes"])
        assertEquals("Video", embyRepository.lastResumeItemsQuery["MediaTypes"])
        assertEquals(true, embyRepository.lastResumeItemsQuery["EnableImages"])
        assertEquals("Primary,Backdrop,Thumb", embyRepository.lastResumeItemsQuery["EnableImageTypes"])
        assertEquals(1, embyRepository.lastResumeItemsQuery["ImageTypeLimit"])
    }

    @Test
    fun loadLatestForView_afterShellLoad_loadsOnlyTargetView() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val movieLatest = listOf(BaseItem(id = "m-1", name = "Movie A", type = "Movie"))
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            perViewLatest = mapOf("view-m" to movieLatest),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(LatestByViewState.Loaded(movieLatest), success.data.latestByView["view-m"])
        assertEquals(2, embyRepository.getLatestItemsCallCount)

        val perViewQuery = embyRepository.latestItemsQueries.last()
        assertEquals("view-m", perViewQuery["ParentId"])
        assertEquals("Video", perViewQuery["MediaTypes"])
    }

    @Test
    fun loadLatestForView_whenAlreadyLoaded_doesNotDuplicateRequest() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val embyRepository = HomeFakeEmbyRepository(views = listOf(view))
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")
        viewModel.loadLatestForView("view-m")

        assertEquals(2, embyRepository.getLatestItemsCallCount)
    }

    @Test
    fun loadLatestForView_withException_keepsHomeSuccess() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            failingLatestViewIds = setOf("view-m"),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")

        val success = viewModel.uiState.value as HomeUiState.Success
        val sectionState = success.data.latestByView["view-m"]
        assertTrue(sectionState is LatestByViewState.Error)
        // 分区失败同样不能把英文原文塞进 UI 状态
        assertEquals("加载失败", (sectionState as LatestByViewState.Error).message)
        assertEquals(listOf(view), success.data.views)
    }

    @Test
    fun load_withoutSavedSession_entersError() = runTest(testDispatcher) {
        val viewModel = HomeViewModel(
            embyRepository = HomeFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Error)
    }

    @Test
    fun load_withException_entersError() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            loadException = RuntimeException("Network error"),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Error)
        // 主文案只有中文；原文走 detail 通道给「查看详细」
        val errorState = uiState as HomeUiState.Error
        assertEquals("加载失败，请重试", errorState.message)
        assertNotNull(errorState.detail)
        assertTrue(errorState.detail!!.contains("Network error"))
        assertFalse(errorState.message.contains("Network error"))
    }

    @Test
    fun load_withUnauthorized_entersLoginExpiredError() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            loadException = com.vplay.android.core.network.EmbyHttpException("/Users/user/Views", 401),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Error)
        // 401 是服务端吊销 token：中文原因 + 原始状态码，不含请求路径
        assertEquals("登录已失效，请重新登录（HTTP 401）", (uiState as HomeUiState.Error).message)
    }

    @Test
    fun load_afterUnauthorized_recoversWhenTokenAcceptedAgain() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            loadException = com.vplay.android.core.network.EmbyHttpException("/Users/user/Views", 401),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        assertTrue(viewModel.uiState.value is HomeUiState.Error)

        embyRepository.loadException = null
        viewModel.load()

        // 错误态必须可恢复：重新认证后再次加载不能还停在 Error
        val recovered = viewModel.uiState.value
        assertTrue(recovered is HomeUiState.Success)
        assertEquals(listOf(view), (recovered as HomeUiState.Success).data.views)
    }

    @Test
    fun load_withServerError_entersReadableError() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            loadException = com.vplay.android.core.network.EmbyHttpException("/Users/user/Views", 500),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Error)
        // 技术原文（HTTP 路径）不能当主文案，但原始状态码必须保留
        assertEquals("服务器开小差了，请稍后重试（HTTP 500）", (uiState as HomeUiState.Error).message)
    }

    @Test
    fun load_withExistingSuccessAndException_keepsSuccess() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val latestItem = BaseItem(id = "latest-1", name = "Latest Movie", type = "Movie")
        val embyRepository = HomeFakeEmbyRepository(
            latestItems = listOf(latestItem),
            views = listOf(view),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        val loadedState = viewModel.uiState.value as HomeUiState.Success

        embyRepository.loadException = RuntimeException("Network error")
        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Success)
        val success = uiState as HomeUiState.Success
        assertEquals(loadedState.data, success.data)
        assertEquals(false, success.isRefreshing)
        // 保留旧内容时的提示也带原文 detail：「查看详细」要有东西可看
        assertNotNull(success.refreshError)
        assertNotNull(success.refreshErrorDetail)
    }

    @Test
    fun playbackRefresh_withExistingSuccess_reusesViewsAndRefreshesVisibleData() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val oldResume = BaseItem(
            id = "resume-old",
            name = "Old Resume",
            type = "Movie",
            userData = UserItemData(playbackPositionTicks = 100L),
        )
        val newResume = BaseItem(
            id = "resume-new",
            name = "New Resume",
            type = "Movie",
            userData = UserItemData(playbackPositionTicks = 200L),
        )
        val oldLatest = BaseItem(id = "latest-old", name = "Old Latest", type = "Movie")
        val newLatest = BaseItem(id = "latest-new", name = "New Latest", type = "Movie")
        val embyRepository = HomeFakeEmbyRepository(
            resumeItems = listOf(oldResume),
            latestItems = listOf(oldLatest),
            views = listOf(view),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        embyRepository.resumeItems = listOf(newResume)
        embyRepository.latestItems = listOf(newLatest)
        embyRepository.views = emptyList()

        viewModel.load(refreshViews = false)

        val refreshed = viewModel.uiState.value as HomeUiState.Success
        assertEquals(listOf(view), refreshed.data.views)
        assertEquals(listOf(newResume), refreshed.data.continueWatching)
        assertEquals(listOf(newLatest), refreshed.data.latestItems)
        assertEquals(1, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun load_withLoadedViewPreview_keepsPreviewAndRefreshesSilently() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val oldPreview = listOf(BaseItem(id = "old-1", name = "Old Movie", type = "Movie"))
        val newPreview = listOf(BaseItem(id = "new-1", name = "New Movie", type = "Movie"))
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            perViewLatest = mapOf("view-m" to oldPreview),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")
        embyRepository.perViewLatest = mapOf("view-m" to newPreview)

        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(LatestByViewState.Loaded(newPreview), success.data.latestByView["view-m"])
    }

    @Test
    fun load_withLoadedViewPreviewAndRefreshFailure_keepsOldPreview() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val oldPreview = listOf(BaseItem(id = "old-1", name = "Old Movie", type = "Movie"))
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            perViewLatest = mapOf("view-m" to oldPreview),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")
        embyRepository.failingLatestViewIds = setOf("view-m")

        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(LatestByViewState.Loaded(oldPreview), success.data.latestByView["view-m"])
    }

    @Test
    fun load_withErroredViewPreview_refreshesSilently() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val refreshedPreview = listOf(BaseItem(id = "new-1", name = "New Movie", type = "Movie"))
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            failingLatestViewIds = setOf("view-m"),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")
        assertTrue(
            (viewModel.uiState.value as HomeUiState.Success)
                .data.latestByView["view-m"] is LatestByViewState.Error,
        )

        embyRepository.failingLatestViewIds = emptySet()
        embyRepository.perViewLatest = mapOf("view-m" to refreshedPreview)
        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(LatestByViewState.Loaded(refreshedPreview), success.data.latestByView["view-m"])
    }

    @Test
    fun explicitRefresh_withChangedViews_updatesStructureAndKeepsExistingPreview() = runTest(testDispatcher) {
        val oldView = View(id = "view-old", name = "Old", collectionType = "movies")
        val newView = View(id = "view-new", name = "New", collectionType = "movies")
        val oldPreview = listOf(BaseItem(id = "old-1", name = "Old Movie", type = "Movie"))
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(oldView),
            perViewLatest = mapOf("view-old" to oldPreview),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()
        viewModel.loadLatestForView("view-old")
        embyRepository.views = listOf(oldView, newView)

        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(listOf(oldView, newView), success.data.views)
        assertEquals(setOf("view-old", "view-new"), success.data.latestByView.keys)
        assertEquals(LatestByViewState.Loaded(oldPreview), success.data.latestByView["view-old"])
        assertEquals(2, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun load_serverResumeIncludesZeroProgress_preservesServerMembershipAndOrder() = runTest(testDispatcher) {
        val itemsWithProgress = listOf(
            BaseItem(
                id = "item-1",
                name = "Progress From Percentage",
                runTimeTicks = 1_000L,
                userData = UserItemData(playbackPositionTicks = 0L, playedPercentage = 24.0),
            ),
            BaseItem(
                id = "item-2",
                name = "Progress From Ticks",
                userData = UserItemData(playbackPositionTicks = 100000000L),
            ),
            BaseItem(
                id = "item-3",
                name = "No Progress",
                userData = UserItemData(playbackPositionTicks = 0L, playedPercentage = 0.0),
            ),
            BaseItem(id = "item-4", name = "No UserData", userData = null),
        )
        val embyRepository = HomeFakeEmbyRepository(
            resumeItems = itemsWithProgress,
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Success)
        val continueWatching = (uiState as HomeUiState.Success).data.continueWatching
        assertEquals(listOf("item-1", "item-2", "item-3", "item-4"), continueWatching.map { it.id })
        assertEquals(1, embyRepository.getResumeItemsCallCount)
        assertEquals(0, embyRepository.getNextUpCallCount)
        assertEquals(0L, resolvePlaybackPositionTicks(continueWatching[2]))
        assertEquals(0L, resolvePlaybackPositionTicks(continueWatching[3]))
    }

    @Test
    fun continueWatching_zeroProgressEpisodeParticipatesInDedupeAndLimit() {
        val nextEpisode = BaseItem(
            id = "next-episode", name = "下一集", type = "Episode",
            userData = UserItemData(playbackPositionTicks = 0L, playedPercentage = 0.0),
        )
        val resumeMovie = BaseItem(
            id = "resume-movie", name = "电影", type = "Movie",
            userData = UserItemData(playbackPositionTicks = 300L),
        )
        val beyondLimit = nextEpisode.copy(id = "another-series")

        val result = buildContinueWatchingItems(listOf(nextEpisode, nextEpisode, resumeMovie, beyondLimit), limit = 2)

        assertEquals(listOf(nextEpisode, resumeMovie), result)
        assertEquals(emptyList<BaseItem>(), buildContinueWatchingItems(listOf(nextEpisode), limit = 0))
    }

    @Test
    fun load_resumeEpisodeWithNextUpOnlyEpisode_showsResumeOnly() = runTest(testDispatcher) {
        val resumeEpisode = BaseItem(
            id = "episode-1",
            name = "Resume Episode",
            type = "Episode",
            seriesId = "series-1",
            seriesName = "Series",
            userData = UserItemData(playbackPositionTicks = 300L),
        )
        val nextUpEpisode = resumeEpisode.copy(
            id = "episode-2",
            name = "Next Episode",
            userData = null,
        )
        val embyRepository = HomeFakeEmbyRepository(
            resumeItems = listOf(resumeEpisode),
            nextUpItems = listOf(nextUpEpisode),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(listOf("Resume Episode"), success.data.continueWatching.map { it.name })
        assertEquals(0, embyRepository.getNextUpCallCount)
    }

    @Test
    fun continueWatching_sameEpisodeDifferentStreamIds_keepsBoth() {
        val a = BaseItem(
            id = "stream-a",
            name = "E1",
            type = "Episode",
            seriesId = "series-1",
            parentIndexNumber = 1,
            indexNumber = 1,
            userData = UserItemData(playbackPositionTicks = 100L),
        )
        val b = BaseItem(
            id = "stream-b",
            name = "E1 4K",
            type = "Episode",
            seriesId = "series-1",
            parentIndexNumber = 1,
            indexNumber = 1,
            userData = UserItemData(playbackPositionTicks = 500L),
        )
        // 同季集不同版本是不同 itemId：继续观看各自保留
        val result = buildContinueWatchingItems(
            resumeItems = listOf(a, b),
        )
        assertEquals(listOf("stream-a", "stream-b"), result.map { it.id })
        assertTrue(continueWatchingDedupeKey(a) != continueWatchingDedupeKey(b))
    }

    @Test
    fun continueWatching_sameMovieDifferentVersions_keepsBoth() {
        val sdr = BaseItem(
            id = "movie-sdr",
            name = "Movie",
            type = "Movie",
            productionYear = 2024,
            userData = UserItemData(playbackPositionTicks = 10L),
        )
        val hdr = BaseItem(
            id = "movie-hdr",
            name = "Movie",
            type = "Movie",
            productionYear = 2024,
            userData = UserItemData(playbackPositionTicks = 20L),
        )
        val result = buildContinueWatchingItems(
            resumeItems = listOf(sdr, hdr),
        )
        assertEquals(listOf("movie-sdr", "movie-hdr"), result.map { it.id })
    }

    @Test
    fun mobileLead_prefersFirstEpisodeAndFallsBackToMovieThenFeatured() = runTest(testDispatcher) {
        val movie = BaseItem("movie", "电影", "Movie")
        val first = BaseItem("ep1", "第 1 集", "Episode", seriesId = "series")
        val items = listOf(movie, first, first.copy(id = "ep2"))
        val repository = HomeFakeEmbyRepository(resumeItems = items)
        val model = HomeViewModel(repository, FakeSessionRepository(savedSession = testSession))
        model.load()
        val data = (model.uiState.value as HomeUiState.Success).data
        assertEquals(first, data.resumeLead())
        assertEquals(items, data.continueWatching)
        assertEquals(4, homeListItemCount(data, wide = false))
        assertEquals(3, homeListItemCount(data, wide = true))
        val single = data.copy(continueWatching = listOf(movie))
        assertEquals(movie, single.resumeLead())
        assertEquals(2, homeListItemCount(single, wide = false))
        val empty = single.copy(continueWatching = emptyList())
        assertNull(empty.resumeLead())
        assertEquals(1, homeListItemCount(empty, wide = false))
        assertEquals(2, homeListItemCount(empty.copy(featuredItems = listOf(movie)), wide = false))
    }

    @Test
    fun leadPoster_reusesKnownArtworkAndIgnoresResultsAfterAccountChange() = runTest(testDispatcher) {
        val item = BaseItem("ep1", "第一集", "Episode", seriesId = "series")
        val repo = HomeFakeEmbyRepository(resumeItems = listOf(item))
        val model = HomeViewModel(repo, FakeSessionRepository(savedSession = testSession))
        model.load()
        val data = (model.uiState.value as HomeUiState.Success).data
        val show = BaseItem("series", "示例剧", "Series", imageTags = mapOf("Primary" to "art"))
        assertEquals("art", data.copy(featuredItems = listOf(show)).seriesPosterTag("series"))
        val pending = launch { model.loadLeadPoster() }
        runCurrent()
        assertEquals(listOf("series"), repo.posterRequests)
        assertNull((model.uiState.value as HomeUiState.Success).data.resumeLead()?.seriesPrimaryImageTag)
        model.resetForAccount()
        repo.posterResult.complete(show)
        pending.join()
        assertTrue(model.uiState.value is HomeUiState.Loading)
        model.load()
        model.loadLeadPoster()
        model.loadLeadPoster()
        assertEquals("art", (model.uiState.value as HomeUiState.Success).data.resumeLead()?.seriesPrimaryImageTag)
        assertEquals(2, repo.posterRequests.size)
    }

    @Test
    fun failedPosterLookup_keepsTheSamePlayableEpisode() = runTest(testDispatcher) {
        val episode = BaseItem("episode", "第一集", "Episode", seriesId = "series")
        val repo = HomeFakeEmbyRepository(resumeItems = listOf(episode))
        val model = HomeViewModel(repo, FakeSessionRepository(savedSession = testSession))
        model.load()
        repo.posterResult.completeExceptionally(java.io.IOException("offline"))
        model.loadLeadPoster()
        val state = model.uiState.value as HomeUiState.Success
        assertEquals(episode, state.data.resumeLead())
        assertNull(state.refreshError)
    }

    @Test
    fun position_usesClickedItemProgressAndRestartsCompletedEpisodes() {
        val item = BaseItem("ep", "示例", runTimeTicks = 1000L)
        val progress = UserItemData(playbackPositionTicks = 400L, playedPercentage = 50.0)
        assertEquals(400L, resolvePlaybackPositionTicks(item.copy(userData = progress)))
        assertEquals(400L, resolvePlaybackPositionTicks(item.copy(userData = progress.copy(played = true))))
        assertEquals(0L, resolvePlaybackPositionTicks(item.copy(userData = UserItemData(played = true))))
        assertEquals(0L, resolvePlaybackPositionTicks(item.copy(userData = progress.copy(playbackPositionTicks = 1000L))))
        assertEquals(0L, resolvePlaybackPositionTicks(item.copy(userData = UserItemData(playedPercentage = 100.0))))
        assertEquals(0L, resolvePlaybackPositionTicks(item))
    }

    @Test
    fun resolvePlaybackPositionTicks_withOnlyPlayedPercentage_usesRuntime() {
        val item = BaseItem(
            id = "item-1",
            name = "Progress",
            runTimeTicks = 1_000L,
            userData = UserItemData(playbackPositionTicks = 0L, playedPercentage = 25.0),
        )

        assertEquals(250L, resolvePlaybackPositionTicks(item))
    }

    @Test
    fun load_featuredItems_useLibraryCatalogAndDeduplicate() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val globalLatest = BaseItem(
            id = "latest-1",
            name = "Latest",
            type = "Movie",
            imageTags = mapOf("Primary" to "p1"),
        )
        val featured = BaseItem(
            id = "featured-1",
            name = "Featured",
            type = "Movie",
            imageTags = mapOf("Primary" to "p2"),
        )
        val embyRepository = HomeFakeEmbyRepository(
            latestItems = listOf(globalLatest),
            views = listOf(view),
            perViewCatalog = mapOf("view-m" to listOf(featured, featured.copy(name = "Duplicate"))),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load()

        val success = viewModel.uiState.value as HomeUiState.Success
        assertEquals(listOf("featured-1"), success.data.featuredItems.map { it.id })
        assertEquals(listOf("Featured"), success.data.featuredItems.map { it.name })
        assertTrue(
            embyRepository.userItemsQueries.any { query ->
                (query["Fields"] as? String)?.contains("Overview") == true &&
                    (query["Fields"] as? String)?.contains("Genres") == true &&
                    (query["Fields"] as? String)?.contains("ParentBackdropItemId") == true
            },
        )
    }

    @Test
    fun load_withRefreshedLibraryPreview_marksOnlyNewItems() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "Movies", collectionType = "movies")
        val baselineItems = listOf(
            BaseItem(id = "stay-1", name = "Stay Movie", type = "Movie"),
            BaseItem(id = "old-1", name = "Old Movie", type = "Movie"),
        )
        val refreshedItems = listOf(
            BaseItem(id = "stay-1", name = "Stay Movie", type = "Movie"),
            BaseItem(id = "new-1", name = "New Movie", type = "Movie"),
        )
        val badgeStore = FakeHomeBadgeStore()
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            perViewLatest = mapOf("view-m" to baselineItems),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            homeBadgeStore = badgeStore,
            clock = { 1_000L },
        )

        viewModel.load()
        viewModel.loadLatestForView("view-m")
        val initialSuccess = viewModel.uiState.value as HomeUiState.Success
        assertEquals(emptySet<String>(), initialSuccess.data.newBadgeIdsByView["view-m"])

        embyRepository.perViewLatest = mapOf("view-m" to refreshedItems)
        viewModel.load()

        val refreshedSuccess = viewModel.uiState.value as HomeUiState.Success
        assertEquals(setOf("new-1"), refreshedSuccess.data.newBadgeIdsByView["view-m"])
        assertEquals(setOf("new-1"), badgeStore.savedBadges["view-m"])
    }

    @Test
    fun loadIfNeeded_afterSuccess_doesNotReloadHomeSections() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.loadIfNeeded()
        viewModel.loadIfNeeded()

        assertTrue(viewModel.uiState.value is HomeUiState.Success)
        // 首页现在主动拉媒体库：Success 后再次 loadIfNeeded 应跳过，仍只调用一次
        assertEquals(1, embyRepository.getUserViewsCallCount)
        assertEquals(1, embyRepository.getResumeItemsCallCount)
        // views 为空时不触发每库 Latest，只全局一次
        assertEquals(1, embyRepository.getLatestItemsCallCount)
    }

    @Test
    fun loadIfNeeded_reloadsWhenAnySourceFilterChanged() = runTest(testDispatcher) {
        val settingsStore = FakeHomeSourceSettingsStore()
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )
        viewModel.load()
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        // 设置未变化：切回首页零网络开销
        viewModel.loadIfNeeded()
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        // 三处来源任一被改过都要触发缓存优先的后台刷新，兑现"回到首页生效"
        val mutations = listOf<(FakeHomeSourceSettingsStore) -> Unit>(
            { it.featured = listOf("view-m") },
            { it.continueWatching = listOf("view-m") },
            { it.latestMedia = listOf("view-m") },
        )
        mutations.forEachIndexed { index, mutate ->
            mutate(settingsStore)
            viewModel.loadIfNeeded()
            assertEquals(
                "第 ${index + 1} 处来源变化应触发一次刷新",
                index + 2,
                embyRepository.getResumeItemsCallCount,
            )
        }
        assertTrue(viewModel.uiState.value is HomeUiState.Success)
    }

    @Test
    fun load_latestMediaFilter_rendersOnlySelectedViews() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            ),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("view-s")),
        )

        viewModel.load()

        val data = (viewModel.uiState.value as HomeUiState.Success).data
        // 未选中的库不参与渲染，也不构造分区状态
        assertEquals(listOf("view-s"), data.views.map { it.id })
        assertEquals(setOf("view-s"), data.latestByView.keys)
    }

    @Test
    fun load_latestMediaFilter_excludedViewIsNotLazyLoaded() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            ),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("view-m")),
        )
        viewModel.load()
        // 首屏只有全局最近添加一次请求
        assertEquals(1, embyRepository.getLatestItemsCallCount)

        viewModel.loadLatestForView("view-s")

        // 被排除的库即使被请求也直接返回：零网络开销、无分区状态
        assertEquals(1, embyRepository.getLatestItemsCallCount)
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertFalse(data.latestByView.containsKey("view-s"))
    }

    @Test
    fun load_latestMediaFilter_excludedLoadedSectionIsNotRefreshed() = runTest(testDispatcher) {
        val viewMovies = View(id = "view-m", name = "电影", collectionType = "movies")
        val viewShows = View(id = "view-s", name = "剧集", collectionType = "tvshows")
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(viewMovies, viewShows),
            perViewLatest = mapOf(
                "view-m" to listOf(BaseItem(id = "m-1", name = "Movie")),
                "view-s" to listOf(BaseItem(id = "s-1", name = "Show")),
            ),
        )
        val settingsStore = FakeHomeSourceSettingsStore()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )
        viewModel.load()
        viewModel.loadLatestForView("view-m")
        viewModel.loadLatestForView("view-s")
        // 1 次全局 + 2 次按库懒加载
        assertEquals(3, embyRepository.getLatestItemsCallCount)

        settingsStore.latestMedia = listOf("view-m")
        viewModel.load()

        // 显式刷新重验库列表；只重拉参与库的分区，未选中的库不发分区请求。
        assertEquals(5, embyRepository.getLatestItemsCallCount)
        assertEquals(2, embyRepository.getUserViewsCallCount)
        assertEquals(
            listOf("view-m", "view-s", "view-m"),
            embyRepository.latestItemsQueries.mapNotNull { it["ParentId"] as? String },
        )
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("view-m"), data.views.map { it.id })
    }

    @Test
    fun load_latestMediaFilter_reIncludedView_doesNotMarkAllItemsAsNew() = runTest(testDispatcher) {
        val baseline = listOf(
            BaseItem(id = "s-1", name = "Show 1"),
            BaseItem(id = "s-2", name = "Show 2"),
        )
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            ),
            perViewLatest = mapOf("view-s" to baseline),
        )
        val settingsStore = FakeHomeSourceSettingsStore()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )
        viewModel.load()
        viewModel.loadLatestForView("view-s")
        assertTrue(
            (viewModel.uiState.value as HomeUiState.Success).data.newBadgeIdsByView["view-s"].orEmpty().isEmpty(),
        )

        // 排除该库（NEW 基线随之清掉），再重新勾选并重新懒加载
        settingsStore.latestMedia = listOf("view-m")
        viewModel.load()
        settingsStore.latestMedia = emptyList()
        viewModel.load()
        embyRepository.perViewLatest = mapOf("view-s" to baseline + BaseItem(id = "s-3", name = "Show 3"))
        viewModel.loadLatestForView("view-s")

        // 重新参与该库时按"首次观察"处理：整排不得被判成新内容而全部标 NEW
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertTrue(data.newBadgeIdsByView["view-s"].orEmpty().isEmpty())
        assertEquals(
            listOf("s-1", "s-2", "s-3"),
            (data.latestByView["view-s"] as LatestByViewState.Loaded).items.map { it.id },
        )
    }

    @Test
    fun load_continueWatchingFilter_allLibraries_sendsSingleRequestWithoutParentId() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            resumeItems = listOf(resumeItem("r-1", "2026-09-01T10:00:00Z")),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(),
        )

        viewModel.load()

        // 全选保持与历史完全一致的一次无 ParentId 请求
        assertEquals(1, embyRepository.getResumeItemsCallCount)
        assertNull(embyRepository.resumeItemsQueries.single()["ParentId"])
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("r-1"), data.continueWatching.map { it.id })
    }

    @Test
    fun load_continueWatchingFilter_singleLibrary_sendsOneRequestWithParentId() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            ),
            perViewResume = mapOf("view-m" to listOf(resumeItem("r-1", "2026-09-01T10:00:00Z"))),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(continueWatching = listOf("view-m")),
        )

        viewModel.load()

        assertEquals(1, embyRepository.getResumeItemsCallCount)
        val query = embyRepository.resumeItemsQueries.single()
        assertEquals("view-m", query["ParentId"])
        // 除 ParentId 外参数与历史一致，库内剧集靠 Recursive 覆盖
        assertEquals(true, query["Recursive"])
        assertEquals("Video", query["MediaTypes"])
        assertEquals("Movie,Episode", query["IncludeItemTypes"])
        assertEquals(true, query["EnableUserData"])
        assertEquals(true, query["EnableImages"])
        assertEquals("Primary,Backdrop,Thumb", query["EnableImageTypes"])
        assertEquals(1, query["ImageTypeLimit"])
        assertEquals(20, query["Limit"])
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("r-1"), data.continueWatching.map { it.id })
    }

    @Test
    fun load_continueWatchingFilter_multipleLibraries_mergesByLastPlayedDateDescending() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
                View(id = "view-x", name = "纪录片", collectionType = "tvshows"),
            ),
            perViewResume = mapOf(
                "view-m" to listOf(
                    resumeItem("m-1", "2026-09-01T10:00:00Z"),
                    resumeItem("m-2", "2026-09-01T08:00:00Z"),
                ),
                "view-s" to listOf(
                    resumeItem("s-1", "2026-09-01T20:00:00.0000000+08:00"),
                    // 跨库重复项（同一 item 出现在两页）：合并后仍按 itemId 去重
                    resumeItem("m-1", "2026-09-01T10:00:00Z"),
                ),
            ),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(continueWatching = listOf("view-m", "view-s")),
        )

        viewModel.load()

        // 只选中 2/3 个库：每个选中库一次并行请求
        assertEquals(2, embyRepository.getResumeItemsCallCount)
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        // 展示顺序只由 LastPlayedDate 降序决定，与库顺序、响应到达顺序无关
        assertEquals(listOf("s-1", "m-1", "m-2"), data.continueWatching.map { it.id })
    }

    @Test
    fun load_continueWatchingFilter_itemsWithoutLastPlayedDate_goLast() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
                View(id = "view-x", name = "纪录片", collectionType = "tvshows"),
            ),
            perViewResume = mapOf(
                "view-m" to listOf(
                    resumeItem("m-dated", "2026-09-01T10:00:00Z"),
                    resumeItem("m-undated", null),
                ),
                "view-s" to listOf(resumeItem("s-dated", "2026-09-01T11:00:00Z")),
            ),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(continueWatching = listOf("view-m", "view-s")),
        )

        viewModel.load()

        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("s-dated", "m-dated", "m-undated"), data.continueWatching.map { it.id })
    }

    @Test
    fun load_continueWatchingFilter_oneLibraryFails_keepsOtherLibraryItems() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
                View(id = "view-x", name = "纪录片", collectionType = "tvshows"),
            ),
            perViewResume = mapOf("view-s" to listOf(resumeItem("s-1", "2026-09-01T10:00:00Z"))),
            failingResumeViewIds = setOf("view-m"),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(continueWatching = listOf("view-m", "view-s")),
        )

        viewModel.load()

        assertEquals(2, embyRepository.getResumeItemsCallCount)
        val state = viewModel.uiState.value as HomeUiState.Success
        // 单库失败只丢该库内容并留日志，不把整屏判失败
        assertEquals(listOf("s-1"), state.data.continueWatching.map { it.id })
        assertNull(state.refreshError)
    }

    @Test
    fun load_continueWatchingFilter_allLibrariesFail_keepsPreviousContentAndSetsRefreshError() =
        runTest(testDispatcher) {
            val embyRepository = HomeFakeEmbyRepository(
                views = listOf(
                    View(id = "view-m", name = "电影", collectionType = "movies"),
                    View(id = "view-s", name = "剧集", collectionType = "tvshows"),
                    View(id = "view-x", name = "纪录片", collectionType = "tvshows"),
                ),
                resumeItems = listOf(resumeItem("old-1", "2026-09-01T09:00:00Z")),
            )
            val settingsStore = FakeHomeSourceSettingsStore()
            val viewModel = HomeViewModel(
                embyRepository = embyRepository,
                sessionRepository = FakeSessionRepository(savedSession = testSession),
                settingsStore = settingsStore,
            )
            viewModel.load()
            assertEquals(
                listOf("old-1"),
                (viewModel.uiState.value as HomeUiState.Success).data.continueWatching.map { it.id },
            )

            // 收窄到两个都会失败的库：续看整排不能静默消失，保留旧内容 + 一次性提示
            settingsStore.continueWatching = listOf("view-m", "view-s")
            embyRepository.failingResumeViewIds = setOf("view-m", "view-s")
            viewModel.load()

            val state = viewModel.uiState.value as HomeUiState.Success
            assertEquals(listOf("old-1"), state.data.continueWatching.map { it.id })
            assertNotNull(state.refreshError)
        }

    @Test
    fun load_continueWatchingFilter_unknownViewIds_fallsBackToUnfilteredRequest() = runTest(testDispatcher) {
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            resumeItems = listOf(resumeItem("r-1", "2026-09-01T10:00:00Z")),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = FakeHomeSourceSettingsStore(continueWatching = listOf("ghost")),
        )

        viewModel.load()

        // 陈旧选择（库已删除）回退全部库：仍是一次无 ParentId 请求，不因筛选落空而白屏
        assertEquals(1, embyRepository.getResumeItemsCallCount)
        assertNull(embyRepository.resumeItemsQueries.single()["ParentId"])
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("r-1"), data.continueWatching.map { it.id })
    }

    @Test
    fun resumeLastPlayedEpochMillis_parsesOffsetAndZuluForms() {
        val zulu = resumeItem("a", "2026-09-01T12:34:56.7890000Z")
        val offset = resumeItem("b", "2026-09-01T20:34:56.789+08:00")
        val noOffset = resumeItem("c", "2026-09-01T12:34:56")

        assertEquals(resumeLastPlayedEpochMillis(zulu), resumeLastPlayedEpochMillis(offset))
        assertNotNull(resumeLastPlayedEpochMillis(noOffset))
    }

    @Test
    fun resumeLastPlayedEpochMillis_invalidOrMissing_returnsNull() {
        assertNull(resumeLastPlayedEpochMillis(BaseItem(id = "a", name = "A")))
        assertNull(resumeLastPlayedEpochMillis(resumeItem("b", null)))
        assertNull(resumeLastPlayedEpochMillis(resumeItem("c", "not-a-date")))
    }

    @Test
    fun mergeResumeItems_isStableForEqualTimestamps() {
        val timestamp = "2026-09-01T10:00:00Z"
        val pageA = listOf(resumeItem("a-1", timestamp), resumeItem("a-2", timestamp))
        val pageB = listOf(resumeItem("b-1", timestamp))

        assertEquals(
            listOf("a-1", "a-2", "b-1"),
            mergeResumeItems(listOf(pageA, pageB)).map { it.id },
        )
    }

    private fun resumeItem(id: String, lastPlayedDate: String?, positionTicks: Long = 500L): BaseItem =
        BaseItem(
            id = id,
            name = id,
            userData = UserItemData(
                playbackPositionTicks = positionTicks,
                lastPlayedDate = lastPlayedDate,
            ),
        )

    @Test
    fun onPlaybackStaleness_versionAdvanced_reloadsHomeSectionsKeepingViews() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )
        viewModel.load()
        assertEquals(1, embyRepository.getResumeItemsCallCount)
        assertEquals(1, embyRepository.getLatestItemsCallCount)

        viewModel.onPlaybackStaleness(1L)

        // 继续观看和最近添加都要重拉，才算真的失效
        assertEquals(2, embyRepository.getResumeItemsCallCount)
        assertEquals(2, embyRepository.getLatestItemsCallCount)
        val success = viewModel.uiState.value as HomeUiState.Success
        assertFalse(success.isRefreshing)
        // 进程内已有一次真网络加载：定向刷新沿用内存态 views，不重复拉媒体库列表
        assertEquals(1, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun onPlaybackStaleness_versionUnchanged_doesNotReload() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )
        viewModel.load()

        // 版本没前进（含重复投递）不能刷：底栏切 tab、重组、进程内重放都不该多打一次网络
        viewModel.onPlaybackStaleness(0L)
        viewModel.onPlaybackStaleness(0L)

        assertEquals(1, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun onPlaybackStaleness_sameVersionDeliveredTwice_reloadsOnlyOnce() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )
        viewModel.load()

        viewModel.onPlaybackStaleness(1L)
        viewModel.onPlaybackStaleness(1L)

        assertEquals(2, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun onPlaybackStaleness_whileLoadInFlight_keepsVersionSoRefreshIsNotLost() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )

        // 制造"刷新在途"：第一次 load 卡在 getResumeItems 上
        val gate = CompletableDeferred<Unit>()
        embyRepository.resumeGate = gate
        viewModel.load()
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        // 在途期间版本前进：既不能起第二个 load，也不能把版本记掉
        viewModel.onPlaybackStaleness(1L)
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        gate.complete(Unit)
        advanceUntilIdle()
        embyRepository.resumeGate = null

        // 空闲后同一版本再投递（首页重新组合重放的就是它）必须真的刷一次
        viewModel.onPlaybackStaleness(1L)
        assertEquals(2, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun watchPlaybackStaleness_versionArrivesWhileRefreshInFlight_reloadsAfterCurrentLoad() =
        runTest(testDispatcher) {
            val staleness = MutableStateFlow(0L)
            val embyRepository = HomeFakeEmbyRepository()
            val viewModel = HomeViewModel(
                embyRepository = embyRepository,
                sessionRepository = FakeSessionRepository(savedSession = testSession),
                playbackStaleness = staleness,
            )
            viewModel.load()
            assertEquals(1, embyRepository.getResumeItemsCallCount)

            val subscription = backgroundScope.launch { viewModel.watchPlaybackStaleness() }
            runCurrent()

            val gate = CompletableDeferred<Unit>()
            embyRepository.resumeGate = gate
            staleness.value = 1L
            runCurrent()
            assertEquals(2, embyRepository.getResumeItemsCallCount)

            // The collector has consumed multiple versions while version 1's refresh is still running.
            staleness.value = 2L
            runCurrent()
            staleness.value = 3L
            runCurrent()
            assertEquals(2, embyRepository.getResumeItemsCallCount)

            gate.complete(Unit)
            advanceUntilIdle()
            embyRepository.resumeGate = null

            // The pending version must trigger one follow-up refresh without another emission.
            assertEquals(3, embyRepository.getResumeItemsCallCount)
            subscription.cancel()
        }

    @Test
    fun onPlaybackStaleness_versionAlreadyAdvancedBeforeConstruction_doesNotReload() = runTest(testDispatcher) {
        // 冷启动前本进程已经播过（例如从详情页进来）：已见过版本用当前值播种，不补多余刷新
        val staleness = MutableStateFlow(7L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )

        viewModel.loadIfNeeded()
        viewModel.onPlaybackStaleness(7L)

        assertEquals(1, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun resetForAccount_reseedsSeenVersion_soStaleBumpDoesNotDoubleLoad() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )
        staleness.value = 1L

        viewModel.resetForAccount()
        viewModel.load()
        viewModel.onPlaybackStaleness(1L)

        // 切号本身已经整页重拉，旧脏版本不再补一次
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        staleness.value = 2L
        viewModel.onPlaybackStaleness(2L)
        assertEquals(2, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun watchPlaybackStaleness_reloadsWhileHomeIsInteractive_andReplaysMissedBumpOnResubscribe() = runTest(testDispatcher) {
        val staleness = MutableStateFlow(0L)
        val embyRepository = HomeFakeEmbyRepository()
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            playbackStaleness = staleness,
        )
        viewModel.load()
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        // 首页在组合中：订阅即重放当前值，不该因此多刷一次
        val subscription = backgroundScope.launch { viewModel.watchPlaybackStaleness() }
        runCurrent()
        assertEquals(1, embyRepository.getResumeItemsCallCount)

        staleness.value = 1L
        runCurrent()
        assertEquals(2, embyRepository.getResumeItemsCallCount)

        // 离开首页（组合销毁 → 订阅取消）期间的打标不得刷，也不能丢
        subscription.cancel()
        staleness.value = 2L
        runCurrent()
        assertEquals(2, embyRepository.getResumeItemsCallCount)

        // 重进首页：晚到的订阅者读到最新值，补且只补一次
        backgroundScope.launch { viewModel.watchPlaybackStaleness() }
        runCurrent()
        runCurrent()
        assertEquals(3, embyRepository.getResumeItemsCallCount)
    }

    @Test
    fun updateCurrentSession_whileError_retriesLoad() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val embyRepository = HomeFakeEmbyRepository(
            views = listOf(view),
            loadException = RuntimeException("HTTP 405"),
        )
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        viewModel.load()
        assertTrue(viewModel.uiState.value is HomeUiState.Error)
        assertEquals(1, embyRepository.getUserViewsCallCount)

        // 编辑当前账户保存（重新认证拿到新会话）：Error 态不能再直接 return，必须真重试一次
        embyRepository.loadException = null
        viewModel.updateCurrentSession(testSession.copy(accessToken = "token-2"))

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Success)
        assertEquals(listOf(view), (uiState as HomeUiState.Success).data.views)
        assertEquals(2, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun updateCurrentSession_whileSuccess_onlyReplacesSession() = runTest(testDispatcher) {
        val view = View(id = "view-m", name = "电影", collectionType = "movies")
        val embyRepository = HomeFakeEmbyRepository(views = listOf(view))
        val viewModel = HomeViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        viewModel.load()

        viewModel.updateCurrentSession(testSession.copy(accessToken = "token-2"))

        val uiState = viewModel.uiState.value
        assertTrue(uiState is HomeUiState.Success)
        assertEquals("token-2", (uiState as HomeUiState.Success).data.session.accessToken)
        // 已有内容时保持低成本路径：只换 session，不整页重刷
        assertEquals(1, embyRepository.getUserViewsCallCount)
        assertEquals(1, embyRepository.getResumeItemsCallCount)
    }

    private class HomeFakeEmbyRepository(
        var resumeItems: List<BaseItem> = emptyList(),
        var latestItems: List<BaseItem> = emptyList(),
        var nextUpItems: List<BaseItem> = emptyList(),
        var views: List<View> = emptyList(),
        var perViewLatest: Map<String, List<BaseItem>> = emptyMap(),
        var perViewCatalog: Map<String, List<BaseItem>> = emptyMap(),
        // 按库筛选（带 ParentId）的续看结果；无 ParentId 的请求仍走 resumeItems
        var perViewResume: Map<String, List<BaseItem>> = emptyMap(),
        var failingResumeViewIds: Set<String> = emptySet(),
        var failingLatestViewIds: Set<String> = emptySet(),
        var loadException: Exception? = null,
    ) : FakeEmbyRepository() {
        val posterRequests = mutableListOf<String>()
        val posterResult = CompletableDeferred<BaseItem?>()

        override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem? {
            posterRequests += itemId
            return posterResult.await()
        }

        var getUserViewsCallCount = 0
            private set
        var getResumeItemsCallCount = 0
            private set
        var getLatestItemsCallCount = 0
            private set
        var getNextUpCallCount = 0
            private set
        var getUserItemsCallCount = 0
            private set
        var lastLatestItemsQuery: Map<String, Any?> = emptyMap()
            private set
        var lastResumeItemsQuery: Map<String, Any?> = emptyMap()
            private set
        val latestItemsQueries = mutableListOf<Map<String, Any?>>()
        val resumeItemsQueries = mutableListOf<Map<String, Any?>>()
        val userItemsQueries = mutableListOf<Map<String, Any?>>()

        // 只用于「刷新在途」用例：非空时 getResumeItems 挂起，模拟一次尚未完成的 load()
        var resumeGate: CompletableDeferred<Unit>? = null

        private fun maybeThrow() {
            loadException?.let { throw it }
        }

        override suspend fun getUserViews(session: EmbySession): List<View> {
            getUserViewsCallCount++
            maybeThrow()
            return views
        }

        override suspend fun getResumeItems(
            session: EmbySession,
            query: Map<String, Any?>
        ): List<BaseItem> {
            getResumeItemsCallCount++
            lastResumeItemsQuery = query
            resumeItemsQueries += query
            maybeThrow()
            resumeGate?.await()
            val parentId = query["ParentId"] as? String
            return if (parentId != null) {
                if (parentId in failingResumeViewIds) {
                    throw RuntimeException("View resume error")
                }
                perViewResume[parentId] ?: emptyList()
            } else {
                resumeItems
            }
        }

        override suspend fun getNextUp(
            session: EmbySession,
            query: Map<String, Any?>
        ): ItemsPage<BaseItem> {
            getNextUpCallCount++
            return ItemsPage(items = nextUpItems, totalRecordCount = nextUpItems.size)
        }

        override suspend fun getLatestItems(
            session: EmbySession,
            query: Map<String, Any?>
        ): List<BaseItem> {
            getLatestItemsCallCount++
            lastLatestItemsQuery = query
            latestItemsQueries.add(query)
            val parentId = query["ParentId"] as? String
            maybeThrow()
            // 无 ParentId 为全局最近添加；有 ParentId 为对应媒体库的最近添加
            if (parentId in failingLatestViewIds) {
                throw RuntimeException("View latest error")
            }
            return if (parentId != null) {
                perViewLatest[parentId] ?: emptyList()
            } else {
                latestItems
            }
        }

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>
        ): ItemsPage<BaseItem> {
            getUserItemsCallCount++
            userItemsQueries += query
            val parentId = query["ParentId"] as? String
            val items = perViewCatalog[parentId].orEmpty()
            return ItemsPage(items = items, totalRecordCount = items.size)
        }
    }

    private class FakeHomeBadgeStore : HomeBadgeStore {
        val savedBadges = mutableMapOf<String, Set<String>>()

        override suspend fun loadActiveBadges(nowMillis: Long): Map<String, Set<String>> {
            return savedBadges.toMap()
        }

        override suspend fun replaceBadges(viewId: String, itemIds: Set<String>, nowMillis: Long) {
            if (itemIds.isEmpty()) {
                savedBadges.remove(viewId)
            } else {
                savedBadges[viewId] = itemIds
            }
        }
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
        )
    }
}
