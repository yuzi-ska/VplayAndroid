/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 统一 JSON 序列化配置：对齐 Emby 服务端的字段宽松处理策略。
 *
 * ignoreUnknownKeys = true：Emby 不同版本返回的字段可能变化，忽略未知字段避免反序列化崩溃。
 * explicitNulls = false：序列化时忽略 null 值，减少请求体大小，与桌面端行为一致。
 * isLenient = true：服务端偶尔返回非标准 JSON（如注释、单引号），宽松模式提高兼容性。
 * encodeDefaults = false：不编码默认值，进一步减少请求体大小。
 * coerceInputValues = true：服务端对非空字段返回 null 时强制转默认值，避免将来引入非空字段时崩溃。
 */

package com.vplay.android.core.serialization

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
object AppJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        encodeDefaults = false
        coerceInputValues = true
    }

    inline fun <reified T> encodeToString(value: T): String = json.encodeToString(value)

    inline fun <reified T> decodeFromString(string: String): T = json.decodeFromString(string)
}
