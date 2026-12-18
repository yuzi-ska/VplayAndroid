/*
 * 创建时间：2026-07-02 17:10:00
 *
 * LibraryViewModel 缓存行为测试：根页库列表快照、库内第一页快照的 SWR 时序与失败保留。
 */

package com.vplay.android.ui.library

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedLibraryPage
import com.vplay.android.data.cache.PersistedLibraryViews
import com.vplay.android.data.cache.PersistedView
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.View
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class LibraryViewModelCacheTest {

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
    fun load_withCachedViews_showsCachedThenReplacesWithFresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.LIBRARY_VIEWS,
            PersistedLibraryViews(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                views = listOf(PersistedView(id = "cached-view", name = "旧库", collectionType = "movies")),
            ),
            PersistedLibraryViews.serializer(),
        )
        val repository = GatedLibraryFakeRepository(
            views = listOf(View(id = "fresh-view", name = "新库", collectionType = "movies")),
        )
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        // init 已触发 load；网络挂起时缓存库列表已上屏
        val intermediate = viewModel.uiState.value
        assertTrue(intermediate is LibraryUiState.Success)
        val intermediateSuccess = intermediate as LibraryUiState.Success
        assertTrue(intermediateSuccess.isRefreshing)
        assertEquals(listOf("cached-view"), intermediateSuccess.views.map { it.id })

        repository.viewsGate.complete(Unit)

        val final = viewModel.uiState.value as LibraryUiState.Success
        assertFalse(final.isRefreshing)
        assertEquals(listOf("fresh-view"), final.views.map { it.id })
        // 快照写回
        val persisted = cache.get(ContentCacheKeys.LIBRARY_VIEWS, PersistedLibraryViews.serializer())
        assertEquals(listOf("fresh-view"), persisted!!.views.map { it.id })
    }

    @Test
    fun load_withCachedViewsAndNetworkFailure_keepsCachedViews() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.LIBRARY_VIEWS,
            PersistedLibraryViews(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                views = listOf(PersistedView(id = "cached-view", name = "旧库", collectionType = "tvshows")),
            ),
            PersistedLibraryViews.serializer(),
        )
        val repository = GatedLibraryFakeRepository(views = emptyList())
        repository.failViews = true
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        repository.viewsGate.complete(Unit)

        val state = viewModel.uiState.value
        assertTrue(state is LibraryUiState.Success)
        val success = state as LibraryUiState.Success
        assertFalse(success.isRefreshing)
        assertEquals(listOf("cached-view"), success.views.map { it.id })
        // 失败必须有一次性提示，不能静默
        assertTrue(success.refreshError != null)
    }

    @Test
    fun load_pendingViewIdMissingFromCache_isAppliedAfterFreshViewsArrive() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.LIBRARY_VIEWS,
            PersistedLibraryViews(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                views = listOf(PersistedView(id = "old-view", name = "旧库", collectionType = "movies")),
            ),
            PersistedLibraryViews.serializer(),
        )
        // 服务器新增了 new-view：深链目标不在旧快照里
        val repository = GatedLibraryFakeRepository(
            views = listOf(
                View(id = "old-view", name = "旧库", collectionType = "movies"),
                View(id = "new-view", name = "新库", collectionType = "tvshows"),
            ),
        )
        repository.itemsGate.complete(Unit)
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )
        viewModel.applyExternalViewId("new-view")

        // 缓存态不含目标库：pendingViewId 必须保留，不被提前消费吞掉
        val cachedState = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(null, cachedState.selectedView)

        repository.viewsGate.complete(Unit)

        // fresh views 到达后深链生效
        val final = viewModel.uiState.value as LibraryUiState.Success
        assertEquals("new-view", final.selectedView?.id)
    }

    @Test
    fun load_freshViewsArrival_doesNotClearInFlightItemsRefresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.LIBRARY_VIEWS,
            PersistedLibraryViews(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                views = listOf(PersistedView(id = "view-m", name = "电影", collectionType = "movies")),
            ),
            PersistedLibraryViews.serializer(),
        )
        cache.put(
            ContentCacheKeys.libraryItems("view-m"),
            PersistedLibraryPage(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                items = listOf(PersistedBaseItem(id = "cached-item", name = "Cached", type = "Movie")),
                totalRecordCount = 40,
                nextStartIndex = 30,
            ),
            PersistedLibraryPage.serializer(),
        )
        val repository = GatedLibraryFakeRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
        )
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )
        // 深链进库：缓存页上屏，第一页替换在飞（itemsGate 挂起）
        viewModel.applyExternalViewId("view-m")
        assertTrue((viewModel.uiState.value as LibraryUiState.Success).isRefreshing)

        // 根 views 拉新完成：不得越权复位库内页的刷新态（否则翻页守卫被提前打开）
        repository.viewsGate.complete(Unit)
        val afterViews = viewModel.uiState.value as LibraryUiState.Success
        assertEquals("view-m", afterViews.selectedView?.id)
        assertTrue(afterViews.isRefreshing)

        // 第一页替换完成后刷新态才复位
        repository.itemsGate.complete(Unit)
        assertFalse((viewModel.uiState.value as LibraryUiState.Success).isRefreshing)
    }

    @Test
    fun load_selectedCachedLibraryRemovedByDisplayFilter_returnsToRoot() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.LIBRARY_VIEWS,
            PersistedLibraryViews(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                views = listOf(PersistedView(id = "view-m", name = "电影", collectionType = "movies")),
            ),
            PersistedLibraryViews.serializer(),
        )
        val repository = GatedLibraryFakeRepository(
            views = listOf(View(id = "view-music", name = "音乐", collectionType = "music")),
        )
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.applyExternalViewId("view-m")
        assertEquals("view-m", (viewModel.uiState.value as LibraryUiState.Success).selectedView?.id)

        repository.viewsGate.complete(Unit)

        val final = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(emptyList<View>(), final.views)
        assertEquals(null, final.selectedView)
        assertEquals(emptyList<BaseItem>(), final.items)
        assertFalse(final.isRefreshing)
    }

    @Test
    fun selectView_withCachedFirstPage_showsCachedThenReplacesWithFresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.libraryItems("view-m"),
            PersistedLibraryPage(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                items = listOf(PersistedBaseItem(id = "cached-item", name = "Cached Movie", type = "Movie")),
                totalRecordCount = 40,
                nextStartIndex = 30,
            ),
            PersistedLibraryPage.serializer(),
        )
        val repository = GatedLibraryFakeRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            libraryItems = listOf(BaseItem(id = "fresh-item", name = "Fresh Movie", type = "Movie")),
        )
        repository.viewsGate.complete(Unit)
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.selectView("view-m")

        // 网络挂起：库内页先显示缓存第一页，处于刷新态而非骨架
        val intermediate = viewModel.uiState.value as LibraryUiState.Success
        assertTrue(intermediate.isRefreshing)
        assertFalse(intermediate.isItemsLoading)
        assertEquals(listOf("cached-item"), intermediate.items.map { it.id })
        assertEquals(40, intermediate.totalRecordCount)

        repository.itemsGate.complete(Unit)

        val final = viewModel.uiState.value as LibraryUiState.Success
        assertFalse(final.isRefreshing)
        assertEquals(listOf("fresh-item"), final.items.map { it.id })
        // 第一页快照写回
        val persisted = cache.get(ContentCacheKeys.libraryItems("view-m"), PersistedLibraryPage.serializer())
        assertEquals(listOf("fresh-item"), persisted!!.items.map { it.id })
    }

    @Test
    fun loadMoreItems_appendPage_doesNotOverwriteFirstPageSnapshot() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val firstPage = (1..LIBRARY_PAGE_SIZE).map { index ->
            BaseItem(id = "item-$index", name = "Movie $index", type = "Movie")
        }
        val repository = GatedLibraryFakeRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            libraryItems = firstPage,
            totalRecordCount = LIBRARY_PAGE_SIZE + 5,
        )
        repository.viewsGate.complete(Unit)
        repository.itemsGate.complete(Unit)
        val viewModel = LibraryViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.selectView("view-m")
        val putCountAfterFirstPage = cache.putCount
        assertTrue(putCountAfterFirstPage > 0)

        repository.libraryItems = listOf(BaseItem(id = "page2-item", name = "Page2", type = "Movie"))
        viewModel.loadMoreItems()

        // 翻页只进内存，不覆盖第一页快照
        assertEquals(putCountAfterFirstPage, cache.putCount)
        val persisted = cache.get(ContentCacheKeys.libraryItems("view-m"), PersistedLibraryPage.serializer())
        assertEquals(LIBRARY_PAGE_SIZE, persisted!!.items.size)
        // 内存态已追加
        val state = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LIBRARY_PAGE_SIZE + 1, state.items.size)
    }


    /** views 与 items 分别门控，可独立断言两级 SWR 中间态 */
    private class GatedLibraryFakeRepository(
        var views: List<View>,
        var libraryItems: List<BaseItem> = emptyList(),
        var totalRecordCount: Int = -1,
    ) : FakeEmbyRepository() {
        val viewsGate = CompletableDeferred<Unit>()
        val itemsGate = CompletableDeferred<Unit>()
        var failViews = false

        override suspend fun getUserViews(session: EmbySession): List<View> {
            viewsGate.await()
            if (failViews) {
                throw RuntimeException("Network error")
            }
            return views
        }

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> {
            itemsGate.await()
            val total = if (totalRecordCount >= 0) totalRecordCount else libraryItems.size
            return ItemsPage(items = libraryItems, totalRecordCount = total)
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
