/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 用户媒体项数据 DTO：EmbyItemUserData 镜像。
 */

package com.vplay.android.data.emby.dto

import kotlinx.serialization.Serializable

@Serializable
data class EmbyItemUserDataDto(
    val PlaybackPositionTicks: Long? = null,
    val PlayedPercentage: Double? = null,
    val Played: Boolean? = null,
    val UnplayedItemCount: Int? = null,
    val PlayCount: Int? = null,
    val LastPlayedDate: String? = null,
    val ItemId: String? = null,
    val IsFavorite: Boolean? = null
)
