/*
 * 创建时间：2026-08-12 16:30:00
 *
 * 随机播放队列进程内注册表：导航路由只传首个媒体 ID，完整队列留在当前进程
 * （与 PlaybackPlaylistRegistry 同模式）。登出/退出播放页时随 PlaybackPlaylistRegistry 一并清理。
 */

package com.vplay.android.playback

import com.vplay.android.domain.model.RandomPlaybackQueueSeed
import java.util.concurrent.ConcurrentHashMap

object RandomPlaybackQueueRegistry {

    private val registry = ConcurrentHashMap<String, RandomPlaybackQueueSeed>()

    fun put(seed: RandomPlaybackQueueSeed) {
        registry[seed.currentItemId] = seed
    }

    fun get(itemId: String): RandomPlaybackQueueSeed? = registry[itemId]

    /** 在活跃队列中查找包含指定媒体的队列种子；未命中返回 null。 */
    fun findByItemId(itemId: String): RandomPlaybackQueueSeed? =
        registry.values.firstOrNull { seed -> seed.itemIds.contains(itemId) }

    fun clear() {
        registry.clear()
    }
}
