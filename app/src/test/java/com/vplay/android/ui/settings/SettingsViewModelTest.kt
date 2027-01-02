/*
 * 设置页的缓存、媒体库筛选、弹幕地址和版本更新交互。
 */

package com.vplay.android.ui.settings

import com.vplay.android.data.cache.CacheStats
import com.vplay.android.data.cache.ImageCacheManager
import com.vplay.android.data.cache.PersistedLibraryViews
import com.vplay.android.data.settings.HomeSourceSelections
import com.vplay.android.data.settings.PlaybackPreferences
import com.vplay.android.data.settings.SettingsSnapshot
import com.vplay.android.data.settings.DEFAULT_DATA_CACHE_LIMIT_BYTES
import com.vplay.android.data.settings.DEFAULT_IMAGE_CACHE_LIMIT_BYTES
import com.vplay.android.data.settings.DEFAULT_MONET_COLOR_ENABLED
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DanmakuService
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.NoOpSettingsStore
import com.vplay.android.domain.repository.AppRelease
import com.vplay.android.domain.repository.ReleaseRepository
import com.vplay.android.data.settings.resolveMonetColorEnabled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.View
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeEmbyRepository
import com.vplay.android.test.FakeSessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

internal class FakeReleaseRepository(
    private val transfer: suspend (AppRelease, (Int) -> Unit) -> File = { _, _ -> error("unexpected download") },
    private val lookup: suspend () -> AppRelease?,
) : ReleaseRepository {
    override suspend fun latest() = lookup()
    override suspend fun download(release: AppRelease, onProgress: (Int) -> Unit) = transfer(release, onProgress)
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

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
    fun manualCheckBypassesStartupLimitAndCannotOverlap() = runTest(testDispatcher) {
        val response = CompletableDeferred<AppRelease?>()
        var calls = 0
        val vm = ReleaseUpdateViewModel(FakeReleaseRepository { calls++; response.await() }, NoOpSettingsStore, "1.0.0")
        vm.check(automatic = true)
        assertEquals(0, calls)
        vm.check()
        vm.check()
        assertTrue(vm.checking)
        assertEquals(1, calls)
        response.complete(AppRelease("v1.1.0", "新版说明", "https://example.com"))
        advanceUntilIdle()
        assertFalse(vm.checking)
        assertEquals("v1.1.0", vm.available?.tag)
        vm.dismiss()
        assertTrue(vm.available == null)
    }

    @Test
    fun automaticFailureIsSilentAndManualCheckDistinguishesEmptyReleaseFromFailure() = runTest(testDispatcher) {
        val store = object : SettingsStore by NoOpSettingsStore {
            override suspend fun reserveAutomaticUpdateCheck(nowMs: Long) = true
        }
        var attempts = 0
        val vm = ReleaseUpdateViewModel(
            repository = FakeReleaseRepository {
                attempts++
                if (attempts <= 2) throw java.io.IOException()
                null
            },
            settings = store,
            installed = com.vplay.android.BuildConfig.VERSION_NAME,
        )

        vm.check(automatic = true)
        advanceUntilIdle()
        assertEquals(1, attempts)
        assertEquals(null, vm.notice)
        assertFalse(vm.checking)

        vm.check()
        advanceUntilIdle()
        assertEquals("无法检查更新，请稍后重试", vm.notice)
        vm.check()
        advanceUntilIdle()
        assertEquals("暂未找到正式版本", vm.notice)
        assertEquals(null, vm.available)
    }

    @Test
    fun manualCheckReportsMatchingStableVersionWithoutOfferingUpdate() = runTest(testDispatcher) {
        val installed = "1.2.3"
        val vm = ReleaseUpdateViewModel(
            repository = FakeReleaseRepository { AppRelease("v$installed", "", "https://example.com") },
            settings = NoOpSettingsStore,
            installed = installed,
        )

        vm.check()
        advanceUntilIdle()
        assertEquals("当前已是最新版本", vm.notice)
        assertEquals(null, vm.available)
        assertFalse(vm.checking)
    }

    @Test
    fun saveNormalizeAndClearDanmakuService() = runTest(testDispatcher) {
        val store = FakeSettingsStore()
        val vm = createViewModel(settingsStore = store)
        val service = DanmakuService("https://example.com/dm", "user-token")
        assertEquals(DanmakuService(), vm.uiState.value.danmakuService)
        vm.saveDanmakuService(DanmakuService(" https://example.com/dm/ ", " user-token "))
        assertEquals(service, vm.uiState.value.danmakuService)
        for (invalid in listOf("file:///data", "https://", "https://user@example.com", "https://example.com?a=b", "https://example.com/#test", "")) {
            vm.saveDanmakuService(service.copy(baseUrl = invalid))
            assertEquals(service, vm.uiState.value.danmakuService)
        }
        for (invalid in listOf("..", ".", "a/b", "a?b", "a#b", "a b", "a\\b")) {
            vm.saveDanmakuService(service.copy(token = invalid))
            assertEquals(service, vm.uiState.value.danmakuService)
        }
        val reopened = createViewModel(settingsStore = store)
        val restored = reopened.uiState.value.danmakuService
        assertEquals(service, restored)
        reopened.saveDanmakuService(restored.withAddress("https://other.example.com"))
        assertEquals(DanmakuService("https://other.example.com"), store.danmakuService())
        reopened.saveDanmakuService(DanmakuService())
        assertEquals(DanmakuService(), createViewModel(settingsStore = store).uiState.value.danmakuService)
    }

    private fun createViewModel(
        settingsStore: FakeSettingsStore = FakeSettingsStore(),
        contentCache: FakeContentCacheStore = FakeContentCacheStore(),
        imageCacheManager: FakeImageCacheManager = FakeImageCacheManager(),
        libraryViews: List<View> = emptyList(),
    ): SettingsViewModel {
        val session = EmbySession(serverUrl = "https://test", accessToken = "tok", userId = "u1")
        val embyRepository = object : FakeEmbyRepository() {
            override suspend fun getUserViews(session: EmbySession): List<View> = libraryViews
        }
        val sessionRepository = FakeSessionRepository(savedSession = session)
        return SettingsViewModel(
            settingsStore = settingsStore,
            contentCache = contentCache,
            imageCacheManager = imageCacheManager,
            embyRepository = embyRepository,
            sessionRepository = sessionRepository,
        )
    }

    @Test
    fun refresh_mergesUntouchedFieldsWithoutUndoingConcurrentEdits() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(readGate = gate, dataLimit = 50L * MB)
        val vm = createViewModel(settingsStore = store)
        vm.setPreferredSubtitleLanguage("en")
        vm.setDanmakuEnabled(false)
        vm.setImageCacheLimit(250L * MB)
        gate.complete(Unit)
        advanceUntilIdle()
        val state = vm.uiState.value
        assertEquals("en", state.preferredSubtitleLanguage)
        assertFalse(state.danmakuPreferences.enabled)
        assertEquals(250L * MB, state.imageCacheLimitBytes)
        assertEquals(50L * MB, state.dataCacheLimitBytes)
    }

    @Test
    fun refresh_preservesExplicitResetEvenWhenItMatchesTheInitialUiValue() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(
            readGate = gate,
            preferredSubtitle = "zh-Hans",
            initialSelections = mapOf(HomeSourceKind.LatestMedia to listOf("a")),
        )
        val vm = createViewModel(settingsStore = store)
        vm.setPreferredSubtitleLanguage("en")
        vm.setPreferredSubtitleLanguage("")
        vm.clearHomeSourceViews(HomeSourceKind.LatestMedia)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.preferredSubtitleLanguage)
        assertTrue(vm.uiState.value.latestMediaViewIds.isEmpty())
    }

    @Test
    fun refresh_doesNotUndoSavedMonetChange() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(readGate = gate)
        val vm = createViewModel(settingsStore = store)
        vm.setMonetColorEnabled(false)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(store.monetColorEnabled())
        assertFalse(vm.uiState.value.monetColorEnabled)
    }

    @Test
    fun init_loadsUsageAndLimits() = runTest(testDispatcher) {
        val settingsStore = FakeSettingsStore(imageLimit = 500L * MB, dataLimit = 50L * MB)
        val contentCache = FakeContentCacheStore()
        contentCache.put("k", PersistedLibraryViews(), PersistedLibraryViews.serializer())
        val imageCacheManager = FakeImageCacheManager(size = 123L * MB)

        val viewModel = createViewModel(
            settingsStore = settingsStore,
            contentCache = contentCache,
            imageCacheManager = imageCacheManager,
        )

        val state = viewModel.uiState.value
        assertEquals(123L * MB, state.imageCacheBytes)
        assertTrue(state.dataCacheBytes > 0L)
        assertEquals(500L * MB, state.imageCacheLimitBytes)
        assertEquals(50L * MB, state.dataCacheLimitBytes)
    }

    @Test
    fun clearCache_clearsBothCachesAndZerosUsage() = runTest(testDispatcher) {
        val contentCache = FakeContentCacheStore()
        contentCache.put("k", PersistedLibraryViews(), PersistedLibraryViews.serializer())
        val imageCacheManager = FakeImageCacheManager(size = 42L * MB)
        val viewModel = createViewModel(
            contentCache = contentCache,
            imageCacheManager = imageCacheManager,
        )

        viewModel.clearCache()

        assertTrue(imageCacheManager.cleared)
        assertEquals(CacheStats(0L, 0), contentCache.stats())
        val state = viewModel.uiState.value
        assertEquals(0L, state.imageCacheBytes)
        assertEquals(0L, state.dataCacheBytes)
        assertFalse(state.isClearingCache)
    }

    @Test
    fun setImageCacheLimit_persistsAndUpdatesState() = runTest(testDispatcher) {
        val settingsStore = FakeSettingsStore()
        val viewModel = createViewModel(settingsStore = settingsStore)

        viewModel.setImageCacheLimit(1024L * MB)

        assertEquals(1024L * MB, settingsStore.imageCacheLimitBytes())
        assertEquals(1024L * MB, viewModel.uiState.value.imageCacheLimitBytes)
    }

    @Test
    fun formatCacheSize_coversBoundaries() {
        assertEquals("0 MB", formatCacheSize(0L))
        assertEquals("<1 MB", formatCacheSize(512L * 1024L))
        assertEquals("100 MB", formatCacheSize(100L * MB))
        assertEquals("1 GB", formatCacheSize(1024L * MB))
        // 非整 GB 落回 MB 展示
        assertEquals("1536 MB", formatCacheSize(1536L * MB))
    }

    @Test
    fun init_loadsAllThreeHomeSourceSelections() = runTest(testDispatcher) {
        val settingsStore = FakeSettingsStore(
            initialSelections = mapOf(
                HomeSourceKind.FeaturedCarousel to listOf("a"),
                HomeSourceKind.ContinueWatching to listOf("b"),
                HomeSourceKind.LatestMedia to listOf("c"),
            ),
        )

        val state = createViewModel(settingsStore = settingsStore).uiState.value

        assertEquals(listOf("a"), state.sourceViewIds(HomeSourceKind.FeaturedCarousel))
        assertEquals(listOf("b"), state.sourceViewIds(HomeSourceKind.ContinueWatching))
        assertEquals(listOf("c"), state.sourceViewIds(HomeSourceKind.LatestMedia))
    }

    @Test
    fun toggleHomeSourceView_fromAllModeExcludesClickedLibrary() = runTest(testDispatcher) {
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
        )
        // 三处来源共用同一套语义，逐来源断言，避免只覆盖精选
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore()
            val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)

            // 初始为空 = 全部模式（所有库都勾选）
            assertTrue(viewModel.uiState.value.sourceViewIds(kind).isEmpty())

            // 全部模式下点「a」= 排除 a，设为所有其他库
            viewModel.toggleHomeSourceView(kind, "a")
            assertEquals(listOf("b", "c"), viewModel.uiState.value.sourceViewIds(kind))
            assertEquals(listOf("b", "c"), settingsStore.sourceViewIds(kind))
        }
    }

    @Test
    fun toggleHomeSourceView_inSelectionModeTogglesAddRemove() = runTest(testDispatcher) {
        // 用 4 个库避免 toggle add 后触发全选简化为空列表
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
            View(id = "d", name = "纪录片", collectionType = "tvshows"),
        )
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore(
                initialSelections = mapOf(kind to listOf("b", "c")),
            )
            val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)
            assertEquals(listOf("b", "c"), viewModel.uiState.value.sourceViewIds(kind))

            // 指定模式下 toggle add：点「a」→ 加入
            viewModel.toggleHomeSourceView(kind, "a")
            assertEquals(listOf("b", "c", "a"), viewModel.uiState.value.sourceViewIds(kind))

            // 指定模式下 toggle remove：再点「b」→ 移除
            viewModel.toggleHomeSourceView(kind, "b")
            assertEquals(listOf("c", "a"), viewModel.uiState.value.sourceViewIds(kind))
        }
    }

    @Test
    fun toggleHomeSourceView_simplifiesToEmptyWhenAllSelected() = runTest(testDispatcher) {
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
        )
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore(initialSelections = mapOf(kind to listOf("b", "c")))
            val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)

            // 当前 [b, c]，点「a」加入 → [a, b, c] → 所有库都在列表中 → 简化为空（等价全部库）
            viewModel.toggleHomeSourceView(kind, "a")
            assertTrue(viewModel.uiState.value.sourceViewIds(kind).isEmpty())
            assertTrue(settingsStore.sourceViewIds(kind).isEmpty())
        }
    }

    @Test
    fun toggleHomeSourceView_keepsLastSelectedLibrary() = runTest(testDispatcher) {
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
        )
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore(initialSelections = mapOf(kind to listOf("c")))
            val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)

            // 取消最后一个已选库：空列表会被解释成"全部库"，静默反转用户意图，必须忽略该点击
            viewModel.toggleHomeSourceView(kind, "c")

            assertEquals(listOf("c"), viewModel.uiState.value.sourceViewIds(kind))
            assertEquals(listOf("c"), settingsStore.sourceViewIds(kind))
        }
    }

    @Test
    fun refresh_startedDuringSave_keepsPendingHomeSourceChoice() = runTest(testDispatcher) {
        val kind = HomeSourceKind.ContinueWatching
        val gate = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(initialSelections = mapOf(kind to listOf("a", "b")))
        val vm = createViewModel(settingsStore = store)
        store.writeGates[kind] = gate
        vm.toggleHomeSourceView(kind, "a")
        vm.refresh()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("b"), store.sourceViewIds(kind))
        assertEquals(listOf("b"), vm.uiState.value.sourceViewIds(kind))
    }

    @Test
    fun toggleHomeSourceView_rapidClicksDoNotDropFirstToggle() = runTest(testDispatcher) {
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
        )
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore()
            val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)
            // 卡住首次写盘：第二次点击落在第一次 DataStore 写完成之前
            val gate = CompletableDeferred<Unit>()
            settingsStore.writeGates[kind] = gate

            viewModel.toggleHomeSourceView(kind, "a")
            viewModel.toggleHomeSourceView(kind, "b")

            // 第二次点击必须基于第一次的结果 [b,c] 计算出 [c]，而不是从旧的全部模式重算成 [a,c]
            assertEquals(listOf("c"), viewModel.uiState.value.sourceViewIds(kind))
            gate.complete(Unit)
            assertEquals(listOf("c"), settingsStore.sourceViewIds(kind))
        }
    }

    @Test
    fun toggleHomeSourceView_onlyTouchesItsOwnSelection() = runTest(testDispatcher) {
        val libraryViews = listOf(
            View(id = "a", name = "电影", collectionType = "movies"),
            View(id = "b", name = "剧集", collectionType = "tvshows"),
            View(id = "c", name = "动漫", collectionType = "tvshows"),
        )
        val settingsStore = FakeSettingsStore(
            initialSelections = mapOf(HomeSourceKind.ContinueWatching to listOf("b", "c")),
        )
        val viewModel = createViewModel(settingsStore = settingsStore, libraryViews = libraryViews)

        viewModel.toggleHomeSourceView(HomeSourceKind.FeaturedCarousel, "a")

        // 动精选来源绝不能改到另两处：状态与磁盘值都要保持原样
        assertEquals(listOf("b", "c"), viewModel.uiState.value.sourceViewIds(HomeSourceKind.ContinueWatching))
        assertEquals(emptyList<String>(), viewModel.uiState.value.sourceViewIds(HomeSourceKind.LatestMedia))
        assertEquals(listOf("b", "c"), viewModel.uiState.value.sourceViewIds(HomeSourceKind.FeaturedCarousel))
        assertEquals(listOf("b", "c"), settingsStore.sourceViewIds(HomeSourceKind.ContinueWatching))
        assertEquals(emptyList<String>(), settingsStore.sourceViewIds(HomeSourceKind.LatestMedia))
    }

    @Test
    fun refresh_networkFailureKeepsLoadedLibraryViews() = runTest(testDispatcher) {
        val libraryViews = listOf(View(id = "a", name = "电影", collectionType = "movies"))
        val session = EmbySession(serverUrl = "https://test", accessToken = "tok", userId = "u1")
        val embyRepository = object : FakeEmbyRepository() {
            var fail = false
            override suspend fun getUserViews(session: EmbySession): List<View> =
                if (fail) throw java.io.IOException("network down") else libraryViews
        }
        val viewModel = SettingsViewModel(
            settingsStore = FakeSettingsStore(),
            contentCache = FakeContentCacheStore(),
            imageCacheManager = FakeImageCacheManager(),
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = session),
        )
        assertEquals(libraryViews, viewModel.uiState.value.libraryViews)

        // 瞬时网络失败再刷新：媒体库列表保留旧值，不清空精选来源 sheet
        embyRepository.fail = true
        viewModel.refresh()

        assertEquals(libraryViews, viewModel.uiState.value.libraryViews)
    }

    @Test
    fun refresh_localDataNotBlockedByNetwork() = runTest(testDispatcher) {
        val session = EmbySession(serverUrl = "https://test", accessToken = "tok", userId = "u1")
        val viewsGate = CompletableDeferred<List<View>>()
        val embyRepository = object : FakeEmbyRepository() {
            override suspend fun getUserViews(session: EmbySession): List<View> = viewsGate.await()
        }
        val settingsStore = FakeSettingsStore(imageLimit = 500L * MB, dataLimit = 50L * MB)
        val viewModel = SettingsViewModel(
            settingsStore = settingsStore,
            contentCache = FakeContentCacheStore(),
            imageCacheManager = FakeImageCacheManager(size = 123L * MB),
            embyRepository = embyRepository,
            sessionRepository = FakeSessionRepository(savedSession = session),
        )

        // 媒体库请求仍挂起时，本地数据必须已经落屏（不被网络超时阻塞）
        val state = viewModel.uiState.value
        assertEquals(123L * MB, state.imageCacheBytes)
        assertEquals(500L * MB, state.imageCacheLimitBytes)
        assertEquals(50L * MB, state.dataCacheLimitBytes)

        viewsGate.complete(emptyList())
    }

    @Test
    fun clearHomeSourceViews_resetsToEmpty() = runTest(testDispatcher) {
        HomeSourceKind.entries.forEach { kind ->
            val settingsStore = FakeSettingsStore(
                initialSelections = mapOf(kind to listOf("a", "b")),
            )
            val viewModel = createViewModel(settingsStore = settingsStore)
            // 初始加载来自 store，应反映已选状态
            assertEquals(listOf("a", "b"), viewModel.uiState.value.sourceViewIds(kind))

            viewModel.clearHomeSourceViews(kind)
            assertTrue(viewModel.uiState.value.sourceViewIds(kind).isEmpty())
            assertTrue(settingsStore.sourceViewIds(kind).isEmpty())
        }
    }

    @Test
    fun monetColorEnabled_defaultsTrueAndPersistsToggle() = runTest(testDispatcher) {
        assertTrue(resolveMonetColorEnabled(null))
        assertTrue(resolveMonetColorEnabled(true))
        assertFalse(resolveMonetColorEnabled(false))

        val settingsStore = FakeSettingsStore()
        val viewModel = createViewModel(settingsStore = settingsStore)
        assertTrue(viewModel.uiState.value.monetColorEnabled)

        viewModel.setMonetColorEnabled(false)
        assertFalse(viewModel.uiState.value.monetColorEnabled)
        assertFalse(settingsStore.monetColorEnabled())

        viewModel.setMonetColorEnabled(true)
        assertTrue(viewModel.uiState.value.monetColorEnabled)
        assertTrue(settingsStore.monetColorEnabled())
    }

    @Test
    fun setMonetColorEnabled_whenStoreFails_rollsBackAndShowsMessage() = runTest(testDispatcher) {
        val settingsStore = FakeSettingsStore(failMonetColorSave = true)
        val viewModel = createViewModel(settingsStore = settingsStore)
        assertTrue(viewModel.uiState.value.monetColorEnabled)

        viewModel.setMonetColorEnabled(false)

        assertTrue(viewModel.uiState.value.monetColorEnabled)
        assertNotNull(viewModel.uiState.value.message)
    }

    private class FakeSettingsStore(
        private var imageLimit: Long = DEFAULT_IMAGE_CACHE_LIMIT_BYTES,
        private var dataLimit: Long = DEFAULT_DATA_CACHE_LIMIT_BYTES,
        private var preferredSubtitle: String = "",
        monetColorEnabled: Boolean = DEFAULT_MONET_COLOR_ENABLED,
        private val failMonetColorSave: Boolean = false,
        private val readGate: CompletableDeferred<Unit>? = null,
        initialSelections: Map<HomeSourceKind, List<String>> = emptyMap(),
    ) : SettingsStore by NoOpSettingsStore {
        private var service = DanmakuService()
        override suspend fun danmakuService() = service
        override suspend fun settingsSnapshot() = SettingsSnapshot(
            imageCacheLimitBytes = imageLimit,
            dataCacheLimitBytes = dataLimit,
            monetColorEnabled = monetColorState.value,
            sources = HomeSourceSelections(
                sourceViewIds(HomeSourceKind.FeaturedCarousel),
                sourceViewIds(HomeSourceKind.ContinueWatching),
                sourceViewIds(HomeSourceKind.LatestMedia),
            ),
            playback = PlaybackPreferences(preferredSubtitle, danmakuPreferencesFlow.value),
            danmakuService = service,
        ).also { readGate?.await() }

        override suspend fun setDanmakuService(value: DanmakuService) { service = value }

        private val monetColorState = MutableStateFlow(monetColorEnabled)
        private val selections: MutableMap<HomeSourceKind, MutableList<String>> =
            HomeSourceKind.entries.associateWith { kind ->
                initialSelections[kind].orEmpty().toMutableList()
            }.toMutableMap()

        // 模拟 DataStore 写盘挂起：竞态用例用它把首次写卡在挂起点上（按来源各一份）
        val writeGates: MutableMap<HomeSourceKind, CompletableDeferred<Unit>> = mutableMapOf()

        override val danmakuPreferencesFlow = MutableStateFlow(DanmakuPreferences())

        fun sourceViewIds(kind: HomeSourceKind): List<String> = selections.getValue(kind).toList()

        private suspend fun writeSourceViewIds(kind: HomeSourceKind, viewIds: List<String>) {
            writeGates[kind]?.await()
            val target = selections.getValue(kind)
            target.clear()
            target.addAll(viewIds)
        }

        override suspend fun imageCacheLimitBytes(): Long = imageLimit
        override suspend fun setImageCacheLimitBytes(value: Long) {
            imageLimit = value
        }
        override suspend fun dataCacheLimitBytes(): Long = dataLimit
        override suspend fun setDataCacheLimitBytes(value: Long) {
            dataLimit = value
        }
        override suspend fun preferredSubtitleLanguage(): String = preferredSubtitle
        override suspend fun setPreferredSubtitleLanguage(value: String) {
            preferredSubtitle = value
        }
        override suspend fun setFeaturedSourceViewIds(viewIds: List<String>) {
            writeSourceViewIds(HomeSourceKind.FeaturedCarousel, viewIds)
        }
        override suspend fun setContinueWatchingViewIds(viewIds: List<String>) {
            writeSourceViewIds(HomeSourceKind.ContinueWatching, viewIds)
        }
        override suspend fun setLatestMediaViewIds(viewIds: List<String>) {
            writeSourceViewIds(HomeSourceKind.LatestMedia, viewIds)
        }
        override suspend fun updateDanmakuPreferences(change: DanmakuChange) {
            danmakuPreferencesFlow.value = change(danmakuPreferencesFlow.value)
        }

        override val monetColorEnabledFlow: Flow<Boolean> = monetColorState
        override suspend fun monetColorEnabled(): Boolean = monetColorState.value
        override suspend fun setMonetColorEnabled(value: Boolean) {
            if (failMonetColorSave) throw java.io.IOException("disk full")
            monetColorState.value = value
        }
    }

    private class FakeImageCacheManager(
        private var size: Long = 0L,
    ) : ImageCacheManager {
        var cleared = false
            private set

        override suspend fun sizeBytes(): Long = size

        override suspend fun clear() {
            cleared = true
            size = 0L
        }
    }

    private companion object {
        const val MB = 1024L * 1024L
    }
}
