/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 播放会话领域模型：承载一次播放所需的所有上下文信息。
 *
 * 字段说明：
 * - itemId：Emby 媒体项 ID，用于播放上报
 * - mediaSourceId：Emby 媒体源 ID，用于播放上报
 * - playSessionId：Emby 播放会话 ID，用于播放上报
 * - playMethod：播放方式（DirectPlay/DirectStream/Transcode），用于播放上报
 * - streamUrl：实际播放地址（由 EmbyUrlBuilder 处理后的最终 URL）
 * - httpHeaders：播放请求所需的 HTTP 头（如 Cookie、X-Emby-Token）
 * - externalSubtitles：外挂字幕列表
 * - audioStreams：音频轨列表（从 MediaSource.mediaStreams 过滤而来）
 * - subtitleStreams：字幕轨列表（从 MediaSource.mediaStreams 过滤而来）
 * - durationMs：媒体时长（毫秒），可选
 *
 * 为什么是纯 Kotlin data class：
 * - domain 层零 Android 依赖，便于单元测试
 * - 不涉及序列化，只在进程内传递
 * - 与 PlaybackService/Media3 解耦，边界清晰
 */

package com.vplay.android.domain.model

data class PlaybackSession(
    val itemId: String,
    val mediaSourceId: String? = null,
    val playSessionId: String? = null,
    val playMethod: PlayMethod,
    val streamUrl: String,
    val httpHeaders: Map<String, String> = emptyMap(),
    val externalSubtitles: List<SubtitleTrack> = emptyList(),
    val audioStreams: List<MediaStream> = emptyList(),
    val subtitleStreams: List<MediaStream> = emptyList(),
    val durationMs: Long? = null,
    // 供 Media3 推断 MIME；static stream 无扩展名时靠 container 避免误判为 MP4
    val container: String? = null,
    // 弹幕匹配用：实际选中媒体源的文件名与字节数（Path 取 basename，缺失时回退 Name）
    val fileName: String? = null,
    val fileSizeBytes: Long? = null,
    // 原始流包含全部音轨；蓝光客户端轨道映射完成后再应用 Emby 侧选择。
    val selectedAudioStreamIndex: Int? = null,
    val selectedExternalSubtitleIndex: Int? = null,
)
