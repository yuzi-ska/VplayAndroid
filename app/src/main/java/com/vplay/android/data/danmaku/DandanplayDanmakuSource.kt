/*
 * 创建时间：2026-09-25 12:02:00
 *
 * 弹幕数据源：按弹弹play 协议（官方或自建兼容服务）取一集的弹幕。
 *
 * 取数顺序：文件名匹配 → 剧名 + 集号搜索（候选按名次逐个试）→ 拉取弹幕 → 解析/排序/降采样。
 * "有没有弹幕"只看实际取到的条目：候选为空或 404 就继续试下一个（上限见 MAX_COMMENT_ATTEMPTS），
 * 候选耗尽时保留首个空结果，全部返回 404 才报告候选失效。
 * 边界：单次响应有界读取（8 MiB）、请求随调用方取消、异常按类别返回不抛出到播放链路。
 */

package com.vplay.android.data.danmaku

import com.vplay.android.core.log.Logger
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.core.util.UrlUtil
import com.vplay.android.core.util.runCatchingCancellable
import com.vplay.android.domain.model.DanmakuEpisode
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuLoadResult
import com.vplay.android.domain.model.DanmakuRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 弹幕数据源契约：UI 只依赖它，测试用 [NoOpDanmakuSource] 或替身 */
fun interface DanmakuSource {
    suspend fun load(request: DanmakuRequest): DanmakuLoadResult
}

/** 未注入依赖时的空实现：恒定返回未配置，绝不发请求 */
object NoOpDanmakuSource : DanmakuSource {
    override suspend fun load(request: DanmakuRequest): DanmakuLoadResult = DanmakuLoadResult.NotConfigured
}

