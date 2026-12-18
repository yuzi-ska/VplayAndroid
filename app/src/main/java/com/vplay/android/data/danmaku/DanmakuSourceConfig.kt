package com.vplay.android.data.danmaku

import com.vplay.android.core.util.UrlUtil

data class DanmakuSourceConfig(
    val baseUrl: String,
    val appId: String,
    val appSecret: String,
    private val token: String = "",
) {
    /** 未配置时返回 NotConfigured，播放面板提示填写 Dandan API。 */
    val isConfigured: Boolean get() = baseUrl.isNotEmpty()

    /** 签名头只在凭证齐全时附加；公共/自建实例通常不需要签名 */
    val hasCredentials: Boolean get() = appId.isNotEmpty() && appSecret.isNotEmpty()

    // danmu_api 校验首个路径段。日志与签名仍只使用固定的接口路径。
    internal fun requestUrl(path: String): String =
        if (token.isEmpty()) baseUrl + path else "$baseUrl/${UrlUtil.encodeUriComponent(token)}$path"

    override fun toString() = "DanmakuSourceConfig(configured=$isConfigured)"

    companion object {
        fun from(
            baseUrl: String,
            appId: String = "",
            appSecret: String = "",
            token: String = "",
        ): DanmakuSourceConfig = DanmakuSourceConfig(
            // 各请求自带 /api/v2，保留用户令牌和反向代理路径。
            baseUrl = baseUrl.trim().trimEnd('/')
                .removeSuffix("/api/v2/match")
                .removeSuffix("/api/v2"),
            appId = appId.trim(),
            appSecret = appSecret.trim(),
            token = token.trim(),
        )
    }
}
