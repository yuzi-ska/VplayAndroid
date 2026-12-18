/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 章节领域模型：用于视频章节跳转。
 *
 * markerType：用于标识特殊章节（如片头/片尾跳过点），普通章节为 null。
 * chapterIndex：服务端返回的索引，UI 展示时从 1 开始计数（index + 1）。
 */

package com.vplay.android.domain.model

data class Chapter(
    val startPositionTicks: Long,
    val name: String? = null,
    val imageTag: String? = null,
    val chapterIndex: Int,
    val markerType: String? = null
)
