/*
 * 创建时间：2026-06-27 15:00:00
 *
 * FavoritesViewModel 测试：验证收藏页分页加载、收藏切换的乐观更新。
 */

package com.vplay.android.ui.favorites

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesViewModelTest {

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
    fun load_withSavedSession_queriesFirstFavoritePageWithCorrectParams() = runTest(testDispatcher) {
        val testItems = listOf(
            BaseItem(id = "movie-1", name = "Favorite Movie 1", type = "Movie"),
            BaseItem(id = "series-1", name = "Favorite Series 1", type = "Series")
        )
        val embyRepository = FavoritesFakeEmbyRepository(
            items = testItems
        )
        val viewModel = FavoritesViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is FavoritesUiState.Success)
        assertEquals(testItems, (uiState as FavoritesUiState.Success).items)
        // 分页请求：首屏只取第一页，不是一次拉全量
        assertEquals(0, embyRepository.lastQuery["StartIndex"])
        assertEquals(FAVORITES_PAGE_SIZE, embyRepository.lastQuery["Limit"])
        assertEquals("true", embyRepository.lastQuery["Recursive"])
        assertEquals("Movie,Series,Episode", embyRepository.lastQuery["IncludeItemTypes"])
        assertEquals("IsFavorite", embyRepository.lastQuery["Filters"])
        assertEquals("SortName", embyRepository.lastQuery["SortBy"])
        assertEquals("Ascending", embyRepository.lastQuery["SortOrder"])
        assertEquals("true", embyRepository.lastQuery["EnableUserData"])
        assertTrue(!(embyRepository.lastQuery["Fields"] as String).contains("DateCreated"))
        // 单集分组依赖：SeriesId/季集号必须显式请求（服务端默认可能不返回）
        val fields = embyRepository.lastQuery["Fields"] as String
        assertTrue(fields.contains("SeriesId"))
        assertTrue(fields.contains("ParentIndexNumber"))
        assertTrue(fields.contains("IndexNumber"))
    }

    @Test
    fun load_whenTotalExceedsPage_reportsHasMore() = runTest(testDispatcher) {
        val all = favoriteItems(250)
        val repository = FavoritesFakeEmbyRepository(items = all)
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()

        val state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(FAVORITES_PAGE_SIZE, state.items.size)
        assertTrue(state.hasMore)
        assertFalse(state.isLoadingMore)
    }

    @Test
    fun loadMore_requestsNextPageByStartIndexAndAppends() = runTest(testDispatcher) {
        val all = favoriteItems(250)
        val repository = FavoritesFakeEmbyRepository(items = all)
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        advanceUntilIdle()

        viewModel.loadMore()
        advanceUntilIdle()

        var state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(200, state.items.size)
        assertEquals(FAVORITES_PAGE_SIZE, repository.lastQuery["StartIndex"])
        assertEquals(FAVORITES_PAGE_SIZE, repository.lastQuery["Limit"])
        assertTrue(state.hasMore)
        assertFalse(state.isLoadingMore)

        viewModel.loadMore()
        advanceUntilIdle()

        state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(250, state.items.size)
        assertFalse(state.hasMore)
        assertEquals(all.map { it.id }, state.items.map { it.id })
        assertEquals(3, repository.getUserItemsCallCount)

        // 无更多时再触底不得继续请求
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(3, repository.getUserItemsCallCount)
    }

    @Test
    fun loadMore_whileRequestInFlight_isIdempotent() = runTest(testDispatcher) {
        val all = favoriteItems(250)
        val repository = FavoritesFakeEmbyRepository(items = all)
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        advanceUntilIdle()

        repository.pageGate = CompletableDeferred()
        viewModel.loadMore()
        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals(2, repository.getUserItemsCallCount)
        assertTrue((viewModel.uiState.value as FavoritesUiState.Success).isLoadingMore)

        repository.pageGate?.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(200, state.items.size)
        assertFalse(state.isLoadingMore)
    }

    @Test
    fun load_whenTotalFitsInOnePage_hasNoMoreAndLoadMoreDoesNothing() = runTest(testDispatcher) {
        val repository = FavoritesFakeEmbyRepository(items = favoriteItems(40))
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        advanceUntilIdle()

        assertFalse((viewModel.uiState.value as FavoritesUiState.Success).hasMore)

        viewModel.loadMore()
        advanceUntilIdle()

        assertEquals(1, repository.getUserItemsCallCount)
    }

    @Test
    fun load_afterLoadMore_resetsToFirstPage() = runTest(testDispatcher) {
        val repository = FavoritesFakeEmbyRepository(items = favoriteItems(250))
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        advanceUntilIdle()
        viewModel.loadMore()
        advanceUntilIdle()
        assertEquals(200, (viewModel.uiState.value as FavoritesUiState.Success).items.size)

        viewModel.load()
        advanceUntilIdle()

        val state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(FAVORITES_PAGE_SIZE, state.items.size)
        assertEquals(0, repository.lastQuery["StartIndex"])
        assertTrue(state.hasMore)
    }

    @Test
    fun refreshFromBottomTab_doesNotDuplicateInitialRequest() = runTest(testDispatcher) {
        val embyRepository = FavoritesFakeEmbyRepository(
            items = listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie")),
        )
        val viewModel = FavoritesViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.refreshFromBottomTab()
        viewModel.refreshFromBottomTab()
        advanceUntilIdle()
        assertEquals(1, embyRepository.getUserItemsCallCount)

        viewModel.refreshFromBottomTab()
        advanceUntilIdle()

        assertEquals(2, embyRepository.getUserItemsCallCount)
    }

    @Test
    fun load_withEmptyFavorites_entersSuccessWithEmptyList() = runTest(testDispatcher) {
        val embyRepository = FavoritesFakeEmbyRepository(
            items = emptyList()
        )
        val viewModel = FavoritesViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is FavoritesUiState.Success)
        assertTrue((uiState as FavoritesUiState.Success).items.isEmpty())
    }

    @Test
    fun load_withoutSavedSession_entersError() = runTest(testDispatcher) {
        val viewModel = FavoritesViewModel(
            embyRepository = FavoritesFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null)
        )

        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is FavoritesUiState.Error)
        assertEquals("未登录，请先登录", (uiState as FavoritesUiState.Error).message)
    }

    private fun favoriteItems(count: Int): List<BaseItem> =
        (1..count).map { index -> BaseItem(id = "fav-$index", name = "Favorite $index", type = "Movie") }

    private class FavoritesFakeEmbyRepository(
        val items: List<BaseItem> = emptyList()
    ) : FakeEmbyRepository() {

        var lastQuery: Map<String, Any?> = emptyMap()
            private set
        var getUserItemsCallCount = 0
            private set
        // 挂起第二页及以后的请求，用于验证 loadMore 的在途幂等
        var pageGate: CompletableDeferred<Unit>? = null

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>
        ): ItemsPage<BaseItem> {
            getUserItemsCallCount++
            lastQuery = query
            if (getUserItemsCallCount > 1) {
                pageGate?.await()
            }
            val startIndex = query["StartIndex"] as? Int ?: 0
            val limit = query["Limit"] as? Int ?: items.size
            return ItemsPage(items = items.drop(startIndex).take(limit), totalRecordCount = items.size)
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
