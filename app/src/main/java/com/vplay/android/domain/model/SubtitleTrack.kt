/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 外部字幕轨领域模型：描述外挂字幕的基本信息。
 *
 * 与 MediaStream 的区别：
 * - MediaStream 用于容器内封装的轨（内封字幕/音轨/视频轨）
 * - SubtitleTrack 用于独立的外部字幕文件（如 .srt、.vtt）
 *
 * streamIndex 用途：Media3 侧选择字幕轨时的索引映射参考。
 */

package com.vplay.android.domain.model

data class SubtitleTrack(
    val url: String,
    val streamIndex: Int,
    val format: String,
    val language: String? = null,
    val title: String? = null
)
