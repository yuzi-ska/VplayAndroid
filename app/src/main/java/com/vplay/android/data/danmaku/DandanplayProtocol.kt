/*
 * 创建时间：2026-09-25 11:54:00
 *
 * 弹弹play 协议纯函数：签名鉴权、匹配请求体、弹幕条目解析、文件名提取、超量降采样、文本池。
 *
 * 全部不触碰网络与 Android API，便于 JVM 单测覆盖；网络编排在 DandanplayDanmakuSource。
 */

package com.vplay.android.data.danmaku

import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/** 单条弹幕文本上限：超长文本会拖垮测量与绘制，同类客户端也做截断 */
internal const val DANMAKU_TEXT_MAX_LENGTH = 200

/** 单集弹幕条目上限：超过后按时间桶均匀降采样，避免极端热集把内存拉爆 */
internal const val DANMAKU_ITEM_LIMIT = 12_000

/** 文本池只收短文本：弹幕重复集中在"哈哈/awsl"这类短句，长文本去重省不出净收益 */
internal const val DANMAKU_TEXT_POOL_MAX_LENGTH = 12

/** 文本池容量上限：池本身也有开销，必须比它省下的重复文本更划算 */
internal const val DANMAKU_TEXT_POOL_CAPACITY = 4096

/** 匹配模式：流式播放拿不到文件本体，只做文件名匹配 */
internal const val DANMAKU_MATCH_MODE_FILE_NAME_ONLY = "fileNameOnly"

/**
 * 官方签名：`base64(sha256(AppId + Timestamp + Path + AppSecret))`，
 * [path] 是不带 query 的 URL 路径（如 `/api/v2/match`），[timestampSeconds] 为秒级时间戳。
 */
internal fun dandanplaySignature(
    appId: String,
    timestampSeconds: Long,
    path: String,
    appSecret: String,
): String {
    val raw = appId + timestampSeconds + path + appSecret
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return Base64.getEncoder().encodeToString(digest)
}

/**
 * 匹配请求体：`fileSize`/`videoDuration` 缺失或非正数时不写字段，让服务端只按文件名匹配。
 * 返回 JsonObject 而非 Map<String, Any>：混合类型 Map 无法直接被 kotlinx.serialization 编码。
 */
internal fun dandanplayMatchBody(
    fileName: String,
    fileSizeBytes: Long?,
    durationSeconds: Long?,
): JsonObject = buildJsonObject {
    put("fileName", fileName)
    if (fileSizeBytes != null && fileSizeBytes > 0L) put("fileSize", fileSizeBytes)
    if (durationSeconds != null && durationSeconds > 0L) put("videoDuration", durationSeconds)
    put("matchMode", DANMAKU_MATCH_MODE_FILE_NAME_ONLY)
}

/**
 * 解析一条弹幕。[p] 形如 `12.34,1,16777215,userid`（时间秒 / 模式 / 32 位颜色 / 用户）。
 * 脏数据（段数不足、时间或颜色非法、模式不支持、文本为空）返回 null 由调用方丢弃。
 */
internal fun parseDandanplayComment(
    comment: DandanplayComment,
    shiftMillis: Long,
): DanmakuItem? {
    val parts = comment.p.split(',')
    if (parts.size < 4) return null
    val seconds = parts[0].toDoubleOrNull() ?: return null
    val mode = when (parts[1].toIntOrNull()) {
        1 -> DanmakuMode.Scroll
        4 -> DanmakuMode.Bottom
        5 -> DanmakuMode.Top
        else -> return null
    }
    val color = parts[2].toIntOrNull() ?: return null
    val text = comment.m.trim().take(DANMAKU_TEXT_MAX_LENGTH)
    if (text.isEmpty()) return null
    // shift 是整库偏移，应用后夹到时间轴起点，避免负数时间被丢弃
    val timeMs = (seconds * 1000.0).toLong() + shiftMillis
    return DanmakuItem(
        id = comment.cid.toString(),
        timeMs = timeMs.coerceAtLeast(0L),
        text = text,
        mode = mode,
        colorArgb = (0xFF000000L or (color.toLong() and 0xFFFFFFL)).toInt(),
    )
}

/**
 * 从 Emby 下发的服务端文件路径里取文件名参与匹配：
 * 兼容 Windows 反斜杠与 POSIX 斜杠，只取最后一段。
 */
internal fun fileNameFromPath(path: String?): String? =
    path?.trim()?.takeIf { it.isNotEmpty() }
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.takeIf { it.isNotEmpty() }

/**
 * 归一化作品名，便于与剧名比较：兼容服务会在作品名后附加类型与来源
 * （实测 `棋魂(2020)【国产剧】from iqiyi`、`棋魂：盲女棋后(2026)【动漫】from 360`），
 * 先截掉 `【` 起的内容，再去掉结尾的年份括号。
 */
internal fun dandanplayNormalizeTitle(raw: String): String =
    raw.substringBefore('【')
        .replace(TRAILING_YEAR_REGEX, "")
        .trim()

