/*
 * 创建时间：2026-07-03 17:35:00
 *
 * 搜索内核测试：归一化、字段权重、Episode 降权、排序链、远程决策——
 * 逐条断言与桌面版 library-search.ts 一致的具体分值与顺序，不做恒真断言。
 */

package com.vplay.android.domain.search

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.Person
import com.vplay.android.domain.query.librarySearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {

    // region normalizeSearchText

    @Test
    fun normalizeSearchText_foldsWidthCaseAndWhitespace() {
        // NFKC 全角字母折叠 + 小写
        assertEquals("abc", normalizeSearchText("ＡＢＣ"))
        // 全角冒号转半角
        assertEquals("re:zero", normalizeSearchText("Re：Zero"))
        // 连续空白折叠为单空格 + 去首尾
        assertEquals("star wars", normalizeSearchText("  Star   Wars  "))
    }

    // endregion

    // region 打分权重（与桌面 scoreText 常量一致）

    @Test
    fun search_exactNameMatch_scores120() {
        val results = searchLibraryItems(
            items = listOf(movie(id = "m1", name = "Inception")),
            query = "inception",
        )
        assertEquals(120, results.single().score)
    }

    @Test
    fun search_prefixNameMatch_scores103() {
        // 前缀命中 = round(90 × 1.15)；IEEE754 下 90×1.15=103.4999…，
        // Kotlin roundToInt 与桌面 JS Math.round 一致得 103
        val results = searchLibraryItems(
            items = listOf(movie(id = "m1", name = "Inception Part Two")),
            query = "inception",
        )
        assertEquals(103, results.single().score)
    }

    @Test
    fun search_containsNameMatch_scores90() {
        val results = searchLibraryItems(
            items = listOf(movie(id = "m1", name = "The Inception Story")),
            query = "inception",
        )
        assertEquals(90, results.single().score)
    }

    @Test
    fun search_multipleFieldsAccumulate() {
        // name 包含(90) + overview 包含(24) = 114
        val results = searchLibraryItems(
            items = listOf(
                movie(id = "m1", name = "The Inception Story", overview = "a movie about inception dreams"),
            ),
            query = "inception",
        )
        assertEquals(114, results.single().score)
    }

    @Test
    fun search_peopleScoreTakesMaxNotSum() {
        // "Tom Hardy" 前缀命中 round(58×1.15)=67，"Actor Tom" 包含命中 58：
        // 取最大不累加，总分 67 而非 125
        val results = searchLibraryItems(
            items = listOf(
                movie(
                    id = "m1",
                    name = "Unrelated",
                    people = listOf(
                        Person(id = "p1", name = "Tom Hardy"),
                        Person(id = "p2", name = "Actor Tom"),
                    ),
                ),
            ),
            query = "tom",
        )
        assertEquals(67, results.single().score)
    }

    @Test
    fun search_episodeIsPenalizedOutsideEpisodeOnlyScope() {
        // 全类型范围：单集精确命中 120 - 100 = 20
        val allTypes = searchLibraryItems(
            items = listOf(episode(id = "e1", name = "Pilot")),
            query = "pilot",
            itemTypes = ALL_LIBRARY_SEARCH_ITEM_TYPES,
        )
        assertEquals(20, allTypes.single().score)

        // 仅单集范围：不降权，保持 120
        val episodeOnly = searchLibraryItems(
            items = listOf(episode(id = "e1", name = "Pilot")),
            query = "pilot",
            itemTypes = listOf(LibrarySearchItemType.Episode),
        )
        assertEquals(120, episodeOnly.single().score)
    }

    // endregion

    // region 范围过滤与排序链

    @Test
    fun search_excludesItemsOutsideTypeScope() {
        val results = searchLibraryItems(
            items = listOf(
                movie(id = "m1", name = "Match"),
                episode(id = "e1", name = "Match"),
            ),
            query = "match",
            itemTypes = listOf(LibrarySearchItemType.Movie),
        )
        assertEquals(listOf("m1"), results.map { it.item.id })
    }

    @Test
    fun search_defaultScope_excludesEpisodes() {
        val results = searchLibraryItems(
            items = listOf(episode(id = "e1", name = "Match")),
            query = "match",
        )
        assertTrue(results.isEmpty())
    }

    @Test
    fun search_sortsByScoreThenTypeThenYearThenName() {
        val items = listOf(
            // 包含命中 90 分
            movie(id = "low-score", name = "Some Match Inside"),
            // 精确命中 120 分：同分下 Series 优先于 Movie
            movie(id = "movie-exact", name = "Match", year = 2020),
            series(id = "series-exact", name = "Match", year = 2010),
            // 同分同类型：年份新的在前
            movie(id = "movie-exact-newer", name = "Match", year = 2024),
        )
        val results = searchLibraryItems(items, query = "match", itemTypes = ALL_LIBRARY_SEARCH_ITEM_TYPES)

        assertEquals(
            listOf("series-exact", "movie-exact-newer", "movie-exact", "low-score"),
            results.map { it.item.id },
        )
    }

    @Test
    fun search_blankQuery_returnsEmpty() {
        val results = searchLibraryItems(
            items = listOf(movie(id = "m1", name = "Anything")),
            query = "   ",
        )
        assertTrue(results.isEmpty())
    }

    // endregion

    // region 远程搜索决策

    @Test
    fun shouldRequestRemoteSearch_rejectsShortQuery() {
        assertFalse(
            shouldRequestRemoteSearch(
                query = "a",
                remoteBackoffUntil = null,
                lastRemoteQueryAt = null,
                now = 10_000L,
            ),
        )
    }

    @Test
    fun shouldRequestRemoteSearch_rejectsDuringBackoff() {
        assertFalse(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = 20_000L,
                lastRemoteQueryAt = null,
                now = 10_000L,
            ),
        )
        // backoff 过期后放行
        assertTrue(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = 20_000L,
                lastRemoteQueryAt = null,
                now = 20_001L,
            ),
        )
    }

    @Test
    fun shouldRequestRemoteSearch_rejectsWithinDebounceWindow() {
        assertFalse(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = null,
                lastRemoteQueryAt = 10_000L,
                now = 10_000L + SEARCH_REMOTE_DEBOUNCE_MS - 1,
            ),
        )
        assertTrue(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = null,
                lastRemoteQueryAt = 10_000L,
                now = 10_000L + SEARCH_REMOTE_DEBOUNCE_MS,
            ),
        )
    }

    @Test
    fun shouldRequestRemoteSearch_shortCircuitsOnlyWithCompleteLocalIndex() {
        // 本地结果足够但索引不完整（Android 当前形态）：仍需远程补充
        assertTrue(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = null,
                lastRemoteQueryAt = null,
                now = 10_000L,
                localResultCount = 20,
                hasCompleteLocalIndex = false,
            ),
        )
        // 索引完整且本地结果 ≥8：跳过远程
        assertFalse(
            shouldRequestRemoteSearch(
                query = "batman",
                remoteBackoffUntil = null,
                lastRemoteQueryAt = null,
                now = 10_000L,
                localResultCount = 8,
                hasCompleteLocalIndex = true,
            ),
        )
    }

    // endregion

    // region librarySearchQuery 参数快照

    @Test
    fun librarySearchQuery_buildsEmbyParameters() {
        val query = librarySearchQuery(
            searchTerm = "  Ｂatman  ",
            itemTypes = listOf(LibrarySearchItemType.Movie, LibrarySearchItemType.Series),
        )

        assertEquals("batman", query["SearchTerm"])
        assertEquals(true, query["Recursive"])
        assertEquals("Movie,Series", query["IncludeItemTypes"])
        assertEquals(SEARCH_REMOTE_RESULT_LIMIT, query["Limit"])
        assertEquals(0, query["StartIndex"])
        val fields = query["Fields"] as String
        // 打分依赖的字段必须在 Fields 中，否则远程结果缺字段导致打分失真
        assertTrue(fields.contains("People"))
        assertTrue(fields.contains("Overview"))
        assertTrue(fields.contains("SortName"))
        assertTrue(fields.contains("SeriesName"))
        assertTrue(fields.contains("ImageTags"))
    }

    // endregion

    private fun movie(
        id: String,
        name: String,
        year: Int? = null,
        overview: String = "",
        people: List<Person> = emptyList(),
    ): BaseItem = BaseItem(
        id = id,
        name = name,
        type = "Movie",
        productionYear = year,
        overview = overview,
        people = people,
    )

    private fun series(id: String, name: String, year: Int? = null): BaseItem = BaseItem(
        id = id,
        name = name,
        type = "Series",
        productionYear = year,
    )

    private fun episode(id: String, name: String): BaseItem = BaseItem(
        id = id,
        name = name,
        type = "Episode",
    )
}
