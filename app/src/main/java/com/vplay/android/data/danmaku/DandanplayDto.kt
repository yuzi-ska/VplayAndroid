/*
 * 创建时间：2026-09-25 11:52:00
 *
 * 弹弹play 协议 DTO：只覆盖本项目用到的三个端点（match / search-episodes / comment）。
 *
 * 字段策略：与项目既有 DTO 一致，可缺省字段一律给默认值并允许为 null，
 * 服务端新增字段由 AppJson 的 ignoreUnknownKeys 兜住。
 */

package com.vplay.android.data.danmaku

import kotlinx.serialization.Serializable

/** `POST /api/v2/match` 响应 */
@Serializable
internal data class DandanplayMatchResponse(
    val isMatched: Boolean = false,
    val matches: List<DandanplayMatch> = emptyList(),
    val errorCode: Int = 0,
    val success: Boolean = true,
    val errorMessage: String? = null,
)

/**
 * 匹配结果。[shift] 是弹幕整体偏移秒数（负数表示提前），应用后弹幕才与画面同步。
 * [url] 是源站节目页链接（兼容服务会返回），有它时优先走 `comment?url=` 取弹幕。
 */
@Serializable
internal data class DandanplayMatch(
    val animeId: Long = 0L,
    val animeTitle: String = "",
    val episodeId: Long = 0L,
    val episodeTitle: String = "",
    val shift: Double = 0.0,
    val type: String = "",
    val url: String? = null,
)

/** `GET /api/v2/search/episodes` 响应（文件名匹配失败后的回退） */
@Serializable
internal data class DandanplaySearchEpisodesResponse(
    val animes: List<DandanplaySearchAnime> = emptyList(),
    val errorCode: Int = 0,
    val success: Boolean = true,
    val errorMessage: String? = null,
)

@Serializable
internal data class DandanplaySearchAnime(
    val animeId: Long = 0L,
    val animeTitle: String = "",
    val episodes: List<DandanplaySearchEpisode> = emptyList(),
)

@Serializable
internal data class DandanplaySearchEpisode(
    val episodeId: Long = 0L,
    val episodeTitle: String = "",
    val episodeNumber: String? = null,
    /** 源站节目页链接（兼容服务返回）：优先用它走 `comment?url=`，见 `dandanplayCommentUrl` */
    val url: String? = null,
)

/** `GET /api/v2/comment/{episodeId}` 响应 */
@Serializable
internal data class DandanplayCommentResponse(
    val count: Int = 0,
    val comments: List<DandanplayComment> = emptyList(),
)

/**
 * 单条弹幕。[p] 为 "出现时间秒,模式,颜色,用户ID" 四段（B站 XML 的 p 属性格式），
 * 由 `parseDandanplayComment` 解析；字段保持 String，脏数据在解析处丢弃。
 */
@Serializable
internal data class DandanplayComment(
    val cid: Long = 0L,
    val p: String = "",
    val m: String = "",
)
