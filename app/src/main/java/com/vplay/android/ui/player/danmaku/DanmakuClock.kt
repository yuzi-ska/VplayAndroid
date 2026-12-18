/*
 * 创建时间：2026-09-25 13:05:00
 *
 * 弹幕时钟纯逻辑：把播放器位置的稀疏采样插值成每帧可读的时间轴位置。
 *
 * 为什么不每帧读 Player.currentPosition：MediaController 是 IPC，60fps 读取开销不可接受。
 * 采样由调用方按 400ms 触发（暂停/seek/倍速事件发生时立即补一次），帧间用单调时钟插值。
 */

package com.vplay.android.ui.player.danmaku

import kotlin.math.ceil

internal class DanmakuClock {
    private var sampledPositionMs: Long = 0L
    private var sampledAtRealtimeMs: Long = 0L
    private var playbackSpeed: Float = 1f
    private var playing: Boolean = false
    private var initialized: Boolean = false

    /**
     * 采一次播放器位置。[realtimeMs] 用单调时钟（如 SystemClock.elapsedRealtime），
     * [playing] 为 false 时位置冻结在该样本。[speed] 为播放倍速（1f 为常速）。
     */
    fun onSample(positionMs: Long, realtimeMs: Long, playing: Boolean, speed: Float) {
        sampledPositionMs = positionMs.coerceAtLeast(0L)
        sampledAtRealtimeMs = realtimeMs
        playbackSpeed = if (speed > 0f) speed else 1f
        this.playing = playing
        initialized = true
    }

    /** 当前应渲染的时间轴位置；未采样过时返回 0 */
    fun positionAt(realtimeMs: Long): Long {
        if (!initialized) return 0L
        if (!playing) return sampledPositionMs
        val elapsed = (realtimeMs - sampledAtRealtimeMs).coerceAtLeast(0L)
        return sampledPositionMs + (elapsed * playbackSpeed).toLong()
    }

    /** 向上取整，避免倍速下提前唤醒后在同一毫秒反复投递；暂停不保留定时唤醒。 */
    fun delayUntil(positionMs: Long, realtimeMs: Long): Long? {
        if (!initialized || !playing) return null
        val remaining = (positionMs - positionAt(realtimeMs)).coerceAtLeast(0L)
        return ceil(remaining.toDouble() / playbackSpeed).toLong()
    }
}
