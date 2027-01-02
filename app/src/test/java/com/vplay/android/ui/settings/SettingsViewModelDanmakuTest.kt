/*
 * 弹幕样式偏好回显、开关立即保存、滑块松手提交。服务地址单独存储。
 */

package com.vplay.android.ui.settings

import com.vplay.android.data.danmaku.NoOpDanmakuSource
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeHomeSourceSettingsStore
import com.vplay.android.ui.player.PlayerDanmakuController
import com.vplay.android.ui.player.PlayerUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelDanmakuTest {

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
    fun refresh_loadsPersistedDanmakuPreferences() = runTest(testDispatcher) {
        val settingsStore = FakeHomeSourceSettingsStore(
            danmaku = DanmakuPreferences(enabled = false, fontScalePercent = 130, densityPercent = 60),
        )

        val viewModel = viewModel(settingsStore)

        val prefs = viewModel.uiState.value.danmakuPreferences
        assertEquals(false, prefs.enabled)
        assertEquals(130, prefs.fontScalePercent)
        assertEquals(60, prefs.densityPercent)
    }

    @Test
    fun setDanmakuEnabled_updatesStateAndPersistsImmediately() = runTest(testDispatcher) {
        val settingsStore = FakeHomeSourceSettingsStore()
        val viewModel = viewModel(settingsStore)

        viewModel.setDanmakuEnabled(false)

        assertEquals(false, viewModel.uiState.value.danmakuPreferences.enabled)
        assertEquals(false, settingsStore.danmaku.enabled)
    }

    @Test
    fun previewDanmakuPreferences_onlyChangesStateUntilCommitted() = runTest(testDispatcher) {
        val settingsStore = FakeHomeSourceSettingsStore()
        val viewModel = viewModel(settingsStore)

        viewModel.previewDanmakuPreferences { it.copy(fontScalePercent = 150) }
        assertEquals(150, viewModel.uiState.value.danmakuPreferences.fontScalePercent)
        // 拖动中不落盘
        assertEquals(100, settingsStore.danmaku.fontScalePercent)

        viewModel.commitDanmakuPreferences()

        assertEquals(150, settingsStore.danmaku.fontScalePercent)
    }

    @Test
    fun previewDanmakuPreferences_clampsOutOfRangeValues() = runTest(testDispatcher) {
        val viewModel = viewModel(FakeHomeSourceSettingsStore())

        viewModel.previewDanmakuPreferences { it.copy(fontScalePercent = 5, densityPercent = 999) }

        val prefs = viewModel.uiState.value.danmakuPreferences
        assertEquals(60, prefs.fontScalePercent)
        assertEquals(100, prefs.densityPercent)
    }

    @Test
    fun openSettingsAndPlayerMergeEditsDuringDragWithoutRefresh() = runTest(testDispatcher) {
        val store = FakeHomeSourceSettingsStore()
        val settings = viewModel(store)
        val state = MutableStateFlow(PlayerUiState())
        val player = PlayerDanmakuController(backgroundScope, store, NoOpDanmakuSource, state)
        runCurrent()

        player.editor.preview { it.copy(displayAreaPercent = 10) }
        player.editor.commit()
        player.editor.addBlockedKeyword("测试")
        runCurrent()
        assertEquals(store.danmaku, settings.uiState.value.danmakuPreferences)

        settings.previewDanmakuPreferences { it.copy(densityPercent = 60) }
        player.editor.preview { it.copy(speedPercent = 150) }
        player.editor.commit()
        runCurrent()
        assertEquals(60, settings.uiState.value.danmakuPreferences.densityPercent)
        assertEquals(100, store.danmaku.densityPercent)
        settings.commitDanmakuPreferences()
        runCurrent()
        val expected = DanmakuPreferences(
            displayAreaPercent = 10, densityPercent = 60, speedPercent = 150, blockedKeywords = listOf("测试"),
        )
        assertEquals(expected, store.danmaku)
        assertEquals(expected, state.value.danmakuPreferences)
        assertEquals(expected, settings.uiState.value.danmakuPreferences)
        settings.setDanmakuEnabled(false)
        runCurrent()
        assertEquals(expected.copy(enabled = false), state.value.danmakuPreferences)
    }

    @Test
    fun newerEditsSurviveDelayedRefreshAndPendingSliderSave() = runTest(testDispatcher) {
        val data = FakeHomeSourceSettingsStore()
        val read = CompletableDeferred<Unit>()
        val write = CompletableDeferred<Unit>()
        val settings = viewModel(object : SettingsStore by data {
            override suspend fun settingsSnapshot() = data.settingsSnapshot().also { read.await() }

            override suspend fun updateDanmakuPreferences(change: DanmakuChange) {
                if (change(data.danmaku).opacityPercent == 70) write.await()
                data.updateDanmakuPreferences(change)
            }
        })
        settings.previewDanmakuPreferences { it.copy(opacityPercent = 70) }
        settings.commitDanmakuPreferences()
        settings.addDanmakuBlockedKeyword(" ABC ")
        settings.addDanmakuBlockedKeyword("abc")
        data.updateDanmakuPreferences { it.copy(displayAreaPercent = 15) }
        read.complete(Unit)
        runCurrent()
        val expected = DanmakuPreferences(opacityPercent = 70, displayAreaPercent = 15, blockedKeywords = listOf("ABC"))
        assertEquals(expected, settings.uiState.value.danmakuPreferences)
        assertEquals(100, data.danmaku.opacityPercent)
        write.complete(Unit)
        runCurrent()
        assertEquals(expected, data.danmaku)
        settings.removeDanmakuBlockedKeyword("ABC")
        assertEquals(expected.copy(blockedKeywords = emptyList()), data.danmaku)
    }

    @Test
    fun failedSaveReportsErrorAndNextChangeOnlyWritesItsOwnField() = runTest(testDispatcher) {
        val data = FakeHomeSourceSettingsStore()
        val settings = viewModel(object : SettingsStore by data {
            var first = true
            override suspend fun updateDanmakuPreferences(change: DanmakuChange) {
                if (first) {
                    first = false
                    throw java.io.IOException("disk full")
                }
                data.updateDanmakuPreferences(change)
            }
        })
        settings.previewDanmakuPreferences { it.copy(displayAreaPercent = 10) }
        settings.commitDanmakuPreferences()
        assertEquals("弹幕设置保存失败，请重试", settings.uiState.value.message)
        assertEquals(DanmakuPreferences(), data.danmaku)
        settings.consumeMessage()
        settings.setDanmakuEnabled(false)
        assertEquals(null, settings.uiState.value.message)
        assertEquals(DanmakuPreferences(enabled = false), data.danmaku)
        assertEquals(data.danmaku, settings.uiState.value.danmakuPreferences)
    }

    private fun viewModel(settingsStore: SettingsStore) = SettingsViewModel(
        settingsStore = settingsStore,
        contentCache = FakeContentCacheStore(),
        imageCacheManager = NoopImageCacheManager,
    )

    private object NoopImageCacheManager : com.vplay.android.data.cache.ImageCacheManager {
        override suspend fun sizeBytes(): Long = 0L

        override suspend fun clear() = Unit
    }
}
