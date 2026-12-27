/*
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
import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.DanmakuRequest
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
) {
    // 弹幕取数单飞：切集/退出时取消，晚到结果按 currentItemId 校验后丢弃
    private var danmakuJob: Job? = null
    private var danmakuPrefJob: Job? = null
    private var currentRequest: DanmakuRequest? = null
    private var readyDanmaku: DanmakuUiState.Ready? = null

    fun resetForMediaChange() {
        danmakuJob?.cancel()
        danmakuJob = null
        currentRequest = null
        readyDanmaku = null
    }

    /** 开关：关闭时不请求也不渲染；重新打开优先复用本集已加载条目 */
    fun setEnabled(enabled: Boolean) {
        val current = uiState.value.danmakuPreferences
        if (current.enabled == enabled) return
        previewPreferences(current.copy(enabled = enabled))
        commitPreferences()
        if (enabled) {
            val cached = readyDanmaku
            if (cached != null) {
                uiState.update { it.copy(danmaku = cached) }
            } else {
                currentRequest?.let(::startLoad)
            }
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

    fun startLoad(request: DanmakuRequest) {
        currentRequest = request
        if (!uiState.value.danmakuPreferences.enabled) return
        uiState.update { it.copy(danmaku = DanmakuUiState.Loading) }
        danmakuJob = scope.launch {
            val result = runCatchingCancellable { danmakuSource.load(request) }.getOrElse { e ->
                Logger.w(TAG, "Danmaku load threw for itemId=${request.itemId}, error=${e.javaClass.simpleName}")
                DanmakuLoadResult.Failed(danmakuFailureDetail(e))
            }
            if (!isActive || uiState.value.currentItemId != request.itemId) return@launch
            val state = result.toUiState()
            readyDanmaku = state as? DanmakuUiState.Ready
            uiState.update { it.copy(danmaku = state) }
        }
    }

    fun clearOnExit() {
        resetForMediaChange()
        danmakuPrefJob?.cancel()
        danmakuPrefJob = null
    }

    private companion object {
        private const val TAG = "PlayerDanmakuController"
    }
}
