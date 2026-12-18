/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby HTTP 异常：封装 HTTP 失败信息，便于上层统一处理。
 *
 * 继承 IOException：与 OkHttp 的 IO 异常保持同一层次，调用者可以统一捕获。
 * 包含路径、状态码、body 摘要：便于调试和错误分析，同时避免大 body 导致内存问题。
 */

package com.vplay.android.core.network

import java.io.IOException

class EmbyHttpException(
    val path: String,
    val statusCode: Int,
    body: String? = null
) : IOException("HTTP request failed: $path (status $statusCode)") {

    companion object {
        private const val MAX_BODY_SUMMARY_LENGTH = 512
    }

    // 摘要只截长度不脱敏是不够的：代理与 5xx 页面常把请求行、请求头原样回显进 body，
    // 512 字符摘要里就可能带着 token 或密码，而这份摘要会进 release 日志和被用户复制外发的详情。
    // 必须先脱敏再截断：截断会把 `Token="…"` 的闭引号切在 512 之外，正则失配后明文前缀照样外发。
    val bodySummary: String? = body?.let { raw ->
        val redacted = redactSecrets(raw).take(MAX_BODY_SUMMARY_LENGTH)
        if (raw.length > MAX_BODY_SUMMARY_LENGTH) "$redacted..." else redacted
    }
}
