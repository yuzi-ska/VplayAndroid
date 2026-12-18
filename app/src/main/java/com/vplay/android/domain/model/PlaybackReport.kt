/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 播放上报领域模型：用于 Sessions/Playing/Progress/Stopped 接口。
 *
 * PlayMethod 枚举：与桌面端保持一致，便于服务端识别播放策略。
 * QueueableMediaTypes：总是传 ["Audio","Video"]，与桌面行为一致，避免部分服务端忽略上报。
 */

package com.vplay.android.domain.model

enum class PlayMethod {
    Transcode,
    DirectStream,
    DirectPlay
}

data class PlaybackReport(
    val itemId: String,
    val positionTicks: Long,
    val isPaused: Boolean,
    val isMuted: Boolean,
    val eventName: String? = null,
    val canSeek: Boolean = true,
    val mediaSourceId: String? = null,
    val playSessionId: String? = null,
    val playMethod: PlayMethod? = null,
    val volumeLevel: Int? = null,
    val playbackRate: Double? = null,
    val queueableMediaTypes: List<String> = listOf("Audio", "Video")
)
