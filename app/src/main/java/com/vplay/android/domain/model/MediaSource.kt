/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 媒体源领域模型：用于播放的核心数据结构。
 *
 * 字段说明：
 * - supportsDirectPlay/supportsDirectStream：告诉 UI 可用的播放方式
 * - directStreamUrl/transcodingUrl：实际播放地址，由 EmbyUrlBuilder 进一步处理
 * - requiredHttpHeaders：部分源需要附加的 HTTP 请求头（如 Cookie）
 * - isRemote：标识是否为远程源（影响播放策略）
 */

package com.vplay.android.domain.model

data class MediaSource(
    val id: String,
    val name: String = "",
    val path: String? = null,
    val directStreamUrl: String? = null,
    val transcodingUrl: String? = null,
    val requiredHttpHeaders: Map<String, String> = emptyMap(),
    val isRemote: Boolean = false,
    val container: String? = null,
    val bitrate: Int? = null,
    val size: Long? = null,
    val supportsDirectPlay: Boolean = false,
    val supportsDirectStream: Boolean = false,
    val mediaStreams: List<MediaStream> = emptyList()
)