class DandanplayDanmakuSource(
    private val okHttpClient: OkHttpClient,
    private val config: DanmakuSourceConfig,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : DanmakuSource {

    override suspend fun load(request: DanmakuRequest): DanmakuLoadResult {
        if (!config.isConfigured) return DanmakuLoadResult.NotConfigured
        return runCatchingCancellable { loadInternal(request) }.getOrElse { e ->
            // 详情只显示 HTTP 状态码或异常类型，避免暴露服务地址和响应正文。
            Logger.w(TAG, "Danmaku load failed: ${e.javaClass.simpleName}")
            DanmakuLoadResult.Failed(danmakuFailureDetail(e))
        }
    }

    /**
     * 取一集的弹幕：候选按需生成、逐个尝试。
     *
     * "有没有弹幕"只看**实际取到的条目**，不看候选数量：某个候选为空或已失效（404）就继续试下一个候选，
     * 命中非空结果立即返回。空结果与 404 并存时保留首个空结果。
     * 非候选自身原因的错误（429/5xx/超时/解析失败）不重试，直接失败以免放大服务端压力。
     */
    private suspend fun loadInternal(request: DanmakuRequest): DanmakuLoadResult {
        val pending = ArrayDeque<MatchedEpisode>()
        matchByFileName(request)?.let { pending.addLast(it) }
        var searchedByTitle = false

        val tried = HashSet<Long>()
        var emptyCandidate: MatchedEpisode? = null
        var lastMissing: DanmakuHttpException? = null
        var attempts = 0
        while (attempts < MAX_COMMENT_ATTEMPTS) {
            if (pending.isEmpty() && !searchedByTitle) {
                // 候选按需生成：文件名匹配没命中（或它没弹幕）时才做一次剧名搜索
                searchedByTitle = true
                pending.addAll(searchEpisodesByTitle(request))
            }
            val candidate = pending.removeFirstOrNull() ?: break
            if (!tried.add(candidate.episode.episodeId)) continue
            attempts += 1
            when (val outcome = tryLoadComments(candidate)) {
                is CommentOutcome.Loaded ->
                    if (outcome.items.isNotEmpty()) {
                        return DanmakuLoadResult.Matched(candidate.episode, outcome.items)
                    } else if (emptyCandidate == null) {
                        emptyCandidate = candidate
                    }

                is CommentOutcome.Missing -> lastMissing = outcome.error
            }
        }
        emptyCandidate?.let { return DanmakuLoadResult.Matched(it.episode, emptyList()) }
        lastMissing?.let { throw it }
        return DanmakuLoadResult.NoMatch
    }

    /** 文件名匹配：命中返回候选，未命中/无文件名返回 null（由调用方决定是否走剧名搜索） */
    private suspend fun matchByFileName(request: DanmakuRequest): MatchedEpisode? {
        val fileName = request.fileName?.takeIf { it.isNotBlank() } ?: return null
        val response = postJson(
            path = MATCH_PATH,
            body = dandanplayMatchBody(fileName, request.fileSizeBytes, request.durationSeconds),
            deserializer = DandanplayMatchResponse.serializer(),
        )
        val hit = response.matches.firstOrNull()
        if (!response.isMatched || hit == null || hit.episodeId <= 0L) return null
        return MatchedEpisode(
            episode = DanmakuEpisode(
                episodeId = hit.episodeId,
                animeTitle = hit.animeTitle,
                episodeTitle = hit.episodeTitle,
            ),
            shiftMillis = (hit.shift * 1000.0).toLong(),
            sourceUrl = dandanplayCommentUrl(hit.url),
        )
    }

    /**
     * 剧名（缺省用条目名）+ 集号搜索，返回**按名次排好的全部候选**，供调用方逐个试。
     * 名次见 [rankOf]；搜索回退拿不到整库偏移，shift 一律按 0 处理。
     */
    private suspend fun searchEpisodesByTitle(request: DanmakuRequest): List<MatchedEpisode> {
        val keyword = request.seriesTitle?.takeIf { it.isNotBlank() }
            ?: request.title.takeIf { it.isNotBlank() }
            ?: return emptyList()
        val response = getJson(
            path = SEARCH_EPISODES_PATH,
            query = buildMap {
                put("anime", keyword)
                request.episodeNumber?.let { put("episode", it.toString()) }
            },
            deserializer = DandanplaySearchEpisodesResponse.serializer(),
        )
        // 条目名只在它确实是"本集名"时才当信号用：电影/单集条目的名字就是作品名，
        // 拿它去匹配集标题会把同名剧集排到前面（实测「泰迪熊」会被 2024 剧集抢走）
        val itemTitle = request.title
            .takeIf { it.isNotBlank() && it.length >= MIN_ITEM_TITLE_LENGTH && it != keyword }
        val target = dandanplayNormalizeTitle(keyword)
        return response.animes.asSequence()
            .filter { it.episodes.isNotEmpty() }
            .filter { anime ->
                // 无季后缀的作品只可作为第一季；非首季必须明确命中季号，避免同名第一季抢先。
                request.seasonNumber == null ||
                    (dandanplayTitleSeason(anime.animeTitle) ?: 1) == request.seasonNumber
            }
            .mapNotNull { anime ->
                val episode = pickEpisode(anime, request.episodeNumber) ?: return@mapNotNull null
                if (episode.episodeId <= 0L) return@mapNotNull null
                rankOf(anime, episode, target, itemTitle, request.productionYear)
            }
            .sortedWith(
                compareBy(
                    { it.titleRank },
                    { it.episodeTitleHit },
                    { it.yearMismatch },
                    { it.titleLength },
                ),
            )
            .map { ranked ->
                MatchedEpisode(
                    episode = DanmakuEpisode(
                        episodeId = ranked.episode.episodeId,
                        animeTitle = ranked.anime.animeTitle,
                        episodeTitle = ranked.episode.episodeTitle,
                    ),
                    shiftMillis = 0L,
                    sourceUrl = dandanplayCommentUrl(ranked.episode.url),
                )
            }
            .toList()
    }

    /**
     * 候选名次：作品名次（同名 → 以剧名开头且标题最短 → 服务端顺序）
     * → 集标题命中本集条目名 → 年份一致 →（前缀档比短）。
     *
     * 同名不同版本靠后两档区分：实测「棋魂(2020)【国产剧】」与「棋魂(2001)【动画】」、
     * 「泰迪熊(2012)【外语电影】」与「泰迪熊(2024)【电视剧】」归一化后同名，只按作品名次
     * 会取到别的版本（内容不对）。年份取不到时该项中性，退回服务端顺序。
     */
    private fun rankOf(
        anime: DandanplaySearchAnime,
        episode: DandanplaySearchEpisode,
        target: String,
        itemTitle: String?,
        productionYear: Int?,
    ): RankedCandidate {
        val title = dandanplayNormalizeTitle(anime.animeTitle)
        val titleRank = when {
            target.isEmpty() -> RANK_OTHER
            title == target -> RANK_EXACT
            title.startsWith(target) -> RANK_PREFIX
            else -> RANK_OTHER
        }
        val episodeTitleHit = if (itemTitle != null && episode.episodeTitle.contains(itemTitle)) 0 else 1
        val candidateYear = dandanplayTitleYear(anime.animeTitle)
        val yearMismatch = when {
            productionYear == null || candidateYear == null -> 0
            candidateYear == productionYear -> 0
            else -> 1
        }
        return RankedCandidate(
            anime = anime,
            episode = episode,
            titleRank = titleRank,
            titleLength = if (titleRank == RANK_PREFIX) title.length else 0,
            episodeTitleHit = episodeTitleHit,
            yearMismatch = yearMismatch,
        )
    }

    /** 选集：集号精确匹配 → 集标题含集号 → 该作品第一集 */
    private fun pickEpisode(
        anime: DandanplaySearchAnime,
        episodeNumber: Int?,
    ): DandanplaySearchEpisode? =
        episodeNumber?.let { number ->
            anime.episodes.firstOrNull { it.episodeNumber?.trim() == number.toString() }
                ?: anime.episodes.firstOrNull { it.episodeTitle.contains(number.toString()) }
        } ?: anime.episodes.firstOrNull()

    private suspend fun tryLoadComments(candidate: MatchedEpisode): CommentOutcome =
        try {
            CommentOutcome.Loaded(fetchComments(candidate))
        } catch (e: DanmakuHttpException) {
            // 404 视为"该候选没有弹幕库/已失效"，换下一个候选；其它状态码不是候选自身的问题，直接失败
            if (e.code == HTTP_NOT_FOUND) CommentOutcome.Missing(e) else throw e
        }

    /**
     * 取一集的弹幕：有源站节目链接就优先 `comment?url=`，否则回退 `comment/{episodeId}`。
     *
     * 数值集 ID 由兼容服务按响应生成、依赖它自己的缓存，实例重启/多实例下会丢映射
     * （表现为 404 或空），而链接是源站页地址、不受那层缓存影响；这也是参考客户端
     * （Fongmi 系）的取法。`chConvert`/`withRelated` 只在 ID 路径附带（官方参数，
     * 兼容服务忽略），URL 路径按该实现只传 `format`。
     */
    private suspend fun fetchComments(candidate: MatchedEpisode): List<DanmakuItem> {
        val sourceUrl = candidate.sourceUrl
        val response = if (sourceUrl != null) {
            getJson(
                path = COMMENT_PATH,
                query = mapOf(
                    "url" to sourceUrl,
                    "format" to "json",
                ),
                deserializer = DandanplayCommentResponse.serializer(),
            )
        } else {
            getJson(
                path = "$COMMENT_PATH/${candidate.episode.episodeId}",
                query = mapOf(
                    // chConvert=0 不转换简繁（对齐参考实现，避免服务端额外处理与误转换）
                    "chConvert" to 0,
                    "withRelated" to true,
                    // 官方忽略该参数，自建兼容服务需要它才返回 JSON
                    "format" to "json",
                ),
                deserializer = DandanplayCommentResponse.serializer(),
            )
        }
        val pool = DanmakuTextPool()
        val parsed = ArrayList<DanmakuItem>(minOf(response.comments.size, DANMAKU_ITEM_LIMIT))
        for (comment in response.comments) {
            val item = parseDandanplayComment(comment, candidate.shiftMillis) ?: continue
            parsed += item.copy(text = pool.intern(item.text))
        }
        parsed.sortBy { it.timeMs }
        return downsampleDanmakuItems(parsed)
    }

    private suspend fun <T> getJson(
        path: String,
        query: Map<String, Any?>,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val url = UrlUtil.appendQueryParams(config.requestUrl(path), query)
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", MEDIA_TYPE_JSON_HEADER)
            .applySignature(path)
        return execute(builder.build(), path, deserializer)
    }

    private suspend fun <T> postJson(
        path: String,
        body: JsonObject,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val requestBody = AppJson.json.encodeToString(JsonObject.serializer(), body)
            .toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(config.requestUrl(path))
            .post(requestBody)
            .header("Accept", MEDIA_TYPE_JSON_HEADER)
            .applySignature(path)
        return execute(builder.build(), path, deserializer)
    }

    /** 签名头只在凭证齐全时附加；时间戳取秒级，Path 不含 query */
    private fun Request.Builder.applySignature(path: String): Request.Builder {
        if (!config.hasCredentials) return this
        val timestampSeconds = clock() / 1000L
        return header("X-AppId", config.appId)
            .header("X-Timestamp", timestampSeconds.toString())
            .header("X-Signature", dandanplaySignature(config.appId, timestampSeconds, path, config.appSecret))
    }

    private suspend fun <T> execute(
        request: Request,
        path: String,
        deserializer: DeserializationStrategy<T>,
    ): T = suspendCancellableCoroutine { continuation ->
        val call = okHttpClient.newCall(request)
        // 等完整响应读完才恢复协程，使取消同时覆盖等响应头和读响应体两个阶段。
        // 读取与解码在 OkHttp 回调线程完成，Response 不跨协程传递，取消竞态也由 use 关闭。
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use {
                        if (continuation.isCancelled) return
                        if (!response.isSuccessful) {
                            // 只记状态码与 path：path 无凭据，签名头与响应体不进日志
                            Logger.w(TAG, "Danmaku HTTP ${response.code} for $path")
                            throw DanmakuHttpException(response.code, "弹幕服务返回 HTTP ${response.code}")
                        }
                        val payload = readBoundedUtf8(response, MAX_RESPONSE_BYTES)
                        AppJson.json.decodeFromString(deserializer, payload)
                    }
                    continuation.resume(value)
                } catch (e: Exception) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                }
            }
        })
    }

    private data class MatchedEpisode(
        val episode: DanmakuEpisode,
        val shiftMillis: Long,
        /** 源站节目页链接；非空时用它走 `comment?url=`（不依赖服务端缓存里的数值集 ID） */
        val sourceUrl: String? = null,
    )

    /** 候选与它的名次：排序键全部越小越优先 */
    private data class RankedCandidate(
        val anime: DandanplaySearchAnime,
        val episode: DandanplaySearchEpisode,
        val titleRank: Int,
        val titleLength: Int,
        val episodeTitleHit: Int,
        val yearMismatch: Int,
    )

    /** 候选取弹幕的结果：Loaded 带条目（可能为空），Missing 表示该候选自身无库/已失效 */
    private sealed interface CommentOutcome {
        data class Loaded(val items: List<DanmakuItem>) : CommentOutcome
        data class Missing(val error: DanmakuHttpException) : CommentOutcome
    }

    private companion object {
        const val TAG = "DanmakuSource"
        const val MATCH_PATH = "/api/v2/match"
        const val SEARCH_EPISODES_PATH = "/api/v2/search/episodes"
        const val COMMENT_PATH = "/api/v2/comment"
        const val MEDIA_TYPE_JSON_HEADER = "application/json"
        val JSON_MEDIA_TYPE = "application/json".toMediaType()

        /**
         * 单次响应上限：实测最热集（15671 条、withRelated 合并多源）约 1.5~2 MB，
         * 8 MiB 留出充足余量（参考客户端同为 8 MiB）；超限则整集判失败，
         * 不做"读到一半"的降级，避免半份数据上屏。
         */
        const val MAX_RESPONSE_BYTES = 8L * 1024L * 1024L

        /** 文件名匹配与剧名搜索共用评论请求次数上限。 */
        const val MAX_COMMENT_ATTEMPTS = 5

        /** 条目名短于该长度不当作"本集名"信号（避免「1」「上」这类噪声匹配到一堆候选） */
        const val MIN_ITEM_TITLE_LENGTH = 2

        const val HTTP_NOT_FOUND = 404
        const val RANK_EXACT = 0
        const val RANK_PREFIX = 1
        const val RANK_OTHER = 2
    }
}

