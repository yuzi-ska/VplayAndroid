package com.vplay.android.playback

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.PlaybackPlaylistSeed
import com.vplay.android.domain.model.RandomPlaybackQueueSeed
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
        PendingPlaybackOptions.set(mediaSourceId = "src-1", audioIndex = 1, subtitleIndex = 2)

        clearPlaybackNavigationRegistries()

        assertNull(PlaybackPlaylistRegistry.get("ep-1"))
        assertNull(RandomPlaybackQueueRegistry.findByItemId("ep-1"))
        val pending = PendingPlaybackOptions.take()
        assertNull(pending.mediaSourceId)
        assertNull(pending.audioIndex)
        assertNull(pending.subtitleIndex)
    }
}
