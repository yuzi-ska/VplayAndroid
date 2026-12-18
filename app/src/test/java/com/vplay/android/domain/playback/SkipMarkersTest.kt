package com.vplay.android.domain.playback

import com.vplay.android.domain.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkipMarkersTest {

    @Test
    fun resolveSkipMarkers_introStartEnd() {
        val chapters = listOf(
            Chapter(startPositionTicks = 0L, name = "Start", chapterIndex = 0),
            Chapter(
                startPositionTicks = 10_000_000L, // 1s
                name = "Opening",
                chapterIndex = 1,
                markerType = "IntroStart",
            ),
            Chapter(
                startPositionTicks = 90_000_000L, // 9s
                name = "Episode",
                chapterIndex = 2,
                markerType = "IntroEnd",
            ),
            Chapter(
                startPositionTicks = 1_000_000_000L,
                name = "Credits",
                chapterIndex = 3,
                markerType = "CreditsStart",
            ),
        )
        val markers = resolveSkipMarkers(chapters)
        assertEquals(1_000L, markers.introStartMs)
        assertEquals(9_000L, markers.introEndMs)
        assertEquals(100_000L, markers.creditsStartMs)
    }

    @Test
    fun resolveActiveSkipAction_introAndCreditsWindows() {
        val markers = SkipMarkers(introStartMs = 0L, introEndMs = 10_000L, creditsStartMs = 50_000L)
        assertEquals(SkipAction.INTRO, resolveActiveSkipAction(1_000L, 60_000L, markers))
        assertNull(resolveActiveSkipAction(20_000L, 60_000L, markers))
        assertEquals(SkipAction.CREDITS, resolveActiveSkipAction(55_000L, 60_000L, markers))
    }
}
