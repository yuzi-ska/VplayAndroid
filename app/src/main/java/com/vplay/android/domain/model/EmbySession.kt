/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby 会话领域模型：纯 Kotlin，不依赖 Android/序列化框架。
 *
 * 职责：传递给 Repository 的会话标识，包含连接服务所需的最小信息。
 * 分离关注点：领域模型只包含业务数据，认证头/URL 构建在 data 层处理。
 */

package com.vplay.android.domain.model

data class EmbySession(
    val serverUrl: String,
    val accessToken: String,
    val userId: String,
    val username: String = "",
    val displayAlias: String = "",
)
