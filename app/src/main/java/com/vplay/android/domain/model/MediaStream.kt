/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 媒体流领域模型：音视频轨/字幕轨的元数据。
 *
 * 索引策略：index 是 Emby 侧的流索引，Media3 侧可能需要重新映射，边界转换在 playback 层处理。
 * 字幕哨兵：index == -1 表示"字幕关闭"选项，与桌面端保持一致语义。
 */

package com.vplay.android.domain.model

data class MediaStream(
    val index: Int,
    val type: String? = null,
    val codec: String? = null,
    val language: String? = null,
    val displayTitle: String? = null,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false,
    val isTextSubtitleStream: Boolean = false,
    val supportsExternalStream: Boolean = false,
    val path: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val averageFrameRate: Double? = null,
    val realFrameRate: Double? = null,
    val bitRate: Int? = null,
    val channels: Int? = null,
    val sampleRate: Int? = null,
    val colorTransfer: String? = null,
    val colorPrimaries: String? = null,
    val colorSpace: String? = null,
    val videoRange: String? = null,
    val bitDepth: Int? = null,
    val pixelFormat: String? = null,
    val aspectRatio: String? = null,
)