/**
 * 带状态码的 HTTP 失败：用于区分"该候选没有弹幕库"与其余服务端错误。
 * 提到文件级是为了让 [danmakuFailureDetail] 能识别它（只有它能透出 message 给界面）。
 */
internal class DanmakuHttpException(val code: Int, message: String) : IOException(message)

/**
 * 有界读取：先看 Content-Length，再按 64 KiB 分块累加，超过上限立即失败，
 * 避免异常大的弹幕响应把内存拉爆（对齐外挂字幕 10 MiB 的同类约束）。
 */
internal fun readBoundedUtf8(response: Response, maxBytes: Long): String {
    val declared = response.body.contentLength()
    if (declared > maxBytes) {
        throw IOException("弹幕响应超过上限 ${maxBytes / 1024 / 1024} MiB")
    }
    response.body.byteStream().use { input ->
        val initialCapacity = declared.takeIf { it in 1..maxBytes }?.toInt() ?: BOUNDED_READ_BUFFER_BYTES
        val output = ByteArrayOutputStream(initialCapacity)
        val buffer = ByteArray(BOUNDED_READ_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("弹幕响应超过上限 ${maxBytes / 1024 / 1024} MiB")
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}

private const val BOUNDED_READ_BUFFER_BYTES = 64 * 1024
