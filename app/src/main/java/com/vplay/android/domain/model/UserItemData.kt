/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 用户媒体项数据领域模型：播放进度、收藏状态、观看次数等。
 *
 * playedPercentage 语义：服务端返回 0-100 的浮点数，UI 层用于显示进度条。
 * lastPlayedDate：ISO 8601 格式字符串，展示时本地化格式化。
 */

package com.vplay.android.domain.model

data class UserItemData(
    val playbackPositionTicks: Long = 0,
    val playedPercentage: Double? = null,
    val played: Boolean = false,
    val unplayedItemCount: Int? = null,
    val playCount: Int = 0,
    val lastPlayedDate: String? = null,
    val itemId: String? = null,
    val isFavorite: Boolean = false
)
