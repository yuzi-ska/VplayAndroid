/*
 * SearchViewModel 测试：本地即时层、防抖单请求、合并去重整表替换、失败 backoff 保留本地结果。
 * delay 由 runTest 虚拟时钟驱动：advanceUntilIdle 前即"防抖窗口内"，天然可断言中间态。
 */

package com.vplay.android.ui.search

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedHomeSnapshot
import com.vplay.android.data.cache.PersistedView
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.search.LibrarySearchItemType
import com.vplay.android.domain.search.SEARCH_REMOTE_BACKOFF_MS
import com.vplay.android.domain.repository.SessionRepository
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private var nowMillis = 1_000_000L

    private fun cacheWithLocalItems(): FakeContentCacheStore {
        val cache = FakeContentCacheStore()
        runTest(testDispatcher) {
            cache.put(
                ContentCacheKeys.HOME_SNAPSHOT,
                PersistedHomeSnapshot(
                    userId = "user-1",
                    serverUrl = testSession.serverUrl,
                    views = listOf(PersistedView(id = "v1", name = "电影")),
                    latestItems = listOf(
                        PersistedBaseItem(id = "local-batman", name = "Batman Begins", type = "Movie"),
                        PersistedBaseItem(id = "local-other", name = "Interstellar", type = "Movie"),
                    ),
                ),
                PersistedHomeSnapshot.serializer(),
            )
        }
        return cache
    }

    private fun createViewModel(
        repository: SearchFakeEmbyRepository,
        cache: FakeContentCacheStore = cacheWithLocalItems(),
    ): SearchViewModel = SearchViewModel(
        embyRepository = repository,
        sessionRepository = FakeSessionRepository(savedSession = testSession),
        contentCache = cache,
        clock = { nowMillis },
    )

    @Test
    fun slowSession_waitsForLoginAndOnlySearchesLatestInput() = runTest(testDispatcher) {
        for (next in listOf("film", "book", "")) {
            val session = CompletableDeferred<EmbySession?>()
            val sessions = object : SessionRepository by FakeSessionRepository() {
                override suspend fun loadSession() = session.await()
            }
            val repo = SearchFakeEmbyRepository()
            val vm = SearchViewModel(repo, sessions)
            vm.onQueryChange("film")
            advanceTimeBy(600)
            assertNull(vm.uiState.value.remoteError)
            if (next != "film") vm.onQueryChange(next)
            session.complete(testSession)
            advanceUntilIdle()
            assertEquals(if (next.isEmpty()) 0 else 1, repo.searchCallCount)
            assertEquals(next.ifEmpty { null }, repo.lastSearchQuery?.get("SearchTerm"))
            assertNull(vm.uiState.value.remoteError)
        }
    }

    @Test
    fun missingSession_doesNotContactServer() = runTest(testDispatcher) {
        val repo = SearchFakeEmbyRepository()
        val vm = SearchViewModel(repo, FakeSessionRepository())
        vm.onQueryChange("film")
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.remoteError)
        assertEquals(0, repo.searchCallCount)
    }

    @Test
    fun onQueryChange_localResultsAppearBeforeRemoteFires() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository(
            remoteItems = listOf(BaseItem(id = "remote-batman", name = "Batman Returns", type = "Movie")),
        )
        val viewModel = createViewModel(repository)

        viewModel.onQueryChange("batman")

        // 防抖窗口内（虚拟时钟未推进）：本地结果已上屏，远程未发出
        assertEquals(0, repository.searchCallCount)
        assertEquals(listOf("local-batman"), viewModel.uiState.value.results.map { it.item.id })

        advanceUntilIdle()

        // 远程返回后合并整表替换：远程 + 本地按打分排序
        assertEquals(1, repository.searchCallCount)
        assertEquals(
            setOf("local-batman", "remote-batman"),
            viewModel.uiState.value.results.map { it.item.id }.toSet(),
        )
    }

    @Test
    fun onQueryChange_rapidTyping_sendsSingleRemoteRequestForLastQuery() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository()
        val viewModel = createViewModel(repository)

        viewModel.onQueryChange("ba")
        advanceTimeBy(300)
        viewModel.onQueryChange("bat")
        advanceTimeBy(300)
        viewModel.onQueryChange("batman")
        advanceTimeBy(499)
        assertEquals(0, repository.searchCallCount)
        advanceTimeBy(2)

        assertEquals(1, repository.searchCallCount)
        assertEquals("batman", repository.lastSearchQuery?.get("SearchTerm"))
    }

    @Test
    fun remoteMerge_dedupesById_remoteFieldsWin() = runTest(testDispatcher) {
        // 本地与远程同 id：远程 Fields 带 People/Overview 更全，合并保留远程版本
        val repository = SearchFakeEmbyRepository(
            remoteItems = listOf(
                BaseItem(
                    id = "local-batman",
                    name = "Batman Begins",
                    type = "Movie",
                    overview = "remote enriched overview about batman",
                ),
            ),
        )
        val viewModel = createViewModel(repository)

        viewModel.onQueryChange("batman")
        advanceUntilIdle()

        val batmanResults = viewModel.uiState.value.results.filter { it.item.id == "local-batman" }
        assertEquals(1, batmanResults.size)
        assertEquals("remote enriched overview about batman", batmanResults.single().item.overview)
    }

    @Test
    fun remoteFailure_keepsLocalResults_showsInlineError_andBacksOff() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository(failSearch = true)
        val viewModel = createViewModel(repository)

        viewModel.onQueryChange("batman")
        advanceUntilIdle()

        // 失败：本地结果保留、行内错误、非整屏 Error
        assertEquals(1, repository.searchCallCount)
        assertEquals(listOf("local-batman"), viewModel.uiState.value.results.map { it.item.id })
        assertNotNull(viewModel.uiState.value.remoteError)

        // backoff 期内重新输入同词：远程被拦截
        viewModel.onQueryChange("batma")
        viewModel.onQueryChange("batman")
        advanceUntilIdle()
        assertEquals(1, repository.searchCallCount)

        // backoff 过期后放行
        nowMillis += SEARCH_REMOTE_BACKOFF_MS + 1
        repository.failSearch = false
        viewModel.onQueryChange("batman ")
        advanceUntilIdle()
        assertEquals(2, repository.searchCallCount)
        assertNull(viewModel.uiState.value.remoteError)
    }

    @Test
    fun retryRemote_clearsBackoffAndRequestsImmediately() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository(failSearch = true)
        val viewModel = createViewModel(repository)
        viewModel.onQueryChange("batman")
        advanceUntilIdle()
        assertEquals(1, repository.searchCallCount)

        // 手动重试无视 backoff（clock 未推进）
        repository.failSearch = false
        viewModel.retryRemote()
        advanceUntilIdle()

        assertEquals(2, repository.searchCallCount)
        assertNull(viewModel.uiState.value.remoteError)
    }

    @Test
    fun clearWhileSearching_cancelsPendingResultsAndStopsLoading() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val repository = SearchFakeEmbyRepository(searchGate = gate)
        val viewModel = createViewModel(repository)
        viewModel.onQueryChange("batman")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isRemoteSearching)
        viewModel.onQueryChange("")
        gate.complete(Unit)
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertEquals("", state.term.raw)
        assertTrue(state.results.isEmpty())
        assertTrue(!state.isRemoteSearching && state.term.tooShort)
    }

    @Test
    fun shortQuery_neverFiresRemote_andClearsResults() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository()
        val viewModel = createViewModel(repository)

        viewModel.onQueryChange("batman")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.results.isNotEmpty())

        viewModel.onQueryChange("b")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.results.isEmpty())
        // 只有第一次有效查询发了远程
        assertEquals(1, repository.searchCallCount)
    }

    @Test
    fun toggleItemType_cannotRemoveLastType_andRefiltersImmediately() = runTest(testDispatcher) {
        val repository = SearchFakeEmbyRepository()
        val viewModel = createViewModel(repository)

        // 默认 Movie+Series：移除 Series 剩 Movie
        viewModel.toggleItemType(LibrarySearchItemType.Series)
        assertEquals(listOf(LibrarySearchItemType.Movie), viewModel.uiState.value.itemTypes)

        // 最后一个类型不可移除
        viewModel.toggleItemType(LibrarySearchItemType.Movie)
        assertEquals(listOf(LibrarySearchItemType.Movie), viewModel.uiState.value.itemTypes)

        // 范围切换是显式动作：有效查询下立即触发远程（不等防抖）
        viewModel.onQueryChange("batman")
        advanceUntilIdle()
        val countAfterQuery = repository.searchCallCount
        nowMillis += 1_000L
        viewModel.toggleItemType(LibrarySearchItemType.Episode)
        advanceUntilIdle()
        assertEquals(countAfterQuery + 1, repository.searchCallCount)
        assertEquals(
            "Movie,Episode",
            repository.lastSearchQuery?.get("IncludeItemTypes"),
        )
    }

    private class SearchFakeEmbyRepository(
        var remoteItems: List<BaseItem> = emptyList(),
        var failSearch: Boolean = false,
        val searchGate: CompletableDeferred<Unit>? = null,
    ) : FakeEmbyRepository() {
        var searchCallCount = 0
            private set
        var lastSearchQuery: Map<String, Any?>? = null
            private set

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> {
            searchCallCount++
            searchGate?.await()
            lastSearchQuery = query
            if (failSearch) {
                throw RuntimeException("Search backend error")
            }
            return ItemsPage(items = remoteItems, totalRecordCount = remoteItems.size)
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
