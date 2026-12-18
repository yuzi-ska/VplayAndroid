/*
 * 创建时间：2026-07-02 17:00:00
 *
 * HomeViewModel 缓存行为测试：验证 stale-while-revalidate 时序——
 * 冷启动先渲染快照（isRefreshing=true）→ 后台拉新 → 整体替换并写回；失败保留快照。
 * 用 CompletableDeferred 门控网络调用，断言真实中间态而非只看最终态。
 */

package com.vplay.android.ui.home

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedHomeSnapshot
import com.vplay.android.data.cache.PersistedUserItemData
import com.vplay.android.data.cache.PersistedView
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.View
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeHomeSourceSettingsStore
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelCacheTest {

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
    fun load_withCachedSnapshot_showsCachedThenReplacesWithFresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.HOME_SNAPSHOT, cachedSnapshot(), PersistedHomeSnapshot.serializer())
        val repository = GatedHomeFakeRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            latestItems = listOf(BaseItem(id = "fresh-latest", name = "Fresh Latest", type = "Movie")),
        )
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()

        // 网络被门控挂起：此刻页面必须已渲染缓存旧内容并处于刷新态
        val intermediate = viewModel.uiState.value
        assertTrue(intermediate is HomeUiState.Success)
        val intermediateSuccess = intermediate as HomeUiState.Success
        assertTrue(intermediateSuccess.isRefreshing)
        assertEquals(listOf("cached-latest"), intermediateSuccess.data.latestItems.map { it.id })
        assertEquals(listOf("cached-view"), intermediateSuccess.data.views.map { it.id })
        assertEquals(listOf("cached-resume", "cached-next-up"), intermediateSuccess.data.continueWatching.map { it.id })
        // 缓存分区恢复为 Loaded，冷启动直接可见
        assertEquals(
            LatestByViewState.Loaded(listOf(BaseItem(id = "cached-preview", name = "Cached Preview"))),
            intermediateSuccess.data.latestByView["cached-view"],
        )

        repository.gate.complete(Unit)

        // 新数据完整取回后一次性替换，刷新态复位
        val final = viewModel.uiState.value as HomeUiState.Success
        assertEquals(false, final.isRefreshing)
        assertEquals(listOf("fresh-latest"), final.data.latestItems.map { it.id })
        assertEquals(listOf("view-m"), final.data.views.map { it.id })
        // 快照写回：下次冷启动用的是新数据
        val persisted = cache.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer())
        assertEquals(listOf("fresh-latest"), persisted!!.latestItems.map { it.id })
        assertEquals(listOf("view-m"), persisted.views.map { it.id })
    }

    @Test
    fun load_withCachedSnapshot_refetchesViewsInsteadOfTrustingCache() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.HOME_SNAPSHOT, cachedSnapshot(), PersistedHomeSnapshot.serializer())
        val serverViews = listOf(
            View(id = "cached-view", name = "旧库", collectionType = "movies"),
            View(id = "brand-new-view", name = "新库", collectionType = "tvshows"),
        )
        val repository = GatedHomeFakeRepository(views = serverViews)
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()
        repository.gate.complete(Unit)

        // 缓存 views 视为可能过期：必须重拉，且新库分区补 Idle 以便懒加载触发
        assertEquals(1, repository.getUserViewsCallCount)
        val final = viewModel.uiState.value as HomeUiState.Success
        assertEquals(listOf("cached-view", "brand-new-view"), final.data.views.map { it.id })
        assertEquals(LatestByViewState.Idle, final.data.latestByView["brand-new-view"])
    }

    @Test
    fun load_withCachedSnapshotAndNetworkFailure_keepsCachedContent() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.HOME_SNAPSHOT, cachedSnapshot(), PersistedHomeSnapshot.serializer())
        val repository = GatedHomeFakeRepository(views = emptyList())
        repository.failViews = true
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()
        repository.gate.complete(Unit)

        // 拉新失败：保留缓存旧内容并停刷新态，不整屏跳 Error；带一次性失败提示
        val state = viewModel.uiState.value
        assertTrue(state is HomeUiState.Success)
        val success = state as HomeUiState.Success
        assertEquals(false, success.isRefreshing)
        assertEquals(listOf("cached-latest"), success.data.latestItems.map { it.id })
        assertEquals(listOf("cached-resume", "cached-next-up"), success.data.continueWatching.map { it.id })
        assertTrue(success.refreshError != null)

        // UI 消费提示后清除，不重复弹出
        viewModel.consumeRefreshError()
        assertEquals(null, (viewModel.uiState.value as HomeUiState.Success).refreshError)
    }

    @Test
    fun load_withoutCache_success_persistsSnapshotForNextLaunch() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val repository = GatedHomeFakeRepository(
            views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            latestItems = listOf(BaseItem(id = "latest-1", name = "Latest", type = "Movie")),
        )
        repository.gate.complete(Unit)
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()

        assertTrue(viewModel.uiState.value is HomeUiState.Success)
        val persisted = cache.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer())
        assertEquals(listOf("latest-1"), persisted!!.latestItems.map { it.id })
        assertEquals(listOf("view-m"), persisted.views.map { it.id })
    }

    @Test
    fun load_withOtherUsersSnapshot_ignoresCacheAndShowsLoading() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        // 登出清缓存与懒加载写入的竞态可能残留他人快照：恢复层必须按 userId 拒绝
        cache.put(
            ContentCacheKeys.HOME_SNAPSHOT,
            cachedSnapshot(userId = "someone-else"),
            PersistedHomeSnapshot.serializer(),
        )
        val repository = GatedHomeFakeRepository(views = emptyList())
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()

        // 他人快照不上屏：门控挂起期间保持 Loading 而非 Success(旧内容)
        assertTrue(viewModel.uiState.value is HomeUiState.Loading)
        repository.gate.complete(Unit)
    }

    @Test
    fun load_withOtherServerSameUserSnapshot_ignoresCacheAndShowsLoading() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.HOME_SNAPSHOT,
            cachedSnapshot(serverUrl = "https://other.emby.example.com"),
            PersistedHomeSnapshot.serializer(),
        )
        val repository = GatedHomeFakeRepository(views = emptyList())
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load()

        assertTrue(viewModel.uiState.value is HomeUiState.Loading)
        repository.gate.complete(Unit)
    }

    @Test
    fun load_withNarrowedLatestMediaFilter_hidesUnselectedRowsFromCachedSnapshot() =
        runTest(testDispatcher) {
            val cache = FakeContentCacheStore()
            cache.put(
                ContentCacheKeys.HOME_SNAPSHOT,
                cachedSnapshot(
                    extraViews = listOf(PersistedView(id = "cached-view-2", name = "旧库二", collectionType = "tvshows")),
                    extraLatestByView = mapOf(
                        "cached-view-2" to listOf(PersistedBaseItem(id = "cached-preview-2", name = "Cached Preview 2")),
                    ),
                ),
                PersistedHomeSnapshot.serializer(),
            )
            val repository = GatedHomeFakeRepository(
                views = listOf(View(id = "view-m", name = "电影", collectionType = "movies")),
            )
            val viewModel = HomeViewModel(
                embyRepository = repository,
                sessionRepository = FakeSessionRepository(savedSession = testSession),
                contentCache = cache,
                settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("cached-view")),
            )

            viewModel.load()

            // 首帧就按当前筛选裁剪：被排除的缓存库不出行也不建分区状态
            val intermediate = viewModel.uiState.value as HomeUiState.Success
            assertTrue(intermediate.isRefreshing)
            assertEquals(listOf("cached-view"), intermediate.data.views.map { it.id })
            assertEquals(setOf("cached-view"), intermediate.data.latestByView.keys)
            // 继续观看不做恢复期裁剪：它没有库归属字段，与精选轮播的缓存口径保持一致
            assertEquals(listOf("cached-resume", "cached-next-up"), intermediate.data.continueWatching.map { it.id })

            repository.gate.complete(Unit)
        }

    @Test
    fun load_withNarrowedLatestMediaFilter_persistsOnlyParticipatingViews() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val repository = GatedHomeFakeRepository(
            views = listOf(
                View(id = "view-m", name = "电影", collectionType = "movies"),
                View(id = "view-s", name = "剧集", collectionType = "tvshows"),
            ),
        )
        repository.gate.complete(Unit)
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
            settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("view-m")),
        )

        viewModel.load()
        // 懒加载一个分区后再写盘：快照只保留参与库的视图与分区
        viewModel.loadLatestForView("view-m")

        val persisted = cache.get(ContentCacheKeys.HOME_SNAPSHOT, PersistedHomeSnapshot.serializer())
        assertEquals(listOf("view-m"), persisted!!.views.map { it.id })
        assertEquals(setOf("view-m"), persisted.latestByView.keys)
    }

    @Test
    fun load_withDisjointLatestMediaSelection_skipsOldCacheAndLoadsSelectedLibrary() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.HOME_SNAPSHOT, cachedSnapshot(), PersistedHomeSnapshot.serializer())
        val repository = GatedHomeFakeRepository(
            views = listOf(View(id = "view-b", name = "新选择", collectionType = "movies")),
        )
        val viewModel = HomeViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
            settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("view-b")),
        )

        viewModel.load()

        // 新选择与旧快照无交集时，等待服务器返回所选媒体库。
        assertEquals(HomeUiState.Loading, viewModel.uiState.value)
        repository.gate.complete(Unit)
        val data = (viewModel.uiState.value as HomeUiState.Success).data
        assertEquals(listOf("view-b"), data.views.map { it.id })
        assertEquals(setOf("view-b"), data.latestByView.keys)
    }

    @Test
    fun load_withDisjointLatestMediaSelectionAndNetworkFailure_doesNotRestoreExcludedLibrary() =
        runTest(testDispatcher) {
            val cache = FakeContentCacheStore()
            cache.put(ContentCacheKeys.HOME_SNAPSHOT, cachedSnapshot(), PersistedHomeSnapshot.serializer())
            val repository = GatedHomeFakeRepository(views = emptyList()).apply { failViews = true }
            val viewModel = HomeViewModel(
                embyRepository = repository,
                sessionRepository = FakeSessionRepository(savedSession = testSession),
                contentCache = cache,
                settingsStore = FakeHomeSourceSettingsStore(latestMedia = listOf("view-b")),
            )

            viewModel.load()
            repository.gate.complete(Unit)

            assertTrue(viewModel.uiState.value is HomeUiState.Error)
        }

    private fun cachedSnapshot(
        userId: String = "user-1",
        serverUrl: String = testSession.serverUrl,
        extraViews: List<PersistedView> = emptyList(),
        extraLatestByView: Map<String, List<PersistedBaseItem>> = emptyMap(),
    ): PersistedHomeSnapshot = PersistedHomeSnapshot(
        userId = userId,
        serverUrl = serverUrl,
        views = listOf(PersistedView(id = "cached-view", name = "旧库", collectionType = "movies")) + extraViews,
        continueWatching = listOf(
            PersistedBaseItem(
                id = "cached-resume",
                name = "Cached Resume",
                userData = PersistedUserItemData(playbackPositionTicks = 100L),
            ),
            PersistedBaseItem(
                id = "cached-next-up",
                name = "Cached Next Up",
                userData = PersistedUserItemData(playbackPositionTicks = 0L),
            ),
        ),
        latestItems = listOf(PersistedBaseItem(id = "cached-latest", name = "Cached Latest")),
        featuredItems = emptyList(),
        latestByView = mapOf(
            "cached-view" to listOf(PersistedBaseItem(id = "cached-preview", name = "Cached Preview")),
        ) + extraLatestByView,
    )

    /** getUserViews 前挂起 gate：load() 在缓存上屏后、网络返回前可被断言中间态 */
    private class GatedHomeFakeRepository(
        var views: List<View>,
        var latestItems: List<BaseItem> = emptyList(),
    ) : FakeEmbyRepository() {
        val gate = CompletableDeferred<Unit>()
        var failViews = false
        var getUserViewsCallCount = 0
            private set

        override suspend fun getUserViews(session: EmbySession): List<View> {
            gate.await()
            getUserViewsCallCount++
            if (failViews) {
                throw RuntimeException("Network error")
            }
            return views
        }

        override suspend fun getResumeItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): List<BaseItem> = emptyList()

        override suspend fun getNextUp(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> = ItemsPage(items = emptyList(), totalRecordCount = 0)

        override suspend fun getLatestItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): List<BaseItem> {
            val parentId = query["ParentId"] as? String
            return if (parentId == null) latestItems else emptyList()
        }

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> = ItemsPage(items = emptyList(), totalRecordCount = 0)
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
        )
    }
}
