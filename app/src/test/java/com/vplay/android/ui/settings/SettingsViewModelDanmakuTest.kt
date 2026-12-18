/*
 * 创建时间：2026-09-25 15:05:00
 *
 * 弹幕样式偏好回显、开关立即保存、滑块松手提交。服务地址单独存储。
 */

package com.vplay.android.ui.settings

import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.test.FakeContentCacheStore
import com.vplay.android.test.FakeHomeSourceSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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

        viewModel.previewDanmakuPreferences(DanmakuPreferences(fontScalePercent = 150))
        assertEquals(150, viewModel.uiState.value.danmakuPreferences.fontScalePercent)
        // 拖动中不落盘
        assertEquals(100, settingsStore.danmaku.fontScalePercent)

        viewModel.commitDanmakuPreferences()

        assertEquals(150, settingsStore.danmaku.fontScalePercent)
    }

    @Test
    fun previewDanmakuPreferences_clampsOutOfRangeValues() = runTest(testDispatcher) {
        val viewModel = viewModel(FakeHomeSourceSettingsStore())

        viewModel.previewDanmakuPreferences(
            DanmakuPreferences(fontScalePercent = 5, densityPercent = 999),
        )

        val prefs = viewModel.uiState.value.danmakuPreferences
        assertEquals(60, prefs.fontScalePercent)
        assertEquals(100, prefs.densityPercent)
    }

    private fun viewModel(settingsStore: FakeHomeSourceSettingsStore) = SettingsViewModel(
        settingsStore = settingsStore,
        contentCache = FakeContentCacheStore(),
        imageCacheManager = NoopImageCacheManager,
    )

    private object NoopImageCacheManager : com.vplay.android.data.cache.ImageCacheManager {
        override suspend fun sizeBytes(): Long = 0L

        override suspend fun clear() = Unit
    }
}
