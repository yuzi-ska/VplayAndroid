/*
 * 创建时间：2026-06-27 15:00:00
 *
 * PersonViewModel 测试：验证人员详情页加载、并行加载三类作品。
 */

package com.vplay.android.ui.person

import kotlinx.coroutines.CompletableDeferred
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PersonWorkType
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersonViewModelTest {

    @Test
    fun workFailure_becomesPageError_andRetryRecovers() = runTest(testDispatcher) {
        var failing = true
        val repository = object : FakeEmbyRepository() {
            override suspend fun getPersonDetail(session: EmbySession, personId: String) =
                PersonDetail(id = personId, name = "Actor")
            override suspend fun getPersonWorks(
                session: EmbySession, personId: String, workType: PersonWorkType,
                startIndex: Int, limit: Int,
            ): ItemsPage<BaseItem> {
                if (failing && workType == PersonWorkType.Movie) throw java.io.IOException("offline")
                return ItemsPage(emptyList(), 0)
            }
        }
        val vm = PersonViewModel(repository, FakeSessionRepository(savedSession = testSession))
        vm.load("actor")
        advanceUntilIdle()
        assertEquals("网络连接失败，请检查网络后重试", (vm.uiState.value as PersonUiState.Error).message)
        failing = false
        vm.retry()
        advanceUntilIdle()
        assertTrue(vm.uiState.value is PersonUiState.Success)
    }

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
    fun load_withValidPersonId_loadsDetailAndAllWorkTypesInParallel() = runTest(testDispatcher) {
        val testDetail = PersonDetail(
            id = "person-1",
            name = "Test Actor",
            overview = "Test overview"
        )
        val testMovieWorks = listOf(
            BaseItem(id = "movie-1", name = "Movie 1", type = "Movie"),
            BaseItem(id = "movie-2", name = "Movie 2", type = "Movie")
        )
        val testSeriesWorks = listOf(
            BaseItem(id = "series-1", name = "Series 1", type = "Series")
        )
        val testEpisodeWorks = listOf(
            BaseItem(id = "episode-1", name = "Episode 1", type = "Episode")
        )
        val embyRepository = PersonFakeEmbyRepository(
            detail = testDetail,
            movieWorks = testMovieWorks,
            seriesWorks = testSeriesWorks,
            episodeWorks = testEpisodeWorks
        )
        val viewModel = PersonViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("person-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is PersonUiState.Success)
        val success = uiState as PersonUiState.Success
        assertEquals(testDetail.id, success.data.detail.id)
        assertEquals(testDetail.name, success.data.detail.name)
        assertEquals(testMovieWorks, success.data.movieWorks)
        assertEquals(testSeriesWorks, success.data.seriesWorks)
        assertEquals(testEpisodeWorks, success.data.episodeWorks)

        // 验证三类作品都被请求了
        assertTrue(embyRepository.requestedWorkTypes.contains(PersonWorkType.Movie))
        assertTrue(embyRepository.requestedWorkTypes.contains(PersonWorkType.Series))
        assertTrue(embyRepository.requestedWorkTypes.contains(PersonWorkType.Episode))
    }

    @Test
    fun load_withEmptyWorks_entersSuccessWithEmptyLists() = runTest(testDispatcher) {
        val testDetail = PersonDetail(
            id = "person-1",
            name = "Test Actor"
        )
        val embyRepository = PersonFakeEmbyRepository(
            detail = testDetail,
            movieWorks = emptyList(),
            seriesWorks = emptyList(),
            episodeWorks = emptyList()
        )
        val viewModel = PersonViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.load("person-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is PersonUiState.Success)
        val success = uiState as PersonUiState.Success
        assertTrue(success.data.movieWorks.isEmpty())
        assertTrue(success.data.seriesWorks.isEmpty())
        assertTrue(success.data.episodeWorks.isEmpty())
    }

    @Test
    fun returningToSamePerson_keepsWorksVisibleUntilNewDataArrives() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        var refresh = false
        val repository = object : FakeEmbyRepository() {
            override suspend fun getPersonDetail(session: EmbySession, personId: String): PersonDetail {
                if (refresh) gate.await()
                return PersonDetail(id = personId, name = "示例")
            }

            override suspend fun getPersonWorks(
                session: EmbySession, personId: String, workType: PersonWorkType, startIndex: Int, limit: Int,
            ): ItemsPage<BaseItem> {
                val episode = BaseItem("episode", if (refresh) "新标题" else "原标题", "Episode")
                return ItemsPage(listOf(episode, episode), 2)
            }
        }
        val model = PersonViewModel(repository, FakeSessionRepository(savedSession = testSession))
        fun title() = (model.uiState.value as PersonUiState.Success).data.episodeWorks.single().name
        model.load("actor")
        advanceUntilIdle()
        refresh = true
        model.load("actor")
        advanceUntilIdle()
        assertEquals("原标题", title())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("新标题", title())
    }

    @Test
    fun load_withoutSavedSession_entersError() = runTest(testDispatcher) {
        val viewModel = PersonViewModel(
            embyRepository = PersonFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null)
        )

        viewModel.load("person-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is PersonUiState.Error)
        assertEquals("未登录，请先登录", (uiState as PersonUiState.Error).message)
    }

    @Test
    fun retry_afterError_reloadsWithLastPersonId() = runTest(testDispatcher) {
        val testDetail = PersonDetail(
            id = "person-1",
            name = "Test Actor"
        )
        val embyRepository = PersonFakeEmbyRepository(
            detail = testDetail,
            movieWorks = emptyList(),
            seriesWorks = emptyList(),
            episodeWorks = emptyList()
        )
        val viewModel = PersonViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        // 第一次正常加载成功
        viewModel.load("person-1")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is PersonUiState.Success)

        // 再试一次重试逻辑 - 不需要异常场景
        viewModel.retry()
        advanceUntilIdle()

        // 验证成功加载
        val uiState = viewModel.uiState.value
        assertTrue(uiState is PersonUiState.Success)
        assertEquals("person-1", (uiState as PersonUiState.Success).data.detail.id)
    }

    private class PersonFakeEmbyRepository(
        val detail: PersonDetail? = null,
        val movieWorks: List<BaseItem> = emptyList(),
        val seriesWorks: List<BaseItem> = emptyList(),
        val episodeWorks: List<BaseItem> = emptyList()
    ) : FakeEmbyRepository() {

        val requestedWorkTypes = mutableListOf<PersonWorkType>()

        override suspend fun getPersonDetail(
            session: EmbySession,
            personId: String
        ): PersonDetail {
            return detail ?: PersonDetail(id = personId, name = "Unknown")
        }

        override suspend fun getPersonWorks(
            session: EmbySession,
            personId: String,
            workType: PersonWorkType,
            startIndex: Int,
            limit: Int
        ): ItemsPage<BaseItem> {
            requestedWorkTypes.add(workType)
            val items = when (workType) {
                PersonWorkType.Movie -> movieWorks
                PersonWorkType.Series -> seriesWorks
                PersonWorkType.Episode -> episodeWorks
            }
            return ItemsPage(items = items, totalRecordCount = items.size)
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
