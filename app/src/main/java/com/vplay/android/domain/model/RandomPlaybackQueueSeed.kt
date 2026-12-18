/*
 * 创建时间：2026-08-12 16:30:00
 *
 * 随机播放队列种子：只保存随机队列的媒体 ID 序列与当前项，不保存播放源或凭据。
 *
 * 与 PlaybackPlaylistSeed（当前季剧集列表）的区别：随机队列来自整个媒体库范围
 * （电影库/剧集库下的内容项），按种子化 Fisher-Yates 固定排列，播放器自动连播到队尾。
 * 队列绑定"库"，不绑定"季"；一旦创建即冻结，不受媒体库页面排序/筛选变化影响。
 */

package com.vplay.android.domain.model

data class RandomPlaybackQueueSeed(
    val userId: String,
    val libraryId: String,
    val itemIds: List<String>,
    val currentItemId: String,
)
