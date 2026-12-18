/*
 * 创建时间：2026-06-27 15:00:00
 *
 * DetailViewModel 测试：验证详情页加载状态、收藏/已播切换的乐观更新。
 */

package com.vplay.android.ui.detail

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedDetailSnapshot
import androidx.compose.ui.graphics.Color
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.DeviceProfile
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.MediaSource
import com.vplay.android.domain.model.MediaStream
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.PlaybackInfo
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeSessionRepository
import com.vplay.android.ui.components.formatEpisodeCode
import com.vplay.android.ui.components.isPosterItemPlayed
import com.vplay.android.ui.components.posterItemPlaybackProgressPercent
import com.vplay.android.ui.home.enrichSeriesPlaybackFromContinueWatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun load_withValidItemId_entersSuccessWithItemPeopleSimilarSeasons() = runTest(testDispatcher) {
        val testItem = BaseItem(
            id = "item-1",
            name = "Test Movie",
            type = "Movie",
            people = listOf(Person(id = "person-1", name = "Actor One"))
        )
        val testPeople = listOf(
            Person(id = "person-1", name = "Actor One", role = "Actor"),
            Person(id = "person-2", name = "Director One", role = "Director")
        )
        val testSimilar = listOf(
            BaseItem(id = "similar-1", name = "Similar Movie 1", type = "Movie"),
            BaseItem(id = "similar-2", name = "Similar Series 2", type = "Series"),
            BaseItem(id = "similar-3", name = "Similar Photo", type = "Photo"),
        )
        val expectedSimilar = testSimilar.take(2)
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = testPeople,
            similar = testSimilar,
            seasons = emptyList()
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is DetailUiState.Success)
        val success = uiState as DetailUiState.Success
        assertEquals(testItem.id, success.item.id)
        // 当 item 本身有 people 时，ViewModel 优先使用 item.people
        assertEquals(testItem.people, success.people)
        assertEquals(expectedSimilar, success.similar)
        assertEquals("user-1", embyRepository.lastSimilarQuery["UserId"])
        assertEquals(null, success.seasons)
        assertEquals(testItem.id, success.playbackTarget?.id)
    }

    @Test
    fun load_whenSimilarFails_keepsDetailSuccessWithEmptySimilar() = runTest(testDispatcher) {
        val embyRepository = DetailFakeEmbyRepository(
            item = BaseItem(id = "item-1", name = "Test Movie", type = "Movie"),
            throwOnGetSimilar = true,
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as DetailUiState.Success
        assertEquals("item-1", success.item.id)
        assertTrue(success.similar.isEmpty())
    }

    @Test
    fun load_whenPeopleEndpointFails_keepsDetailSuccessWithEmptyPeople() = runTest(testDispatcher) {
        val embyRepository = DetailFakeEmbyRepository(
            item = BaseItem(id = "item-1", name = "Test Movie", type = "Movie", people = emptyList()),
            throwOnGetPeople = true,
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as DetailUiState.Success
        assertEquals("item-1", success.item.id)
        assertTrue(success.people.isEmpty())
    }

    @Test
    fun load_withSeriesItem_loadsSeasons() = runTest(testDispatcher) {
        val testSeries = BaseItem(
            id = "series-1",
            name = "Test Series",
            type = "Series"
        )
        val testSeasons = listOf(
            BaseItem(id = "season-1", name = "Season 1", type = "Season"),
            BaseItem(id = "season-2", name = "Season 2", type = "Season")
        )
        val episodes = listOf(
            BaseItem(id = "episode-1", name = "Episode 1", type = "Episode"),
            BaseItem(
                id = "episode-2",
                name = "Episode 2",
                type = "Episode",
                userData = UserItemData(playbackPositionTicks = 100L),
            ),
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testSeries,
            people = emptyList(),
            similar = emptyList(),
            seasons = testSeasons,
            episodes = episodes,
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is DetailUiState.Success)
        val success = uiState as DetailUiState.Success
        assertEquals(testSeasons, success.seasons)
        assertEquals("episode-2", success.playbackTarget?.id)
    }

    @Test
    fun resolveDetailPlaybackTarget_withSeriesWithoutEpisodes_returnsNull() {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")

        assertNull(resolveDetailPlaybackTarget(series, emptyList()))
    }

    @Test
    fun resolveDetailPlaybackTarget_withSeries_prefersEpisodeWithProgress() {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val firstEpisode = BaseItem(id = "episode-1", name = "Episode 1", type = "Episode")
        val resumeEpisode = BaseItem(
            id = "episode-2",
            name = "Episode 2",
            type = "Episode",
            userData = UserItemData(playedPercentage = 20.0),
        )

        assertEquals(
            "episode-2",
            resolveDetailPlaybackTarget(series, listOf(firstEpisode, resumeEpisode))?.id,
        )
    }

    @Test
    fun load_withSeriesItem_deduplicatesSeasonsById() = runTest(testDispatcher) {
        val testSeries = BaseItem(
            id = "series-1",
            name = "Test Series",
            type = "Series",
        )
        val firstSeason = BaseItem(id = "season-1", name = "Season 1", type = "Season")
        val embyRepository = DetailFakeEmbyRepository(
            item = testSeries,
            seasons = listOf(firstSeason, firstSeason.copy(name = "Season 1 Duplicate")),
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as DetailUiState.Success
        assertEquals(listOf(firstSeason), success.seasons)
        assertEquals("season-1", success.selectedSeasonId)
    }

    @Test
    fun load_withSeriesItem_requestsSeasonsAndResumeInParallel() = runTest(testDispatcher) {
        val seasonsGate = CompletableDeferred<Unit>()
        val resumeGate = CompletableDeferred<Unit>()
        val season = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(season),
            showSeasonsGate = seasonsGate,
            resumeItemsGate = resumeGate,
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        runCurrent()

        // 两个请求互不依赖：都应已发出并同时挂起，而不是串行等前一个返回
        assertEquals(1, repository.getShowSeasonsCallCount)
        assertEquals(1, repository.getResumeItemsCallCount)

        seasonsGate.complete(Unit)
        resumeGate.complete(Unit)
        advanceUntilIdle()

        val success = viewModel.uiState.value as DetailUiState.Success
        assertEquals(listOf(season), success.seasons)
        assertEquals("season-1", success.selectedSeasonId)
    }

    @Test
    fun normalizeDetailSeasons_deduplicatesDifferentIdsWithSameSeasonNumber() {
        val seasons = listOf(
            BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
            BaseItem(id = "season-1-old", name = "Season 1 old", type = "Season", indexNumber = 1),
            BaseItem(id = "season-1-new", name = "Season 1 new", type = "Season", indexNumber = 1),
            BaseItem(id = "specials", name = "Specials", type = "Season"),
        )

        val normalized = normalizeDetailSeasons(seasons)

        assertEquals(listOf("season-1-old", "season-2", "specials"), normalized.map { it.id })
    }

    @Test
    fun load_withSeriesItem_requestsSeasonIndexAndEpisodeImages() = runTest(testDispatcher) {
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        assertTrue((repository.lastSeasonQuery["Fields"] as String).contains("IndexNumber"))
        assertEquals(testSession.userId, repository.lastSeasonQuery["UserId"])
        assertTrue((repository.lastEpisodeQuery["Fields"] as String).contains("ImageTags"))
        assertEquals("Primary,Backdrop,Thumb", repository.lastEpisodeQuery["EnableImageTypes"])
        // Emby 契约：/Shows/{id}/Episodes 与 Seasons 的 UserId 为必填，缺它响应不含 UserData（进度/已看）
        assertEquals(testSession.userId, repository.lastEpisodeQuery["UserId"])
    }

    @Test
    fun posterPlaybackIndicators_coverPlayedAndPartialProgressForMoviesAndSeries() {
        val unplayedMovie = BaseItem(id = "m-0", name = "未播电影", type = "Movie")
        assertFalse(isPosterItemPlayed(unplayedMovie))
        assertEquals(0, posterItemPlaybackProgressPercent(unplayedMovie))

        val playedMovie = BaseItem(
            id = "m-1",
            name = "已播电影",
            type = "Movie",
            userData = UserItemData(played = true, playedPercentage = 100.0),
        )
        assertTrue(isPosterItemPlayed(playedMovie))
        assertEquals(0, posterItemPlaybackProgressPercent(playedMovie))

        val partialMovie = BaseItem(
            id = "m-2",
            name = "观看中电影",
            type = "Movie",
            userData = UserItemData(played = false, playedPercentage = 26.4),
        )
        assertFalse(isPosterItemPlayed(partialMovie))
        assertEquals(26, posterItemPlaybackProgressPercent(partialMovie))

        val partialSeriesByCount = BaseItem(
            id = "s-1",
            name = "追剧中剧集",
            type = "Series",
            recursiveItemCount = 8,
            userData = UserItemData(played = false, unplayedItemCount = 6),
        )
        assertFalse(isPosterItemPlayed(partialSeriesByCount))
        assertEquals(25, posterItemPlaybackProgressPercent(partialSeriesByCount))

        val completedSeriesByUnplayedCount = BaseItem(
            id = "s-2",
            name = "全部看完剧集",
            type = "Series",
            recursiveItemCount = 8,
            userData = UserItemData(played = false, unplayedItemCount = 0),
        )
        assertTrue(isPosterItemPlayed(completedSeriesByUnplayedCount))
        assertEquals(0, posterItemPlaybackProgressPercent(completedSeriesByUnplayedCount))

        // 仅第 1 集看到 12%（尚无完整已播集）的剧集，通过继续观看回填后海报同样可展示观看中状态
        val rawSeries = BaseItem(
            id = "s-3",
            name = "棋魂",
            type = "Series",
            userData = UserItemData(played = false),
        )
        val resumeEpisode = BaseItem(
            id = "ep-1",
            name = "时光褚嬴初遇",
            type = "Episode",
            seriesId = "s-3",
            seriesName = "棋魂",
            userData = UserItemData(played = false, playedPercentage = 12.0),
        )
        val enriched = enrichSeriesPlaybackFromContinueWatching(listOf(rawSeries), listOf(resumeEpisode)).single()
        assertFalse(isPosterItemPlayed(enriched))
        assertEquals(12, posterItemPlaybackProgressPercent(enriched))
    }

    @Test
    fun seasonFailure_keepsOriginalSelectionAndAllowsRetryToAnEmptySeason() = runTest(testDispatcher) {
        val pending = CompletableDeferred<ItemsPage<BaseItem>>()
        val episode = BaseItem(id = "ep1", name = "Episode", type = "Episode", seasonId = "s1")
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series", name = "Series", type = "Series"),
            seasons = listOf(
                BaseItem(id = "s1", name = "Season 1", type = "Season", indexNumber = 1),
                BaseItem(id = "s2", name = "Season 2", type = "Season", indexNumber = 2),
            ),
            episodesBySeasonId = mapOf("s1" to listOf(episode)),
            episodeResultsByCall = mapOf(2 to pending),
        )
        val model = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession))
        fun state() = model.uiState.value as DetailUiState.Success
        model.load("series")
        advanceUntilIdle()
        model.loadEpisodes("s2")
        runCurrent()
        assertEquals(SeasonRequest.Loading("s2"), state().seasonRequest)
        pending.completeExceptionally(IllegalStateException("Offline"))
        advanceUntilIdle()
        assertEquals(SeasonRequest.Failed("s2"), state().seasonRequest)
        assertEquals("s1", state().selectedSeasonId)
        assertEquals(listOf(episode), state().episodes)
        assertEquals(episode, state().playbackTarget)

        model.loadEpisodes("s2")
        advanceUntilIdle()
        assertNull(state().seasonRequest)
        assertEquals("s2", state().selectedSeasonId)
        assertTrue(state().episodes.isEmpty())
        assertNull(state().playbackTarget)
    }

    @Test
    fun episodeDetail_retryAfterInitialFailure_usesParentSeries() = runTest(testDispatcher) {
        val pending = CompletableDeferred<ItemsPage<BaseItem>>()
        val episode = BaseItem(id = "ep1", name = "Episode", type = "Episode", seasonId = "s1", seriesId = "show")
        val repository = DetailFakeEmbyRepository(
            item = episode,
            episodesBySeasonId = mapOf("s1" to listOf(episode)),
            episodeResultsByCall = mapOf(1 to pending),
        )
        val model = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession))
        model.load("ep1")
        runCurrent()
        assertEquals(SeasonRequest.Loading("s1"), (model.uiState.value as DetailUiState.Success).seasonRequest)
        pending.completeExceptionally(IllegalStateException("Offline"))
        advanceUntilIdle()
        assertEquals(SeasonRequest.Failed("s1"), (model.uiState.value as DetailUiState.Success).seasonRequest)
        model.loadEpisodes("s1")
        advanceUntilIdle()
        val state = model.uiState.value as DetailUiState.Success
        assertNull(state.seasonRequest)
        assertEquals(listOf(episode), state.episodes)
        assertEquals(listOf("show", "show"), repository.episodeSeriesIds)
    }

    @Test
    fun header_keepsPortraitPostersAndUsesFullWidthForLandscapeImages() {
        assertTrue(usePortraitPoster("Primary", 0.67, "Movie"))
        assertTrue(usePortraitPoster("Primary", null, "Series"))
        assertFalse(usePortraitPoster("Primary", null, "Episode"))
        assertFalse(usePortraitPoster("Primary", 1.78, "Movie"))
        assertFalse(usePortraitPoster("Backdrop", 0.67, "Series"))
        assertEquals(Color.Black, contentColorFor(Color(0xFFE7BA94)))
        assertEquals(Color.White, contentColorFor(Color(0xFF202020)))
    }

    @Test
    fun loadEpisodes_whenSeasonRequestsOverlap_keepsLatestSeason() = runTest(testDispatcher) {
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(
                BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
            ),
            getShowEpisodesGateBySeasonId = mapOf(
                "season-1" to firstGate,
                "season-2" to secondGate,
            ),
            episodesBySeasonId = mapOf(
                "season-1" to listOf(BaseItem(id = "episode-1", name = "Episode 1", type = "Episode")),
                "season-2" to listOf(BaseItem(id = "episode-2", name = "Episode 2", type = "Episode")),
            ),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()
        viewModel.loadEpisodes("season-1")
        runCurrent()
        viewModel.loadEpisodes("season-2")
        secondGate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-2", state.selectedSeasonId)
        assertEquals(listOf("episode-2"), state.episodes.map { it.id })
        firstGate.complete(Unit)
        advanceUntilIdle()
        assertEquals("season-2", (viewModel.uiState.value as DetailUiState.Success).selectedSeasonId)
    }

    @Test
    fun load_withCachedSeason_userSeasonChangeIsNotOverwrittenByFreshInitialRequest() = runTest(testDispatcher) {
        val firstSeasonGate = CompletableDeferred<Unit>()
        val secondSeasonGate = CompletableDeferred<Unit>()
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.detail("series-1"),
            PersistedDetailSnapshot(
                userId = testSession.userId,
                serverUrl = testSession.serverUrl,
                item = PersistedBaseItem(id = "series-1", name = "Series", type = "Series"),
                seasons = listOf(
                    PersistedBaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                    PersistedBaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
                ),
                episodes = listOf(PersistedBaseItem(id = "episode-1", name = "Episode 1", type = "Episode")),
                selectedSeasonId = "season-1",
            ),
            PersistedDetailSnapshot.serializer(),
        )
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(
                BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
            ),
            initialShowEpisodesGate = firstSeasonGate,
            getShowEpisodesGateBySeasonId = mapOf("season-2" to secondSeasonGate),
            episodesBySeasonId = mapOf(
                "season-1" to listOf(BaseItem(id = "episode-1", name = "Episode 1", type = "Episode")),
                "season-2" to listOf(BaseItem(id = "episode-2", name = "Episode 2", type = "Episode")),
            ),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("series-1")
        runCurrent()
        val refreshing = viewModel.uiState.value as DetailUiState.Success
        assertEquals(SeasonRequest.Loading("season-1"), refreshing.seasonRequest)
        assertEquals("episode-1", refreshing.playbackTarget?.id)
        assertTrue(refreshing.streamsLoading)
        viewModel.loadEpisodes("season-2")
        secondSeasonGate.complete(Unit)
        advanceUntilIdle()
        assertEquals("season-2", (viewModel.uiState.value as DetailUiState.Success).selectedSeasonId)

        firstSeasonGate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertFalse(state.streamsLoading)
        assertEquals("season-2", state.selectedSeasonId)
        assertEquals(listOf("episode-2"), state.episodes.map { it.id })
    }

    @Test
    fun load_withEpisodeItem_keepsParentSeriesTarget() = runTest(testDispatcher) {
        val episode = BaseItem(
            id = "episode-1",
            name = "Episode 1",
            type = "Episode",
            seriesId = "series-1",
            seriesName = "Series One",
            parentIndexNumber = 1,
            indexNumber = 3,
        )
        val embyRepository = DetailFakeEmbyRepository(item = episode)
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("episode-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as DetailUiState.Success
        assertEquals("series-1", success.parentSeriesId)
        assertEquals("Series One", success.parentSeriesName)
        val fields = embyRepository.lastUserItemQuery["Fields"] as String
        assertTrue(fields.contains("SeriesId"))
        assertTrue(fields.contains("SeriesName"))
        assertEquals("S1E3", formatEpisodeCode(success.item))
        assertEquals(0, detailPlaybackProgressPercent(success.item))
    }

    @Test
    fun formatEpisodeCode_and_progress_helpers() {
        assertEquals(
            "S2E5",
            formatEpisodeCode(
                BaseItem(
                    id = "e",
                    name = "E",
                    type = "Episode",
                    parentIndexNumber = 2,
                    indexNumber = 5,
                ),
            ),
        )
        assertNull(formatEpisodeCode(BaseItem(id = "m", name = "M", type = "Movie")))
        assertEquals(
            25,
            detailPlaybackProgressPercent(
                BaseItem(
                    id = "m",
                    name = "M",
                    type = "Movie",
                    runTimeTicks = 1000L,
                    userData = UserItemData(playbackPositionTicks = 250L),
                ),
            ),
        )
        assertEquals(
            40,
            detailPlaybackProgressPercent(
                BaseItem(
                    id = "m",
                    name = "M",
                    type = "Movie",
                    userData = UserItemData(playedPercentage = 40.0),
                ),
            ),
        )
        // 仅有 ticks、无总时长时 percent 可为 0，但仍算有进度并给出时间文案
        val ticksOnly = BaseItem(
            id = "e",
            name = "E",
            type = "Episode",
            parentIndexNumber = 1,
            indexNumber = 2,
            userData = UserItemData(playbackPositionTicks = 90_000_000L),
        )
        assertTrue(hasDetailPlaybackProgress(ticksOnly))
        assertEquals(0, detailPlaybackProgressPercent(ticksOnly))
        assertEquals("S1E2 · 已播 0:09", detailPlaybackProgressLabel(ticksOnly))

        // 轨选择显示规则：仅可切换时显示
        assertFalse(shouldShowVideoTrackSelector(listOf(MediaSource(id = "a"))))
        assertTrue(
            shouldShowVideoTrackSelector(
                listOf(MediaSource(id = "a"), MediaSource(id = "b")),
            ),
        )
        assertFalse(
            shouldShowAudioTrackSelector(
                listOf(MediaStream(index = 0, type = "Audio")),
            ),
        )
        assertTrue(
            shouldShowAudioTrackSelector(
                listOf(
                    MediaStream(index = 0, type = "Audio"),
                    MediaStream(index = 1, type = "Audio"),
                ),
            ),
        )
        assertFalse(shouldShowSubtitleTrackSelector(emptyList()))
        assertTrue(
            shouldShowSubtitleTrackSelector(
                listOf(MediaStream(index = 2, type = "Subtitle")),
            ),
        )
    }

    @Test
    fun load_withoutSavedSession_entersError() = runTest(testDispatcher) {
        val viewModel = DetailViewModel(
            embyRepository = DetailFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null)
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is DetailUiState.Error)
        assertEquals("未登录，请先登录", (uiState as DetailUiState.Error).message)
    }

    @Test
    fun load_withRepositoryException_entersError() = runTest(testDispatcher) {
        val embyRepository = DetailFakeEmbyRepository(
            throwOnGetUserItem = true
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is DetailUiState.Error)
    }

    @Test
    fun retry_afterLoadError_reloadsLastItem() = runTest(testDispatcher) {
        val testItem = BaseItem(
            id = "item-1",
            name = "Retry Movie",
            type = "Movie"
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList(),
            failGetUserItemCalls = 1
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("item-1")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DetailUiState.Error)

        viewModel.retry()
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is DetailUiState.Success)
        assertEquals("item-1", (uiState as DetailUiState.Success).item.id)
        assertEquals(2, embyRepository.getUserItemCallCount)
    }

    @Test
    fun toggleFavorite_whenSuccess_togglesOptimistically() = runTest(testDispatcher) {
        val testItem = BaseItem(
            id = "item-1",
            name = "Test Movie",
            type = "Movie",
            userData = UserItemData(isFavorite = false)
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList()
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        // 先加载
        viewModel.load("item-1")
        advanceUntilIdle()

        // 验证初始状态
        val initialState = viewModel.uiState.value as DetailUiState.Success
        assertFalse(initialState.item.userData?.isFavorite ?: false)

        // 切换收藏
        viewModel.toggleFavorite()

        // 验证乐观更新（立即生效，无需等待 API）
        val optimisticState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(optimisticState.item.userData?.isFavorite ?: false)

        // 等待 API 完成
        advanceUntilIdle()

        // 验证最终状态保持
        val finalState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(finalState.item.userData?.isFavorite ?: false)
    }

    @Test
    fun toggleFavorite_whenApiFails_rollsBack() = runTest(testDispatcher) {
        val testItem = BaseItem(
            id = "item-1",
            name = "Test Movie",
            type = "Movie",
            userData = UserItemData(isFavorite = false)
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList(),
            throwOnSetFavorite = true
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        // 先加载
        viewModel.load("item-1")
        advanceUntilIdle()

        // 切换收藏
        viewModel.toggleFavorite()

        // 验证乐观更新（暂时生效）
        val optimisticState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(optimisticState.item.userData?.isFavorite ?: false)

        // 等待 API 失败并回滚
        advanceUntilIdle()

        // 验证回滚到原状态
        val finalState = viewModel.uiState.value as DetailUiState.Success
        assertFalse(finalState.item.userData?.isFavorite ?: false)
    }

    @Test
    fun load_switchingItem_showsLoadingThenReplaces() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val testItem = BaseItem(id = "item-1", name = "Movie One", type = "Movie")
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList(),
            getUserItemGate = gate,
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        // 首次加载正常完成
        viewModel.load("item-1")
        advanceUntilIdle()
        val first = viewModel.uiState.value as DetailUiState.Success
        assertEquals("item-1", first.item.id)

        // 切换到 item-2：getUserItem 第二次调用挂起在 gate 上
        viewModel.load("item-2")
        runCurrent()
        assertTrue(viewModel.uiState.value is DetailUiState.Loading)

        // 数据到达后平滑替换为新内容
        gate.complete(Unit)
        advanceUntilIdle()
        val refreshed = viewModel.uiState.value as DetailUiState.Success
        assertEquals("item-2", refreshed.item.id)
    }

    @Test
    fun load_whenOldEpisodeRequestReturnsLate_doesNotOverwriteNewItem() = runTest(testDispatcher) {
        val oldEpisodesGate = CompletableDeferred<Unit>()
        val series = BaseItem(id = "item-1", name = "Series", type = "Series")
        val season = BaseItem(id = "season-1", name = "Season 1", type = "Season")
        val embyRepository = DetailFakeEmbyRepository(
            item = series,
            people = emptyList(),
            similar = emptyList(),
            seasons = listOf(season),
            getShowEpisodesGateBySeriesId = mapOf("item-2" to oldEpisodesGate),
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("item-1")
        advanceUntilIdle()
        assertEquals("item-1", (viewModel.uiState.value as DetailUiState.Success).item.id)

        viewModel.load("item-2")
        runCurrent()
        // 首屏不再等集列表：详情项已可读，旧集请求仍挂起在 gate 上
        val item2State = viewModel.uiState.value as DetailUiState.Success
        assertEquals("item-2", item2State.item.id)
        assertTrue(item2State.episodes.isEmpty())

        viewModel.load("item-3")
        advanceUntilIdle()
        assertEquals("item-3", (viewModel.uiState.value as DetailUiState.Success).item.id)

        oldEpisodesGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("item-3", (viewModel.uiState.value as DetailUiState.Success).item.id)
    }

    @Test
    fun togglePlayed_whenSuccess_togglesOptimistically() = runTest(testDispatcher) {
        val testItem = BaseItem(
            id = "item-1",
            name = "Test Movie",
            type = "Movie",
            userData = UserItemData(played = false)
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList()
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        // 先加载
        viewModel.load("item-1")
        advanceUntilIdle()

        // 验证初始状态
        val initialState = viewModel.uiState.value as DetailUiState.Success
        assertFalse(initialState.item.userData?.played ?: false)

        // 切换已播
        viewModel.togglePlayed()

        // 验证乐观更新（立即生效）
        val optimisticState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(optimisticState.item.userData?.played ?: false)

        // 等待 API 完成
        advanceUntilIdle()

        // 验证最终状态保持
        val finalState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(finalState.item.userData?.played ?: false)
    }

    @Test
    fun togglePlayed_onSeries_refetchesSeasonEpisodesAndRecomputesTarget() = runTest(testDispatcher) {
        val firstEpisodeStreams = CompletableDeferred<PlaybackInfo>()
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val season1 = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val firstEpisodes = listOf(
            BaseItem(id = "ep-1", name = "E1", type = "Episode", parentIndexNumber = 1, indexNumber = 1),
            BaseItem(
                id = "ep-2",
                name = "E2",
                type = "Episode",
                parentIndexNumber = 1,
                indexNumber = 2,
                userData = UserItemData(playbackPositionTicks = 500L),
            ),
        )
        val repository = DetailFakeEmbyRepository(
            item = series,
            seasons = listOf(season1),
            episodesBySeasonId = mapOf("season-1" to firstEpisodes),
            playbackInfoByItemId = mapOf(
                "ep-2" to PlaybackInfo(listOf(MediaSource(id = "source-ep-2", mediaStreams = listOf(
                    MediaStream(index = 1, type = "Audio", isDefault = true),
                    MediaStream(index = 2, type = "Subtitle"),
                )))),
            ),
            playbackInfoResultByItemId = mapOf("ep-1" to firstEpisodeStreams),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()
        val initial = viewModel.uiState.value as DetailUiState.Success
        assertEquals(1, repository.getShowEpisodesCallCount)
        // 初始播放入口 = 有进度的 E2
        assertEquals("ep-2", initial.playbackTarget?.id)
        assertEquals("source-ep-2", initial.selectedMediaSourceId)
        viewModel.selectSubtitleIndex(2)

        // 服务端级联后的真值：整剧已看、进度清零
        repository.episodesBySeasonIdOverride = mapOf(
            "season-1" to firstEpisodes.map { it.copy(userData = UserItemData(played = true)) },
        )
        viewModel.togglePlayed()
        runCurrent()

        val waitingForStreams = viewModel.uiState.value as DetailUiState.Success
        assertEquals("ep-1", waitingForStreams.playbackTarget?.id)
        assertTrue(waitingForStreams.mediaSources.isEmpty())
        assertNull(waitingForStreams.selectedMediaSourceId)
        assertNull(waitingForStreams.selectedAudioIndex)
        assertNull(waitingForStreams.selectedSubtitleIndex)
        assertTrue(waitingForStreams.streamsLoading)
        firstEpisodeStreams.complete(PlaybackInfo(listOf(MediaSource(id = "source-ep-1"))))
        advanceUntilIdle()

        val afterToggle = viewModel.uiState.value as DetailUiState.Success
        assertTrue(afterToggle.item.userData?.played ?: false)
        // 单集列表必须级联重拉（否则角标/进度要等下次重进才更新）
        assertEquals(2, repository.getShowEpisodesCallCount)
        assertTrue(afterToggle.episodes.all { it.userData?.played == true })
        // 播放入口同步重算：无进度集回退当前季第一集（与重进 load 的真值一致）
        assertEquals("ep-1", afterToggle.playbackTarget?.id)
        assertEquals("source-ep-1", afterToggle.selectedMediaSourceId)
        assertEquals(listOf("ep-2", "ep-1"), repository.getPlaybackInfoItemIds)
        assertFalse(afterToggle.streamsLoading)
    }

    @Test
    fun togglePlayed_whenEpisodeRefreshesCompleteOutOfOrder_keepsLatestStateAndCache() = runTest(testDispatcher) {
        val oldEpisodes = CompletableDeferred<ItemsPage<BaseItem>>()
        val newEpisodes = CompletableDeferred<ItemsPage<BaseItem>>()
        val episode = BaseItem(id = "ep-1", name = "E1", type = "Episode")
        val cache = FakeContentCacheStore()
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)),
            episodes = listOf(episode),
            episodeResultsByCall = mapOf(2 to oldEpisodes, 3 to newEpisodes),
        )
        val viewModel = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession), cache)
        viewModel.load("series-1")
        advanceUntilIdle()

        viewModel.togglePlayed()
        runCurrent()
        viewModel.togglePlayed()
        runCurrent()
        newEpisodes.complete(ItemsPage(listOf(episode.copy(userData = UserItemData(played = false))), 1))
        runCurrent()
        oldEpisodes.complete(ItemsPage(listOf(episode.copy(userData = UserItemData(played = true))), 1))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertFalse(state.item.userData?.played ?: true)
        assertFalse(state.episodes.single().userData?.played ?: true)
        val snapshot = cache.get(ContentCacheKeys.detail("series-1"), PersistedDetailSnapshot.serializer())
        assertFalse(snapshot?.episodes?.single()?.userData?.played ?: true)
    }

    @Test
    fun togglePlayed_whenOldStreamsArriveAfterTargetChanges_keepsNewTargetStreams() = runTest(testDispatcher) {
        val oldStreams = CompletableDeferred<PlaybackInfo>()
        val firstEpisode = BaseItem(id = "ep-1", name = "E1", type = "Episode", indexNumber = 1)
        val resumedEpisode = BaseItem(id = "ep-2", name = "E2", type = "Episode", indexNumber = 2,
            userData = UserItemData(playbackPositionTicks = 500L))
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)),
            episodes = listOf(firstEpisode, resumedEpisode),
            playbackInfoResultByItemId = mapOf("ep-2" to oldStreams),
            playbackInfoByItemId = mapOf("ep-1" to PlaybackInfo(listOf(MediaSource(id = "source-ep-1")))),
        )
        val viewModel = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession))
        viewModel.load("series-1")
        runCurrent()
        repository.episodesBySeasonIdOverride = mapOf("season-1" to listOf(firstEpisode, resumedEpisode.copy(userData = UserItemData(played = true))))
        viewModel.togglePlayed()
        runCurrent()
        oldStreams.complete(PlaybackInfo(listOf(MediaSource(id = "source-ep-2"))))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals("ep-1", state.playbackTarget?.id)
        assertEquals("source-ep-1", state.selectedMediaSourceId)
        assertEquals(listOf("source-ep-1"), state.mediaSources.map { it.id })
    }

    @Test
    fun togglePlayed_whenEpisodeRefreshFails_keepsEpisodesAndStreamSelection() = runTest(testDispatcher) {
        val failedEpisodes = CompletableDeferred<ItemsPage<BaseItem>>()
        val episode = BaseItem(id = "ep-1", name = "E1", type = "Episode")
        val source = MediaSource(id = "source-ep-1", mediaStreams = listOf(MediaStream(index = 1, type = "Audio", isDefault = true)))
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)),
            episodes = listOf(episode),
            episodeResultsByCall = mapOf(2 to failedEpisodes),
            playbackInfoByItemId = mapOf("ep-1" to PlaybackInfo(listOf(source))),
        )
        val viewModel = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession))
        viewModel.load("series-1")
        advanceUntilIdle()
        viewModel.togglePlayed()
        runCurrent()
        failedEpisodes.completeExceptionally(IllegalStateException("Episode refresh failed"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertTrue(state.item.userData?.played ?: false)
        assertEquals(listOf(episode), state.episodes)
        assertEquals("source-ep-1", state.selectedMediaSourceId)
        assertEquals(1, state.selectedAudioIndex)
        assertEquals(listOf("ep-1"), repository.getPlaybackInfoItemIds)
    }

    @Test
    fun togglePlayed_whileSeasonIsLoading_refreshesChosenSeasonWithoutReloadingItsStreams() = runTest(testDispatcher) {
        val seasonEpisodes = CompletableDeferred<ItemsPage<BaseItem>>()
        val latestSeasonEpisodes = CompletableDeferred<ItemsPage<BaseItem>>()
        val firstEpisode = BaseItem(id = "ep-1", name = "E1", type = "Episode")
        val latestEpisode = BaseItem(id = "ep-3", name = "E3", type = "Episode")
        val repository = DetailFakeEmbyRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
            seasons = listOf(
                BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
                BaseItem(id = "season-3", name = "Season 3", type = "Season", indexNumber = 3),
            ),
            episodesBySeasonId = mapOf("season-1" to listOf(firstEpisode)),
            episodeResultsByCall = mapOf(2 to seasonEpisodes, 3 to latestSeasonEpisodes),
            playbackInfoByItemId = mapOf(
                "ep-1" to PlaybackInfo(listOf(MediaSource(id = "source-ep-1"))),
                "ep-3" to PlaybackInfo(listOf(MediaSource(id = "source-ep-3"))),
            ),
        )
        val viewModel = DetailViewModel(repository, FakeSessionRepository(savedSession = testSession))
        viewModel.load("series-1")
        advanceUntilIdle()
        viewModel.loadEpisodes("season-2")
        runCurrent()
        viewModel.togglePlayed()
        runCurrent()
        // 已看级联不能抢回当前仍在加载的用户选季。
        assertEquals(2, repository.getShowEpisodesCallCount)
        viewModel.loadEpisodes("season-3")
        runCurrent()
        // 等待中的旧切季被新切季替换后，级联刷新仍须等待最新选择。
        assertEquals(3, repository.getShowEpisodesCallCount)
        repository.episodesBySeasonIdOverride = mapOf(
            "season-3" to listOf(latestEpisode.copy(userData = UserItemData(played = true))),
        )
        seasonEpisodes.complete(ItemsPage(emptyList(), 0))
        latestSeasonEpisodes.complete(ItemsPage(listOf(latestEpisode), 1))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-3", state.selectedSeasonId)
        assertTrue(state.episodes.single().userData?.played ?: false)
        assertEquals("ep-3", state.playbackTarget?.id)
        assertEquals("source-ep-3", state.selectedMediaSourceId)
        assertEquals(listOf("ep-1", "ep-3"), repository.getPlaybackInfoItemIds)
        assertEquals(4, repository.getShowEpisodesCallCount)
    }

    @Test
    fun toggleFavoriteAndPlayed_whenRequestsCompleteOutOfOrder_keepsBothLatestFields() = runTest(testDispatcher) {
        val favoriteResult = CompletableDeferred<UserItemData>()
        val playedResult = CompletableDeferred<UserItemData>()
        val testItem = BaseItem(
            id = "item-1",
            name = "Test Movie",
            type = "Movie",
            userData = UserItemData(isFavorite = false, played = false)
        )
        val embyRepository = DetailFakeEmbyRepository(
            item = testItem,
            people = emptyList(),
            similar = emptyList(),
            seasons = emptyList(),
            favoriteResult = favoriteResult,
            playedResult = playedResult
        )
        val viewModel = DetailViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("item-1")
        advanceUntilIdle()

        viewModel.toggleFavorite()
        viewModel.togglePlayed()
        advanceUntilIdle()

        val optimisticState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(optimisticState.item.userData?.isFavorite ?: false)
        assertTrue(optimisticState.item.userData?.played ?: false)

        playedResult.complete(UserItemData(isFavorite = false, played = true))
        advanceUntilIdle()
        val afterPlayedState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(afterPlayedState.item.userData?.isFavorite ?: false)
        assertTrue(afterPlayedState.item.userData?.played ?: false)

        favoriteResult.complete(UserItemData(isFavorite = true, played = false))
        advanceUntilIdle()
        val finalState = viewModel.uiState.value as DetailUiState.Success
        assertTrue(finalState.item.userData?.isFavorite ?: false)
        assertTrue(finalState.item.userData?.played ?: false)
    }

    @Test
    fun load_withSeriesItem_zeroProgressResumeEpisodeSelectsTargetAndSeason() = runTest(testDispatcher) {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val season1 = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val season2 = BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2)
        val ep5 = BaseItem(
            id = "ep-5",
            name = "第五集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 5,
            userData = UserItemData(played = true),
        )
        val ep6 = BaseItem(
            id = "ep-6",
            name = "第六集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 6,
            userData = UserItemData(playbackPositionTicks = 0L, played = false),
        )
        val repository = DetailFakeEmbyRepository(
            item = series,
            seasons = listOf(season1, season2),
            resumeItems = listOf(ep6),
            episodesBySeasonId = mapOf("season-1" to listOf(ep5, ep6)),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-1", state.selectedSeasonId)
        assertEquals("ep-6", state.playbackTarget?.id)
        assertTrue(state.isPlaybackTargetResume)
        assertEquals(0, repository.getNextUpCallCount)
        assertEquals("继续播放 S1E6", detailPlayButtonLabel(state.item, state.playbackTarget, state.isPlaybackTargetResume))
        assertEquals("S1E6 · 0:00", detailPlaybackProgressLabel(state.playbackTarget!!, includeZeroProgress = true))
    }

    @Test
    fun load_withSeriesItem_whenResumeEmpty_fallsBackToNextUpAcrossSeasons() = runTest(testDispatcher) {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val season1 = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val season2 = BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2)
        val s2e1 = BaseItem(
            id = "s2-ep-1",
            name = "新篇章",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-2",
            parentIndexNumber = 2,
            indexNumber = 1,
            userData = UserItemData(playbackPositionTicks = 0L, played = false),
        )
        val repository = DetailFakeEmbyRepository(
            item = series,
            seasons = listOf(season1, season2),
            resumeItems = emptyList(),
            nextUpItems = listOf(s2e1),
            episodesBySeasonId = mapOf("season-2" to listOf(s2e1)),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals(1, repository.getNextUpCallCount)
        assertEquals(testSession.userId, repository.lastNextUpQuery["UserId"])
        assertEquals("series-1", repository.lastNextUpQuery["SeriesId"])
        assertEquals("season-2", state.selectedSeasonId)
        assertEquals("s2-ep-1", state.playbackTarget?.id)
        assertTrue(state.isPlaybackTargetResume)
    }

    @Test
    fun load_withSeriesItem_whenResumeAndNextUpEmpty_selectsFirstUnplayedAfterLastPlayed() = runTest(testDispatcher) {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val season1 = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val episodes = (1..6).map { index ->
            BaseItem(
                id = "ep-$index",
                name = "第 $index 集",
                type = "Episode",
                seriesId = "series-1",
                seasonId = "season-1",
                parentIndexNumber = 1,
                indexNumber = index,
                userData = UserItemData(played = index <= 5),
            )
        }
        val repository = DetailFakeEmbyRepository(
            item = series,
            seasons = listOf(season1),
            episodesBySeasonId = mapOf("season-1" to episodes),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals("ep-6", state.playbackTarget?.id)
        assertTrue(state.isPlaybackTargetResume)
    }

    @Test
    fun resolveDetailPlayback_coversUnwatchedAllWatchedSkippedAndStaleResume() {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val ep1 = BaseItem(id = "ep-1", name = "E1", type = "Episode", parentIndexNumber = 1, indexNumber = 1)
        val ep2 = BaseItem(id = "ep-2", name = "E2", type = "Episode", parentIndexNumber = 1, indexNumber = 2)
        val ep3 = BaseItem(id = "ep-3", name = "E3", type = "Episode", parentIndexNumber = 1, indexNumber = 3)

        // 全未看：落到第一集，非续播态
        val unwatched = resolveDetailPlayback(series, listOf(ep1, ep2, ep3))
        assertEquals("ep-1", unwatched.target?.id)
        assertFalse(unwatched.isResume)

        // 全已看：落到第一集，非续播态
        val allWatched = resolveDetailPlayback(
            series,
            listOf(
                ep1.copy(userData = UserItemData(played = true)),
                ep2.copy(userData = UserItemData(played = true)),
            ),
        )
        assertEquals("ep-1", allWatched.target?.id)
        assertFalse(allWatched.isResume)

        // 跳过 E1 只看 E2：续播指向 E2 之后的第一个未看集 E3
        val skipped = resolveDetailPlayback(
            series,
            listOf(ep1, ep2.copy(userData = UserItemData(played = true)), ep3),
        )
        assertEquals("ep-3", skipped.target?.id)
        assertTrue(skipped.isResume)

        // 服务端 resumeEpisode 指向 E2，但当前季最新列表里 E2 已被标记已看：跳过过期 E2 落到 E3
        val staleResume = resolveDetailPlayback(
            series,
            episodes = listOf(
                ep1.copy(userData = UserItemData(played = true)),
                ep2.copy(userData = UserItemData(played = true)),
                ep3,
            ),
            resumeEpisode = ep2,
        )
        assertEquals("ep-3", staleResume.target?.id)
        assertTrue(staleResume.isResume)

        // 当前季存在断点进度集时优先断点集
        val inProgress = resolveDetailPlayback(
            series,
            episodes = listOf(
                ep1.copy(userData = UserItemData(played = true)),
                ep2.copy(userData = UserItemData(playbackPositionTicks = 500L)),
                ep3,
            ),
            resumeEpisode = ep3,
        )
        assertEquals("ep-2", inProgress.target?.id)
        assertTrue(inProgress.isResume)
    }

    @Test
    fun loadEpisodes_switchingSeason_preservesZeroProgressResumeAndGuardsPlaylistSeed() = runTest(testDispatcher) {
        val series = BaseItem(id = "series-1", name = "Series", type = "Series")
        val season1 = BaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1)
        val season2 = BaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2)
        val s1e5 = BaseItem(
            id = "s1-ep-5",
            name = "S1E5",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 5,
            userData = UserItemData(played = true),
        )
        val s1e6 = BaseItem(
            id = "s1-ep-6",
            name = "S1E6",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 6,
            userData = UserItemData(played = false),
        )
        val s2e1 = BaseItem(
            id = "s2-ep-1",
            name = "S2E1",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-2",
            parentIndexNumber = 2,
            indexNumber = 1,
        )
        val s2e2 = BaseItem(
            id = "s2-ep-2",
            name = "S2E2",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-2",
            parentIndexNumber = 2,
            indexNumber = 2,
        )
        val repository = DetailFakeEmbyRepository(
            item = series,
            seasons = listOf(season1, season2),
            resumeItems = listOf(s1e6),
            episodesBySeasonId = mapOf(
                "season-1" to listOf(s1e5, s1e6),
                "season-2" to listOf(s2e1, s2e2),
            ),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("series-1")
        advanceUntilIdle()
        val initial = viewModel.uiState.value as DetailUiState.Success
        assertEquals("s1-ep-6", initial.playbackTarget?.id)
        val initialSeed = buildDetailPlaybackPlaylistSeed(initial)
        assertEquals("season-1", initialSeed?.seasonId)
        assertEquals(listOf("s1-ep-5", "s1-ep-6"), initialSeed?.episodes?.map { it.id })

        // 切去浏览第 2 季：顶部保留全剧续播 S1E6，且不把 S1E6 混进 S2 播放列表种子
        viewModel.loadEpisodes("season-2")
        advanceUntilIdle()
        val afterSwitch = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-2", afterSwitch.selectedSeasonId)
        assertEquals("s1-ep-6", afterSwitch.playbackTarget?.id)
        assertTrue(afterSwitch.isPlaybackTargetResume)
        assertNull(buildDetailPlaybackPlaylistSeed(afterSwitch))
        val clicked = buildDetailPlaybackPlaylistSeed(afterSwitch, s2e2)
        assertEquals(s2e2.id, clicked?.currentItemId)
        assertEquals("season-2", clicked?.seasonId)
        assertEquals(listOf(s2e1, s2e2), clicked?.episodes)

        // 从单集返回后，等后台刷新完成再检查浏览位置。
        viewModel.load("series-1")
        advanceUntilIdle()
        val refreshed = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-2", refreshed.selectedSeasonId)
        assertEquals(listOf(s2e1, s2e2), refreshed.episodes)
        assertEquals("s1-ep-6", refreshed.playbackTarget?.id)
        assertNull(buildDetailPlaybackPlaylistSeed(refreshed))
    }

    @Test
    fun load_withEpisodeItem_loadsSameSeasonEpisodesAndBuildsPlaylistSeed() = runTest(testDispatcher) {
        val ep1 = BaseItem(
            id = "ep-1",
            name = "第一集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            seriesName = "Series One",
            parentIndexNumber = 1,
            indexNumber = 1,
            userData = UserItemData(played = true),
        )
        val ep2 = BaseItem(
            id = "ep-2",
            name = "第二集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            seriesName = "Series One",
            parentIndexNumber = 1,
            indexNumber = 2,
        )
        val ep3 = BaseItem(
            id = "ep-3",
            name = "第三集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            seriesName = "Series One",
            parentIndexNumber = 1,
            indexNumber = 3,
        )
        val repository = DetailFakeEmbyRepository(
            item = ep2,
            episodesBySeasonId = mapOf("season-1" to listOf(ep3, ep1, ep2)),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("ep-2")
        advanceUntilIdle()

        val state = viewModel.uiState.value as DetailUiState.Success
        val userItemFields = repository.lastUserItemQuery["Fields"] as String
        assertTrue(userItemFields.contains("SeasonId"))
        assertEquals("season-1", state.selectedSeasonId)
        assertEquals("season-1", repository.lastEpisodeQuery["SeasonId"])
        assertEquals(testSession.userId, repository.lastEpisodeQuery["UserId"])
        assertEquals(listOf("ep-1", "ep-2", "ep-3"), state.episodes.map { it.id })

        val seed = buildDetailPlaybackPlaylistSeed(state)
        assertEquals("series-1", seed?.seriesId)
        assertEquals("season-1", seed?.seasonId)
        assertEquals("ep-2", seed?.currentItemId)
        assertEquals(listOf("ep-1", "ep-2", "ep-3"), seed?.episodes?.map { it.id })

        // 头图、操作行、选集区
        assertEquals(
            3,
            detailListItemCount(
                item = state.item,
                people = emptyList(),
                similar = emptyList(),
                seasons = null,
                episodes = state.episodes,
            ),
        )
    }

    @Test
    fun toggleFavoriteAndPlayed_onEpisode_syncsCurrentEpisodeInSeasonEpisodesAndRollsBack() = runTest(testDispatcher) {
        val ep1 = BaseItem(
            id = "ep-1",
            name = "E1",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 1,
        )
        val ep2 = BaseItem(
            id = "ep-2",
            name = "E2",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-1",
            parentIndexNumber = 1,
            indexNumber = 2,
            userData = UserItemData(
                isFavorite = false,
                played = false,
                playbackPositionTicks = 300_000_000L,
                playedPercentage = 42.0,
            ),
        )
        val playedDeferred = CompletableDeferred<UserItemData>()
        val repository = DetailFakeEmbyRepository(
            item = ep2,
            episodesBySeasonId = mapOf("season-1" to listOf(ep1, ep2)),
            throwOnSetFavorite = true,
            playedResult = playedDeferred,
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.load("ep-2")
        advanceUntilIdle()
        assertTrue((repository.lastEpisodeQuery["Fields"] as? String)?.contains("SeasonId") == true)

        // 切换已播：乐观更新立即清零残留播放进度并同步到下方同季剧集卡片；失败后完整回滚原进度
        viewModel.togglePlayed()
        val optimisticPlayed = viewModel.uiState.value as DetailUiState.Success
        assertEquals(true, optimisticPlayed.item.userData?.played)
        assertEquals(0L, optimisticPlayed.item.userData?.playbackPositionTicks)
        assertNull(optimisticPlayed.item.userData?.playedPercentage)
        assertEquals(false, optimisticPlayed.isPlaybackTargetResume)
        assertEquals(true, optimisticPlayed.episodes.first { it.id == "ep-2" }.userData?.played)
        assertEquals(0L, optimisticPlayed.episodes.first { it.id == "ep-2" }.userData?.playbackPositionTicks)

        playedDeferred.completeExceptionally(RuntimeException("Set played failed"))
        advanceUntilIdle()
        val rolledBackPlayed = viewModel.uiState.value as DetailUiState.Success
        assertEquals(false, rolledBackPlayed.item.userData?.played)
        assertEquals(300_000_000L, rolledBackPlayed.item.userData?.playbackPositionTicks)
        assertEquals(42.0, rolledBackPlayed.item.userData?.playedPercentage ?: 0.0, 0.001)
        assertEquals(true, rolledBackPlayed.isPlaybackTargetResume)
        assertEquals(300_000_000L, rolledBackPlayed.episodes.first { it.id == "ep-2" }.userData?.playbackPositionTicks)

        // 切换收藏失败：先乐观同步，失败后连同 episodes 一起回滚
        viewModel.toggleFavorite()
        val optimisticFav = viewModel.uiState.value as DetailUiState.Success
        assertEquals(true, optimisticFav.episodes.first { it.id == "ep-2" }.userData?.isFavorite)
        advanceUntilIdle()
        val rolledBackFav = viewModel.uiState.value as DetailUiState.Success
        assertEquals(false, rolledBackFav.episodes.first { it.id == "ep-2" }.userData?.isFavorite)
    }

    @Test
    fun detailLabels_coverEpisodeSectionTitleAndResumeButtonHints() {
        assertEquals(
            "第 2 季 · 剧集",
            episodeSeasonSectionTitle(BaseItem(id = "e", name = "E", type = "Episode", parentIndexNumber = 2)),
        )
        assertEquals(
            "特别篇 · 剧集",
            episodeSeasonSectionTitle(BaseItem(id = "e", name = "E", type = "Episode", parentIndexNumber = 0)),
        )
        assertEquals(
            "剧集",
            episodeSeasonSectionTitle(BaseItem(id = "e", name = "E", type = "Episode", parentIndexNumber = null)),
        )

        val series = BaseItem(id = "s", name = "Show", type = "Series")
        val ep6ZeroWithDuration = BaseItem(
            id = "e6",
            name = "转折点",
            type = "Episode",
            parentIndexNumber = 1,
            indexNumber = 6,
            runTimeTicks = 17_740_000_000L, // 29:34
        )
        val ep6ZeroNoDuration = ep6ZeroWithDuration.copy(runTimeTicks = null)
        val ep6Progress = ep6ZeroWithDuration.copy(userData = UserItemData(playbackPositionTicks = 120_000_000L))

        assertEquals("播放", detailPlayButtonLabel(series, ep6ZeroWithDuration, isPlaybackTargetResume = false))
        assertNull(detailPlaybackProgressLabel(ep6ZeroWithDuration, includeZeroProgress = false))

        assertEquals("继续播放 S1E6", detailPlayButtonLabel(series, ep6ZeroWithDuration, isPlaybackTargetResume = true))
        assertEquals("S1E6 · 0:00 / 29:34", detailPlaybackProgressLabel(ep6ZeroWithDuration, includeZeroProgress = true))
        assertEquals("S1E6 · 0:00", detailPlaybackProgressLabel(ep6ZeroNoDuration, includeZeroProgress = true))

        assertEquals("继续播放 S1E6", detailPlayButtonLabel(series, ep6Progress, isPlaybackTargetResume = true))
        assertEquals("S1E6 · 0:12 / 29:34", detailPlaybackProgressLabel(ep6Progress, includeZeroProgress = true))

        assertEquals("继续播放", detailPlayButtonLabel(ep6Progress, ep6Progress, isPlaybackTargetResume = true))
        assertEquals("播放", detailPlayButtonLabel(ep6ZeroWithDuration, ep6ZeroWithDuration, isPlaybackTargetResume = false))
    }

    @Test
    fun detailMonetColor_fallsBackToThemePrimaryWhenDisabledOrSamplingFails() {
        val themePrimary = Color(0xFF0B64FE)
        val sampledGreen = Color(0xFF2E8B57)

        // 1. 莫奈开启且采样成功 → 使用采样色
        assertEquals(
            sampledGreen,
            resolveDetailAccentColorFallback(enabled = true, sampledColor = sampledGreen, fallbackColor = themePrimary),
        )
        // 2. 莫奈开启但采样失效（无图 / 解码失败 / 黑白纯灰海报）→ 回退应用主题色
        assertEquals(
            themePrimary,
            resolveDetailAccentColorFallback(enabled = true, sampledColor = null, fallbackColor = themePrimary),
        )
        // 3. 莫奈关闭 → 即使有采样色也强制使用应用主题色
        assertEquals(
            themePrimary,
            resolveDetailAccentColorFallback(enabled = false, sampledColor = sampledGreen, fallbackColor = themePrimary),
        )

        // 4. 像素采样失效场景：透明、纯白、纯黑、纯灰、低饱和图全部返回 null（进而回退主题色）
        assertNull(sampleAccentColorArgb(intArrayOf(0x00FF0000, 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF808080.toInt(), 0xFF70757A.toInt())))
        // 5. 有效彩色像素：采样出高饱和度适中明度像素
        val forestGreenArgb = 0xFF2E8B57.toInt()
        assertEquals(
            forestGreenArgb,
            sampleAccentColorArgb(intArrayOf(0xFF808080.toInt(), forestGreenArgb, 0xFF101010.toInt())),
        )

        // 6. 主题色在浅色与深色表面均原样保持，仅极端亮度采样色做可读性修正
        assertEquals(themePrimary, readableAccentOnSurface(themePrimary, Color(0xFFFDFCFF)))
        assertEquals(Color(0xFFADC6FF), readableAccentOnSurface(Color(0xFFADC6FF), Color(0xFF1A1C1E)))
    }

    @Test
    fun filterAndSortSeasonEpisodes_supportsDefaultAscendingDescendingAndInlineSearch() {
        val ep1 = BaseItem(
            id = "e1",
            name = "开学第一天",
            type = "Episode",
            parentIndexNumber = 2,
            indexNumber = 1,
            overview = "约翰与泰迪熊重返高中课堂。",
        )
        val ep2 = BaseItem(
            id = "e2",
            name = "舞会风波",
            type = "Episode",
            parentIndexNumber = 2,
            indexNumber = 2,
            overview = "校园舞会前夕发生的一系列插曲。",
        )
        val ep3 = BaseItem(
            id = "e3",
            name = "毒贩与地下城",
            type = "Episode",
            parentIndexNumber = 2,
            indexNumber = 3,
            overview = "桌面角色扮演游戏之夜失控。",
        )
        val rawEpisodes = listOf(ep3, ep1, ep2)

        // 1. 默认正序（按季/集号升序）
        assertEquals(
            listOf("e1", "e2", "e3"),
            filterAndSortSeasonEpisodes(rawEpisodes, query = "").map { it.id },
        )

        // 2. 倒序（按季/集号降序）
        assertEquals(
            listOf("e3", "e2", "e1"),
            filterAndSortSeasonEpisodes(
                episodes = rawEpisodes,
                query = "",
                sortOrder = EpisodePreviewSortOrder.DESCENDING,
            ).map { it.id },
        )

        // 3. 页内单集搜索：支持标题、集号（S2E3 / E3 / 第3集 / 3）与简介关键词，且受正/倒序控制
        assertEquals(
            listOf("e3"),
            filterAndSortSeasonEpisodes(rawEpisodes, query = "地下城").map { it.id },
        )
        assertEquals(
            listOf("e3"),
            filterAndSortSeasonEpisodes(rawEpisodes, query = "s2e3").map { it.id },
        )
        assertEquals(
            listOf("e2"),
            filterAndSortSeasonEpisodes(rawEpisodes, query = "第2集").map { it.id },
        )
        assertEquals(
            listOf("e3"),
            filterAndSortSeasonEpisodes(rawEpisodes, query = "角色扮演").map { it.id },
        )
        assertTrue(filterAndSortSeasonEpisodes(rawEpisodes, query = "不存在的关键词").isEmpty())
    }

    private class DetailFakeEmbyRepository(
        val item: BaseItem? = null,
        val people: List<Person> = emptyList(),
        val similar: List<BaseItem> = emptyList(),
        val seasons: List<BaseItem> = emptyList(),
        val throwOnGetUserItem: Boolean = false,
        val throwOnGetSimilar: Boolean = false,
        val throwOnGetPeople: Boolean = false,
        val throwOnSetFavorite: Boolean = false,
        val failGetUserItemCalls: Int = 0,
        val favoriteResult: CompletableDeferred<UserItemData>? = null,
        val playedResult: CompletableDeferred<UserItemData>? = null,
        // 切换 item 测试用：getUserItem 在返回前挂起在此 deferred 上，控制时序观察 Loading 中间态
        val getUserItemGate: CompletableDeferred<Unit>? = null,
        val initialShowEpisodesGate: CompletableDeferred<Unit>? = null,
        val getShowEpisodesGateBySeriesId: Map<String, CompletableDeferred<Unit>> = emptyMap(),
        val getShowEpisodesGateBySeasonId: Map<String, CompletableDeferred<Unit>> = emptyMap(),
        // 验证 seasons/resume 并行：两个请求各自挂在自己的 gate 上
        val showSeasonsGate: CompletableDeferred<Unit>? = null,
        val resumeItemsGate: CompletableDeferred<Unit>? = null,
        val episodesBySeasonId: Map<String, List<BaseItem>> = emptyMap(),
        val episodes: List<BaseItem> = emptyList(),
        val resumeItems: List<BaseItem> = emptyList(),
        val nextUpItems: List<BaseItem> = emptyList(),
        val episodeResultsByCall: Map<Int, CompletableDeferred<ItemsPage<BaseItem>>> = emptyMap(),
        val playbackInfoByItemId: Map<String, PlaybackInfo> = emptyMap(),
        val playbackInfoResultByItemId: Map<String, CompletableDeferred<PlaybackInfo>> = emptyMap(),
    ) : FakeEmbyRepository() {

        var getUserItemCallCount = 0
        var setFavoriteCallCount = 0
        var setPlayedCallCount = 0
        val episodeSeriesIds = mutableListOf<String>()
        var getShowEpisodesCallCount = 0
        var getShowSeasonsCallCount = 0
        var getResumeItemsCallCount = 0
        var getNextUpCallCount = 0
        // 模拟"服务端级联后的新真值"：设置后优先于 episodesBySeasonId 返回
        var episodesBySeasonIdOverride: Map<String, List<BaseItem>>? = null
        var lastUserItemQuery: Map<String, Any?> = emptyMap()
        var lastSimilarQuery: Map<String, Any?> = emptyMap()
        var lastSeasonQuery: Map<String, Any?> = emptyMap()
        var lastEpisodeQuery: Map<String, Any?> = emptyMap()
        var lastNextUpQuery: Map<String, Any?> = emptyMap()
        val getPlaybackInfoItemIds = mutableListOf<String>()

        override suspend fun getUserItem(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>
        ): BaseItem? {
            getUserItemCallCount++
            lastUserItemQuery = query
            if (throwOnGetUserItem || getUserItemCallCount <= failGetUserItemCalls) {
                throw RuntimeException("Get user item failed")
            }
            // 仅切换 item（第二次及以后）时挂起，便于观察 Loading 中间态；首次正常完成
            if (getUserItemGate != null && getUserItemCallCount > 1) {
                getUserItemGate.await()
            }
            // 按 itemId 返回对应 id 的 item，便于切换 item 测试区分新旧内容
            return item?.copy(id = itemId)
        }

        override suspend fun getResumeItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): List<BaseItem> {
            getResumeItemsCallCount++
            resumeItemsGate?.await()
            return resumeItems
        }

        override suspend fun getNextUp(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> {
            getNextUpCallCount++
            lastNextUpQuery = query
            return ItemsPage(items = nextUpItems, totalRecordCount = nextUpItems.size)
        }

        override suspend fun getItemPeople(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>
        ): List<Person> {
            if (throwOnGetPeople) {
                throw RuntimeException("HTTP request failed: Items/$itemId/People (status 404)")
            }
            return people
        }

        override suspend fun getSimilarItems(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>
        ): List<BaseItem> {
            lastSimilarQuery = query
            if (throwOnGetSimilar) {
                throw RuntimeException("Similar failed")
            }
            return similar
        }

        override suspend fun getShowSeasons(
            session: EmbySession,
            seriesId: String,
            query: Map<String, Any?>
        ): List<BaseItem> {
            getShowSeasonsCallCount++
            lastSeasonQuery = query
            showSeasonsGate?.await()
            return seasons
        }

        override suspend fun getShowEpisodes(
            session: EmbySession,
            seriesId: String,
            query: Map<String, Any?>
        ): ItemsPage<BaseItem> {
            episodeSeriesIds += seriesId
            getShowEpisodesCallCount++
            lastEpisodeQuery = query
            episodeResultsByCall[getShowEpisodesCallCount]?.let { return it.await() }
            if (getShowEpisodesCallCount == 1) {
                initialShowEpisodesGate?.await()
            }
            getShowEpisodesGateBySeriesId[seriesId]?.await()
            val seasonId = query["SeasonId"] as? String
            if (getShowEpisodesCallCount > 1) {
                getShowEpisodesGateBySeasonId[seasonId]?.await()
            }
            val result = episodesBySeasonIdOverride?.get(seasonId)
                ?: episodesBySeasonId[seasonId]
                ?: episodes
            return ItemsPage(items = result, totalRecordCount = result.size)
        }

        override suspend fun setItemFavoriteState(
            session: EmbySession,
            itemId: String,
            favorite: Boolean
        ): UserItemData {
            setFavoriteCallCount++
            if (throwOnSetFavorite) throw RuntimeException("Set favorite failed")
            favoriteResult?.let { return it.await() }
            return UserItemData(isFavorite = favorite)
        }

        override suspend fun getPlaybackInfo(
            session: EmbySession,
            itemId: String,
            userId: String,
            mediaSourceId: String?,
            audioStreamIndex: Int?,
            subtitleStreamIndex: Int?,
            maxStreamingBitrate: Long?,
            deviceProfile: DeviceProfile?,
            enableDirectPlay: Boolean,
            enableDirectStream: Boolean,
            enableTranscoding: Boolean,
        ): PlaybackInfo {
            getPlaybackInfoItemIds += itemId
            playbackInfoResultByItemId[itemId]?.let { return it.await() }
            return playbackInfoByItemId[itemId] ?: unsupported("getPlaybackInfo")
        }

        override suspend fun setItemPlayedState(
            session: EmbySession,
            itemId: String,
            played: Boolean
        ): UserItemData {
            setPlayedCallCount++
            playedResult?.let { return it.await() }
            return UserItemData(played = played)
        }
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1"
        )
    }
}
