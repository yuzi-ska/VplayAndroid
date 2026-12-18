/*
 * 创建时间：2026-06-24 12:00:00
 *
 * PlaybackService coordinator binding tests.
 */

package com.vplay.android.playback

import com.vplay.android.domain.model.EmbySession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceCoordinatorBindingTest {

    @Test
    fun mediaItemBeforeSession_allowsBindAfterSessionLoads() {
        val mediaId = "item-1|source-1"

        assertFalse(
            shouldBindPlaybackCoordinator(
                currentMediaId = mediaId,
                activeCoordinatorMediaId = null,
                hasPlaybackSession = true,
                hasEmbySession = false
            )
        )

        assertTrue(
            shouldBindPlaybackCoordinator(
                currentMediaId = mediaId,
                activeCoordinatorMediaId = null,
                hasPlaybackSession = true,
                hasEmbySession = true
            )
        )
    }

    @Test
    fun sessionBeforeMediaItem_allowsBindAfterMediaItemArrives() {
        assertFalse(
            shouldBindPlaybackCoordinator(
                currentMediaId = null,
                activeCoordinatorMediaId = null,
                hasPlaybackSession = true,
                hasEmbySession = true
            )
        )

        assertTrue(
            shouldBindPlaybackCoordinator(
                currentMediaId = "item-1|source-1",
                activeCoordinatorMediaId = null,
                hasPlaybackSession = true,
                hasEmbySession = true
            )
        )
    }

    @Test
    fun existingCoordinatorForSameMediaItem_doesNotBindAgain() {
        assertFalse(
            shouldBindPlaybackCoordinator(
                currentMediaId = "item-1|source-1",
                activeCoordinatorMediaId = "item-1|source-1",
                hasPlaybackSession = true,
                hasEmbySession = true
            )
        )
    }

    @Test
    fun testPlaybackWithoutEmbySession_doesNotCreateRealCoordinator() {
        assertFalse(
            shouldBindPlaybackCoordinator(
                currentMediaId = "test-item|test-source",
                activeCoordinatorMediaId = null,
                hasPlaybackSession = true,
                hasEmbySession = false
            )
        )
    }

    @Test
    fun mediaItemCleared_stopsPlaybackService() {
        assertTrue(shouldStopPlaybackService(hasMediaItem = false))
        assertFalse(shouldStopPlaybackService(hasMediaItem = true))
    }

    @Test
    fun recordedStopPosition_isConsumedOnlyByTheReleasedMediaItem() {
        PlaybackSessionRegistry.clear()
        try {
            PlaybackSessionRegistry.recordStopPosition("episode-1|source-1", 42_000L)

            assertEquals(42_000L, PlaybackSessionRegistry.takeStopPosition("episode-1|source-1"))
            assertNull(PlaybackSessionRegistry.takeStopPosition("episode-1|source-1"))
        } finally {
            PlaybackSessionRegistry.clear()
        }
    }

    @Test
    fun sessionChange_requiresCoordinatorRebindWhenAccountOrTokenDiffers() {
        val sessionA = EmbySession("https://a.example.com", "token-1", "user-1")
        val sessionASame = EmbySession("https://a.example.com", "token-1", "user-1")
        val sessionATokenRefreshed = EmbySession("https://a.example.com", "token-2", "user-1")
        val sessionB = EmbySession("https://a.example.com", "token-1", "user-2")

        assertFalse(shouldRebindCoordinatorForSessionChange(null, sessionA))
        assertFalse(shouldRebindCoordinatorForSessionChange(sessionA, null))
        assertFalse(shouldRebindCoordinatorForSessionChange(sessionA, sessionASame))
        assertTrue(shouldRebindCoordinatorForSessionChange(sessionA, sessionATokenRefreshed))
        assertTrue(shouldRebindCoordinatorForSessionChange(sessionA, sessionB))
    }
}
