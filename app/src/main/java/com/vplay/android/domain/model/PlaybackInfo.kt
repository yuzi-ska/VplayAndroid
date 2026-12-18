/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 播放信息领域模型：PlaybackInfo 请求的返回结果。
 *
 * errorCode 语义：
 * - mediaSources 非空：成功，正常播放
 * - mediaSources 空 + errorCode 非空：请求被服务端拒绝（如无有效会话、DRM 不匹配）
 * - mediaSources 空 + errorCode 空：服务端返回空列表，提示没有可用源
 */

package com.vplay.android.domain.model

data class PlaybackInfo(
    val mediaSources: List<MediaSource>,
    val playSessionId: String? = null,
    val errorCode: String? = null
)
