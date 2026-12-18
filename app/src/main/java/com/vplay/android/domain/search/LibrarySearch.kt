/*
 * 创建时间：2026-07-03 17:20:00
 *
 * 媒体库搜索内核：归一化、打分、排序与远程搜索决策，纯 Kotlin 零依赖。
 *
 * 语义逐条移植自桌面版 emby-play src/library-search.ts，字段权重与排序链保持一致：
 * - 归一化：NFKC + 全角冒号转半角 + 空白折叠 + zh-CN 小写
 * - 打分：精确命中 > 前缀命中(×1.15) > 包含命中；name/sortName/seriesName/people/overview 各有权重
 * - 非"仅单集"范围下 Episode 结果降权 100，避免单集淹没电影/剧集
 * - 排序：总分 → 类型优先级(Series>Movie>Episode) → 年份 → 名称中文序
 *
 * 与桌面版的差异（Android 单服务器会话）：
 * - 去掉多源 sourceKey/当前源优先级
 * - 无全量本地索引，hasCompleteLocalIndex 恒 false 时本地结果不短路远程查询
 */

package com.vplay.android.domain.search

import com.vplay.android.domain.model.BaseItem
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

enum class LibrarySearchItemType {
    Movie,
    Series,
    Episode,
}

val ALL_LIBRARY_SEARCH_ITEM_TYPES: List<LibrarySearchItemType> = listOf(
    LibrarySearchItemType.Movie,
    LibrarySearchItemType.Series,
    LibrarySearchItemType.Episode,
)

// 默认不含单集：单集数量庞大且标题重复率高，用户显式勾选后才参与
val DEFAULT_LIBRARY_SEARCH_ITEM_TYPES: List<LibrarySearchItemType> = listOf(
    LibrarySearchItemType.Movie,
    LibrarySearchItemType.Series,
)

const val SEARCH_MIN_QUERY_LENGTH = 2
const val SEARCH_REMOTE_DEBOUNCE_MS = 500L
const val SEARCH_REMOTE_BACKOFF_MS = 30_000L
const val SEARCH_REMOTE_RESULT_LIMIT = 50
const val SEARCH_LOCAL_RESULTS_SHORT_CIRCUIT = 8

private val WHITESPACE_RUN = Regex("\\s+")

// Collator 非线程安全：搜索只在主线程调用（SearchViewModel 全在 viewModelScope 主线程），保持单线程共享
private val CHINA_COLLATOR = Collator.getInstance(Locale.CHINA)

data class LibrarySearchResult(
    val item: BaseItem,
    val score: Int,
)

fun normalizeSearchText(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .replace("：", ":")
    .replace(WHITESPACE_RUN, " ")
    .trim()
    .lowercase(Locale.CHINA)

private fun scoreText(query: String, text: String?, exactScore: Int, containsScore: Int): Int {
    if (query.isEmpty() || text.isNullOrEmpty()) {
        return 0
    }
    val normalized = normalizeSearchText(text)
    if (normalized.isEmpty()) {
        return 0
    }
    return when {
        normalized == query -> exactScore
        normalized.startsWith(query) -> (containsScore * 1.15).roundToInt()
        normalized.contains(query) -> containsScore
        else -> 0
    }
}

private fun typePriority(item: BaseItem): Int = when (item.type) {
    "Series" -> 3
    "Movie" -> 2
    "Episode" -> 1
    else -> 0
}

/**
 * 对已知条目列表按查询词打分排序。
 *
 * @param items 参与搜索的条目（来自缓存快照聚合或远程结果）
 * @param query 原始输入，内部归一化
 * @param itemTypes 类型范围，不在范围内的条目直接排除
 */
fun searchLibraryItems(
    items: List<BaseItem>,
    query: String,
    itemTypes: List<LibrarySearchItemType> = DEFAULT_LIBRARY_SEARCH_ITEM_TYPES,
): List<LibrarySearchResult> {
    val normalizedQuery = normalizeSearchText(query)
    if (normalizedQuery.isEmpty()) {
        return emptyList()
    }
    val allowedTypes = itemTypes.map { it.name }.toSet()
    val isEpisodeOnlyScope = itemTypes.size == 1 && itemTypes.single() == LibrarySearchItemType.Episode
    val collator = CHINA_COLLATOR

    val results = mutableListOf<LibrarySearchResult>()
    for (item in items) {
        if (item.type !in allowedTypes) {
            continue
        }

        var score = 0
        score += scoreText(normalizedQuery, item.name, exactScore = 120, containsScore = 90)
        score += scoreText(normalizedQuery, item.sortName, exactScore = 95, containsScore = 70)
        score += scoreText(normalizedQuery, item.seriesName, exactScore = 90, containsScore = 70)

        // 人员分取所有命中里的最大值，不累加：多个演员命中同词不该线性放大条目权重
        val peopleScore = item.people.maxOfOrNull { person ->
            maxOf(
                scoreText(normalizedQuery, person.name, exactScore = 78, containsScore = 58),
                scoreText(normalizedQuery, person.role, exactScore = 45, containsScore = 30),
            )
        } ?: 0
        score += peopleScore

        score += scoreText(normalizedQuery, item.overview, exactScore = 45, containsScore = 24)

        if (score <= 0) {
            continue
        }
        if (item.type == "Episode" && !isEpisodeOnlyScope) {
            score -= 100
        }
        results.add(LibrarySearchResult(item = item, score = score))
    }

    return results.sortedWith(
        compareByDescending<LibrarySearchResult> { it.score }
            .thenByDescending { typePriority(it.item) }
            .thenByDescending { it.item.productionYear ?: 0 }
            .thenComparator { left, right -> collator.compare(left.item.name, right.item.name) },
    )
}

/**
 * 远程搜索决策：满足全部条件才发起 Emby SearchTerm 请求。
 * 否决条件与桌面版一致：词太短 / backoff 未过期 / 防抖窗口内 / 本地索引完整且结果足够。
 */
fun shouldRequestRemoteSearch(
    query: String,
    remoteBackoffUntil: Long?,
    lastRemoteQueryAt: Long?,
    now: Long,
    localResultCount: Int = 0,
    hasCompleteLocalIndex: Boolean = false,
    minQueryLength: Int = SEARCH_MIN_QUERY_LENGTH,
    minLocalResults: Int = SEARCH_LOCAL_RESULTS_SHORT_CIRCUIT,
    debounceMs: Long = SEARCH_REMOTE_DEBOUNCE_MS,
): Boolean {
    if (normalizeSearchText(query).length < minQueryLength) {
        return false
    }
    if (remoteBackoffUntil != null && remoteBackoffUntil > now) {
        return false
    }
    if (lastRemoteQueryAt != null && now - lastRemoteQueryAt < debounceMs) {
        return false
    }
    if (hasCompleteLocalIndex && localResultCount >= minLocalResults) {
        return false
    }
    return true
}
