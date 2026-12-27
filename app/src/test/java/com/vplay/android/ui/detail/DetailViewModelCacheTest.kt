/*
 * DetailViewModel 缓存行为测试：快照先行渲染、拉新替换、失败保留、收藏切换同步快照。
 */

package com.vplay.android.ui.detail

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedDetailSnapshot
import com.vplay.android.data.cache.PersistedUserItemData
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.model.UserItemData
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
class DetailViewModelCacheTest {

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
    fun load_withoutSupplementalContent_writesOnlyOneSnapshot() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val repo = GatedDetailFakeRepository(BaseItem(id = "item-1", name = "Film", type = "Movie"))
        val vm = DetailViewModel(repo, FakeSessionRepository(testSession), cache)
        vm.load("item-1")
        repo.gate.complete(Unit)
        assertEquals(1, cache.putCount)
    }

    @Test
    fun load_withCachedSnapshot_showsCachedThenReplacesWithFresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.detail("item-1"), cachedSnapshot(), PersistedDetailSnapshot.serializer())
        val repository = GatedDetailFakeRepository(
            item = BaseItem(id = "item-1", name = "Fresh Name", type = "Movie", overview = "fresh overview"),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("item-1")

        // 网络挂起：详情已用快照渲染，处于刷新态
        val intermediate = viewModel.uiState.value
        assertTrue(intermediate is DetailUiState.Success)
        val intermediateSuccess = intermediate as DetailUiState.Success
        assertTrue(intermediateSuccess.isRefreshing)
        assertEquals("Cached Name", intermediateSuccess.item.name)
        assertEquals(listOf("Cached Actor"), intermediateSuccess.people.map { it.name })

        repository.gate.complete(Unit)

        val final = viewModel.uiState.value as DetailUiState.Success
        assertFalse(final.isRefreshing)
        assertEquals("Fresh Name", final.item.name)
        // 快照写回
        val persisted = cache.get(ContentCacheKeys.detail("item-1"), PersistedDetailSnapshot.serializer())
        assertEquals("Fresh Name", persisted!!.item.name)
        assertTrue(persisted.people.isEmpty() && persisted.similar.isEmpty())
    }

    @Test
    fun load_withCachedSnapshotAndNetworkFailure_keepsCachedContent() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.detail("item-1"), cachedSnapshot(), PersistedDetailSnapshot.serializer())
        val repository = GatedDetailFakeRepository(item = null, failLoad = true)
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("item-1")
        repository.gate.complete(Unit)

        val state = viewModel.uiState.value
        assertTrue(state is DetailUiState.Success)
        val success = state as DetailUiState.Success
        assertFalse(success.isRefreshing)
        assertEquals("Cached Name", success.item.name)
    }

    @Test
    fun load_withCachedDuplicateSeasons_normalizesBeforeFirstRender() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.detail("series-1"),
            PersistedDetailSnapshot(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                item = PersistedBaseItem(id = "series-1", name = "Series", type = "Series"),
                seasons = listOf(
                    PersistedBaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                    PersistedBaseItem(id = "season-1-duplicate", name = "Season 1 duplicate", type = "Season", indexNumber = 1),
                    PersistedBaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
                ),
                selectedSeasonId = "season-1-duplicate",
            ),
            PersistedDetailSnapshot.serializer(),
        )
        val repository = GatedDetailFakeRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("series-1")

        val state = viewModel.uiState.value as DetailUiState.Success
        assertEquals(listOf("season-1", "season-2"), state.seasons?.map { it.id })
        assertEquals("season-1", state.selectedSeasonId)
        repository.gate.complete(Unit)
    }

    @Test
    fun load_withoutCacheAndNetworkFailure_entersError() = runTest(testDispatcher) {
        val repository = GatedDetailFakeRepository(item = null, failLoad = true)
        repository.gate.complete(Unit)
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = FakeContentCacheStore(),
        )

        viewModel.load("item-1")

        assertTrue(viewModel.uiState.value is DetailUiState.Error)
    }

    @Test
    fun toggleFavorite_success_updatesSnapshotUserData() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val repository = GatedDetailFakeRepository(
            item = BaseItem(
                id = "item-1",
                name = "Movie",
                type = "Movie",
                userData = UserItemData(isFavorite = false),
            ),
        )
        repository.gate.complete(Unit)
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )
        viewModel.load("item-1")

        viewModel.toggleFavorite()

        // 收藏成功后快照同步，冷启动不显示过期收藏态
        val persisted = cache.get(ContentCacheKeys.detail("item-1"), PersistedDetailSnapshot.serializer())
        assertEquals(true, persisted!!.item.userData?.isFavorite)
        assertEquals(true, (viewModel.uiState.value as DetailUiState.Success).item.userData?.isFavorite)
    }

    @Test
    fun toggleDuringRefresh_survivesFreshStateReplacement() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.detail("item-1"), cachedSnapshot(), PersistedDetailSnapshot.serializer())
        // 拉新返回的 item 携带 toggle 之前的旧收藏态（请求发出早于用户操作）
        val repository = GatedDetailFakeRepository(
            item = BaseItem(
                id = "item-1",
                name = "Fresh Name",
                type = "Movie",
                userData = UserItemData(isFavorite = false),
            ),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )
        viewModel.load("item-1")

        // 快照先行渲染让页面可交互：刷新窗口内用户切换收藏并已在服务器生效
        viewModel.toggleFavorite()
        assertEquals(true, (viewModel.uiState.value as DetailUiState.Success).item.userData?.isFavorite)

        repository.gate.complete(Unit)

        // 拉新完成：已确认的收藏态不得被拉新前的旧值覆盖，快照同样保留新值
        val final = viewModel.uiState.value as DetailUiState.Success
        assertEquals("Fresh Name", final.item.name)
        assertEquals(true, final.item.userData?.isFavorite)
        val persisted = cache.get(ContentCacheKeys.detail("item-1"), PersistedDetailSnapshot.serializer())
        assertEquals(true, persisted!!.item.userData?.isFavorite)
    }

    @Test
    fun toggleDuringRefresh_survivesRefreshFailure() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.detail("item-1"), cachedSnapshot(), PersistedDetailSnapshot.serializer())
        val repository = GatedDetailFakeRepository(item = null, failLoad = true)
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )
        viewModel.load("item-1")

        viewModel.toggleFavorite()
        repository.gate.complete(Unit)

        // 拉新失败回退用当前 state（含乐观更新），而非 load 开始时捕获的旧快照
        val final = viewModel.uiState.value as DetailUiState.Success
        assertEquals(true, final.item.userData?.isFavorite)
        assertEquals(false, final.isRefreshing)
    }

    @Test
    fun load_withCachedSeriesResumeEpisode_restoresZeroProgressTargetBeforeNetwork() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val s2e1 = PersistedBaseItem(
            id = "s2-ep-1",
            name = "第二季首集",
            type = "Episode",
            seriesId = "series-1",
            seasonId = "season-2",
            parentIndexNumber = 2,
            indexNumber = 1,
            userData = PersistedUserItemData(played = false),
        )
        cache.put(
            ContentCacheKeys.detail("series-1"),
            PersistedDetailSnapshot(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                item = PersistedBaseItem(id = "series-1", name = "Series", type = "Series"),
                seasons = listOf(
                    PersistedBaseItem(id = "season-1", name = "Season 1", type = "Season", indexNumber = 1),
                    PersistedBaseItem(id = "season-2", name = "Season 2", type = "Season", indexNumber = 2),
                ),
                episodes = listOf(s2e1),
                selectedSeasonId = "season-2",
                resumeEpisode = s2e1,
            ),
            PersistedDetailSnapshot.serializer(),
        )
        val repository = GatedDetailFakeRepository(
            item = BaseItem(id = "series-1", name = "Series", type = "Series"),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("series-1")

        val restored = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-2", restored.selectedSeasonId)
        assertEquals("s2-ep-1", restored.playbackTarget?.id)
        assertTrue(restored.isPlaybackTargetResume)
        repository.gate.complete(Unit)
    }

    @Test
    fun load_withCachedEpisodeSnapshot_restoresSeasonEpisodesAndSeasonId() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(
            ContentCacheKeys.detail("ep-2"),
            PersistedDetailSnapshot(
                userId = "user-1",
                serverUrl = testSession.serverUrl,
                item = PersistedBaseItem(
                    id = "ep-2",
                    name = "第二集",
                    type = "Episode",
                    seriesId = "series-1",
                    seasonId = "season-1",
                    parentIndexNumber = 1,
                    indexNumber = 2,
                ),
                episodes = listOf(
                    PersistedBaseItem(id = "ep-1", name = "第一集", type = "Episode", parentIndexNumber = 1, indexNumber = 1),
                    PersistedBaseItem(id = "ep-2", name = "第二集", type = "Episode", parentIndexNumber = 1, indexNumber = 2),
                ),
                selectedSeasonId = "season-1",
                parentSeriesId = "series-1",
                parentSeriesName = "Series",
            ),
            PersistedDetailSnapshot.serializer(),
        )
        val repository = GatedDetailFakeRepository(
            item = BaseItem(
                id = "ep-2",
                name = "第二集",
                type = "Episode",
                seriesId = "series-1",
                seasonId = "season-1",
                parentIndexNumber = 1,
                indexNumber = 2,
            ),
        )
        val viewModel = DetailViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        viewModel.load("ep-2")

        val restored = viewModel.uiState.value as DetailUiState.Success
        assertEquals("season-1", restored.selectedSeasonId)
        assertEquals(listOf("ep-1", "ep-2"), restored.episodes.map { it.id })
        repository.gate.complete(Unit)
    }

    private fun cachedSnapshot(): PersistedDetailSnapshot = PersistedDetailSnapshot(
        userId = "user-1",
        serverUrl = testSession.serverUrl,
        item = PersistedBaseItem(
            id = "item-1",
            name = "Cached Name",
            type = "Movie",
            overview = "cached overview",
            userData = PersistedUserItemData(isFavorite = false),
        ),
        people = listOf(
            com.vplay.android.data.cache.PersistedPerson(id = "p-1", name = "Cached Actor", role = "主演"),
        ),
        similar = listOf(PersistedBaseItem(id = "similar-1", name = "Cached Similar")),
    )

    /** getUserItem 前挂起 gate：load() 在快照上屏后、网络返回前可被断言中间态 */
    private class GatedDetailFakeRepository(
        var item: BaseItem?,
        var failLoad: Boolean = false,
    ) : FakeEmbyRepository() {
        val gate = CompletableDeferred<Unit>()

        override suspend fun getUserItem(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): BaseItem? {
            gate.await()
            if (failLoad) {
                throw RuntimeException("Network error")
            }
            return item
        }

        override suspend fun getItemPeople(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): List<Person> = emptyList()

        override suspend fun getSimilarItems(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): List<BaseItem> = emptyList()

        override suspend fun setItemFavoriteState(
            session: EmbySession,
            itemId: String,
            favorite: Boolean,
        ): UserItemData = UserItemData(isFavorite = favorite, itemId = itemId)
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
        )
    }
}
