package com.vplay.android.playback

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.RandomPlaybackQueueSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackRuntimeRegistriesTest {

    @Test
    fun `clearPlaybackNavigationRegistries clears playlist random queue and pending options together`() {
        val ep1 = BaseItem(id = "ep-1", name = "Episode 1", type = "Episode")
        val ep2 = BaseItem(id = "ep-2", name = "Episode 2", type = "Episode")
        PlaybackPlaylistRegistry.put(
            PlaybackPlaylistSeed(
                userId = "user-1",
                seriesId = "series-1",
                seasonId = "season-1",
                currentItemId = "ep-1",
                episodes = listOf(ep1, ep2),
            ),
        )
        RandomPlaybackQueueRegistry.put(
            RandomPlaybackQueueSeed(
                userId = "user-1",
                libraryId = "lib-1",
                itemIds = listOf("ep-1", "ep-2"),
                currentItemId = "ep-1",
            ),
        )
        PendingPlaybackOptions.set(PlaybackOptions("ep-1", "src-1", 1, 2))

        clearPlaybackNavigationRegistries()

        assertNull(PlaybackPlaylistRegistry.get("ep-1"))
        assertNull(RandomPlaybackQueueRegistry.findByItemId("ep-1"))
        assertNull(PendingPlaybackOptions.take("ep-1"))
    }

    @Test
    fun optionsAreConsumedOnceAndCannotCrossItems() {
        val selection = PlaybackOptions("a", "source", 1, 2)
        PendingPlaybackOptions.set(selection)
        assertNull(PendingPlaybackOptions.take("b"))
        assertNull(PendingPlaybackOptions.take("a"))
        PendingPlaybackOptions.set(selection)
        assertEquals(selection, PendingPlaybackOptions.take("a"))
        assertNull(PendingPlaybackOptions.take("a"))
    }
}
