/*
 * 创建时间：2026-06-29 00:00:00
 *
 * LibraryViewModel 测试：确认媒体库先展示 View，二次选择后再加载库内内容。
 */

package com.vplay.android.ui.library

import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.librarySortAccountKey
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.View
import com.vplay.android.playback.RandomPlaybackQueueRegistry
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        // 进程内单例：清理随机播放队列，避免跨测试残留
        RandomPlaybackQueueRegistry.clear()
    }

    @Test
    fun load_withSavedSession_loadsViewsOnly() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(view))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is LibraryUiState.Success)
        val success = uiState as LibraryUiState.Success
        assertEquals(listOf(view), success.views)
        assertNull(success.selectedView)
        assertEquals(emptyList<BaseItem>(), success.items)
        assertEquals(0, embyRepository.getUserItemsCallCount)
    }

    @Test
    fun load_filtersOutMusicLibrary() = runTest(testDispatcher) {
        val movies = View(id = "view-m", name = "电影", collectionType = "movies")
        val music = View(id = "view-mu", name = "音乐", collectionType = "music")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(movies, music))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(listOf(movies), success.views)
    }

    @Test
    fun selectView_loadsSecondLevelItemsByParentId() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val movie = BaseItem(id = "movie-1", name = "Movie One", type = "Movie")
        val movieTwo = BaseItem(id = "movie-2", name = "Movie Two", type = "Movie")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(movie, movieTwo))
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is LibraryUiState.Success)
        val success = uiState as LibraryUiState.Success
        assertEquals(view, success.selectedView)
        assertEquals(listOf(movie, movieTwo), success.items)
        assertEquals("view-1", embyRepository.lastUserItemsQuery["ParentId"])
        assertEquals(0, embyRepository.lastUserItemsQuery["StartIndex"])
        assertEquals(LIBRARY_PAGE_SIZE, embyRepository.lastUserItemsQuery["Limit"])
        // movies 库规范化查询：Recursive=true + IncludeItemTypes=Movie，默认按名称升序（SortName + Ascending）
        assertEquals(true, embyRepository.lastUserItemsQuery["Recursive"])
        assertEquals("Movie", embyRepository.lastUserItemsQuery["IncludeItemTypes"])
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, success.sortDirection)
        assertEquals("SortName", embyRepository.lastUserItemsQuery["SortBy"])
        assertEquals("Ascending", embyRepository.lastUserItemsQuery["SortOrder"])
        assertEquals(true, embyRepository.lastUserItemsQuery["EnableUserData"])
        assertEquals(2, success.totalRecordCount)
        assertEquals(2, success.nextStartIndex)
        assertEquals(false, success.hasMoreItems)
    }

    @Test
    fun selectView_whenSameLibraryAlreadyLoaded_doesNotClearItemsOrReload() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val movie = BaseItem(id = "movie-1", name = "Movie One", type = "Movie")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(movie)),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        val callCount = embyRepository.getUserItemsCallCount

        viewModel.selectView("view-1")

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(listOf(movie), success.items)
        assertEquals(false, success.isItemsLoading)
        assertEquals(callCount, embyRepository.getUserItemsCallCount)
    }

    @Test
    fun selectView_whenFirstPageFails_keepsSelectedLibraryShell() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            userItemsException = RuntimeException("items failed"),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(view, success.selectedView)
        assertEquals(emptyList<BaseItem>(), success.items)
        assertEquals(false, success.isItemsLoading)
    }

    @Test
    fun loadMoreItems_appendsNextPage() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..35).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()

        var success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(30, success.items.size)
        assertEquals(30, success.nextStartIndex)
        assertTrue(success.hasMoreItems)

        viewModel.loadMoreItems()
        advanceUntilIdle()

        success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(35, success.items.size)
        assertEquals("movie-35", success.items.last().id)
        assertEquals(30, embyRepository.lastUserItemsQuery["StartIndex"])
        assertEquals(LIBRARY_PAGE_SIZE, embyRepository.lastUserItemsQuery["Limit"])
        assertEquals(false, success.hasMoreItems)
    }

    @Test
    fun loadMoreItems_marksBottomLoadingWithoutFullItemLoading() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..35).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()

        viewModel.loadMoreItems()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(false, success.isItemsLoading)
        assertEquals(true, success.isLoadingMore)
    }

    @Test
    fun loadMoreItems_whenNoMoreItems_doesNotRequestAgain() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..5).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        val callCount = embyRepository.getUserItemsCallCount

        viewModel.loadMoreItems()
        advanceUntilIdle()

        assertEquals(callCount, embyRepository.getUserItemsCallCount)
    }

    @Test
    fun selectViewWhenReady_beforeViewsLoad_selectsAfterLoad() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val movie = BaseItem(id = "movie-1", name = "Movie One", type = "Movie")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(movie)),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        viewModel.selectViewWhenReady("view-1")
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(view, success.selectedView)
        assertEquals(listOf(movie), success.items)
        assertEquals(1, embyRepository.getUserItemsCallCount)
    }

    @Test
    fun selectView_whenSwitchingQuickly_keepsLastSelectionOnly() = runTest(testDispatcher) {
        val viewOne = View(id = "view-1", name = "Movies", collectionType = "movies")
        val viewTwo = View(id = "view-2", name = "TV Shows", collectionType = "tvshows")
        val itemTwo = BaseItem(id = "series-1", name = "Series One", type = "Series")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(viewOne, viewTwo),
            itemsByParentId = mapOf(
                "view-1" to listOf(BaseItem(id = "movie-1", name = "Movie One", type = "Movie")),
                "view-2" to listOf(itemTwo),
            )
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        viewModel.selectView("view-2")
        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is LibraryUiState.Success)
        val success = uiState as LibraryUiState.Success
        assertEquals(viewTwo, success.selectedView)
        assertEquals(listOf(itemTwo), success.items)
        assertEquals("view-2", embyRepository.lastUserItemsQuery["ParentId"])
    }

    @Test
    fun applyExternalViewId_afterBack_doesNotReselectSameRouteEntry() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.applyExternalViewId(view.id, externalRouteKey = "entry-1")
        advanceUntilIdle()
        viewModel.clearSelectedView()
        viewModel.applyExternalViewId(view.id, externalRouteKey = "entry-1")
        advanceUntilIdle()

        assertNull((viewModel.uiState.value as LibraryUiState.Success).selectedView)
    }

    @Test
    fun pendingExternalViewId_isClearedWhenBackHappensBeforeViewsLoad() = runTest(testDispatcher) {
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(
                views = listOf(View(id = "view-1", name = "Movies", collectionType = "movies")),
            ),
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        viewModel.applyExternalViewId("view-1", externalRouteKey = "entry-1")
        viewModel.clearSelectedView()
        advanceUntilIdle()

        assertNull((viewModel.uiState.value as LibraryUiState.Success).selectedView)
    }

    @Test
    fun selectSortMode_recentUsesDateCreatedDescending() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.RECENT)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.RECENT, success.sortMode)
        assertEquals("DateCreated", embyRepository.lastUserItemsQuery["SortBy"])
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_yearUsesProductionYearDescending() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.YEAR, success.sortMode)
        assertEquals("ProductionYear,SortName", embyRepository.lastUserItemsQuery["SortBy"])
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_ratingUsesCommunityRatingDescending() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.RATING)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.RATING, success.sortMode)
        assertEquals("CommunityRating,SortName", embyRepository.lastUserItemsQuery["SortBy"])
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_nameUsesSortNameAscendingByDefault() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        // 先切到最近添加，再切回名称排序：默认按名称升序排序
        viewModel.selectSortMode(LibrarySortMode.RECENT)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.NAME)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, success.sortDirection)
        assertEquals("SortName", embyRepository.lastUserItemsQuery["SortBy"])
        assertEquals("Ascending", embyRepository.lastUserItemsQuery["SortOrder"])
        assertEquals("已按名称升序排序", success.sortChanged)
    }

    @Test
    fun selectSortMode_sameModeTogglesDirection() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        // 首选年份 = 倒序（新片在前）
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
        // 二次点击同模式 = 翻为正序，且带提示
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()

        var success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.YEAR, success.sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, success.sortDirection)
        assertEquals("Ascending", embyRepository.lastUserItemsQuery["SortOrder"])
        assertEquals("年份已切换为升序", success.sortChanged)
        // 三次点击 = 再翻回倒序
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()
        success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortDirection.DESCENDING, success.sortDirection)
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_switchingModeResetsToDefaultDirection() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        // 年份翻到正序后切名称：名称按自己的默认方向（升序）开始
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.NAME)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, success.sortDirection)
        assertEquals("Ascending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_defaultNameTogglesDirectionOnSecondClick() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        // 默认已是名称升序；再次点击名称翻转到倒序
        viewModel.selectSortMode(LibrarySortMode.NAME)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(LibrarySortDirection.DESCENDING, success.sortDirection)
        assertEquals("名称已切换为倒序", success.sortChanged)
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])
        // ALL 已从枚举移除，避免与默认名称升序重复
        assertTrue(LibrarySortMode.entries.none { it.name == "ALL" })
        assertEquals(
            LibrarySortMode.NAME to LibrarySortDirection.ASCENDING,
            LibrarySortMode.fromStored("ALL:DESCENDING"),
        )
    }

    @Test
    fun selectView_restoresPersistedDirection() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val accountKey = librarySortAccountKey(testSession.serverUrl, testSession.userId)
        val settingsStore = FakeSettingsStore(
            initial = mapOf(
                accountKey to mapOf(
                    // 旧格式（无方向后缀）兼容：落默认倒序
                    "view-1" to "YEAR",
                    "view-2" to "NAME:ASCENDING",
                ),
            ),
        )
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(
                view,
                View(id = "view-2", name = "Shows", collectionType = "tvshows"),
            ),
            itemsByParentId = mapOf(
                "view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie")),
                "view-2" to listOf(BaseItem(id = "show-1", name = "Show", type = "Series")),
            ),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        // 旧格式：方向落默认 DESCENDING
        viewModel.selectView(view.id)
        advanceUntilIdle()
        assertEquals(
            LibrarySortDirection.DESCENDING,
            (viewModel.uiState.value as LibraryUiState.Success).sortDirection,
        )
        assertEquals("Descending", embyRepository.lastUserItemsQuery["SortOrder"])

        // 新格式：方向精确恢复
        viewModel.selectView("view-2")
        advanceUntilIdle()
        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, success.sortDirection)
        assertEquals("Ascending", embyRepository.lastUserItemsQuery["SortOrder"])
    }

    @Test
    fun selectSortMode_persistsPerAccountAndView() = runTest(testDispatcher) {
        val view1 = View(id = "view-1", name = "Movies", collectionType = "movies")
        val view2 = View(id = "view-2", name = "Shows", collectionType = "tvshows")
        val items = mapOf(
            "view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie")),
            "view-2" to listOf(BaseItem(id = "show-1", name = "Show", type = "Series")),
        )
        val settingsStore = FakeSettingsStore()
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(views = listOf(view1, view2), itemsByParentId = items),
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        viewModel.selectView(view1.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.YEAR)
        advanceUntilIdle()
        viewModel.selectView(view2.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.RATING)
        advanceUntilIdle()

        // 用真实派生函数生成键，保持测试与生产格式同步；方向随模式一并落盘
        val accountKey = librarySortAccountKey(testSession.serverUrl, testSession.userId)
        assertEquals(
            LibrarySortMode.encodeWithDirection(LibrarySortMode.YEAR, LibrarySortDirection.DESCENDING),
            settingsStore.stored.getValue(accountKey).getValue("view-1"),
        )
        assertEquals(
            LibrarySortMode.encodeWithDirection(LibrarySortMode.RATING, LibrarySortDirection.DESCENDING),
            settingsStore.stored.getValue(accountKey).getValue("view-2"),
        )
    }

    @Test
    fun selectView_restoresPersistedModeForThatView() = runTest(testDispatcher) {
        val view1 = View(id = "view-1", name = "Movies", collectionType = "movies")
        val view2 = View(id = "view-2", name = "Shows", collectionType = "tvshows")
        val items = mapOf(
            "view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie")),
            "view-2" to listOf(BaseItem(id = "show-1", name = "Show", type = "Series")),
        )
        val settingsStore = FakeSettingsStore(
            initial = mapOf(
                librarySortAccountKey(testSession.serverUrl, testSession.userId) to mapOf("view-1" to "YEAR"),
            ),
        )
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(view1, view2), itemsByParentId = items)
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        viewModel.selectView(view1.id)
        advanceUntilIdle()

        assertEquals(LibrarySortMode.YEAR, (viewModel.uiState.value as LibraryUiState.Success).sortMode)
        assertEquals("ProductionYear,SortName", embyRepository.lastUserItemsQuery["SortBy"])

        // 无存储的库恢复默认 NAME 升序，两库互不影响
        viewModel.selectView(view2.id)
        advanceUntilIdle()
        assertEquals(LibrarySortMode.NAME, (viewModel.uiState.value as LibraryUiState.Success).sortMode)
        assertEquals(LibrarySortDirection.ASCENDING, (viewModel.uiState.value as LibraryUiState.Success).sortDirection)
        assertEquals("SortName", embyRepository.lastUserItemsQuery["SortBy"])
    }

    @Test
    fun selectView_sortModeNullDuringRestoreThenSettles() = runTest(testDispatcher) {
        // 磁盘读取挂起期间 sortMode 为 null（不显示上一库的模式、不吞相同模式的点击）
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val gate = CompletableDeferred<Unit>()
        val settingsStore = object : SettingsStore by NoOpSettingsStore {
            var gateOpened = false
            override suspend fun librarySortMode(accountKey: String, viewId: String): String? {
                if (!gateOpened) {
                    gate.await()
                    gateOpened = true
                }
                return "YEAR"
            }
        }
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(
                views = listOf(view),
                itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
            ),
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        runCurrent()

        // 恢复挂起中：sortMode 未定
        assertNull((viewModel.uiState.value as LibraryUiState.Success).sortMode)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(LibrarySortMode.YEAR, (viewModel.uiState.value as LibraryUiState.Success).sortMode)
    }

    @Test
    fun selectView_randomModeNotRestored() = runTest(testDispatcher) {
        // RANDOM 恢复后顺序不可复现（seed 未持久化），落回 ALL
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val settingsStore = FakeSettingsStore(
            initial = mapOf(
                librarySortAccountKey(testSession.serverUrl, testSession.userId) to mapOf("view-1" to "RANDOM"),
            ),
        )
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(
                views = listOf(view),
                itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
            ),
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()

        assertEquals(LibrarySortMode.NAME, (viewModel.uiState.value as LibraryUiState.Success).sortMode)
    }

    @Test
    fun selectView_storedModeForOtherAccountDoesNotLeak() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val settingsStore = FakeSettingsStore(
            initial = mapOf("https://other.example.com::user-9" to mapOf("view-1" to "YEAR")),
        )
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(
                views = listOf(view),
                itemsByParentId = mapOf("view-1" to listOf(BaseItem(id = "movie-1", name = "Movie", type = "Movie"))),
            ),
            sessionRepository = FakeSessionRepository(savedSession = testSession),
            settingsStore = settingsStore,
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()

        assertEquals(LibrarySortMode.NAME, (viewModel.uiState.value as LibraryUiState.Success).sortMode)
    }

    @Test
    fun selectSortMode_random_buildsCandidateIndexThenQueriesByIds() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..40).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        // 清空进入库时的查询记录，只观察随机排序产生的请求
        embyRepository.userItemsQueries.clear()
        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.RANDOM, success.sortMode)
        // 索引查询用轻量参数且不命中 Ids
        val indexQueries = embyRepository.userItemsQueries.filter { it["Ids"] == null }
        assertTrue(indexQueries.isNotEmpty())
        assertEquals(false, indexQueries.first()["EnableImages"])
        assertEquals(false, indexQueries.first()["EnableUserData"])
        // 分页回查命中 Ids 且排序参数被清掉（顺序由本地排列决定）
        val idsQueries = embyRepository.userItemsQueries.filter { it["Ids"] != null }
        assertTrue(idsQueries.isNotEmpty())
        assertNull(idsQueries.first()["SortBy"])
        assertNull(idsQueries.first()["SortOrder"])
        // 第一页按 30 条切片
        assertEquals(30, success.items.size)
        assertEquals(30, success.nextStartIndex)
        assertTrue(success.hasMoreItems)
        assertEquals(40, success.totalRecordCount)
        // 候选快照已保存在状态，用于翻页；随机播放另有可播单元候选，不复用此快照
        assertEquals((1..40).map { "movie-$it" }, success.randomCandidateIds)
        assertNotNull(success.randomSeed)
    }

    @Test
    fun selectSortMode_random_secondClickReshufflesWithSameCandidates() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..40).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()
        val firstItems = (viewModel.uiState.value as LibraryUiState.Success).items
        val firstCandidateCount = embyRepository.userItemsQueries.count { it["Ids"] == null }

        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        // 重新随机换了 seed：排列应变化
        assertNotEquals(firstItems, success.items)
        assertEquals((1..40).map { "movie-$it" }, success.randomCandidateIds)
        // 候选未重建：索引查询次数不变
        assertEquals(firstCandidateCount, embyRepository.userItemsQueries.count { it["Ids"] == null })
    }

    @Test
    fun randomSort_loadMore_pagesStayStable() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..40).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()

        val firstPage = (viewModel.uiState.value as LibraryUiState.Success).items
        viewModel.loadMoreItems()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(40, success.items.size)
        // 两页合并后仍是同一排列的 40 项：ID 去重不重不漏
        val allIds = success.items.map { it.id }
        assertEquals(40, allIds.distinct().size)
        // 翻页不改写候选与 seed
        assertEquals((1..40).map { "movie-$it" }, success.randomCandidateIds)
        assertNotNull(success.randomSeed)
        // 第一页内容仍是原排列前 30
        assertEquals(firstPage, success.items.take(30))
    }

    @Test
    fun randomSort_switchBackToAll_restoresOriginalOrder() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..40).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        val originalFirstPage = (viewModel.uiState.value as LibraryUiState.Success).items

        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()
        viewModel.selectSortMode(LibrarySortMode.NAME)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(LibrarySortMode.NAME, success.sortMode)
        assertEquals(originalFirstPage, success.items)
    }

    @Test
    fun shufflePlay_buildsQueueWithAllCandidatesAndFiresCallback() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..40).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        var queue: List<String>? = null

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        viewModel.shufflePlay(onShuffleReady = { queue = it })
        advanceUntilIdle()

        // 队列必须覆盖全部候选且一轮不重复
        assertNotNull(queue)
        assertEquals(40, queue!!.size)
        assertEquals(40, queue!!.distinct().size)
        assertEquals((1..40).map { "movie-$it" }.toSet(), queue!!.toSet())
        // 队列首个 ID 即注册表当前项
        val seed = RandomPlaybackQueueRegistry.get(queue!!.first())
        assertNotNull(seed)
        assertEquals(view.id, seed!!.libraryId)
        assertEquals(testSession.userId, seed.userId)
        assertEquals(queue, seed.itemIds)
    }

    @Test
    fun shufflePlay_tvshows_expandsToEpisodesNotSeries() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Shows", collectionType = "tvshows")
        val items = listOf(
            BaseItem(id = "series-1", name = "Show One", type = "Series"),
            BaseItem(id = "ep-1", name = "E1", type = "Episode"),
            BaseItem(id = "ep-2", name = "E2", type = "Episode"),
        )
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        var queue: List<String>? = null

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        embyRepository.userItemsQueries.clear()
        viewModel.shufflePlay(onShuffleReady = { queue = it })
        advanceUntilIdle()

        // Series 不是可播实体：直接进队会让 PlaybackInfo 500（Unable to cast Series to IHasMediaSources）
        assertNotNull(queue)
        assertEquals(setOf("ep-1", "ep-2"), queue!!.toSet())
        // 队列候选单独查询可播单元，不复用随机排序的展示快照
        val playableQuery = embyRepository.userItemsQueries.last { it["EnableImages"] == false }
        assertEquals("Movie,Episode", playableQuery["IncludeItemTypes"])
        assertEquals("view-1", playableQuery["ParentId"])
    }

    @Test
    fun shufflePlay_withoutRandomSortCandidate_pullsLightIndexFirst() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..5).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        var queue: List<String>? = null

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        embyRepository.userItemsQueries.clear()
        viewModel.shufflePlay(onShuffleReady = { queue = it })
        advanceUntilIdle()

        assertNotNull(queue)
        assertEquals(5, queue!!.size)
        // 独立播放队列不污染排序状态
        val success = viewModel.uiState.value as LibraryUiState.Success
        assertNull(success.randomSeed)
        assertEquals(emptyList<String>(), success.randomCandidateIds)
    }

    @Test
    fun selectSortMode_random_largeLibrarySamplesBoundedCandidateWindows() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..5000).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        embyRepository.userItemsQueries.clear()
        viewModel.selectSortMode(LibrarySortMode.RANDOM)
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        val indexQueries = embyRepository.userItemsQueries.filter { it["Ids"] == null }
        // 1 次取总数 + 3 个随机窗口；旧实现按 500/页全量扫需要 11 次
        assertTrue(indexQueries.size <= 10)
        assertEquals(0, indexQueries.first()["StartIndex"])
        assertTrue(success.randomCandidateIds.isNotEmpty())
        assertTrue(success.randomCandidateIds.size <= RANDOM_CANDIDATE_LIMIT)
        // 随机窗口可能重叠：候选必须去重，跨页不重复
        assertEquals(success.randomCandidateIds.distinct().size, success.randomCandidateIds.size)
        assertNotNull(success.randomSeed)
    }

    @Test
    fun shufflePlay_largeLibrary_truncatesQueueToCandidateLimit() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val items = (1..5000).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to items),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )
        var queue: List<String>? = null

        advanceUntilIdle()
        viewModel.selectView(view.id)
        advanceUntilIdle()
        embyRepository.userItemsQueries.clear()
        viewModel.shufflePlay(onShuffleReady = { queue = it })
        advanceUntilIdle()

        val playableQueries = embyRepository.userItemsQueries.filter { it["Ids"] == null }
        assertTrue(playableQueries.size <= 10)
        assertEquals(false, playableQueries.first()["EnableImages"])
        assertNotNull(queue)
        assertTrue(queue!!.size <= RANDOM_CANDIDATE_LIMIT)
        assertEquals(queue!!.distinct().size, queue!!.size)
    }

    @Test
    fun loadIfNeeded_afterSuccess_doesNotReloadViews() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(view))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession)
        )

        advanceUntilIdle()
        assertEquals(1, embyRepository.getUserViewsCallCount)

        // tab 切换重建后再调 loadIfNeeded，已是 Success 应跳过，不重复全屏 loading
        viewModel.loadIfNeeded()
        advanceUntilIdle()
        assertEquals(1, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun load_withExistingSuccessAndException_keepsSuccess() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val movie = BaseItem(id = "movie-1", name = "Movie One", type = "Movie")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(movie)),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        val loadedState = viewModel.uiState.value

        embyRepository.loadViewsException = RuntimeException("views failed")
        viewModel.load()
        advanceUntilIdle()

        assertEquals(loadedState, viewModel.uiState.value)
    }

    @Test
    fun load_withRootSuccess_doesNotReplaceViews() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(view))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        embyRepository.views = emptyList()
        viewModel.load()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(listOf(view), success.views)
        assertNull(success.selectedView)
        assertEquals(1, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun refreshSelectedView_reloadsCurrentLibraryFirstPage() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val oldItems = (1..35).map { index ->
            BaseItem(id = "old-$index", name = "Old Movie $index", type = "Movie")
        }
        val refreshedItems = (1..35).map { index ->
            BaseItem(id = "new-$index", name = "New Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to oldItems),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        viewModel.loadMoreItems()
        advanceUntilIdle()
        assertEquals(35, (viewModel.uiState.value as LibraryUiState.Success).items.size)

        embyRepository.itemsByParentId = mapOf("view-1" to refreshedItems)
        viewModel.refreshSelectedView()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(30, success.items.size)
        assertEquals("new-1", success.items.first().id)
        assertEquals("new-30", success.items.last().id)
        assertEquals(false, success.isItemsLoading)
        assertEquals(0, embyRepository.lastUserItemsQuery["StartIndex"])
        assertEquals(30, embyRepository.lastUserItemsQuery["Limit"])
    }

    @Test
    fun refreshSelectedView_keepsVisibleItemsWhileRefreshing() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val gate = CompletableDeferred<Unit>()
        val oldItems = listOf(BaseItem(id = "movie-1", name = "Movie One", type = "Movie"))
        val refreshedItems = listOf(BaseItem(id = "movie-2", name = "Movie Two", type = "Movie"))
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to oldItems),
            gatedUserItemsCalls = setOf(2),
            userItemsGate = gate,
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        embyRepository.itemsByParentId = mapOf("view-1" to refreshedItems)

        viewModel.refreshSelectedView()
        runCurrent()

        val refreshing = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(oldItems, refreshing.items)
        assertEquals(true, refreshing.isRefreshing)
        assertEquals(false, refreshing.isItemsLoading)

        gate.complete(Unit)
        advanceUntilIdle()

        val refreshed = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(refreshedItems, refreshed.items)
        assertEquals(false, refreshed.isRefreshing)
    }

    @Test
    fun refreshViews_updatesRootLibraries() = runTest(testDispatcher) {
        val oldView = View(id = "view-1", name = "Movies", collectionType = "movies")
        val newView = View(id = "view-2", name = "Series", collectionType = "tvshows")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(oldView))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        embyRepository.views = listOf(newView)

        viewModel.refreshViews()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(listOf(newView), success.views)
        assertEquals(false, success.isRefreshing)
        assertNull(success.selectedView)
    }

    @Test
    fun refreshFromBottomTab_collapsesSelectedLibraryAndRefreshesRootOnce() = runTest(testDispatcher) {
        val oldView = View(id = "view-1", name = "Movies", collectionType = "movies")
        val newView = View(id = "view-2", name = "Series", collectionType = "tvshows")
        val embyRepository = LibraryFakeEmbyRepository(views = listOf(oldView))
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView(oldView.id)
        advanceUntilIdle()
        embyRepository.views = listOf(newView)

        viewModel.refreshFromBottomTab()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertNull(success.selectedView)
        assertEquals(listOf(newView), success.views)
        assertEquals(2, embyRepository.getUserViewsCallCount)
    }

    @Test
    fun load_withSelectedLibrary_doesNotSilentlyRefreshItems() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val oldItems = (1..30).map { index ->
            BaseItem(id = "movie-$index", name = "Movie $index", type = "Movie")
        }
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to oldItems),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        embyRepository.itemsByParentId = mapOf(
            "view-1" to listOf(BaseItem(id = "new-1", name = "New Movie", type = "Movie")),
        )

        viewModel.load()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(oldItems, success.items)
        assertEquals(false, success.isItemsLoading)
        assertEquals(false, success.isLoadingMore)
    }

    @Test
    fun load_whenSelectedLibraryRemoved_keepsSelectedLibraryAndItems() = runTest(testDispatcher) {
        val view = View(id = "view-1", name = "Movies", collectionType = "movies")
        val movie = BaseItem(id = "movie-1", name = "Movie One", type = "Movie")
        val embyRepository = LibraryFakeEmbyRepository(
            views = listOf(view),
            itemsByParentId = mapOf("view-1" to listOf(movie)),
        )
        val viewModel = LibraryViewModel(
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = testSession),
        )

        advanceUntilIdle()
        viewModel.selectView("view-1")
        advanceUntilIdle()
        embyRepository.views = emptyList()

        viewModel.load()
        advanceUntilIdle()

        val success = viewModel.uiState.value as LibraryUiState.Success
        assertEquals(view, success.selectedView)
        assertEquals(listOf(view), success.views)
        assertEquals(listOf(movie), success.items)
        assertEquals(1, success.totalRecordCount)
        assertEquals(1, success.nextStartIndex)
        assertEquals(false, success.hasMoreItems)
    }

    @Test
    fun libraryViewCardAspectRatio_matchesOriginalHorizontalLibraryImage() {
        assertEquals(16f / 9f, LIBRARY_VIEW_CARD_ASPECT_RATIO, 0.0001f)
    }

    @Test
    fun load_withoutSavedSession_entersError() = runTest(testDispatcher) {
        val viewModel = LibraryViewModel(
            embyRepository = LibraryFakeEmbyRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null)
        )

        advanceUntilIdle()

        val uiState = viewModel.uiState.value
        assertTrue(uiState is LibraryUiState.Error)
    }

    private class LibraryFakeEmbyRepository(
        var views: List<View> = emptyList(),
        var itemsByParentId: Map<String, List<BaseItem>> = emptyMap(),
        var loadViewsException: Exception? = null,
        var userItemsException: Exception? = null,
        var gatedUserItemsCalls: Set<Int> = emptySet(),
        var userItemsGate: CompletableDeferred<Unit>? = null,
    ) : FakeEmbyRepository() {

        var lastUserItemsQuery: Map<String, Any?> = emptyMap()
            private set
        var getUserItemsCallCount = 0
            private set
        var getUserViewsCallCount = 0
            private set
        val userItemsQueries = mutableListOf<Map<String, Any?>>()

        override suspend fun getUserViews(session: EmbySession): List<View> {
            getUserViewsCallCount++
            loadViewsException?.let { throw it }
            return views
        }

        override suspend fun getUserItems(
            session: EmbySession,
            query: Map<String, Any?>
        ): ItemsPage<BaseItem> {
            getUserItemsCallCount++
            if (getUserItemsCallCount in gatedUserItemsCalls) {
                userItemsGate?.await()
            }
            userItemsException?.let { throw it }
            lastUserItemsQuery = query
            userItemsQueries += query
            val parentId = query["ParentId"] as? String
            // 模拟服务端 IncludeItemTypes 过滤：随机播放候选（Movie,Episode）与展示单元
            // （如剧集库 Series）靠它区分，fake 不同口径就会掩盖真实的 Series 入队问题
            val includeTypes = (query["IncludeItemTypes"] as? String)
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.toSet()
            val allItems = itemsByParentId[parentId].orEmpty()
                .filter { includeTypes.isNullOrEmpty() || it.type in includeTypes }
            // Ids 批量回查：只返回请求序列中的对象；其余按 StartIndex/Limit 分页
            val ids = (query["Ids"] as? String)
                ?.split(",")
                ?.filter { it.isNotBlank() }
            val items = if (ids != null) {
                val byId = allItems.associateBy { it.id }
                ids.mapNotNull { byId[it] }
            } else {
                val startIndex = query["StartIndex"] as? Int ?: 0
                val limit = query["Limit"] as? Int ?: allItems.size
                allItems.drop(startIndex).take(limit)
            }
            return ItemsPage(
                items = items,
                totalRecordCount = allItems.size,
            )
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

/** 最小内存实现：只覆盖排序持久化，其余委托 NoOp；预置数据用 map 注入 */
private class FakeSettingsStore(
    initial: Map<String, Map<String, String>> = emptyMap(),
) : SettingsStore by NoOpSettingsStore {
    val stored = mutableMapOf<String, MutableMap<String, String>>()

    init {
        initial.forEach { (account, views) -> stored[account] = views.toMutableMap() }
    }

    override suspend fun librarySortMode(accountKey: String, viewId: String): String? =
        stored[accountKey]?.get(viewId)

    override suspend fun setLibrarySortMode(accountKey: String, viewId: String, modeName: String) {
        stored.getOrPut(accountKey) { mutableMapOf() }[viewId] = modeName
    }
}
