/*
 * 创建时间：2026-07-10 14:10:00
 *
 * 当前季播放列表的排序、去重和切换请求守卫测试。
 */

package com.vplay.android.playback

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.createPlaybackPlaylistSeed
import com.vplay.android.domain.model.normalizePlaybackPlaylistEpisodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPlaylistTest {

    @Test
    fun normalizePlaybackPlaylistEpisodes_deduplicatesAndSortsByEpisodeNumber() {
        val episodes = normalizePlaybackPlaylistEpisodes(
            listOf(
                episode("episode-2", 2),
                episode("episode-1", 1),
                episode("episode-2", 2, name = "Duplicate"),
                BaseItem(id = "movie-1", name = "Movie", type = "Movie"),
            ),
        )

        assertEquals(listOf("episode-1", "episode-2"), episodes.map { it.id })
    }

    @Test
    fun createPlaybackPlaylistSeed_returnsNullWithoutSeasonOrMultipleEpisodes() {
        assertNull(
            createPlaybackPlaylistSeed(
                userId = "user-1",
                currentItem = episode("episode-1", 1, seasonId = null),
                episodes = listOf(episode("episode-1", 1, seasonId = null)),
            ),
        )
        assertNull(
            createPlaybackPlaylistSeed(
                userId = "user-1",
                currentItem = episode("episode-1", 1),
                episodes = emptyList(),
            ),
        )
    }

    @Test
    fun createPlaybackPlaylistSeed_keepsCurrentEpisodeAndAccountBoundary() {
        val seed = createPlaybackPlaylistSeed(
            userId = "user-1",
            currentItem = episode("episode-2", 2),
            episodes = listOf(episode("episode-1", 1), episode("episode-2", 2)),
        )

        assertEquals("user-1", seed?.userId)
        assertEquals("episode-2", seed?.currentItemId)
        assertEquals(listOf("episode-1", "episode-2"), seed?.episodes?.map { it.id })
    }

    @Test
    fun isCurrentPlaylistSwitch_rejectsStaleRequest() {
        assertTrue(isCurrentPlaylistSwitch(2L, 2L, "episode-2", "episode-2"))
        assertFalse(isCurrentPlaylistSwitch(1L, 2L, "episode-2", "episode-2"))
        assertFalse(isCurrentPlaylistSwitch(2L, 2L, "episode-1", "episode-2"))
    }

    private fun episode(
        id: String,
        index: Int,
        name: String = id,
        seasonId: String? = "season-1",
    ) = BaseItem(
        id = id,
        name = name,
        type = "Episode",
        seriesId = "series-1",
        seasonId = seasonId,
        parentIndexNumber = 1,
        indexNumber = index,
    )
}
