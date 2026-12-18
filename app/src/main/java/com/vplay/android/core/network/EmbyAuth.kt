/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby 认证会话信息：传递给拦截器的轻量级数据类。
 *
 * 职责分离：拦截器不负责拼装 MediaBrowser 字符串，只负责把已有的 header/token 贴到请求上。
 * authorizationHeader 由上层（data/emby）调用 buildMediaBrowserAuthHeader 生成后传入。
 * accessToken 可选：登录探针请求只有 authorizationHeader 没有 token。
 */

package com.vplay.android.core.network

data class EmbyAuth(
    val serverUrl: String,
    val accessToken: String? = null,
    val authorizationHeader: String? = null
)
