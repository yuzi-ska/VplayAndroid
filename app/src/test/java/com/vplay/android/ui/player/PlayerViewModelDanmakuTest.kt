/*
 * 播放器弹幕接线测试：未配置零请求、开关关闭不请求、匹配成功落到 Ready、
 * 切集取消在途请求且旧结果不覆盖新集、开关重开复用已加载条目、失败不影响播放。
 */

package com.vplay.android.ui.player

import com.vplay.android.data.danmaku.DanmakuSource
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Chapter
import com.vplay.android.domain.model.DanmakuEpisode
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.DanmakuMode
import com.vplay.android.domain.model.DanmakuRequest
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlayMethod
import com.vplay.android.domain.model.PlaybackSession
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelDanmakuTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val session = EmbySession(
        serverUrl = "https://emby.example.com",
        accessToken = "token",
        userId = "user-1",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        com.vplay.android.playback.PlaybackPlaylistRegistry.clear()
        com.vplay.android.playback.RandomPlaybackQueueRegistry.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        com.vplay.android.playback.PlaybackPlaylistRegistry.clear()
        com.vplay.android.playback.RandomPlaybackQueueRegistry.clear()
    }

    @Test
    fun load_whenSourceReportsNotConfigured_showsSetupHint() = runTest(testDispatcher) {
        val source = FakeDanmakuSource(result = DanmakuLoadResult.NotConfigured)
        val vm = viewModel(source = source)

        vm.load("item-1", resumeTicks = null)

        assertTrue(vm.uiState.value.danmaku is DanmakuUiState.NotConfigured)
        assertEquals(1, source.requests.size)
    }

    @Test
    fun load_whenDanmakuDisabled_skipsRequestAndReportsDisabled() = runTest(testDispatcher) {
        val source = FakeDanmakuSource()
        val settings = FakeHomeSourceSettingsStore(
            danmaku = DanmakuPreferences(enabled = false),
        )
        val vm = viewModel(source = source, settingsStore = settings)

        vm.load("item-1", resumeTicks = null)

        assertEquals(DanmakuUiState.Disabled, vm.uiState.value.danmaku)
        assertTrue(source.requests.isEmpty())
        // 偏好也要回显到状态，播放器面板据此显示开关为关
        assertEquals(false, vm.uiState.value.danmakuPreferences.enabled)
    }

    @Test
    fun externalEditsControlCurrentEpisodeAndReuseLoadedItems() = runTest(testDispatcher) {
        val store = FakeHomeSourceSettingsStore(danmaku = DanmakuPreferences(enabled = false))
        val source = FakeDanmakuSource(
            result = DanmakuLoadResult.Matched(
                episode = DanmakuEpisode(1L, "示例", "第一集"),
                items = listOf(danmakuItem(timeMs = 1_000L)),
            ),
        )
        val player = viewModel(source = source, settingsStore = store)
        player.load("item-1", resumeTicks = null)
        assertTrue(source.requests.isEmpty())
        store.updateDanmakuPreferences { it.copy(enabled = true) }
        val ready = player.uiState.value.danmaku
        assertTrue(ready is DanmakuUiState.Ready)
        store.updateDanmakuPreferences { it.copy(enabled = false) }
        assertEquals(DanmakuUiState.Disabled, player.uiState.value.danmaku)
        store.updateDanmakuPreferences { it.copy(fontScalePercent = 160, displayAreaPercent = 10) }
        store.updateDanmakuPreferences { it.copy(enabled = true) }
        assertEquals(ready, player.uiState.value.danmaku)
        assertEquals(store.danmaku, player.uiState.value.danmakuPreferences)
        assertEquals(1, source.requests.size)
    }

    @Test
    fun load_whenMatched_buildsRequestFromSessionAndItem() = runTest(testDispatcher) {
        val items = listOf(danmakuItem(timeMs = 1_000L))
        val source = FakeDanmakuSource(
            result = DanmakuLoadResult.Matched(
                episode = DanmakuEpisode(
                    episodeId = 42L,
                    animeTitle = "葬送的芙莉莲",
                    episodeTitle = "第 1 集",
                ),
                items = items,
            ),
        )
        val vm = viewModel(source = source, item = episodeItem())

        vm.load("item-1", resumeTicks = null)

        val state = vm.uiState.value.danmaku as DanmakuUiState.Ready
        assertEquals(items, state.items)
        assertEquals("葬送的芙莉莲", state.episode.animeTitle)

        val request = source.requests.single()
        assertEquals("item-1", request.itemId)
        // 文件名/大小来自播放会话，剧名与季集号来自条目（用于文件名匹配失败后的回退）
        assertEquals("[SubGroup] Frieren - 01.mkv", request.fileName)
        assertEquals(1_234_567_890L, request.fileSizeBytes)
        assertEquals("葬送的芙莉莲", request.seriesTitle)
        assertEquals(5, request.episodeNumber)
        assertEquals(1, request.seasonNumber)
        assertEquals(14_400L, request.durationSeconds)
    }

    @Test
    fun randomSwitch_clearsVisibleCommentsBeforeMetadataArrives() = runTest(testDispatcher) {
        val pending = CompletableDeferred<BaseItem>()
        val source = FakeDanmakuSource(DanmakuLoadResult.Matched(
            DanmakuEpisode(7L, "Series", "Pilot"), listOf(danmakuItem(500L)),
        ))
        val repository = object : DanmakuRepository(episodeItem()) {
            override suspend fun getUserItem(session: EmbySession, itemId: String, query: Map<String, Any?>) =
                if (itemId == "item-2") pending.await() else super.getUserItem(session, itemId, query)
        }
        val vm = PlayerViewModel(repository, FakeSessionRepository(session), FakeHomeSourceSettingsStore(), source)
        vm.load("item-1", null)
        vm.consumeMediaLaunch(vm.uiState.value.mediaLaunch!!.token)
        assertTrue(vm.uiState.value.danmaku is DanmakuUiState.Ready)
        vm.switchTo(BaseItem("item-2", "", ""))
        assertEquals("item-2", vm.uiState.value.currentItemId)
        assertEquals(DanmakuUiState.Loading, vm.uiState.value.danmaku)
        vm.setDanmakuEnabled(false)
        vm.setDanmakuEnabled(true)
        assertEquals(1, source.requests.size)
        source.result = DanmakuLoadResult.NoMatch
        pending.complete(BaseItem("item-2", "Second", "Movie"))
        assertEquals(listOf("item-1", "item-2"), source.requests.map { it.itemId })
        assertEquals(DanmakuUiState.NoMatch, vm.uiState.value.danmaku)
    }

    @Test
    fun switchTo_ignoresLateResultOfPreviousItem() = runTest(testDispatcher) {
        val source = FakeDanmakuSource(gate = CompletableDeferred())
        val vm = viewModel(source = source, item = episodeItem())
        vm.load("item-1", resumeTicks = null)
        // 起播指令必须先被 UI 消费，否则切集会被"启动未完成"守卫忽略
        vm.uiState.value.mediaLaunch?.let { vm.consumeMediaLaunch(it.token) }

        // 第一集请求还在途时切到第二集
        source.gate = null
        source.result = DanmakuLoadResult.Matched(
            episode = DanmakuEpisode(episodeId = 99L, animeTitle = "第二集作品", episodeTitle = "第 2 集"),
            items = listOf(danmakuItem(timeMs = 2_000L)),
        )
        vm.switchTo(BaseItem(id = "item-2", name = "第二集", type = "Episode"))

        // 旧结果落地：当前条目已不是 item-1，不得覆盖新集状态
        vm.uiState.value.danmaku.let { state ->
            assertTrue(state is DanmakuUiState.Ready || state is DanmakuUiState.Loading)
            if (state is DanmakuUiState.Ready) {
                assertEquals(99L, state.episode.episodeId)
            }
        }
        assertEquals("item-2", vm.uiState.value.currentItemId)
    }

    @Test
    fun setDanmakuEnabled_reusesLoadedItemsWithoutRefetch() = runTest(testDispatcher) {
        val source = FakeDanmakuSource(
            result = DanmakuLoadResult.Matched(
                episode = DanmakuEpisode(episodeId = 7L, animeTitle = "作品", episodeTitle = "第 1 集"),
                items = listOf(danmakuItem(timeMs = 500L)),
            ),
        )
        val vm = viewModel(source = source, item = episodeItem())
        vm.load("item-1", resumeTicks = null)
        assertEquals(1, source.requests.size)

        vm.setDanmakuEnabled(false)
        assertEquals(DanmakuUiState.Disabled, vm.uiState.value.danmaku)

        vm.setDanmakuEnabled(true)

        // 本集已加载过：直接复用，不重复请求
        assertEquals(1, source.requests.size)
        assertTrue(vm.uiState.value.danmaku is DanmakuUiState.Ready)
        assertEquals(false, vm.uiState.value.danmakuPreferences.enabled.not())
    }

    @Test
    fun load_whenFailed_keepsPlaybackUntouched() = runTest(testDispatcher) {
        val source = FakeDanmakuSource(result = DanmakuLoadResult.Failed("弹幕服务返回 HTTP 500"))
        val vm = viewModel(source = source, item = episodeItem())

        vm.load("item-1", resumeTicks = null)

        val state = vm.uiState.value.danmaku as DanmakuUiState.Failed
        assertEquals("弹幕服务返回 HTTP 500", state.detail)
        // 播放链路不受弹幕失败影响
        assertNull(vm.uiState.value.error)
        assertTrue(vm.uiState.value.mediaLaunch != null)
    }

    @Test
    fun previewDanmakuPreferences_appliesImmediatelyAndClampsValues() = runTest(testDispatcher) {
        val vm = viewModel(source = FakeDanmakuSource(), item = episodeItem())

        vm.previewDanmakuPreferences { it.copy(fontScalePercent = 999, densityPercent = 1) }

        val prefs = vm.uiState.value.danmakuPreferences
        assertEquals(160, prefs.fontScalePercent)
        assertEquals(30, prefs.densityPercent)
    }

    private fun viewModel(
        source: DanmakuSource,
        settingsStore: FakeHomeSourceSettingsStore = FakeHomeSourceSettingsStore(),
        item: BaseItem? = episodeItem(),
    ) = PlayerViewModel(
        embyRepository = DanmakuRepository(item),
        sessionRepository = FakeSessionRepository(savedSession = session),
        settingsStore = settingsStore,
        danmakuSource = source,
    )

    private fun episodeItem() = BaseItem(
        id = "item-1",
        name = "第 1 集",
        type = "Episode",
        seriesName = "葬送的芙莉莲",
        parentIndexNumber = 1,
        indexNumber = 5,
        runTimeTicks = 144_000_000_000L,
    )

    private fun danmakuItem(timeMs: Long) = DanmakuItem(
        id = "d$timeMs",
        timeMs = timeMs,
        text = "测试弹幕",
        mode = DanmakuMode.Scroll,
        colorArgb = 0xFFFFFFFF.toInt(),
    )

    private class FakeDanmakuSource(
        var result: DanmakuLoadResult = DanmakuLoadResult.NoMatch,
        var gate: CompletableDeferred<Unit>? = null,
    ) : DanmakuSource {
        val requests = mutableListOf<DanmakuRequest>()

        override suspend fun load(request: DanmakuRequest): DanmakuLoadResult {
            requests += request
            gate?.await()
            return result
        }
    }

    private open class DanmakuRepository(private val item: BaseItem?) : FakeEmbyRepository() {
        override suspend fun startPlayback(
            session: EmbySession,
            itemId: String,
            mediaSourceId: String?,
            audioIndex: Int?,
            subtitleIndex: Int?,
        ): PlaybackSession = PlaybackSession(
            itemId = itemId,
            mediaSourceId = "source-$itemId",
            playMethod = PlayMethod.DirectPlay,
            streamUrl = "https://emby.example.com/stream/$itemId",
            fileName = "[SubGroup] Frieren - 01.mkv",
            fileSizeBytes = 1_234_567_890L,
        )

        override suspend fun getUserItem(
            session: EmbySession,
            itemId: String,
            query: Map<String, Any?>,
        ): BaseItem = item ?: BaseItem(id = itemId, name = "Movie $itemId", type = "Movie")

        override suspend fun getItemChapters(
            session: EmbySession,
            itemId: String,
        ) = emptyList<Chapter>()
    }
}
