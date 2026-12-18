/*
 * 创建时间：2026-06-24 12:00:00
 *
 * PlaybackSession 内存注册表：解决 MediaItem 跨进程传递丢失 localConfiguration 的问题。
 *
 * 为什么需要：
 * - MediaController 跨进程传递 MediaItem 时，localConfiguration（包含 uri/headers/subtitles）会被剥离
 * - Service 端需要按 mediaId 重建完整的 MediaItem
 * - Service 端需要 PlaybackSession 提供的 http headers 来配置 DataSource.Factory
 *
 * 实现细节：
 * - 使用 ConcurrentHashMap 保证线程安全（UI 线程 put，Service 线程 get）
 * - mediaId 以 itemId 开头，应用内每次起播使用独立的启动指令键
 * - UI 回收未提交的会话，Service 回收已接管的会话。替换媒体的窗口允许两者短暂共存
 */

package com.vplay.android.playback

import com.vplay.android.domain.model.PlaybackSession
import java.util.concurrent.ConcurrentHashMap

object PlaybackSessionRegistry {

    private val registry = ConcurrentHashMap<String, PlaybackSession>()
    private val stopPositionsMs = ConcurrentHashMap<String, Long>()
    private val playbackAdvanceTimesMs = ConcurrentHashMap<String, Long>()

    /**
     * 存入 PlaybackSession。
     *
     * @param mediaId MediaItem 使用的注册键
     * @param session 完整的 PlaybackSession
     */
    fun put(mediaId: String, session: PlaybackSession) {
        registry[mediaId] = session
    }

    /**
     * 获取 PlaybackSession。
     *
     * @param mediaId 编码后的 mediaId
     * @return PlaybackSession，不存在时返回 null
     */
    fun get(mediaId: String): PlaybackSession? {
        return registry[mediaId]
    }

    /**
     * 移除 PlaybackSession。
     *
     * @param mediaId 编码后的 mediaId
     */
    fun remove(mediaId: String) {
        registry.remove(mediaId)
        stopPositionsMs.remove(mediaId)
        playbackAdvanceTimesMs.remove(mediaId)
    }

    /** 播放项替换会重置 Player 位置，先保留旧项位置供 Service 上报 Stop。 */
    fun recordStopPosition(mediaId: String, positionMs: Long) {
        if (positionMs >= 0L) {
            stopPositionsMs[mediaId] = positionMs
        }
    }

    fun takeStopPosition(mediaId: String?): Long? = mediaId?.let(stopPositionsMs::remove)

    /** 只由 Service 的真实播放器进度采样更新，单位为 elapsedRealtime 毫秒。 */
    fun recordPlaybackAdvance(mediaId: String, elapsedRealtimeMs: Long) {
        playbackAdvanceTimesMs[mediaId] = elapsedRealtimeMs
    }

    fun lastPlaybackAdvanceAtMs(mediaId: String?): Long? = mediaId?.let(playbackAdvanceTimesMs::get)

    /**
     * 清空所有 PlaybackSession。
     * 通常在 Service onDestroy 时调用。
     */
    fun clear() {
        registry.clear()
        stopPositionsMs.clear()
        playbackAdvanceTimesMs.clear()
    }

    /**
     * 检查是否包含指定 mediaId。
     */
    fun contains(mediaId: String): Boolean {
        return registry.containsKey(mediaId)
    }
}
