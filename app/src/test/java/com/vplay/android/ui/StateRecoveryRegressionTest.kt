package com.vplay.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.domain.model.*
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import com.vplay.android.ui.detail.*
import com.vplay.android.ui.favorites.*
import com.vplay.android.ui.library.*
import com.vplay.android.ui.player.PlayerViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class StateRecoveryRegressionTest {
    private val dispatcher = StandardTestDispatcher()
    private val account = EmbySession("https://test.example", "test-token", "user")
    private val models = mutableListOf<ViewModel>()
    private fun <T : ViewModel> own(vm: T) = vm.also { models.add(it) }
    private fun movie(id: String, favorite: Boolean = false) = BaseItem(id, id, "Movie", userData = UserItemData(isFavorite = favorite))
    private fun playback(id: String) = PlaybackSession(id, playMethod = PlayMethod.DirectPlay, streamUrl = "https://test.example/$id.mp4")
    private open inner class DetailRepository : FakeEmbyRepository() {
        override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>) = movie(itemId)
        override suspend fun getItemPeople(session: EmbySession, itemId: String, query: Map<String, Any?>) = emptyList<Person>()
        override suspend fun getSimilarItems(session: EmbySession, itemId: String, query: Map<String, Any?>) = emptyList<BaseItem>()
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() {
        models.forEach { it.viewModelScope.cancel() }
        com.vplay.android.playback.PlaybackSessionRegistry.clear()
        com.vplay.android.playback.PlaybackPlaylistRegistry.clear()
        com.vplay.android.playback.RandomPlaybackQueueRegistry.clear()
        Dispatchers.resetMain()
    }

    @Test fun detailContent_isReadable_beforePeopleCompletes() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val vm = own(DetailViewModel(object : DetailRepository() {
            override suspend fun getItemPeople(session: EmbySession, itemId: String, query: Map<String, Any?>): List<Person> {
                gate.await()
                return listOf(Person(id = "actor", name = "Actor"))
            }
        }, FakeSessionRepository(account)))
        vm.load("movie")
        runCurrent()
        assertEquals("movie", (vm.uiState.value as DetailUiState.Success).item.id)
        gate.complete(Unit)
        runCurrent()
        assertEquals("actor", (vm.uiState.value as DetailUiState.Success).people.single().id)
    }

    @Test fun playbackLaunch_doesNotWaitForChaptersOrCatalog_andSwitchCancelsOldMetadata() = runTest(dispatcher) {
        val metadataGate = CompletableDeferred<Unit>()
        var oldMetadataCancelled = false
        val chapterRequests = mutableListOf<String>()
        val vm = own(PlayerViewModel(object : FakeEmbyRepository() {
            override suspend fun startPlayback(session: EmbySession, itemId: String, mediaSourceId: String?, audioIndex: Int?, subtitleIndex: Int?) = playback(itemId)
            override suspend fun getItemChapters(session: EmbySession, itemId: String): List<Chapter> {
                chapterRequests.add(itemId)
                return emptyList()
            }
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem {
                if (itemId == "A") {
                    assertTrue("Chapters" in query["Fields"].toString().split(','))
                    try {
                        metadataGate.await()
                    } catch (e: CancellationException) {
                        oldMetadataCancelled = true
                        throw e
                    }
                }
                return movie(itemId)
            }
        }, FakeSessionRepository(account)))
        vm.load("A", null)
        runCurrent()
        val first = vm.uiState.value.mediaLaunch!!
        assertEquals("A", first.itemId)
        vm.consumeMediaLaunch(first.token)
        vm.switchTo(movie("B"))
        runCurrent()
        assertEquals("B", vm.uiState.value.mediaLaunch!!.itemId)
        assertTrue(oldMetadataCancelled)
        assertEquals(listOf("B"), chapterRequests)
        metadataGate.complete(Unit)
        runCurrent()
        assertEquals("B", vm.uiState.value.currentItemId)
    }

    @Test fun favoriteRapidAba_oldFailure_doesNotRollbackLatestIntent_andRequestsAreBounded() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val writes = mutableListOf<Boolean>()
        var serverFavorite = false
        val vm = own(DetailViewModel(object : DetailRepository() {
            override suspend fun setItemFavoriteState(session: EmbySession, itemId: String, favorite: Boolean): UserItemData {
                writes.add(favorite)
                if (writes.size == 1) { gate.await(); throw IOException("old write failed") }
                serverFavorite = favorite
                return UserItemData(isFavorite = favorite)
            }
        }, FakeSessionRepository(account)))
        vm.load("movie")
        runCurrent()
        vm.toggleFavorite()
        runCurrent()
        vm.toggleFavorite()
        vm.toggleFavorite()
        runCurrent()
        assertEquals(listOf(true), writes)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(true, true), writes)
        assertTrue(serverFavorite)
        assertTrue((vm.uiState.value as DetailUiState.Success).item.userData!!.isFavorite)
    }

    @Test fun confirmedFavoriteChanges_refreshRetainedList_onReturn_andDuringLoad() = runTest(dispatcher) {
        val versions = MutableStateFlow(0L)
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val vm = own(FavoritesViewModel(object : FakeEmbyRepository() {
            override suspend fun getUserItems(session: EmbySession, query: Map<String, Any?>): ItemsPage<BaseItem> {
                val request = ++calls
                if (request == 2) gate.await()
                return ItemsPage(listOf(movie("$request", true)), 1)
            }
        }, FakeSessionRepository(account), favoriteChanges = versions))
        runCurrent()
        versions.value = 1
        backgroundScope.launch { vm.watchFavoriteChanges() }
        runCurrent()
        assertEquals(2, calls)
        versions.value = 2
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(3, calls)
        assertEquals("3", (vm.uiState.value as FavoritesUiState.Success).items.single().id)
    }

    @Test fun detailRefresh_doesNotReplacePendingFavoriteIntentWithOldServerValue() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val vm = own(DetailViewModel(object : DetailRepository() {
            override suspend fun setItemFavoriteState(session: EmbySession, itemId: String, favorite: Boolean): UserItemData {
                gate.await()
                return UserItemData(isFavorite = favorite)
            }
        }, FakeSessionRepository(account)))
        vm.load("M")
        runCurrent()
        vm.toggleFavorite()
        runCurrent()
        vm.load("M")
        runCurrent()
        assertTrue((vm.uiState.value as DetailUiState.Success).item.userData!!.isFavorite)
        gate.complete(Unit)
        runCurrent()
        assertTrue((vm.uiState.value as DetailUiState.Success).item.userData!!.isFavorite)
    }

    @Test fun favoriteRefreshFailure_keepsContent_andShowsConsumableError() = runTest(dispatcher) {
        var failing = false
        val vm = own(FavoritesViewModel(object : FakeEmbyRepository() {
            override suspend fun getUserItems(session: EmbySession, query: Map<String, Any?>): ItemsPage<BaseItem> {
                if (failing) throw IOException("offline")
                return ItemsPage(listOf(movie("M", true)), 1)
            }
        }, FakeSessionRepository(account)))
        runCurrent()
        failing = true
        vm.load()
        runCurrent()
        val state = vm.uiState.value as FavoritesUiState.Success
        assertEquals("M", state.items.single().id)
        assertEquals("网络连接失败，请检查网络后重试", state.refreshError)
        assertFalse(state.isRefreshing)
        vm.consumeRefreshError()
        assertNull((vm.uiState.value as FavoritesUiState.Success).refreshError)
    }

    @Test fun detailRefreshFailure_keepsContent_andShowsConsumableError() = runTest(dispatcher) {
        var failing = false
        val vm = own(DetailViewModel(object : DetailRepository() {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem {
                if (failing) throw IOException("offline")
                return movie(itemId)
            }
        }, FakeSessionRepository(account)))
        vm.load("M")
        runCurrent()
        failing = true
        vm.load("M")
        runCurrent()
        val state = vm.uiState.value as DetailUiState.Success
        assertEquals("M", state.item.id)
        assertEquals("网络连接失败，请检查网络后重试", state.refreshError)
        vm.consumeRefreshError()
        assertNull((vm.uiState.value as DetailUiState.Success).refreshError)
    }

    @Test fun shuffleExit_cancelsRequest_andIgnoresUncooperativeLateResult() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val vm = own(LibraryViewModel(object : FakeEmbyRepository() {
            override suspend fun getUserViews(session: EmbySession) = listOf(View("L", "Library", "movies"))
            override suspend fun getUserItems(session: EmbySession, query: Map<String, Any?>): ItemsPage<BaseItem> {
                if ((query["StartIndex"] as? Int ?: 0) > 0) return ItemsPage(emptyList(), 1)
                if (query["Fields"] == "SortName") withContext(NonCancellable) { gate.await() }
                return ItemsPage(listOf(movie("M")), 1)
            }
        }, FakeSessionRepository(account)))
        vm.load()
        runCurrent()
        vm.selectView("L")
        runCurrent()
        var navigated = false
        vm.shufflePlay { navigated = true }
        runCurrent()
        vm.clearSelectedView()
        gate.complete(Unit)
        runCurrent()
        assertFalse(navigated)
        val state = vm.uiState.value as LibraryUiState.Success
        assertNull(state.selectedView)
        assertFalse(state.isShuffleLoading)
    }
}
