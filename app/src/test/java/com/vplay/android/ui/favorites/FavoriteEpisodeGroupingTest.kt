/*
 * 创建时间：2026-10-06 10:30:00
 *
 * 收藏页单集分组回归测试（groupFavoriteEpisodes）：
 * - 多剧混合输入按 seriesId/seriesName 正确分组，组间按剧名排序
 * - 组内按季/集号升序（与详情页集列表排序对齐）
 * - 键缺失（seriesId/seriesName 都为空）归「其他单集」并置底
 * - 空输入返回空列表
 */

package com.vplay.android.ui.favorites

import com.vplay.android.domain.model.BaseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteEpisodeGroupingTest {

    private fun episode(
        id: String,
        name: String,
        seriesId: String? = null,
        seriesName: String? = null,
        season: Int? = null,
        number: Int? = null,
    ): BaseItem = BaseItem(
        id = id,
        name = name,
        type = "Episode",
        seriesId = seriesId,
        seriesName = seriesName,
        parentIndexNumber = season,
        indexNumber = number,
    )

    @Test
    fun emptyInput_returnsEmptyList() {
        assertTrue(groupFavoriteEpisodes(emptyList()).isEmpty())
    }

    @Test
    fun mixedSeries_areGroupedAndSortedByTitle() {
        val items = listOf(
            episode("b-1", "B 第1集", seriesId = "s-b", seriesName = "B剧", season = 1, number = 1),
            episode("a-1", "A 第1集", seriesId = "s-a", seriesName = "A剧", season = 1, number = 1),
            episode("a-2", "A 第2集", seriesId = "s-a", seriesName = "A剧", season = 1, number = 2),
        )

        val groups = groupFavoriteEpisodes(items)

        assertEquals(listOf("A剧", "B剧"), groups.map { it.title })
        assertEquals(listOf("a-1", "a-2"), groups[0].episodes.map { it.id })
        assertEquals(listOf("b-1"), groups[1].episodes.map { it.id })
    }

    @Test
    fun groupTitles_sortedByPinyin_notCodePoint() {
        // 码点序会排成 沉(U+6C89) < 贝(U+8D1D) < 阿(U+963F)，与拼音序相反
        val items = listOf(
            episode("chen-1", "第1集", seriesId = "s-chen", seriesName = "沉剧", season = 1, number = 1),
            episode("a-1", "第1集", seriesId = "s-a", seriesName = "阿剧", season = 1, number = 1),
            episode("bei-1", "第1集", seriesId = "s-bei", seriesName = "贝剧", season = 1, number = 1),
        )

        val groups = groupFavoriteEpisodes(items)

        assertEquals(listOf("阿剧", "贝剧", "沉剧"), groups.map { it.title })
    }

    @Test
    fun episodesWithinGroup_sortedBySeasonThenNumber() {
        val items = listOf(
            episode("e-s2-3", "第3集", seriesId = "s-a", seriesName = "A剧", season = 2, number = 3),
            episode("e-s1-2", "第2集", seriesId = "s-a", seriesName = "A剧", season = 1, number = 2),
            episode("e-s1-1", "第1集", seriesId = "s-a", seriesName = "A剧", season = 1, number = 1),
        )

        val group = groupFavoriteEpisodes(items).single()

        assertEquals(listOf("e-s1-1", "e-s1-2", "e-s2-3"), group.episodes.map { it.id })
    }

    @Test
    fun fallbackGroup_lastAndTitledOther() {
        val items = listOf(
            episode("orphan", "无剧集信息", season = null, number = null),
            episode("a-1", "A 第1集", seriesId = "s-a", seriesName = "A剧", season = 1, number = 1),
        )

        val groups = groupFavoriteEpisodes(items)

        assertEquals(2, groups.size)
        assertEquals("A剧", groups[0].title)
        assertEquals("其他单集", groups[1].title)
        assertEquals(listOf("orphan"), groups[1].episodes.map { it.id })
    }

    @Test
    fun seriesNameOnlyWithoutSeriesId_groupsBySeriesName() {
        // 服务端只回 SeriesName 不回 SeriesId 时按剧名降级分组，不与有 id 的组混排
        val items = listOf(
            episode("name-1", "第1集", seriesName = "仅名称剧", season = 1, number = 1),
            episode("name-2", "第2集", seriesName = "仅名称剧", season = 1, number = 2),
        )

        val groups = groupFavoriteEpisodes(items).single()

        assertEquals("仅名称剧", groups.title)
        assertEquals(listOf("name-1", "name-2"), groups.episodes.map { it.id })
    }
}
