package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class ThumbnailSetDto(val Thumbnails: List<ThumbnailInfoDto> = emptyList())

@Serializable
data class ThumbnailInfoDto(val PositionTicks: Long = -1, val ImageTag: String = "")
