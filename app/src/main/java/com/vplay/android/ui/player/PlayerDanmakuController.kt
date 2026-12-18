/*
 * 创建时间：2026-11-26 16:40:00
 *
 * 播放器弹幕协作者：从 PlayerViewModel 拆出弹幕取数、内存复用、样式偏好持久化与关键词屏蔽逻辑。
 * 保持单飞取数、按 currentItemId 丢弃晚到结果、失败不污染播放主链路等既定不变量。
 */

package com.vplay.android.ui.player

import com.vplay.android.R
import com.vplay.android.core.log.Logger
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.data.danmaku.DanmakuSource
import com.vplay.android.data.danmaku.danmakuFailureDetail
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.clampDanmakuPreferences
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.PlaybackSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

internal class PlayerDanmakuController(
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val danmakuSource: DanmakuSource,
    private val uiState: MutableStateFlow<PlayerUiState>,
    private val currentPlaybackSessionProvider: () -> PlaybackSession?,
) {
    // 弹幕取数单飞：切集/退出时取消，晚到结果按 currentItemId 校验后丢弃
    private var danmakuJob: Job? = null
    private var danmakuPrefJob: Job? = null
    // 本集是否已成功加载过弹幕（关开关再打开时直接复用，不重复请求）
    private var loadedDanmakuItemId: String? = null
    // 已加载的弹幕条目：关开关时状态切到 Disabled，但这份数据保留在内存供重新打开复用。
    // 上界 = 单集条目上限（12000 条，约 1~2 MB）；切集与退出播放页都会清空。
    private var readyDanmaku: DanmakuUiState.Ready? = null
    // 弹幕匹配与重载所需的当前媒体条目上下文
    private var currentMatchItem: BaseItem? = null

    fun setMatchContext(item: BaseItem?, clearLoadedCache: Boolean = true) {
        currentMatchItem = item
        if (clearLoadedCache) {
            loadedDanmakuItemId = null
        }
    }

    /** 开关：关闭时不请求也不渲染；重新打开优先复用本集已加载条目 */
    fun setEnabled(enabled: Boolean) {
        val current = uiState.value.danmakuPreferences
        if (current.enabled == enabled) return
        previewPreferences(current.copy(enabled = enabled))
        commitPreferences()
        if (enabled) {
            reloadForCurrentItem()
        } else {
            danmakuJob?.cancel()
            danmakuJob = null
            uiState.update { it.copy(danmaku = DanmakuUiState.Disabled) }
        }
    }

    /** 拖动中只改状态不落盘：渲染层据此立即重排/改属性（松手时由 UI 调 [commitPreferences]）。 */
    fun previewPreferences(preferences: DanmakuPreferences) {
        uiState.update { it.copy(danmakuPreferences = clampDanmakuPreferences(preferences)) }
    }

    /** 把当前偏好落盘；失败只发一次性行内提示，不改动已生效的界面值 */
    fun commitPreferences() {
        val preferences = uiState.value.danmakuPreferences
        danmakuPrefJob?.cancel()
        danmakuPrefJob = scope.launch {
            runCatchingCancellable { settingsStore.setDanmakuPreferences(preferences) }
                .onFailure { e ->
                    Logger.w(TAG, "Persist danmaku preferences failed", e)
                    uiState.update { it.copy(playlistNoticeRes = R.string.danmaku_pref_save_failed) }
                }
        }
    }

    fun addBlockedKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        val current = uiState.value.danmakuPreferences
        if (current.blockedKeywords.any { it.equals(trimmed, ignoreCase = true) }) return
        previewPreferences(current.copy(blockedKeywords = current.blockedKeywords + trimmed))
        commitPreferences()
    }

    fun removeBlockedKeyword(keyword: String) {
        val current = uiState.value.danmakuPreferences
        if (keyword !in current.blockedKeywords) return
        previewPreferences(current.copy(blockedKeywords = current.blockedKeywords - keyword))
        commitPreferences()
    }

    /**
     * 取本集弹幕：未配置/开关关闭时不发请求，直接落到对应状态；
     * 结果回写前按 currentItemId 校验，晚到的旧集结果不得覆盖新集。
     */
    fun startLoad(
        itemId: String,
        playbackSession: PlaybackSession,
        item: BaseItem?,
    ) {
        danmakuJob?.cancel()
        if (!uiState.value.danmakuPreferences.enabled) {
            uiState.update { it.copy(danmaku = DanmakuUiState.Disabled) }
            return
        }
        readyDanmaku = null
        loadedDanmakuItemId = null
        val request = buildDanmakuRequest(item = item, playbackSession = playbackSession, itemId = itemId)
        uiState.update { it.copy(danmaku = DanmakuUiState.Loading) }
        danmakuJob = scope.launch {
            // 取数层自带兜底，这里再包一层：未捕获异常会走 viewModelScope 的默认处理器直接崩溃
            val result = runCatchingCancellable { danmakuSource.load(request) }.getOrElse { e ->
                Logger.w(TAG, "Danmaku load threw for itemId=$itemId, error=${e.javaClass.simpleName}")
                DanmakuLoadResult.Failed(danmakuFailureDetail(e))
            }
            if (!isActive || uiState.value.currentItemId != itemId) return@launch
            if (result is DanmakuLoadResult.Matched) {
                loadedDanmakuItemId = itemId
                readyDanmaku = result.toUiState() as DanmakuUiState.Ready
            }
            uiState.update { state ->
                if (state.currentItemId != itemId) state else state.copy(danmaku = result.toUiState())
            }
        }
    }

    /** 开关重新打开时：本集已加载过就直接复用，否则按当前上下文重拉 */
    private fun reloadForCurrentItem() {
        val state = uiState.value
        val cached = readyDanmaku
        if (loadedDanmakuItemId == state.currentItemId && cached != null) {
            uiState.update { it.copy(danmaku = cached) }
            return
        }
        val playbackSession = currentPlaybackSessionProvider() ?: return
        startLoad(
            itemId = state.currentItemId,
            playbackSession = playbackSession,
            item = currentMatchItem,
        )
    }

    fun clearOnExit() {
        danmakuJob?.cancel()
        danmakuJob = null
        danmakuPrefJob?.cancel()
        danmakuPrefJob = null
        loadedDanmakuItemId = null
        readyDanmaku = null
        currentMatchItem = null
    }

    private companion object {
        private const val TAG = "PlayerDanmakuController"
    }
}
