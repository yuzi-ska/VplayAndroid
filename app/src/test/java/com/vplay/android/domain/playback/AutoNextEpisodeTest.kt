/*
 * 创建时间：2026-09-10 12:00:00
 *
 * 自动连播目标解析测试：季内推进、季末跨季、特别季不桥接、集号歧义拒绝、目录去重与降级。
 */

package com.vplay.android.domain.playback

import com.vplay.android.domain.model.BaseItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoNextEpisodeTest {

    private fun episode(
        id: String,
        season: Int?,
        number: Int?,
        seasonId: String? = season?.let { "season-$it" },
        seriesId: String = "series-1",
        type: String = "Episode",
    ) = BaseItem(
        id = id,
        name = "E$id",
        type = type,
        seriesId = seriesId,
        seasonId = seasonId,
        seriesName = "剧集A",
        parentIndexNumber = season,
        indexNumber = number,
    )

    private val s1e1 get() = episode("s1e1", season = 1, number = 1)
    private val s1e2 get() = episode("s1e2", season = 1, number = 2)
    private val s2e1 get() = episode("s2e1", season = 2, number = 1, seasonId = "season-2")
    private val s2e2 get() = episode("s2e2", season = 2, number = 2, seasonId = "season-2")

    @Test
    fun resolveNextAutoEpisode_withinSeasonTakesNextEpisodeWithoutCatalog() {
        val season = listOf(s1e1, s1e2)

        val target = resolveNextAutoEpisode(
            current = s1e1,
            currentSeasonEpisodes = season,
            seriesEpisodes = emptyList(),
        )

        assertEquals("s1e2", target?.episode?.id)
        assertEquals(season, target?.seasonEpisodes)
    }

    @Test
    fun resolveNextAutoEpisode_seasonEndEntersNextSeasonAndCarriesItsEpisodes() {
        val season = listOf(s1e1, s1e2)
        val catalog = listOf(s1e1, s1e2, s2e1, s2e2)

        val target = resolveNextAutoEpisode(
            current = s1e2,
            currentSeasonEpisodes = season,
            seriesEpisodes = catalog,
        )

        assertEquals("s2e1", target?.episode?.id)
        // 带回完整目标季，供上层原子替换播放列表种子
        assertEquals(listOf("s2e1", "s2e2"), target?.seasonEpisodes?.map { it.id })
    }

    @Test
    fun resolveNextAutoEpisode_nextSeasonWithSingleEpisodeIsStillPlayable() {
        val catalog = listOf(s1e1, s1e2, s2e1)

        val target = resolveNextAutoEpisode(
            current = s1e2,
            currentSeasonEpisodes = listOf(s1e1, s1e2),
            seriesEpisodes = catalog,
        )

        assertEquals("s2e1", target?.episode?.id)
        assertEquals(listOf("s2e1"), target?.seasonEpisodes?.map { it.id })
    }

    @Test
    fun resolveNextAutoEpisode_specialsNeverBridgeIntoFirstNormalSeason() {
        val special = episode("sp1", season = 0, number = 1, seasonId = "season-0")
        val specialNext = episode("sp2", season = 0, number = 2, seasonId = "season-0")
        val catalog = listOf(special, specialNext, s1e1, s1e2)

        // 特别篇季末：宁可不播，也不把 S0 当成进正片的跳板
        assertNull(
            resolveNextAutoEpisode(
                current = specialNext,
                currentSeasonEpisodes = listOf(special, specialNext),
                seriesEpisodes = catalog,
            ),
        )
    }

    @Test
    fun resolveNextAutoEpisode_ambiguousEpisodeNumbersInsideSeasonRejectsGuess() {
        // 同季两个 E1（多部分一集错刮）：目标不再唯一，季内与跨季都不许猜
        val duplicated = listOf(s1e1, episode("s1e1-alt", season = 1, number = 1), s1e2)
        val catalog = duplicated + listOf(s2e1, s2e2)

        assertNull(
            resolveNextAutoEpisode(
                current = s1e1,
                currentSeasonEpisodes = duplicated,
                seriesEpisodes = catalog,
            ),
        )
    }

    @Test
    fun resolveNextAutoEpisode_skipsEmptyAndAmbiguousLaterSeasons() {
        val ambiguousS2a = episode("s2a", season = 2, number = 1, seasonId = "season-2")
        val ambiguousS2b = episode("s2b", season = 2, number = 1, seasonId = "season-2")
        val s3e1 = episode("s3e1", season = 3, number = 1, seasonId = "season-3")
        val s3e2 = episode("s3e2", season = 3, number = 2, seasonId = "season-3")

        val target = resolveNextAutoEpisode(
            current = s1e2,
            currentSeasonEpisodes = listOf(s1e1, s1e2),
            // S2 集号歧义、S4 之后没有，落到 S3 第一集
            seriesEpisodes = listOf(s1e1, s1e2, ambiguousS2a, ambiguousS2b, s3e1, s3e2),
        )

        assertEquals("s3e1", target?.episode?.id)
        assertEquals(listOf("s3e1", "s3e2"), target?.seasonEpisodes?.map { it.id })
    }

    @Test
    fun resolveNextAutoEpisode_duplicateIdsAreDeduplicatedBeforeChoosing() {
        val season = listOf(s1e1, s1e1.copy(name = "重复条目"), s1e2)

        val target = resolveNextAutoEpisode(
            current = s1e1,
            currentSeasonEpisodes = season,
            seriesEpisodes = emptyList(),
        )

        assertEquals("s1e2", target?.episode?.id)
    }

    @Test
    fun resolveNextAutoEpisode_withoutSeasonNumberFallsBackToServerCatalogOrder() {
        val first = episode("nx1", season = null, number = 1)
        val second = episode("nx2", season = null, number = 2)

        val target = resolveNextAutoEpisode(
            current = first,
            currentSeasonEpisodes = emptyList(),
            seriesEpisodes = listOf(first, second),
        )

        assertEquals("nx2", target?.episode?.id)
    }

    @Test
    fun resolveNextAutoEpisode_lastSeasonEndHasNoTarget() {
        assertNull(
            resolveNextAutoEpisode(
                current = s2e2,
                currentSeasonEpisodes = listOf(s2e1, s2e2),
                seriesEpisodes = listOf(s1e1, s1e2, s2e1, s2e2),
            ),
        )
    }

    @Test
    fun resolveNextAutoEpisode_emptyCatalogAndNonEpisodeReturnNull() {
        assertNull(
            resolveNextAutoEpisode(
                current = s1e1,
                currentSeasonEpisodes = emptyList(),
                seriesEpisodes = emptyList(),
            ),
        )
        // 电影没有"下一集"可言
        assertNull(
            resolveNextAutoEpisode(
                current = episode("movie", season = null, number = null, type = "Movie"),
                currentSeasonEpisodes = null,
                seriesEpisodes = listOf(s1e1, s1e2),
            ),
        )
    }

    @Test
    fun resolveNextAutoEpisode_currentMissingFromSeasonUsesCatalog() {
        // 种子与实际播放条目短暂失同步时，仍以全剧目录为准，不误跳
        val catalog = listOf(s1e1, s1e2, s2e1, s2e2)

        val target = resolveNextAutoEpisode(
            current = s1e2,
            currentSeasonEpisodes = listOf(s2e1, s2e2),
            seriesEpisodes = catalog,
        )

        assertEquals("s2e1", target?.episode?.id)
    }
}
