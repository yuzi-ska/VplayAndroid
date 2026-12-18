package com.vplay.android.ui.player

import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTransportControlsTest {

    @Test
    fun `shouldAutoHideFullscreenControls returns true only during unobstructed active fullscreen playback`() {
        assertTrue(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = false,
                isScrubbing = false,
                hasActiveSheet = false,
                hasError = false,
            ),
        )
    }

    @Test
    fun `shouldAutoHideFullscreenControls stays visible when paused ended scrubbing sheet open or error`() {
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = false,
                isEnded = false,
                isScrubbing = false,
                hasActiveSheet = false,
                hasError = false,
            ),
        )
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = true,
                isScrubbing = false,
                hasActiveSheet = false,
                hasError = false,
            ),
        )
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = false,
                isScrubbing = true,
                hasActiveSheet = false,
                hasError = false,
            ),
        )
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = false,
                isScrubbing = false,
                hasActiveSheet = true,
                hasError = false,
            ),
        )
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = false,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = false,
                isScrubbing = false,
                hasActiveSheet = false,
                hasError = true,
            ),
        )
        assertFalse(
            shouldAutoHideFullscreenControls(
                controlsVisible = true,
                isTabletopMode = true,
                isInPictureInPictureMode = false,
                isPlaying = true,
                isEnded = false,
                isScrubbing = false,
                hasActiveSheet = false,
                hasError = false,
            ),
        )
    }

    @Test
    fun `nextControlsVisibilityAfterDoubleTap shows controls on pause and hides on resume`() {
        assertTrue(nextControlsVisibilityAfterDoubleTap(currentVisible = false, nextPlayWhenReady = false))
        assertTrue(nextControlsVisibilityAfterDoubleTap(currentVisible = true, nextPlayWhenReady = false))
        assertFalse(nextControlsVisibilityAfterDoubleTap(currentVisible = false, nextPlayWhenReady = true))
        assertFalse(nextControlsVisibilityAfterDoubleTap(currentVisible = true, nextPlayWhenReady = true))
    }

    @Test
    fun `resolveLongPressBoostSpeed boosts below 2x and skips when already 2x or faster`() {
        assertEquals(2f, resolveLongPressBoostSpeed(0.75f))
        assertEquals(2f, resolveLongPressBoostSpeed(1f))
        assertEquals(2f, resolveLongPressBoostSpeed(1.5f))
        assertEquals(null, resolveLongPressBoostSpeed(2f))
        assertEquals(null, resolveLongPressBoostSpeed(2.5f))
    }

    @Test
    fun `resolveDoubleTapZone keeps narrow 20 percent edges for seek and 60 percent center for pause`() {
        assertEquals(PlayerDoubleTapZone.REWIND, resolveDoubleTapZone(tapX = 0f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.REWIND, resolveDoubleTapZone(tapX = 199f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.PLAY_PAUSE, resolveDoubleTapZone(tapX = 200f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.PLAY_PAUSE, resolveDoubleTapZone(tapX = 500f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.PLAY_PAUSE, resolveDoubleTapZone(tapX = 800f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.FORWARD, resolveDoubleTapZone(tapX = 801f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.FORWARD, resolveDoubleTapZone(tapX = 1000f, containerWidth = 1000f))
        assertEquals(PlayerDoubleTapZone.PLAY_PAUSE, resolveDoubleTapZone(tapX = 100f, containerWidth = 0f))
    }

    @Test
    fun `computeDoubleTapSeekTargetMs clamps within zero and duration`() {
        assertEquals(0L, computeDoubleTapSeekTargetMs(currentPositionMs = 4_000L, durationMs = 60_000L, deltaMs = -10_000L))
        assertEquals(15_000L, computeDoubleTapSeekTargetMs(currentPositionMs = 25_000L, durationMs = 60_000L, deltaMs = -10_000L))
        assertEquals(35_000L, computeDoubleTapSeekTargetMs(currentPositionMs = 25_000L, durationMs = 60_000L, deltaMs = 10_000L))
        assertEquals(60_000L, computeDoubleTapSeekTargetMs(currentPositionMs = 55_000L, durationMs = 60_000L, deltaMs = 10_000L))
    }

    @Test
    fun `artworkUrlOf resolves thumb backdrop primary parentBackdrop priority without api_key`() {
        val session = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "secret-token",
            userId = "user-1",
        )
        val withThumb = BaseItem(
            id = "ep-1",
            name = "第一集",
            imageTags = mapOf("Thumb" to "thumb-tag", "Primary" to "primary-tag"),
            backdropImageTags = listOf("backdrop-tag"),
        )
        val thumbUrl = artworkUrlOf(session, withThumb)
        assertTrue(thumbUrl != null && thumbUrl.contains("/Items/ep-1/Images/Thumb") && !thumbUrl.contains("secret-token"))

        val withBackdrop = BaseItem(
            id = "movie-1",
            name = "电影",
            imageTags = mapOf("Primary" to "primary-tag"),
            backdropImageTags = listOf("backdrop-tag"),
        )
        assertTrue(artworkUrlOf(session, withBackdrop)!!.contains("/Items/movie-1/Images/Backdrop/0"))

        val withPrimaryOnly = BaseItem(
            id = "movie-2",
            name = "电影2",
            imageTags = mapOf("Primary" to "primary-tag"),
        )
        assertTrue(artworkUrlOf(session, withPrimaryOnly)!!.contains("/Items/movie-2/Images/Primary"))

        val withParentBackdrop = BaseItem(
            id = "ep-2",
            name = "第二集",
            parentBackdropItemId = "series-9",
            parentBackdropImageTags = listOf("parent-bd"),
        )
        assertTrue(artworkUrlOf(session, withParentBackdrop)!!.contains("/Items/series-9/Images/Backdrop/0"))

        assertNull(artworkUrlOf(null, withThumb))
        assertNull(artworkUrlOf(session, BaseItem(id = "empty", name = "空")))
    }

    @Test
    fun `formatPlayerTimestamp formats negative zero minute and hour positions`() {
        assertEquals("00:00", formatPlayerTimestamp(-5_000L))
        assertEquals("00:00", formatPlayerTimestamp(0L))
        assertEquals("01:05", formatPlayerTimestamp(65_000L))
        assertEquals("1:02:03", formatPlayerTimestamp(3_723_000L))
    }
}
