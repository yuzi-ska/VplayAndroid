/*
 * 创建时间：2026-07-10 14:00:00
 *
 * 播放列表进程内注册表：导航路由只传短 ID，季集元数据留在当前进程。
 */

package com.vplay.android.playback

import com.vplay.android.domain.model.PlaybackPlaylistSeed
import java.util.concurrent.ConcurrentHashMap

object PlaybackPlaylistRegistry {

    private val registry = ConcurrentHashMap<String, PlaybackPlaylistSeed>()

    fun put(seed: PlaybackPlaylistSeed) {
        registry[seed.currentItemId] = seed
    }

    fun get(itemId: String): PlaybackPlaylistSeed? = registry[itemId]

    fun clear() {
        registry.clear()
    }
}

internal fun isCurrentPlaylistSwitch(
    requestToken: Long,
    activeToken: Long,
    targetItemId: String,
    activeTargetItemId: String,
): Boolean = requestToken == activeToken && targetItemId == activeTargetItemId
