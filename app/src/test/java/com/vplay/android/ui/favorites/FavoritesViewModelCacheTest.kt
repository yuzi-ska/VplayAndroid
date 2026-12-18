/*
 * 创建时间：2026-07-02 17:30:00
 *
 * FavoritesViewModel 缓存行为测试：快照先行渲染、拉新替换、失败保留、取消收藏同步快照。
 */

package com.vplay.android.ui.favorites

import com.vplay.android.data.cache.ContentCacheKeys
import com.vplay.android.data.cache.PersistedBaseItem
import com.vplay.android.data.cache.PersistedFavoritesSnapshot
import com.vplay.android.data.cache.PersistedUserItemData
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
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
class FavoritesViewModelCacheTest {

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
    fun init_withCachedSnapshot_showsCachedThenReplacesWithFresh() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.FAVORITES_SNAPSHOT, cachedSnapshot(), PersistedFavoritesSnapshot.serializer())
        val repository = GatedFavoritesFakeRepository(
            items = listOf(favoriteItem("fresh-1")),
        )
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        // init 已触发 load；网络挂起时快照已上屏
        val intermediate = viewModel.uiState.value
        assertTrue(intermediate is FavoritesUiState.Success)
        val intermediateSuccess = intermediate as FavoritesUiState.Success
        assertTrue(intermediateSuccess.isRefreshing)
        assertEquals(listOf("cached-1"), intermediateSuccess.items.map { it.id })

        repository.gate.complete(Unit)

        val final = viewModel.uiState.value as FavoritesUiState.Success
        assertFalse(final.isRefreshing)
        assertEquals(listOf("fresh-1"), final.items.map { it.id })
        // 快照写回
        val persisted = cache.get(ContentCacheKeys.FAVORITES_SNAPSHOT, PersistedFavoritesSnapshot.serializer())
        assertEquals(listOf("fresh-1"), persisted!!.items.map { it.id })
    }

    @Test
    fun load_withCachedSnapshotAndNetworkFailure_keepsCachedContent() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        cache.put(ContentCacheKeys.FAVORITES_SNAPSHOT, cachedSnapshot(), PersistedFavoritesSnapshot.serializer())
        val repository = GatedFavoritesFakeRepository(items = emptyList(), failLoad = true)
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        repository.gate.complete(Unit)

        val state = viewModel.uiState.value
        assertTrue(state is FavoritesUiState.Success)
        val success = state as FavoritesUiState.Success
        assertFalse(success.isRefreshing)
        assertEquals(listOf("cached-1"), success.items.map { it.id })
    }

    @Test
    fun load_persistsOnlyFirstPageSnapshot() = runTest(testDispatcher) {
        val cache = FakeContentCacheStore()
        val all = (1..150).map { favoriteItem("id-$it") }
        val repository = GatedFavoritesFakeRepository(items = all)
        val viewModel = FavoritesViewModel(
            embyRepository = repository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            contentCache = cache,
        )

        repository.gate.complete(Unit)

        val state = viewModel.uiState.value as FavoritesUiState.Success
        assertEquals(FAVORITES_PAGE_SIZE, state.items.size)
        assertTrue(state.hasMore)
        // 只落第一页：整表快照会顶穿内容缓存上限
        val persisted = cache.get(ContentCacheKeys.FAVORITES_SNAPSHOT, PersistedFavoritesSnapshot.serializer())
        assertEquals(FAVORITES_PAGE_SIZE, persisted!!.items.size)
    }

    private fun cachedSnapshot(): PersistedFavoritesSnapshot = PersistedFavoritesSnapshot(
        userId = "user-1",
        serverUrl = testSession.serverUrl,
        items = listOf(
            PersistedBaseItem(
                id = "cached-1",
                name = "Cached Favorite",
                type = "Movie",
                userData = PersistedUserItemData(isFavorite = true),
            ),
        ),
    )

    private fun favoriteItem(id: String): BaseItem = BaseItem(
        id = id,
        name = "Favorite $id",
        type = "Movie",
        userData = UserItemData(isFavorite = true),
    )

    /** getUserItems 前挂起 gate：init/load 在快照上屏后、网络返回前可被断言中间态 */
    private class GatedFavoritesFakeRepository(
        var items: List<BaseItem>,
        var failLoad: Boolean = false,
    ) : FakeEmbyRepository() {
        val gate = CompletableDeferred<Unit>()

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> {
            gate.await()
            if (failLoad) {
                throw RuntimeException("Network error")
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
            userId = "user-1",
        )
    }
}