/**
 * 取作品名里的年份（`棋魂(2020)【国产剧】from iqiyi`、`荒野求生 第一季(2006)` 都能取到），
 * 用于同一部剧的多个版本之间挑年份一致的那个；取不到返回 null（调用方按中性处理）。
 */
internal fun dandanplayTitleYear(raw: String): Int? =
    TITLE_YEAR_REGEX.find(raw)?.groupValues?.get(1)?.toIntOrNull()

/**
 * 搜索结果没有独立季字段，只读取标题里的明确季标记（第 N 季 / Season N / SNN）。
 * 中文数字支持零至九十九；无标记返回 null，由匹配层仅对第一季允许省略季后缀。
 */
internal fun dandanplayTitleSeason(raw: String): Int? {
    val match = TITLE_SEASON_REGEX.find(raw.substringBefore('【')) ?: return null
    val numeral = match.groupValues[1].ifEmpty { match.groupValues[2] }
    numeral.toIntOrNull()?.let { return it }
    val parts = numeral.replace('两', '二').replace('〇', '零').split('十')
    if (parts.size == 1) {
        return parts[0].singleOrNull()?.let { CHINESE_SEASON_DIGITS.indexOf(it).takeIf { digit -> digit >= 0 } }
    }
    if (parts.size != 2 || parts.any { it.length > 1 }) return null
    val tens = parts[0].singleOrNull()?.let(CHINESE_SEASON_DIGITS::indexOf) ?: 1
    val units = parts[1].singleOrNull()?.let(CHINESE_SEASON_DIGITS::indexOf) ?: 0
    return if (tens in 1..9 && units in 0..9) tens * 10 + units else null
}

/**
 * 校验兼容服务返回的节目页链接，供 `comment?url=` 使用。
 *
 * 只用链接取弹幕的原因：数值集 ID 由服务端按响应生成、依赖其内存缓存，实例重启或
 * 多实例下会丢失映射（表现为 404/空），链接则是源站页地址、不依赖那层缓存。
 * 只接受 http(s)、带 host、无凭据、长度受限的地址，其余一律按"没有链接"处理。
 */
internal fun dandanplayCommentUrl(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty() || value.length > DANMAKU_SOURCE_URL_MAX_LENGTH) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    if (uri.userInfo != null || uri.host.isNullOrBlank()) return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    return uri.toASCIIString()
}

/** 源站链接长度上限：对齐参考客户端的 2048，避免异常超长参数 */
internal const val DANMAKU_SOURCE_URL_MAX_LENGTH = 2048

/** 面板只显示受控的 HTTP 错误或异常类型，原始异常可能含地址或响应片段。 */
internal fun danmakuFailureDetail(error: Throwable): String =
    if (error is DanmakuHttpException) {
        error.message ?: FALLBACK_DANMAKU_FAILURE
    } else {
        error::class.java.simpleName.ifEmpty { FALLBACK_DANMAKU_FAILURE }
    }

internal const val FALLBACK_DANMAKU_FAILURE = "弹幕服务请求失败"

private val TRAILING_YEAR_REGEX = Regex("""[（(]\s*\d{4}\s*[)）]\s*$""")
private val TITLE_YEAR_REGEX = Regex("""[（(]\s*(\d{4})\s*[)）]""")
private val TITLE_SEASON_REGEX = Regex(
    """第\s*([0-9零〇一二两三四五六七八九十]+)\s*季|\b(?:season\s*|s)([0-9]+)\b""",
    RegexOption.IGNORE_CASE,
)
private const val CHINESE_SEASON_DIGITS = "零一二三四五六七八九"

/**
 * 超量降采样：条数不超上限时原样返回；超出则按时间桶均匀取样（保序、覆盖全片，
 * 不做"砍尾巴"——那会让后半程完全没弹幕）。
 */
internal fun downsampleDanmakuItems(
    items: List<DanmakuItem>,
    limit: Int = DANMAKU_ITEM_LIMIT,
): List<DanmakuItem> {
    if (limit <= 0 || items.size <= limit) return items
    val step = items.size.toDouble() / limit
    return List(limit) { index -> items[(index * step).toInt()] }
}

/**
 * 有界文本池：同文本复用同一实例，避免热集里大量重复短句各占一份堆。
 * 只收 [DANMAKU_TEXT_POOL_MAX_LENGTH] 以内的短文本，容量到 [DANMAKU_TEXT_POOL_CAPACITY] 后不再新增；
 * 生命周期与单集弹幕相同，不做全局缓存。
 */
internal class DanmakuTextPool {
    private val pool = HashMap<String, String>(minOf(DANMAKU_TEXT_POOL_CAPACITY, 1024))

    fun intern(text: String): String {
        if (text.length > DANMAKU_TEXT_POOL_MAX_LENGTH) return text
        pool[text]?.let { return it }
        if (pool.size >= DANMAKU_TEXT_POOL_CAPACITY) return text
        pool[text] = text
        return text
    }
}
