/*
 * 创建时间：2026-06-21 12:00:00
 *
 * URL 工具：迁移自桌面端 main.ts 的同名函数，保持行为一致。
 *
 * normalizeServerUrl：去尾斜杠并 trim，确保 URL 拼接的一致性。
 * encodeUriComponent：按 path segment 编码 ID，避免 / ? % 空格破坏路由或接口路径。
 * isAbsoluteHttpUrl：验证是否为 http/https 开头的绝对 URL，用于用户输入校验。
 * appendQueryParameters：安全拼接查询参数，跳过 null/空值，对值进行 encode。
 */

package com.vplay.android.core.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object UrlUtil {

    fun normalizeServerUrl(serverUrl: String): String =
        serverUrl.trim().replace(Regex("/+$"), "")

    /** 弹幕接口自行追加路径与查询参数，空字符串用于移除服务。 */
    fun danmakuBaseUrl(input: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return ""
        if (!isAbsoluteHttpUrl(value.lowercase()) || value.any { it.isWhitespace() || it == '\\' }) return null
        val authority = value.substringAfter("://").substringBefore('/')
        if (authority.isBlank() || '@' in authority) return null
        val url = value.toHttpUrlOrNull() ?: return null
        if (url.query != null || url.fragment != null || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.toString().trimEnd('/')
    }

    fun encodeUriComponent(value: String): String {
        return HttpUrl.Builder()
            .scheme("https")
            .host("vplay.local")
            .addPathSegment(value)
            .build()
            .encodedPathSegments
            .last()
    }

    fun isAbsoluteHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("http://") || trimmed.startsWith("https://")
    }

    fun appendQueryParameters(
        baseUrl: String,
        params: Map<String, Any?>,
        serverUrl: String? = null
    ): String {
        val normalizedBase = if (serverUrl != null) {
            normalizeServerUrl(serverUrl) + baseUrl
        } else {
            baseUrl
        }

        val httpUrl = normalizedBase.toHttpUrlOrNull() ?: return normalizedBase

        val urlBuilder = httpUrl.newBuilder()

        params.forEach { (key, value) ->
            when (value) {
                null, "", Unit -> {} // 跳过 null、空字符串、Unit
                is Collection<*> -> {
                    value.forEach { item ->
                        item?.let { urlBuilder.addQueryParameter(key, it.toString()) }
                    }
                }
                is Array<*> -> {
                    value.forEach { item ->
                        item?.let { urlBuilder.addQueryParameter(key, it.toString()) }
                    }
                }
                else -> urlBuilder.addQueryParameter(key, value.toString())
            }
        }

        return urlBuilder.build().toString()
    }

    // 简化别名，方便调用
    fun appendQueryParams(
        baseUrl: String,
        params: Map<String, Any?>,
        serverUrl: String? = null
    ): String = appendQueryParameters(baseUrl, params, serverUrl)
}
