/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 播放上报 DTO：Sessions/Playing/Progress/Stopped 请求体。
 *
 * PlayMethod 枚举：使用 @Serializable 确保未知值能容错（由 Json 配置 ignoreUnknownKeys 处理）。
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
enum class PlayMethodDto {
    Transcode,
    DirectStream,
    DirectPlay
}

@Serializable
data class PlaybackProgressPayloadDto(
    val ItemId: String? = null,
    val PositionTicks: Long? = null,
    val IsPaused: Boolean? = null,
    val IsMuted: Boolean? = null,
    val EventName: String? = null,
    val CanSeek: Boolean? = null,
    val MediaSourceId: String? = null,
    val PlaySessionId: String? = null,
    val PlayMethod: PlayMethodDto? = null,
    val VolumeLevel: Int? = null,
    val PlaybackRate: Double? = null,
    val QueueableMediaTypes: List<String>? = null
)
