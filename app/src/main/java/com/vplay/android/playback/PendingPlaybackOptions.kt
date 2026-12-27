package com.vplay.android.playback

import androidx.annotation.MainThread

data class PlaybackOptions(
    val itemId: String,
    val mediaSourceId: String? = null,
    val audioIndex: Int? = null,
    val subtitleIndex: Int? = null,
)

/** 仅在导航到播放器期间持有预选，重试由当前播放器负责。 */
object PendingPlaybackOptions {
    private var pending: PlaybackOptions? = null

    @MainThread
    fun set(options: PlaybackOptions?) {
        pending = options
    }

    @MainThread
    fun take(itemId: String): PlaybackOptions? {
        val options = pending
        pending = null
        return options?.takeIf { it.itemId == itemId }
    }
}
