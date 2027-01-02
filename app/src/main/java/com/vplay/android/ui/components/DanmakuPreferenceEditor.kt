package com.vplay.android.ui.components

import com.vplay.android.core.log.Logger
import com.vplay.android.data.settings.DanmakuChange
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.SettingsStore
import com.vplay.android.data.settings.clampDanmakuPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** 两个页面共享持久化值，各自只保留本地拖动预览和还未完成的编辑。 */
internal class DanmakuPreferenceEditor(
    private val scope: CoroutineScope,
    private val store: SettingsStore,
    private val onChanged: (DanmakuPreferences) -> Unit,
    private val onSaveFailure: (Exception) -> Unit,
) {
    private var current = DanmakuPreferences()
    private var initialized = false
    private val pending = mutableListOf<DanmakuChange>()
    private var preview: DanmakuChange? = null

    init {
        scope.launch {
            store.danmakuPreferencesFlow
                .catch { Logger.w(TAG, "Read danmaku preferences failed", it) }
                .collect { stored ->
                    initialized = true
                    val committed = pending.fold(stored) { value, change -> change(value) }
                    show(preview?.invoke(committed) ?: committed)
                }
        }
    }

    // 起播快照可能先于订阅到达，不能用晚到的快照覆盖新值。
    fun initialize(stored: DanmakuPreferences) {
        if (!initialized) {
            initialized = true
            show(preview?.invoke(stored) ?: stored)
        }
    }

    fun preview(change: DanmakuChange) {
        preview = change
        show(change(current))
    }

    fun commit() {
        val change = preview ?: return
        preview = null
        save(change)
    }

    fun setEnabled(enabled: Boolean) = edit { it.copy(enabled = enabled) }

    fun addBlockedKeyword(keyword: String) {
        val word = keyword.trim()
        if (word.isBlank()) return
        edit { value ->
            if (value.blockedKeywords.any { it.equals(word, ignoreCase = true) }) value
            else value.copy(blockedKeywords = value.blockedKeywords + word)
        }
    }

    fun removeBlockedKeyword(keyword: String) = edit { it.copy(blockedKeywords = it.blockedKeywords - keyword) }

    private fun edit(change: DanmakuChange) {
        if (show(change(current))) save(change)
    }

    private fun show(value: DanmakuPreferences): Boolean {
        val next = clampDanmakuPreferences(value)
        if (current == next) return false
        current = next
        onChanged(next)
        return true
    }

    private fun save(change: DanmakuChange) {
        initialized = true
        pending.add(change)
        scope.launch {
            try {
                store.updateDanmakuPreferences(change)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Persist danmaku preferences failed", e)
                onSaveFailure(e)
            } finally {
                pending.remove(change)
            }
        }
    }

    private companion object {
        const val TAG = "DanmakuPreferenceEditor"
    }
}
