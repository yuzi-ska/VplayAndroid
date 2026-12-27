/*
 * PlayerViewModel 测试：播放会话加载、切集竞态守卫、媒体启动指令下发与错误路径。
 */

package com.vplay.android.ui.player

import com.vplay.android.R
import com.vplay.android.core.network.EmbyHttpException
import com.vplay.android.data.settings.DEFAULT_DISPLAY_ASPECT_MODE
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.data.settings.PlaybackPreferences
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.ItemsPage
import com.vplay.android.domain.model.PlayMethod
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.RandomPlaybackQueueSeed
import com.vplay.android.domain.model.SeekThumbnails
import com.vplay.android.domain.model.UserItemData
import com.vplay.android.playback.PlaybackOptions
import com.vplay.android.playback.PlaybackPlaylistRegistry
import com.vplay.android.playback.PlaybackSessionRegistry
import com.vplay.android.playback.RandomPlaybackQueueRegistry
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val session = EmbySession(
        serverUrl = "https://emby.example.com",
        accessToken = "token",
        userId = "user-1",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        PlaybackPlaylistRegistry.clear()
        RandomPlaybackQueueRegistry.clear()
        PlaybackSessionRegistry.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        PlaybackPlaylistRegistry.clear()
        RandomPlaybackQueueRegistry.clear()
        PlaybackSessionRegistry.clear()
    }

    private fun playbackSession(itemId: String) = PlaybackSession(
        itemId = itemId,
        mediaSourceId = "source-$itemId",
        playMethod = PlayMethod.DirectPlay,
        streamUrl = "https://emby.example.com/stream/$itemId",
    )

    private open inner class PlayableRepository : FakeEmbyRepository() {
        val startedItemIds = mutableListOf<String>()
        // 每次 startPlayback 收到的详情页预选：重试用例据它比对两次请求是否携带同一套参数
        val startPlaybackOptions = mutableListOf<Triple<String?, Int?, Int?>>()
        var failNextStartPlayback: Throwable? = null

        override suspend fun startPlayback(
            session: EmbySession,
            itemId: String,
            mediaSourceId: String?,
            audioIndex: Int?,
            subtitleIndex: Int?,
        ): PlaybackSession {
            startedItemIds += itemId
            startPlaybackOptions += Triple(mediaSourceId, audioIndex, subtitleIndex)
            failNextStartPlayback?.let { error ->
                failNextStartPlayback = null
                throw error
            }
            return playbackSession(itemId)
        }

        // 电影没有季集：返回非 Episode 项让播放列表种子解析走"无列表"路径
        override suspend fun getUserItem(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): BaseItem = BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

        override suspend fun getItemChapters(
            session: EmbySession,
            itemId: String,
        ) = emptyList<com.vplay.android.domain.model.Chapter>()
    }

    private fun viewModel(
        repository: FakeEmbyRepository = PlayableRepository(),
        settingsStore: SettingsStore = NoOpSettingsStore,
        options: PlaybackOptions? = null,
    ) = PlayerViewModel(
        initialOptions = options,
        embyRepository = repository,
        sessionRepository = FakeSessionRepository(savedSession = session),
        settingsStore = settingsStore,
    )

    private fun consumePendingMediaLaunch(vm: PlayerViewModel) {
        vm.uiState.value.mediaLaunch?.let { vm.consumeMediaLaunch(it.token) }
    }

    @Test
    fun seekThumbnails_afterRenewal_usesCurrentAccountForIndexAndPreview() = runTest(testDispatcher) {
        val renewed = session.copy(accessToken = "renewed")
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession, itemId: String, mediaSourceId: String?, audioIndex: Int?, subtitleIndex: Int?,
            ) = playbackSession(itemId).copy(httpHeaders = mapOf("X-Emby-Token" to session.accessToken))

            override suspend fun getSeekThumbnails(session: EmbySession, itemId: String, mediaSourceId: String?) =
                SeekThumbnails(itemId, mediaSourceId, emptyList()).also {
                    assertEquals(renewed, session)
                }
        }
        val vm = viewModel(repository)
        vm.load("a", null)
        val mediaId = vm.uiState.value.mediaLaunch!!.mediaId
        consumePendingMediaLaunch(vm)
        PlaybackSessionRegistry.forAccount(mediaId, renewed)
        assertNotNull(vm.loadSeekThumbnails(mediaId))
        assertEquals(renewed, vm.uiState.value.session)
        vm.onPlayerExit()
        assertNull(vm.loadSeekThumbnails(mediaId))
    }

    @Test
    fun switchTo_usesRenewedCredentialsWhenPlaybackInfoWasInFlight() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val chapterAccounts = mutableListOf<EmbySession>()
        val vm = viewModel(object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession, itemId: String, mediaSourceId: String?, audioIndex: Int?, subtitleIndex: Int?,
            ): PlaybackSession {
                if (itemId == "b") gate.await()
                return playbackSession(itemId).copy(httpHeaders = mapOf("X-Emby-Token" to session.accessToken))
            }

            override suspend fun getItemChapters(session: EmbySession, itemId: String): List<Chapter> {
                chapterAccounts += session
                return emptyList()
            }
        })
        vm.load("a", null)
        val firstId = vm.uiState.value.mediaLaunch!!.mediaId
        consumePendingMediaLaunch(vm)
        vm.switchTo(episodeItem("b", "Next", 1, 2))
        val renewed = session.copy(accessToken = "renewed")
        PlaybackSessionRegistry.forAccount(firstId, renewed)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(renewed), chapterAccounts)
        val nextId = vm.uiState.value.mediaLaunch!!.mediaId
        assertEquals("renewed", PlaybackSessionRegistry.get(nextId)?.httpHeaders?.get("X-Emby-Token"))
    }

    @Test
    fun switchTo_releasedRegistrationDiscardsPendingResponse() = runTest(testDispatcher) {
        val repo = TwoSeasonRepository()
        val vm = viewModel(repo)
        vm.load("e-1", null)
        val firstId = vm.uiState.value.mediaLaunch!!.mediaId
        consumePendingMediaLaunch(vm)
        repo.playbackGate = CompletableDeferred()
        vm.playNext()
        PlaybackSessionRegistry.remove(firstId)
        repo.playbackGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("e-1", vm.uiState.value.currentItemId)
        assertNull(vm.uiState.value.mediaLaunch)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun lateControllerTransition_preservesNewLaunchAndCredentialSubscription() = runTest(testDispatcher) {
        val vm = viewModel(TwoSeasonRepository())
        vm.load("e-1", null)
        val first = vm.uiState.value.mediaLaunch!!
        consumePendingMediaLaunch(vm)
        vm.playNext()
        val second = vm.uiState.value.mediaLaunch!!
        vm.onMediaItemTransition(first.mediaId)
        assertEquals("e-2", vm.uiState.value.currentItemId)
        vm.onMediaItemTransition(second.mediaId)
        consumePendingMediaLaunch(vm)
        vm.onMediaItemTransition(first.mediaId)
        assertEquals("第二集", vm.uiState.value.currentItemName)
        val renewed = session.copy(accessToken = "renewed")
        PlaybackSessionRegistry.forAccount(second.mediaId, renewed)
        assertEquals(renewed, vm.uiState.value.session)
    }

    @Test
    fun directEpisode_usesSeasonTitleBeforeRequestingDisplayInfo() = runTest(testDispatcher) {
        var itemRequests = 0
        val vm = viewModel(object : PlayableRepository() {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem {
                itemRequests++
                return episodeItem(itemId, "", 1, 1)
            }

            override suspend fun getShowEpisodes(session: EmbySession, seriesId: String, query: Map<String, Any?>) =
                ItemsPage(listOf(episodeItem("one", "Pilot", 1, 1), episodeItem("two", "Second", 1, 2)), 2)
        })
        vm.load("one", null)
        advanceUntilIdle()
        assertEquals("Pilot", vm.uiState.value.currentItemName)
        assertEquals(1, itemRequests)
    }

    @Test
    fun directEpisode_missingSeasonAndTitle_fallsBackOnceWithLatestAccount() = runTest(testDispatcher) {
        val season = CompletableDeferred<ItemsPage<BaseItem>>()
        val titleAccounts = mutableListOf<EmbySession>()
        val vm = viewModel(object : PlayableRepository() {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem {
                if (query["Fields"] == DISPLAY_INFO_FIELDS) {
                    titleAccounts += session
                    return episodeItem(itemId, "Pilot", 1, 1)
                }
                return episodeItem(itemId, "", 1, 1).copy(chapters = listOf(Chapter(100L, chapterIndex = 0)))
            }

            override suspend fun getShowEpisodes(session: EmbySession, seriesId: String, query: Map<String, Any?>) =
                season.await()
        })
        vm.load("one", null)
        assertEquals(1, vm.uiState.value.chapters.size)
        assertTrue(titleAccounts.isEmpty())
        val renewed = session.copy(accessToken = "renewed")
        PlaybackSessionRegistry.forAccount(vm.uiState.value.mediaLaunch!!.mediaId, renewed)
        season.completeExceptionally(IOException("season unavailable"))
        advanceUntilIdle()
        assertEquals(listOf(renewed), titleAccounts)
        assertEquals("Pilot", vm.uiState.value.currentItemName)
    }

    @Test
    fun controllerTransition_discardsPendingMetadataOfPreviousItem() = runTest(testDispatcher) {
        val pending = CompletableDeferred<BaseItem>()
        val vm = viewModel(object : PlayableRepository() {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>) =
                pending.await()
        })
        vm.load("a", null)
        consumePendingMediaLaunch(vm)
        vm.onMediaItemTransition("b")
        pending.complete(BaseItem("a", "Old title", "Movie", chapters = listOf(Chapter(100L, chapterIndex = 0))))
        advanceUntilIdle()
        assertEquals("b", vm.uiState.value.currentItemId)
        assertEquals("", vm.uiState.value.currentItemName)
        assertTrue(vm.uiState.value.chapters.isEmpty())
    }

    @Test
    fun seekThumbnails_onlyLoadOnDemandForMatchingMediaAndDiscardLateResults() = runTest(testDispatcher) {
        val pending = CompletableDeferred<SeekThumbnails>()
        var requests = 0
        val repository = object : PlayableRepository() {
            override suspend fun getSeekThumbnails(session: EmbySession, itemId: String, mediaSourceId: String?): SeekThumbnails? {
                requests++
                assertEquals("a", itemId)
                assertEquals("source-a", mediaSourceId)
                return pending.await()
            }
        }
        val vm = viewModel(repository)
        vm.load("a", null)
        advanceUntilIdle()
        val mediaId = checkNotNull(vm.uiState.value.mediaLaunch).mediaId
        assertEquals(0, requests)
        assertNull(vm.loadSeekThumbnails("different|source"))
        val result = async { vm.loadSeekThumbnails(mediaId) }
        assertEquals(1, requests)
        vm.load("b", null)
        advanceUntilIdle()
        val replacementMediaId = checkNotNull(vm.uiState.value.mediaLaunch).mediaId
        pending.complete(SeekThumbnails("a", "source-a", emptyList()))
        assertNull(result.await())
        vm.onPlayerExit()
        assertNull(vm.loadSeekThumbnails(replacementMediaId))
    }

    @Test
    fun load_success_emitsMediaLaunchWithResumePosition() = runTest(testDispatcher) {
        val vm = viewModel()

        vm.load("item-1", resumeTicks = 500000000L)

        val state = vm.uiState.value
        assertNull(state.error)
        // isLoading 保持 true：等待 Player.Listener READY 后由 UI 回写关闭
        assertTrue(state.isLoading)
        val launch = state.mediaLaunch
        assertNotNull(launch)
        assertEquals("item-1", launch!!.itemId)
        assertEquals(50000L, launch.startPositionMs)
        // 会话已写入注册表：PlaybackService 按 mediaId 取流地址
        assertEquals(launch.playbackSession, PlaybackSessionRegistry.get(launch.mediaId))
    }

    @Test
    fun load_withoutSession_setsErrorMessage() = runTest(testDispatcher) {
        val vm = PlayerViewModel(
            embyRepository = PlayableRepository(),
            sessionRepository = FakeSessionRepository(savedSession = null),
        )

        vm.load("item-1", resumeTicks = null)

        val state = vm.uiState.value
        assertEquals(PlayerFailureKind.Unknown, state.error?.kind)
        assertFalse(state.isLoading)
        assertNull(state.mediaLaunch)
    }

    @Test
    fun load_playbackInfoRejected_mapsHttpStatusToUserMessage() = runTest(testDispatcher) {
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession = throw EmbyHttpException("Items/$itemId/PlaybackInfo", 500)
        }
        val vm = viewModel(repository)

        vm.load("item-1", resumeTicks = null)

        val error = vm.uiState.value.error
        assertEquals(PlayerFailureKind.Server, error?.kind)
        // 状态码与路径只进 detail（详情弹层可复制），不进用户文案
        assertTrue(error?.detail?.contains("status=500") == true)
    }

    @Test
    fun load_sameArgsTwice_doesNotReload() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)

        vm.load("item-1", resumeTicks = null)
        vm.load("item-1", resumeTicks = null)

        assertEquals(listOf("item-1"), repository.startedItemIds)
    }

    @Test
    fun switchTo_success_updatesCurrentItemAndEmitsNewLaunch() = runTest(testDispatcher) {
        val repository = object : PlayableRepository() {
            override suspend fun getItemChapters(
                session: EmbySession,
                itemId: String,
            ) = if (itemId == "item-2") {
                listOf(
                    com.vplay.android.domain.model.Chapter(
                        startPositionTicks = 0L,
                        name = "Intro",
                        chapterIndex = 0,
                        markerType = "IntroStart",
                    ),
                    com.vplay.android.domain.model.Chapter(
                        startPositionTicks = 600_000_000L,
                        name = "Main",
                        chapterIndex = 1,
                        markerType = "IntroEnd",
                    ),
                )
            } else {
                emptyList()
            }
        }
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        val firstToken = vm.uiState.value.mediaLaunch!!.token
        consumePendingMediaLaunch(vm)

        vm.switchTo(BaseItem(id = "item-2", name = "E2", type = "Episode"))

        val state = vm.uiState.value
        assertEquals("item-2", state.currentItemId)
        assertNull(state.playlistNoticeRes)
        val launch = state.mediaLaunch
        assertNotNull(launch)
        assertTrue(launch!!.token > firstToken)
        assertEquals("item-2", launch.itemId)
        // 切集始终从头播，不带 resume 位置
        assertNull(launch.startPositionMs)
        // 跳过标记随切集重载为新集的章节数据，不残留旧集区间
        assertNotNull(state.skipMarkers.introEndMs)
        assertEquals(listOf(0L, 600_000_000L), state.chapters.map { it.startPositionTicks })
    }

    @Test
    fun switchTo_failure_keepsCurrentPlaybackAndShowsInlineError() = runTest(testDispatcher) {
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession {
                if (itemId == "item-2") throw EmbyHttpException("Items/item-2/PlaybackInfo", 403)
                return super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
            }
        }
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.switchTo(BaseItem(id = "item-2", name = "E2", type = "Episode"))

        val state = vm.uiState.value
        // 失败保留当前集：行内提示，不整屏 Error
        assertEquals("item-1", state.currentItemId)
        assertNull(state.error)
        // 行内提示只带文案资源 id：切集失败按类别给一句人话，技术细节留在日志
        assertEquals(R.string.player_error_server, state.playlistNoticeRes)
        assertFalse(state.isLoading)
    }

    @Test
    fun switchTo_failure_keepsCurrentMetadataLoadingWithoutRetry() = runTest(testDispatcher) {
        // 两种返回顺序都不能丢结果，也不能靠重新请求当前媒体来补救。
        for (failureFirst in listOf(true, false)) {
            putQueue("item-1", "item-2")
            val pendingChapters = CompletableDeferred<List<Chapter>>()
            val pendingTitle = CompletableDeferred<BaseItem>()
            val pendingSwitch = CompletableDeferred<PlaybackSession>()
            var chapterRequests = 0
            var titleRequests = 0
            val repository = object : PlayableRepository() {
                override suspend fun startPlayback(
                    session: EmbySession,
                    itemId: String,
                    mediaSourceId: String?,
                    audioIndex: Int?,
                    subtitleIndex: Int?,
                ): PlaybackSession = if (itemId == "item-2") pendingSwitch.await() else {
                    super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
                }

                override suspend fun getItemChapters(session: EmbySession, itemId: String): List<Chapter> {
                    chapterRequests += 1
                    return pendingChapters.await()
                }

                override suspend fun getUserItem(
                    session: EmbySession,
                    itemId: String,
                    query: Map<String, Any?>,
                ): BaseItem {
                    if (query["Fields"] == DISPLAY_INFO_FIELDS) {
                        titleRequests += 1
                        return pendingTitle.await()
                    }
                    throw java.io.IOException("combined metadata unavailable")
                }
            }
            val vm = viewModel(repository)
            vm.load("item-1", resumeTicks = null)
            consumePendingMediaLaunch(vm)
            assertEquals(1, chapterRequests)
            assertEquals(1, titleRequests)

            vm.playNext()
            assertEquals("item-1", vm.uiState.value.currentItemId)
            assertTrue(vm.uiState.value.isLoading)
            val failure = EmbyHttpException("Items/item-2/PlaybackInfo", 403)
            if (failureFirst) pendingSwitch.completeExceptionally(failure)
            val chapters = listOf(
                Chapter(startPositionTicks = 0L, chapterIndex = 0, markerType = "IntroStart"),
                Chapter(startPositionTicks = 600_000_000L, chapterIndex = 1, markerType = "IntroEnd"),
            )
            pendingChapters.complete(chapters)
            pendingTitle.complete(BaseItem(id = "item-1", name = "Current movie", type = "Movie"))
            advanceUntilIdle()

            assertEquals(chapters, vm.uiState.value.chapters)
            assertEquals(60_000L, vm.uiState.value.skipMarkers.introEndMs)
            assertEquals("Current movie", vm.uiState.value.currentItemName)
            if (!failureFirst) pendingSwitch.completeExceptionally(failure)
            advanceUntilIdle()
            val state = vm.uiState.value
            assertEquals("item-1", state.currentItemId)
            assertEquals(0, state.randomQueueIndex)
            assertNull(state.mediaLaunch)
            assertNull(state.error)
            assertEquals(R.string.player_error_server, state.playlistNoticeRes)
            assertFalse(state.isLoading)
            assertEquals(1, chapterRequests)
            assertEquals(1, titleRequests)
            vm.onPlayerExit()
        }
    }

    @Test
    fun switchTo_success_cancelsPreviousMetadataAndKeepsNewResults() = runTest(testDispatcher) {
        putQueue("item-1", "item-2")
        val pendingChapters = CompletableDeferred<List<Chapter>>()
        val pendingTitle = CompletableDeferred<BaseItem>()
        val chaptersCancelled = CompletableDeferred<Unit>()
        val titleCancelled = CompletableDeferred<Unit>()
        val newChapters = listOf(Chapter(startPositionTicks = 120_000_000L, chapterIndex = 0))
        val repository = object : PlayableRepository() {
            override suspend fun getItemChapters(session: EmbySession, itemId: String): List<Chapter> {
                if (itemId == "item-1") {
                    try {
                        return pendingChapters.await()
                    } finally {
                        chaptersCancelled.complete(Unit)
                    }
                }
                return newChapters
            }

            override suspend fun getUserItem(
                session: EmbySession,
                itemId: String,
                query: Map<String, Any?>,
            ): BaseItem {
                if (itemId == "item-1") {
                    if (query["Fields"] == DISPLAY_INFO_FIELDS) {
                        try {
                            return pendingTitle.await()
                        } finally {
                            titleCancelled.complete(Unit)
                        }
                    }
                    throw java.io.IOException("combined metadata unavailable")
                }
                return super.getUserItem(session, itemId, query).copy(chapters = newChapters)
            }
        }
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.playNext()
        assertTrue(chaptersCancelled.isCompleted)
        assertTrue(titleCancelled.isCompleted)
        pendingChapters.complete(listOf(Chapter(startPositionTicks = 0L, chapterIndex = 0)))
        pendingTitle.complete(BaseItem(id = "item-1", name = "Late old title", type = "Movie"))
        advanceUntilIdle()

        assertEquals("item-2", vm.uiState.value.currentItemId)
        assertEquals(newChapters, vm.uiState.value.chapters)
        assertEquals("Movie item-2", vm.uiState.value.currentItemName)
        assertEquals("item-2", vm.uiState.value.mediaLaunch?.itemId)
        vm.onPlayerExit()
    }

    @Test
    fun switchTo_sameItem_isNoOp() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)

        vm.switchTo(BaseItem(id = "item-1", name = "E1", type = "Episode"))

        assertEquals(listOf("item-1"), repository.startedItemIds)
    }

    @Test
    fun onPlayerExit_cancelsInFlightSwitch() = runTest(testDispatcher) {
        val gate = CompletableDeferred<PlaybackSession>()
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession {
                return if (itemId == "item-2") {
                    gate.await()
                } else {
                    super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
                }
            }
        }
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        val launchBefore = vm.uiState.value.mediaLaunch
        consumePendingMediaLaunch(vm)

        vm.switchTo(BaseItem(id = "item-2", name = "E2", type = "Episode"))
        assertTrue(vm.uiState.value.isLoading)

        // 退出播放页取消在途切集：晚到的响应不得再生效
        vm.onPlayerExit()
        gate.complete(playbackSession("item-2"))

        val state = vm.uiState.value
        assertEquals("item-1", state.currentItemId)
        assertNotNull(launchBefore)
        assertNull(state.mediaLaunch)
        assertFalse(state.isLoading)
        assertNull(state.playlistNoticeRes)
    }

    @Test
    fun consumeMediaLaunch_onlyClearsMatchingToken() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)
        val token = vm.uiState.value.mediaLaunch!!.token

        // 过期 token 不清除当前指令
        vm.consumeMediaLaunch(token - 1)
        assertNotNull(vm.uiState.value.mediaLaunch)

        vm.consumeMediaLaunch(token)
        assertNull(vm.uiState.value.mediaLaunch)
    }

    @Test
    fun mediaLaunchError_clearsLaunchAndStopsLoading() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)
        val token = vm.uiState.value.mediaLaunch!!.token

        vm.onMediaLaunchError(token, "item-1", IllegalArgumentException("bad media"))

        assertNull(vm.uiState.value.mediaLaunch)
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(PlayerFailureKind.Unknown, vm.uiState.value.error?.kind)
    }

    @Test
    fun load_movieWithoutEpisodes_hasNoPlaylistSeed() = runTest(testDispatcher) {
        val vm = viewModel()

        vm.load("movie-1", resumeTicks = null)

        assertNull(vm.uiState.value.playlistSeed)
        assertNotNull(vm.uiState.value.mediaLaunch)
    }

    @Test
    fun playerListenerCallbacks_roundTripLoadingAndErrors() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)

        vm.updatePlayerLoading(false)
        assertFalse(vm.uiState.value.isLoading)

        vm.updateError(
            PlayerPlaybackError(PlayerFailureKind.Network, "itemId=item-1, code=ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"),
        )
        assertEquals(PlayerFailureKind.Network, vm.uiState.value.error?.kind)
        assertFalse(vm.uiState.value.isLoading)

        // READY 说明这条内容出画面了：可恢复类的旧错误必须被清掉
        vm.onPlaybackReady()
        assertNull(vm.uiState.value.error)

        vm.onMediaItemTransition("item-9")
        assertEquals("item-9", vm.uiState.value.currentItemId)
    }

    @Test
    fun subtitleChoice_rememberThenRead_returnsSameValue() {
        val vm = viewModel()

        // 未选择时无记忆：不自动开字幕
        assertNull(vm.currentSubtitleChoice())

        vm.rememberSubtitleTrack("sub-2-0")
        assertEquals("sub-2-0", vm.currentSubtitleChoice())
    }

    @Test
    fun subtitleChoice_explicitOff_rememberedAsOff() {
        val vm = viewModel()

        vm.rememberSubtitleTrack("off")
        assertEquals("off", vm.currentSubtitleChoice())

        // 用户重新选择轨道后覆盖记忆
        vm.rememberSubtitleTrack("sub-1-0")
        assertEquals("sub-1-0", vm.currentSubtitleChoice())
    }

    private fun putQueue(vararg itemIds: String) {
        RandomPlaybackQueueRegistry.put(
            RandomPlaybackQueueSeed(
                userId = session.userId,
                libraryId = "view-1",
                itemIds = itemIds.toList(),
                currentItemId = itemIds.first(),
            ),
        )
    }

    @Test
    fun load_withRandomQueue_recordsQueueAndCurrentIndex() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val vm = viewModel()

        vm.load("m-1", resumeTicks = null)

        val state = vm.uiState.value
        assertEquals(listOf("m-1", "m-2", "m-3"), state.randomQueueItemIds)
        assertEquals(0, state.randomQueueIndex)
        assertNotNull(state.mediaLaunch)
    }

    @Test
    fun load_fromQueueMiddle_recordsExactIndex() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val vm = viewModel()

        vm.load("m-2", resumeTicks = null)

        val state = vm.uiState.value
        assertEquals(listOf("m-1", "m-2", "m-3"), state.randomQueueItemIds)
        assertEquals(1, state.randomQueueIndex)
    }

    @Test
    fun load_withoutQueue_hasNullQueue() = runTest(testDispatcher) {
        val vm = viewModel()

        vm.load("m-1", resumeTicks = null)

        assertNull(vm.uiState.value.randomQueueItemIds)
    }

    @Test
    fun playNext_movesToNextItemAndAdvancesIndex() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.playNext()

        val state = vm.uiState.value
        assertEquals("m-2", state.currentItemId)
        assertEquals(1, state.randomQueueIndex)
        assertEquals(listOf("m-1", "m-2", "m-3"), state.randomQueueItemIds)
        assertEquals(listOf("m-1", "m-2"), repository.startedItemIds)

        consumePendingMediaLaunch(vm)
        vm.playNext()

        val nextState = vm.uiState.value
        assertEquals("m-3", nextState.currentItemId)
        assertEquals(2, nextState.randomQueueIndex)
        assertEquals(listOf("m-1", "m-2", "m-3"), repository.startedItemIds)
    }

    @Test
    fun playNext_atQueueEnd_doesNothing() = runTest(testDispatcher) {
        putQueue("m-1", "m-2")
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        vm.playNext()
        assertEquals("m-2", vm.uiState.value.currentItemId)

        // 队尾：不再切集，保持当前项与启动次数；下标停在队尾不越界
        vm.playNext()

        assertEquals("m-2", vm.uiState.value.currentItemId)
        assertEquals(1, vm.uiState.value.randomQueueIndex)
        assertEquals(listOf("m-1", "m-2"), repository.startedItemIds)
    }

    @Test
    fun playNext_withoutQueue_isNoOp() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)

        vm.playNext()

        assertEquals(listOf("m-1"), repository.startedItemIds)
        assertNull(vm.uiState.value.randomQueueItemIds)
    }

    @Test
    fun hasNextInQueue_tracksQueuePosition() = runTest(testDispatcher) {
        putQueue("m-1", "m-2")
        val vm = viewModel()
        vm.load("m-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        assertTrue(vm.hasNextInQueue())
        vm.playNext()
        // 队尾：无下一项
        assertFalse(vm.hasNextInQueue())
    }

    @Test
    fun playNext_withoutQueueButWithPlaylist_advancesSeedEpisode() = runTest(testDispatcher) {
        val episodes = listOf(
            BaseItem(
                id = "e-1", name = "第一集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
            BaseItem(
                id = "e-2", name = "第二集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
        )
        val repository = object : PlayableRepository() {
            override suspend fun getUserItem(
                session: EmbySession,
                itemId: String,
                query: Map<String, Any?>,
            ): BaseItem = episodes.firstOrNull { it.id == itemId }
                ?: BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

            override suspend fun getShowEpisodes(
                session: EmbySession,
                seriesId: String,
                query: Map<String, Any?>,
            ) = ItemsPage(items = episodes, totalRecordCount = episodes.size)
        }
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        // 种子已按季构建：当前集有名称与剧集名
        assertEquals("第一集", vm.uiState.value.currentItemName)
        assertEquals("剧集A", vm.uiState.value.currentItemSubtitle)

        assertTrue(vm.hasNextInQueue())
        vm.playNext()

        val state = vm.uiState.value
        assertEquals("e-2", state.currentItemId)
        assertEquals("第二集", state.currentItemName)
        assertFalse(vm.hasNextInQueue())
    }

    @Test
    fun playNext_withRandomQueuePrefersQueueOverPlaylist() = runTest(testDispatcher) {
        val episodes = listOf(
            BaseItem(
                id = "e-1", name = "第一集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
            BaseItem(
                id = "e-2", name = "第二集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
        )
        val repository = object : PlayableRepository() {
            override suspend fun getUserItem(
                session: EmbySession,
                itemId: String,
                query: Map<String, Any?>,
            ): BaseItem = episodes.firstOrNull { it.id == itemId }
                ?: BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

            override suspend fun getShowEpisodes(
                session: EmbySession,
                seriesId: String,
                query: Map<String, Any?>,
            ) = ItemsPage(items = episodes, totalRecordCount = episodes.size)
        }
        // 随机队列进入优先于播放列表：队列必须在 load 前入注册表，load 时才解析得到
        putQueue("e-1", "m-9")
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.playNext()

        assertEquals("m-9", vm.uiState.value.currentItemId)
    }

    @Test
    fun playNext_whileMediaLaunchPending_doesNotSkipItem() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)
        val initialLaunch = vm.uiState.value.mediaLaunch
        assertNotNull(initialLaunch)
        vm.consumeMediaLaunch(initialLaunch!!.token)

        vm.playNext()
        val pendingLaunch = vm.uiState.value.mediaLaunch
        assertNotNull(pendingLaunch)
        assertEquals("m-2", pendingLaunch!!.itemId)

        // UI 尚未消费 m-2 的启动指令时，第二次 next 不能覆盖该指令并直接跳到 m-3。
        vm.playNext()

        assertEquals("m-2", vm.uiState.value.currentItemId)
        assertEquals("m-2", vm.uiState.value.mediaLaunch?.itemId)
        assertEquals(listOf("m-1", "m-2"), repository.startedItemIds)
    }

    @Test
    fun playNext_whileSwitchInFlight_isIgnored() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val switchStarted = CompletableDeferred<Unit>()
        val releaseSwitch = CompletableDeferred<Unit>()
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession {
                if (itemId == "m-2") {
                    switchStarted.complete(Unit)
                    try {
                        releaseSwitch.await()
                    } catch (e: CancellationException) {
                        throw e
                    }
                }
                return super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
            }
        }
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)
        val initialLaunch = vm.uiState.value.mediaLaunch
        assertNotNull(initialLaunch)
        vm.consumeMediaLaunch(initialLaunch!!.token)

        vm.playNext()
        assertTrue(switchStarted.isCompleted)

        // 网络切集尚未完成时，重复 next 不能取消并重启同一请求或改写目标。
        vm.playNext()
        releaseSwitch.complete(Unit)
        advanceUntilIdle()

        assertEquals("m-2", vm.uiState.value.currentItemId)
        assertEquals(listOf("m-1", "m-2"), repository.startedItemIds)
    }

    @Test
    fun detailPlayback_reusesCurrentEpisodeForTitleAndArtwork() = runTest(testDispatcher) {
        var reads = 0
        val episodes = object : AbstractList<BaseItem>() {
            override val size = 10
            override fun get(index: Int): BaseItem {
                reads++
                return episodeItem("e-$index", "Episode $index", 1, index)
            }
        }
        PlaybackPlaylistRegistry.put(PlaybackPlaylistSeed(session.userId, "show", "season", episodes, "e-9"))
        val vm = viewModel()
        vm.load("e-9", null)
        assertEquals("Episode 9", vm.uiState.value.currentItemName)
        // 一次定位，按下标取当前集。后续查询按钮可用性不再扫描或读取条目。
        assertEquals(episodes.size + 1, reads)
        repeat(10) {
            assertTrue(vm.hasPreviousInQueue())
            assertFalse(vm.hasNextInQueue())
        }
        assertEquals(episodes.size + 1, reads)
    }

    @Test
    fun directEpisode_keepsMetadataWhenSeasonFails_andDoesNotRefetch() = runTest(testDispatcher) {
        val chapters = listOf(Chapter(startPositionTicks = 100L, chapterIndex = 0))
        var itemRequests = 0
        var chapterRequests = 0
        var seasonRequests = 0
        val repository = object : PlayableRepository() {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>): BaseItem {
                itemRequests++
                return episodeItem(itemId, "Pilot", 1, 1).copy(
                    seriesId = "series", seasonId = "season",
                    chapters = if ("Chapters" in query["Fields"].toString().split(',')) chapters else emptyList(),
                )
            }

            override suspend fun getItemChapters(session: EmbySession, itemId: String): List<Chapter> {
                chapterRequests++
                return chapters
            }

            override suspend fun getShowEpisodes(session: EmbySession, seriesId: String, query: Map<String, Any?>): ItemsPage<BaseItem> {
                seasonRequests++
                throw java.io.IOException("season unavailable")
            }
        }
        val vm = viewModel(repository)
        vm.load("one", null)
        advanceUntilIdle()
        val state = vm.uiState.value
        assertEquals("Pilot", state.currentItemName)
        assertEquals(chapters, state.chapters)
        assertNull(state.playlistSeed)
        assertEquals(1, seasonRequests)
        assertEquals(1, itemRequests)
        assertEquals(0, chapterRequests)
    }

    @Test
    fun load_movieWithoutSeed_resolvesDisplayNameFromItem() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("m-1", resumeTicks = null)

        val state = vm.uiState.value
        assertEquals("Movie m-1", state.currentItemName)
        assertEquals("", state.currentItemSubtitle)
    }

    @Test
    fun onPlayerExit_cancelsInFlightDisplayInfoLookup() = runTest(testDispatcher) {
        val metadataStarted = CompletableDeferred<Unit>()
        val metadataCancelled = CompletableDeferred<Unit>()
        val releaseMetadata = CompletableDeferred<Unit>()
        val repository = object : PlayableRepository() {
            override suspend fun getUserItem(
                session: EmbySession,
                itemId: String,
                query: Map<String, Any?>,
            ): BaseItem {
                if (query["Fields"] == DISPLAY_INFO_FIELDS) {
                    metadataStarted.complete(Unit)
                    try {
                        releaseMetadata.await()
                    } catch (e: CancellationException) {
                        metadataCancelled.complete(Unit)
                        throw e
                    }
                    return BaseItem(id = itemId, name = "Late title", type = "Movie")
                }
                throw java.io.IOException("combined metadata unavailable")
            }
        }
        val vm = viewModel(repository)
        vm.load("m-1", resumeTicks = null)
        assertTrue(metadataStarted.isCompleted)

        vm.onPlayerExit()

        assertTrue(metadataCancelled.isCompleted)
        releaseMetadata.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.currentItemName)
    }

    @Test
    fun playPrevious_inQueue_movesBackAndKeepsIndexSynced() = runTest(testDispatcher) {
        putQueue("m-1", "m-2", "m-3")
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("m-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        assertEquals(1, vm.uiState.value.randomQueueIndex)

        assertTrue(vm.hasPreviousInQueue())
        vm.playPrevious()

        val state = vm.uiState.value
        assertEquals("m-1", state.currentItemId)
        assertEquals(0, state.randomQueueIndex)
        assertEquals(listOf("m-2", "m-1"), repository.startedItemIds)
        // 队首：无上一项
        assertFalse(vm.hasPreviousInQueue())
        vm.playPrevious()
        assertEquals("m-1", vm.uiState.value.currentItemId)
    }

    @Test
    fun playPrevious_withPlaylist_movesToPreviousEpisode() = runTest(testDispatcher) {
        val episodes = listOf(
            BaseItem(
                id = "e-1", name = "第一集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
            BaseItem(
                id = "e-2", name = "第二集", type = "Episode", seriesName = "剧集A",
                seriesId = "series-1", seasonId = "season-1",
            ),
        )
        val repository = object : PlayableRepository() {
            override suspend fun getUserItem(
                session: EmbySession,
                itemId: String,
                query: Map<String, Any?>,
            ): BaseItem = episodes.firstOrNull { it.id == itemId }
                ?: BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

            override suspend fun getShowEpisodes(
                session: EmbySession,
                seriesId: String,
                query: Map<String, Any?>,
            ) = ItemsPage(items = episodes, totalRecordCount = episodes.size)
        }
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        assertTrue(vm.hasPreviousInQueue())
        vm.playPrevious()

        val state = vm.uiState.value
        assertEquals("e-1", state.currentItemId)
        assertEquals("第一集", state.currentItemName)
        assertFalse(vm.hasPreviousInQueue())
    }

    // region 顶栏集号与片尾自动连播

    private fun episodeItem(id: String, name: String, season: Int, number: Int) = BaseItem(
        id = id,
        name = name,
        type = "Episode",
        seriesName = "剧集A",
        seriesId = "series-1",
        seasonId = "season-$season",
        parentIndexNumber = season,
        indexNumber = number,
    )

    /** 两季各两集：季内切集、季末跨季与目录失败都跑在这个夹具上 */
    private inner class TwoSeasonRepository : PlayableRepository() {
        var seasonOne = listOf(
            episodeItem("e-1", "第一集", season = 1, number = 1),
            episodeItem("e-2", "第二集", season = 1, number = 2),
        )
        val seasonTwo = listOf(
            episodeItem("e-3", "下一季首集", season = 2, number = 1),
            episodeItem("e-4", "下一季次集", season = 2, number = 2),
        )
        private val all get() = seasonOne + seasonTwo

        var catalogQueries = 0
        var failCatalog = false
        var catalogGate: CompletableDeferred<Unit>? = null
        var playbackGate: CompletableDeferred<Unit>? = null

        override suspend fun startPlayback(
            session: EmbySession,
            itemId: String,
            mediaSourceId: String?,
            audioIndex: Int?,
            subtitleIndex: Int?,
        ): PlaybackSession {
            playbackGate?.await()
            return super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
        }

        override suspend fun getUserItem(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): BaseItem = all.firstOrNull { it.id == itemId }
            ?: BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

        override suspend fun getShowEpisodes(
            session: EmbySession,
            seriesId: String,
            query: Map<String, Any?>,
        ): ItemsPage<BaseItem> {
            val seasonId = query["SeasonId"] as String?
            if (seasonId != null) {
                val items = when (seasonId) {
                    "season-1" -> seasonOne
                    "season-2" -> seasonTwo
                    else -> emptyList()
                }
                return ItemsPage(items = items, totalRecordCount = items.size)
            }
            catalogQueries += 1
            if (failCatalog) throw java.io.IOException("catalog unavailable")
            catalogGate?.await()
            return ItemsPage(items = all, totalRecordCount = all.size)
        }
    }

    /** 只覆盖自动连播偏好的可写假实现，其余委托 NoOp */
    private class FakeAutoPlaySettingsStore(
        var autoPlayNext: Boolean = true,
    ) : SettingsStore by NoOpSettingsStore {
        override suspend fun playbackPreferences() = PlaybackPreferences(autoPlayNextEnabled = autoPlayNext)
        override suspend fun autoPlayNextEnabled(): Boolean = autoPlayNext
        override suspend fun setAutoPlayNextEnabled(value: Boolean) {
            autoPlayNext = value
        }
    }

    @Test
    fun load_episodeWithNumbers_showsSeriesAndEpisodeCode() = runTest(testDispatcher) {
        val vm = viewModel(TwoSeasonRepository())

        vm.load("e-1", resumeTicks = null)

        val state = vm.uiState.value
        assertEquals("第一集", state.currentItemName)
        assertEquals("剧集A · S1E1", state.currentItemSubtitle)
    }

    @Test
    fun load_movie_showsNoEpisodeCodePlaceholder() = runTest(testDispatcher) {
        val vm = viewModel()

        vm.load("m-1", resumeTicks = null)

        assertEquals("Movie m-1", vm.uiState.value.currentItemName)
        // 电影没有季集号：副标题为空串，顶栏不渲染占位
        assertEquals("", vm.uiState.value.currentItemSubtitle)
    }

    @Test
    fun load_andSetAutoPlayNextEnabled_reflectsStateAndPersists() = runTest(testDispatcher) {
        val store = FakeAutoPlaySettingsStore(autoPlayNext = true)
        val vm = viewModel(TwoSeasonRepository(), settingsStore = store)

        vm.load("e-1", resumeTicks = null)
        assertTrue(vm.uiState.value.autoPlayNextEnabled)

        vm.setAutoPlayNextEnabled(false)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.autoPlayNextEnabled)
        assertFalse(store.autoPlayNextEnabled())
    }

    @Test
    fun setAutoPlayNextEnabled_olderFailureCannotOverwriteLatestChoice() = runTest(testDispatcher) {
        val firstWrite = CompletableDeferred<Unit>()
        val store = object : SettingsStore by NoOpSettingsStore {
            var saved = true
            var writes = 0
            override suspend fun playbackPreferences() = PlaybackPreferences(autoPlayNextEnabled = saved)
            override suspend fun autoPlayNextEnabled() = saved
            override suspend fun setAutoPlayNextEnabled(value: Boolean) {
                if (++writes == 1) {
                    firstWrite.await()
                    throw java.io.IOException("first write failed")
                }
                saved = value
            }
        }
        val vm = viewModel(TwoSeasonRepository(), settingsStore = store)
        vm.load("e-1", resumeTicks = null)

        vm.setAutoPlayNextEnabled(false)
        vm.setAutoPlayNextEnabled(true)
        vm.setAutoPlayNextEnabled(false)
        firstWrite.complete(Unit)
        advanceUntilIdle()

        assertFalse(store.saved)
        assertFalse(vm.uiState.value.autoPlayNextEnabled)
    }

    @Test
    fun setAutoPlayNextEnabled_failedWriteRollsBackAndShowsError() = runTest(testDispatcher) {
        val store = object : SettingsStore by NoOpSettingsStore {
            override suspend fun setAutoPlayNextEnabled(value: Boolean) {
                throw java.io.IOException("write failed")
            }
        }
        val vm = viewModel(TwoSeasonRepository(), settingsStore = store)
        vm.load("e-1", resumeTicks = null)

        vm.setAutoPlayNextEnabled(false)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.autoPlayNextEnabled)
        assertNotNull(vm.uiState.value.playlistNoticeRes)
    }

    @Test
    fun setDisplayAspectMode_reflectsStateAndPersists() = runTest(testDispatcher) {
        val store = object : SettingsStore by NoOpSettingsStore {
            var saved: DisplayAspectMode = DEFAULT_DISPLAY_ASPECT_MODE
            override suspend fun playbackPreferences() = PlaybackPreferences(displayAspectMode = saved)
            override suspend fun setDisplayAspectMode(value: DisplayAspectMode) {
                saved = value
            }
        }
        val vm = viewModel(TwoSeasonRepository(), settingsStore = store)
        vm.load("e-1", resumeTicks = null)
        assertEquals(DisplayAspectMode.FIT, vm.uiState.value.displayAspectMode)

        vm.setDisplayAspectMode(DisplayAspectMode.RATIO_16_9)
        advanceUntilIdle()

        assertEquals(DisplayAspectMode.RATIO_16_9, vm.uiState.value.displayAspectMode)
        assertEquals(DisplayAspectMode.RATIO_16_9, store.playbackPreferences().displayAspectMode)
    }

    @Test
    fun setDisplayAspectMode_failedWriteKeepsAppliedModeWithNotice() = runTest(testDispatcher) {
        // 比例是即时可视偏好：落盘失败不回滚已生效的观感，只提示一次
        val store = object : SettingsStore by NoOpSettingsStore {
            override suspend fun setDisplayAspectMode(value: DisplayAspectMode) {
                throw java.io.IOException("write failed")
            }
        }
        val vm = viewModel(TwoSeasonRepository(), settingsStore = store)
        vm.load("e-1", resumeTicks = null)

        vm.setDisplayAspectMode(DisplayAspectMode.CROP)
        advanceUntilIdle()

        assertEquals(DisplayAspectMode.CROP, vm.uiState.value.displayAspectMode)
        assertNotNull(vm.uiState.value.playlistNoticeRes)
    }

    @Test
    fun onPlaybackEnded_withSettingDisabled_doesNotAdvance() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository, settingsStore = FakeAutoPlaySettingsStore(autoPlayNext = false))
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals("e-1", vm.uiState.value.currentItemId)
        assertEquals(listOf("e-1"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_advancesWithinSeasonWithoutCatalogRequest() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("e-2", state.currentItemId)
        assertEquals("第二集", state.currentItemName)
        assertEquals("剧集A · S1E2", state.currentItemSubtitle)
        // 季内目标已可确定：不能多发一次全剧目录请求
        assertEquals(0, repository.catalogQueries)
        assertEquals(listOf("e-1", "e-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_atSeasonEnd_entersNextSeasonAndReplacesSeed() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("e-3", state.currentItemId)
        assertEquals(1, repository.catalogQueries)
        // 顶栏列表整体换成新一季，不会继到旧季列表
        assertEquals("season-2", state.playlistSeed?.seasonId)
        assertEquals(listOf("e-3", "e-4"), state.playlistSeed?.episodes?.map { it.id })
        assertEquals("下一季首集", state.currentItemName)
        assertEquals("剧集A · S2E1", state.currentItemSubtitle)
        assertEquals(listOf("e-2", "e-3"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_atSeriesEnd_staysWithoutMessage() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-4", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        val state = vm.uiState.value
        // 确认没有下一集：停留片尾结束态，不报错
        assertEquals("e-4", state.currentItemId)
        assertNull(state.playlistNoticeRes)
        assertEquals(listOf("e-4"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_whenCatalogLookupFails_showsMessageAndKeepsState() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        repository.failCatalog = true
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        val seedBefore = vm.uiState.value.playlistSeed

        vm.onPlaybackEnded()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("e-2", state.currentItemId)
        assertEquals(seedBefore, state.playlistSeed)
        assertNotNull(state.playlistNoticeRes)
        assertEquals(listOf("e-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_whenCatalogLookupTimesOut_showsMessageAndKeepsState() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        // 永不返回的目录请求：有界超时不能只靠假设，必须验证到提示落地
        repository.catalogGate = CompletableDeferred()
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        // 超过 ViewModel 里的 15s 解析上限
        advanceTimeBy(16_000L)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("e-2", state.currentItemId)
        assertNotNull(state.playlistNoticeRes)
        assertEquals(listOf("e-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_whenUserSwitchesDuringLookup_lateResultIgnored() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val gate = CompletableDeferred<Unit>()
        repository.catalogGate = gate
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        // 用户手动点了列表里的本集上一集：跨季结果晚到也不能覆盖手动目标
        vm.switchTo(repository.seasonOne.first())
        gate.complete(Unit)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("e-1", state.currentItemId)
        assertEquals(listOf("e-2", "e-1"), repository.startedItemIds)
        assertNull(state.playlistNoticeRes)
    }

    @Test
    fun onPlaybackEnded_whenPlayerExitsDuringLookup_lateResultIgnored() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val gate = CompletableDeferred<Unit>()
        repository.catalogGate = gate
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        vm.onPlayerExit()
        gate.complete(Unit)
        advanceUntilIdle()

        // 退出后注册表会被 UI 清空；这里只验证晚到的目录结果不再切集也不弹提示
        assertEquals("e-2", vm.uiState.value.currentItemId)
        assertNull(vm.uiState.value.playlistNoticeRes)
        assertEquals(listOf("e-2"), repository.startedItemIds)
    }

    @Test
    fun cancelPendingAutoNext_whileCatalogInFlight_discardsLateResult() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val gate = CompletableDeferred<Unit>()
        repository.catalogGate = gate
        val vm = viewModel(repository)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        assertEquals(1, repository.catalogQueries)

        vm.cancelPendingAutoNext()
        gate.complete(Unit)
        advanceUntilIdle()

        // 用户在片尾拖回本集：晚到的目录结果不得把下一季顶上来
        assertEquals("e-2", vm.uiState.value.currentItemId)
        assertNull(vm.uiState.value.playlistNoticeRes)
        assertEquals(listOf("e-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_withSettingTurnedOffDuringLookup_doesNotSwitch() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val gate = CompletableDeferred<Unit>()
        repository.catalogGate = gate
        val settingsStore = FakeAutoPlaySettingsStore()
        val vm = viewModel(repository, settingsStore = settingsStore)
        vm.load("e-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        // 目录请求在途期间用户去设置页关掉了开关
        settingsStore.autoPlayNext = false
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("e-2", vm.uiState.value.currentItemId)
        assertEquals(listOf("e-2"), repository.startedItemIds)
    }

    @Test
    fun cancelPendingAutoNext_duringPlaybackRequest_keepsCurrentAndAllowsLaterEof() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        val gate = CompletableDeferred<Unit>()
        repository.playbackGate = gate

        vm.onPlaybackEnded()
        assertTrue(vm.uiState.value.isLoading)
        vm.cancelPendingAutoNext()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("e-1", vm.uiState.value.currentItemId)
        assertNull(vm.uiState.value.mediaLaunch)
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(listOf("e-1"), repository.startedItemIds)
        vm.onPlaybackEnded()
        advanceUntilIdle()
        assertEquals("e-2", vm.uiState.value.currentItemId)
    }

    @Test
    fun onPlaybackEnded_singleEpisodeSeasonLoadedDirectly_advancesToNextSeason() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository().apply { seasonOne = seasonOne.take(1) }
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        assertNull(vm.uiState.value.playlistSeed)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals("e-3", vm.uiState.value.currentItemId)
        assertEquals("season-2", vm.uiState.value.playlistSeed?.seasonId)
    }

    @Test
    fun onPlaybackEnded_ambiguousSeason_doesNotAdvanceButManualNextStillWorks() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository().apply {
            seasonOne = listOf(seasonOne.first(), seasonOne.last().copy(indexNumber = 1))
        }
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals("e-1", vm.uiState.value.currentItemId)
        assertEquals(0, repository.catalogQueries)
        vm.playNext()
        advanceUntilIdle()
        assertEquals("e-2", vm.uiState.value.currentItemId)
    }

    @Test
    fun onPlaybackEnded_repeatedCalls_decideOnce() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        // 重复 EOF（同一集多次观测）不能连跳两集
        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals("e-2", vm.uiState.value.currentItemId)
        assertEquals(listOf("e-1", "e-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_atRandomQueueEnd_doesNotQueryCatalog() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        putQueue("m-1", "m-2")
        val vm = viewModel(repository)
        vm.load("m-2", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        vm.onPlaybackEnded()
        advanceUntilIdle()

        val state = vm.uiState.value
        // 随机队列队尾：按现行为停留，不走跨季目录解析
        assertEquals("m-2", state.currentItemId)
        assertEquals(0, repository.catalogQueries)
        assertNull(state.playlistNoticeRes)
        assertEquals(listOf("m-2"), repository.startedItemIds)
    }

    @Test
    fun onPlaybackEnded_whileMediaLaunchPending_isIgnored() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        assertNotNull(vm.uiState.value.mediaLaunch)

        // UI 尚未消费启动指令时到达的结束态不算真片尾，不能提前跳集
        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals(listOf("e-1"), repository.startedItemIds)

        consumePendingMediaLaunch(vm)
        vm.onPlaybackEnded()
        advanceUntilIdle()

        assertEquals("e-2", vm.uiState.value.currentItemId)
    }
    // endregion

    private val dolbyVisionFailure = PlayerPlaybackError(
        kind = PlayerFailureKind.DolbyVisionUnsupported,
        detail = "缺少解码组件 video/dolby-vision: codecs=dvhe.05.06, profile=5, itemId=item-1",
    )

    @Test
    fun onVideoPathFailure_withUnplayableDolbyVision_setsErrorAndStopsLoading() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)

        vm.onVideoPathFailure(dolbyVisionFailure)

        val state = vm.uiState.value
        assertEquals(PlayerFailureKind.DolbyVisionUnsupported, state.error?.kind)
        assertEquals(false, state.isLoading)
        // 本机没有解码器：重试必然同样失败，所以类别标成不可恢复，卡片不给重试
        assertFalse(state.error!!.kind.recoverable)
    }

    @Test
    fun onPlaybackReady_keepsVideoPathFailureButClearsRecoverableError() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)

        // READY 通常晚于轨道事件：无差别清空等于回到有声无画没提示
        vm.onVideoPathFailure(dolbyVisionFailure)
        vm.onPlaybackReady()
        assertEquals(PlayerFailureKind.DolbyVisionUnsupported, vm.uiState.value.error?.kind)

        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Network, "itemId=item-1"))
        vm.onPlaybackReady()
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun onVideoPathFailure_whenVideoTrackSelectedAgain_clearsOnlyItsOwnError() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.onVideoPathFailure(dolbyVisionFailure)
        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Server, "itemId=item-1, status=500"))

        // 下一次轨道评估视频轨被选中：只清轨道事实那类，服务器错误归它自己的路径管
        vm.onVideoPathFailure(null)

        assertEquals(PlayerFailureKind.Server, vm.uiState.value.error?.kind)
    }

    @Test
    fun onMediaItemTransition_discardsPreviousItemFailure() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.onVideoPathFailure(dolbyVisionFailure)

        // 连播换集可能换到能出画面的一集，上一条目的失败必须作废；新条目由自己的轨道事件重新判定
        vm.onMediaItemTransition("e-2")

        assertNull(vm.uiState.value.error)
    }

    @Test
    fun retry_reloadsSameItemAndClearsError() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        val startedAfterLoad = repository.startedItemIds.size
        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Network, "itemId=item-1"))

        vm.retry()

        // load 按 (itemId, resumeTicks) 去重，重试必须先清去重键才会真的重新请求
        assertEquals(startedAfterLoad + 1, repository.startedItemIds.size)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun retry_afterPlaylistSwitch_reloadsCurrentEpisode() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("item-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        vm.switchTo(BaseItem(id = "item-2", name = "E2", type = "Episode"))
        assertEquals("item-2", vm.uiState.value.currentItemId)
        consumePendingMediaLaunch(vm)
        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Network, "itemId=item-2"))

        vm.retry()

        // 切集后 loadedKey 必须跟着换：否则用户点「重试」会被拉回本次会话的初始集
        assertEquals("item-2", repository.startedItemIds.last())
        assertEquals("item-2", vm.uiState.value.currentItemId)
    }

    @Test
    fun retry_afterStartPlaybackFailure_keepsDetailPageSourceAndTracks() = runTest(testDispatcher) {
        val repository = PlayableRepository().apply {
            failNextStartPlayback = EmbyHttpException("Items/item-1/PlaybackInfo", 500)
        }
        val vm = viewModel(repository, options = PlaybackOptions("item-1", "source-4k", 2, 5))

        vm.load("item-1", resumeTicks = null)
        assertEquals(PlayerFailureKind.Server, vm.uiState.value.error?.kind)
        assertEquals(1, repository.startPlaybackOptions.size)

        vm.retry()

        // 第二次请求必须与第一次携带同一套详情页预选，否则重试会静默回落到服务端默认源/轨/字幕
        assertEquals(2, repository.startPlaybackOptions.size)
        assertEquals(repository.startPlaybackOptions[0], repository.startPlaybackOptions[1])
        assertEquals(Triple("source-4k", 2, 5), repository.startPlaybackOptions[1])
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun retry_afterSuccessfulLoad_doesNotReplayConsumedOptions() = runTest(testDispatcher) {
        // 成功路径保持“已消费”：起播成功后的重试不重新套用详情页预选
        val repository = PlayableRepository()
        val vm = viewModel(repository, options = PlaybackOptions("item-1", "source-4k", 2, 5))

        vm.load("item-1", resumeTicks = null)
        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Network, "itemId=item-1"))
        vm.retry()

        assertEquals(2, repository.startPlaybackOptions.size)
        assertEquals(Triple<String?, Int?, Int?>(null, null, null), repository.startPlaybackOptions[1])
    }

    @Test
    fun failedStart_doesNotShareOptionsWithAnotherPlayer() = runTest(testDispatcher) {
        val repository = PlayableRepository().apply {
            failNextStartPlayback = EmbyHttpException("Items/item-1/PlaybackInfo", 500)
        }
        val vm = viewModel(repository, options = PlaybackOptions("item-1", "source-4k", 2, 5))

        vm.load("item-1", resumeTicks = null)
        vm.onPlayerExit()

        // 失败的预选不能留到下一次播放（很可能是另一个条目）时误用
        viewModel(repository).load("item-2", null)
        assertEquals(Triple<String?, Int?, Int?>(null, null, null), repository.startPlaybackOptions.last())
    }

    @Test
    fun mediaLaunchError_removesUnstartedSessionFromRegistry() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("unstarted-item", resumeTicks = null)
        val launch = checkNotNull(vm.uiState.value.mediaLaunch)
        assertTrue(PlaybackSessionRegistry.contains(launch.mediaId))

        vm.onMediaLaunchError(launch.token, "unstarted-item", IllegalArgumentException("bad media"))

        // setMediaItem 从未执行：条目与其中 token 不能留到进程结束
        assertFalse(PlaybackSessionRegistry.contains(launch.mediaId))
    }

    @Test
    fun onPlayerExit_removesUnstartedSessionButKeepsPlayingOne() = runTest(testDispatcher) {
        val vm = viewModel()
        // A：启动指令未被消费就返回
        vm.load("exited-item", resumeTicks = null)
        val exitedMediaId = checkNotNull(vm.uiState.value.mediaLaunch).mediaId
        assertTrue(PlaybackSessionRegistry.contains(exitedMediaId))
        vm.onPlayerExit()
        assertFalse(PlaybackSessionRegistry.contains(exitedMediaId))
        assertTrue(vm.uiState.value.isExitingPlayback)
        assertNull(vm.uiState.value.mediaLaunch)
        vm.recoverPlayback()
        assertNull(vm.uiState.value.mediaLaunch)

        // B：指令已被 UI 消费（正在播放）：回收归 Service，退出路径不能误删
        val playingVm = viewModel()
        playingVm.load("playing-item", resumeTicks = null)
        val playingMediaId = checkNotNull(playingVm.uiState.value.mediaLaunch).mediaId
        consumePendingMediaLaunch(playingVm)
        playingVm.onPlayerExit()
        assertTrue(PlaybackSessionRegistry.contains(playingMediaId))
    }

    @Test
    fun playbackErrorOf_neverCarriesExceptionMessageIntoDetail() {
        val leakyMessage = "Response for http://192.0.2.10:8096/videos/stream?api_key=SECRET: 500"

        val network = playbackErrorOf("item-1", IOException(leakyMessage))
        val unknown = playbackErrorOf("item-1", IllegalStateException(leakyMessage, IOException("reset")))

        for (detail in listOf(network.detail, unknown.detail)) {
            assertFalse(detail, detail.contains("api_key"))
            assertFalse(detail, detail.contains("SECRET"))
            assertFalse(detail, detail.contains("192.0.2.10"))
            assertTrue(detail, detail.contains("itemId=item-1"))
        }
        // 类名要留着：不看 message 也要能分清是 IO 还是程序异常
        assertTrue(network.detail, network.detail.contains("IOException"))
        assertTrue(unknown.detail, unknown.detail.contains("IllegalStateException"))
        assertTrue(unknown.detail, unknown.detail.contains("cause=IOException"))
    }

    @Test
    fun playbackErrorOf_serverDetailKeepsStatusAndRelativePath() {
        val error = EmbyHttpException(
            path = "/Items/1/PlaybackInfo",
            statusCode = 401,
            body = """{"message":"Invalid token for request http://192.0.2.10:8096/x?api_key=SECRET"}""",
        )

        val failure = playbackErrorOf("item-1", error)

        assertEquals(PlayerFailureKind.Server, failure.kind)
        assertFalse(failure.detail, failure.detail.contains("SECRET"))
        // 键名保留、值打码：管理员要能看出是哪种凭据失效，但不该拿到凭据本身。
        // 服务器自己回显在响应体里的主机名不属凭据，path 字段本来就保留同类信息。
        assertTrue(failure.detail, failure.detail.contains("api_key=***"))
        assertTrue(failure.detail, failure.detail.contains("status=401"))
        assertTrue(failure.detail, failure.detail.contains("path=/Items/1/PlaybackInfo"))
    }

    @Test
    fun onMediaItemTransition_sameItemId_preservesVideoPathError() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("item-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        val dvError = PlayerPlaybackError(PlayerFailureKind.DolbyVisionUnsupported, "missing dv")
        vm.onVideoPathFailure(dvError)

        // 同集 replaceMediaItem 刷新系统媒体控制元数据触发的过渡不能抹掉轨道错误卡
        vm.onMediaItemTransition("item-1")
        assertEquals(dvError, vm.uiState.value.error)

        // 真正切到新条目时才清旧错误
        vm.onMediaItemTransition("item-2")
        assertNull(vm.uiState.value.error)
        assertEquals("item-2", vm.uiState.value.currentItemId)
    }

    @Test
    fun recoverPlayback_reloadsSessionAtRememberedPositionAndPreservesPlaylist() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        val originalSeed = vm.uiState.value.playlistSeed
        assertNotNull(originalSeed)

        // 模拟长时间暂停息屏：记录当前播放进度，随后服务回收清空注册表
        vm.rememberPlaybackPosition("e-1", 402_000L)
        PlaybackSessionRegistry.clear()

        vm.recoverPlayback(autoPlay = false)
        advanceUntilIdle()

        val launch = vm.uiState.value.mediaLaunch
        assertNotNull(launch)
        assertEquals("e-1", launch!!.itemId)
        assertEquals(402_000L, launch.startPositionMs)
        assertFalse(launch.autoPlay)
        assertEquals(originalSeed, vm.uiState.value.playlistSeed)
        assertTrue(PlaybackSessionRegistry.contains(launch.mediaId))
    }

    @Test
    fun recoverPlayback_sameSourceKeepsIndependentRegistrationAndStopPosition() = runTest(testDispatcher) {
        var sessionNumber = 0
        val repository = object : PlayableRepository() {
            override suspend fun startPlayback(
                session: EmbySession, itemId: String, mediaSourceId: String?,
                audioIndex: Int?, subtitleIndex: Int?,
            ): PlaybackSession = super.startPlayback(session, itemId, mediaSourceId, audioIndex, subtitleIndex)
                .copy(playSessionId = "playback-${++sessionNumber}")
        }
        val vm = viewModel(repository)
        vm.load("movie-1", resumeTicks = null)
        val original = checkNotNull(vm.uiState.value.mediaLaunch)
        consumePendingMediaLaunch(vm)
        PlaybackSessionRegistry.recordStopPosition(original.mediaId, 25_000L)

        vm.recoverPlayback(resumePositionMs = 25_000L)
        val replacement = checkNotNull(vm.uiState.value.mediaLaunch)

        assertEquals(original.playbackSession.mediaSourceId, replacement.playbackSession.mediaSourceId)
        assertTrue(original.mediaId != replacement.mediaId)
        assertEquals("playback-1", PlaybackSessionRegistry.get(original.mediaId)?.playSessionId)
        assertEquals("playback-2", PlaybackSessionRegistry.get(replacement.mediaId)?.playSessionId)
        assertEquals(25_000L, PlaybackSessionRegistry.takeStopPosition(original.mediaId))
        assertNull(PlaybackSessionRegistry.takeStopPosition(replacement.mediaId))

        vm.onPlayerExit()
        assertTrue(PlaybackSessionRegistry.contains(original.mediaId))
        assertFalse(PlaybackSessionRegistry.contains(replacement.mediaId))
    }

    @Test
    fun recoverPlayback_mergesPlayRequestWhilePlaybackInfoIsInFlight() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)

        val gate = CompletableDeferred<Unit>()
        repository.playbackGate = gate
        vm.recoverPlayback(autoPlay = false)
        assertNull(vm.uiState.value.mediaLaunch)
        vm.recoverPlayback(autoPlay = true)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("e-1", "e-1"), repository.startedItemIds)
        assertEquals(true, vm.uiState.value.mediaLaunch?.autoPlay)
    }

    @Test
    fun recoverPlayback_playRequestUpgradesPublishedPausedLaunch() = runTest(testDispatcher) {
        val repository = PlayableRepository()
        val vm = viewModel(repository)
        vm.load("movie-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        vm.recoverPlayback(autoPlay = false)
        val pausedLaunch = checkNotNull(vm.uiState.value.mediaLaunch)

        vm.recoverPlayback(autoPlay = true)

        assertEquals(listOf("movie-1", "movie-1"), repository.startedItemIds)
        assertEquals(pausedLaunch.copy(autoPlay = true), vm.uiState.value.mediaLaunch)
    }

    @Test
    fun recoverPlayback_keepsConfirmedSeekToBeginningAfterSessionLoss() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load("movie-1", resumeTicks = 900_000_000L)
        consumePendingMediaLaunch(vm)
        vm.rememberPlaybackPosition("movie-1", 100_000L)
        vm.rememberPlaybackPosition("movie-1", 0L)
        PlaybackSessionRegistry.clear()

        vm.recoverPlayback(autoPlay = false)

        assertEquals(0L, vm.uiState.value.mediaLaunch?.startPositionMs)
    }

    @Test
    fun retry_afterRememberedPosition_resumesAtRememberedPositionInsteadOfStart() = runTest(testDispatcher) {
        val repository = TwoSeasonRepository()
        val vm = viewModel(repository)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        vm.rememberPlaybackPosition("e-1", 315_000L)
        vm.updateError(PlayerPlaybackError(PlayerFailureKind.Network, "timeout"))

        vm.retry()
        advanceUntilIdle()

        val launch = vm.uiState.value.mediaLaunch
        assertNotNull(launch)
        assertEquals("e-1", launch!!.itemId)
        assertEquals(315_000L, launch.startPositionMs)
        assertTrue(launch.autoPlay)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun recoverPlayback_preservesSelectedMediaSourceIdAndUsesFreshSession() = runTest(testDispatcher) {
        val capturedMediaSourceIds = mutableListOf<String?>()
        val capturedTokens = mutableListOf<String>()
        val currentSavedSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token-v1",
            userId = "user-1",
        )
        val sessionRepo = FakeSessionRepository(savedSession = currentSavedSession)
        val repo = object : FakeEmbyRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession {
                capturedMediaSourceIds += mediaSourceId
                capturedTokens += session.accessToken
                val resolvedSource = mediaSourceId ?: "default-source"
                return PlaybackSession(
                    itemId = itemId,
                    mediaSourceId = resolvedSource,
                    playSessionId = "ps-${capturedTokens.size}",
                    streamUrl = "${session.serverUrl}/Videos/$itemId/stream",
                    playMethod = PlayMethod.DirectPlay,
                    container = "mkv",
                )
            }
        }
        val vm = PlayerViewModel(
            initialOptions = PlaybackOptions("movie-1", "src-1080p-sdr"),
            embyRepository = repo,
            sessionRepository = sessionRepo,
            settingsStore = NoOpSettingsStore,
        )
        vm.load("movie-1", resumeTicks = null)
        advanceUntilIdle()
        consumePendingMediaLaunch(vm)
        vm.rememberPlaybackPosition("movie-1", 180_000L)

        // 模拟后台期间 token 刷新后触发息屏恢复
        sessionRepo.savedSession = currentSavedSession.copy(accessToken = "token-v2")
        vm.recoverPlayback(autoPlay = false)
        advanceUntilIdle()

        assertEquals(listOf("src-1080p-sdr", "src-1080p-sdr"), capturedMediaSourceIds)
        assertEquals(listOf("token-v1", "token-v2"), capturedTokens)
        assertEquals("token-v2", vm.uiState.value.session?.accessToken)
        assertEquals(180_000L, vm.uiState.value.mediaLaunch?.startPositionMs)
    }

    @Test
    fun recoverPlayback_whenPreemptedBySwitchTo_doesNotOverwriteSwitchedEpisode() = runTest(testDispatcher) {
        val recoverGate = CompletableDeferred<Unit>()
        val repo = TwoSeasonRepository()
        val vm = viewModel(repo)
        vm.load("e-1", resumeTicks = null)
        consumePendingMediaLaunch(vm)
        vm.rememberPlaybackPosition("e-1", 90_000L)

        // 启动 e-1 恢复（挂起），在途用户主动切到 e-2（清掉 gate 让 e-2 立即返回）
        repo.playbackGate = recoverGate
        vm.recoverPlayback(autoPlay = false)
        repo.playbackGate = null
        vm.switchTo(BaseItem(id = "e-2", name = "第二集", type = "Episode"))
        recoverGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("e-2", vm.uiState.value.currentItemId)
        assertEquals("e-2", vm.uiState.value.mediaLaunch?.itemId)
        assertNull(vm.uiState.value.mediaLaunch?.startPositionMs)
    }

    @Test
    fun recoverPlayback_whenPersistedSessionCleared_failsWithoutReusingMemoryToken() = runTest(testDispatcher) {
        var startPlaybackCalls = 0
        val sessionRepo = FakeSessionRepository(
            savedSession = EmbySession(
                serverUrl = "https://emby.example.com",
                accessToken = "token-v1",
                userId = "user-1",
            ),
        )
        val repo = object : FakeEmbyRepository() {
            override suspend fun startPlayback(
                session: EmbySession,
                itemId: String,
                mediaSourceId: String?,
                audioIndex: Int?,
                subtitleIndex: Int?,
            ): PlaybackSession {
                startPlaybackCalls += 1
                return PlaybackSession(
                    itemId = itemId,
                    mediaSourceId = "src-1",
                    playSessionId = "ps-$startPlaybackCalls",
                    streamUrl = "${session.serverUrl}/Videos/$itemId/stream",
                    playMethod = PlayMethod.DirectPlay,
                    container = "mkv",
                )
            }
        }
        val vm = PlayerViewModel(
            embyRepository = repo,
            sessionRepository = sessionRepo,
            settingsStore = NoOpSettingsStore,
        )
        vm.load("movie-1", resumeTicks = null)
        advanceUntilIdle()
        consumePendingMediaLaunch(vm)
        vm.rememberPlaybackPosition("movie-1", 60_000L)

        // 模拟后台期间 401 或退出登录清空了持久化会话
        sessionRepo.savedSession = null
        vm.recoverPlayback(autoPlay = true)
        advanceUntilIdle()

        assertEquals(1, startPlaybackCalls)
        assertNull(vm.uiState.value.mediaLaunch)
        assertNotNull(vm.uiState.value.error)
        assertFalse(vm.uiState.value.isLoading)
    }
}
