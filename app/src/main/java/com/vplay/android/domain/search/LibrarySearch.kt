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

data class SearchTerm(val raw: String) {
    val normalized = normalizeSearchText(raw)
    val tooShort = normalized.length < SEARCH_MIN_QUERY_LENGTH
}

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
 * @param query 同一次输入的本地和远程搜索词
 * @param itemTypes 类型范围，不在范围内的条目直接排除
 */
fun searchLibraryItems(
    items: List<BaseItem>,
    query: SearchTerm,
    itemTypes: List<LibrarySearchItemType> = DEFAULT_LIBRARY_SEARCH_ITEM_TYPES,
): List<LibrarySearchResult> {
    val normalizedQuery = query.normalized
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
