package com.vplay.android.ui.player

import org.junit.Assert.*
import org.junit.Test

class PlayerScrubGestureTest {
    private fun gesture(position: Long = 50_000, duration: Long = 100_000, seekable: Boolean = true) =
        PlayerScrubGesture(24f, 2f).apply { begin(100f, 100f, position, duration, seekable, 400f) }

    @Test fun unbatchedMovesUseWholeDisplacementAndReverseFromSameBase() {
        val drag = gesture()
        assertNull(drag.move(120f, 100f))
        assertEquals(ScrubPreview(50_000, 65_000), drag.move(130f, 101f))
        assertEquals(ScrubPreview(50_000, 80_000), drag.move(160f, 100f))
        assertEquals(ScrubPreview(50_000, 40_000), drag.move(80f, 100f))
        assertTrue(drag.isDragging)
    }

    @Test fun clampPreviewAndSeekToSameTimelineBoundary() {
        assertEquals(ScrubPreview(2_000, 0), gesture(2_000).move(50f, 100f))
        assertEquals(ScrubPreview(99_000, 100_000), gesture(99_000).move(160f, 100f))
    }

    @Test fun cancellationDiscardsTouchUntilNextDown() {
        val drag = gesture()
        assertNotNull(drag.move(150f, 100f))
        drag.cancel()
        assertFalse(drag.isDragging)
        assertNull(drag.move(180f, 100f))
        drag.begin(200f, 100f, 80_000, 100_000, true, 400f)
        assertEquals(ScrubPreview(80_000, 60_000), drag.move(160f, 100f))
    }

    @Test fun verticalMovementDoesNotTurnIntoSeekLater() {
        val drag = gesture()
        assertNull(drag.move(101f, 160f))
        assertNull(drag.move(200f, 160f))
        assertFalse(drag.isDragging)
    }

    @Test fun tapsUnknownDurationsAndNonSeekableMediaCannotScrub() {
        assertNull(gesture().move(110f, 100f))
        assertNull(gesture(duration = -9223372036854775807).move(200f, 100f))
        assertNull(gesture(seekable = false).move(200f, 100f))
    }

    @Test fun smallVerticalDriftAndUpwardMovementOutsideTopQuarterDoNotCancel() {
        val drag = PlayerScrubGesture(24f, 2f).apply { begin(100f, 600f, 50_000, 100_000, true, 1000f) }
        assertFalse(drag.move(140f, 580f)!!.isCancelPending)
        assertFalse(drag.move(160f, 300f)!!.isCancelPending)
        assertEquals(80_000L, drag.finish(160f, 300f))
    }

    @Test fun enteringTopQuarterCancelsOnRelease() {
        val drag = PlayerScrubGesture(24f, 2f).apply { begin(100f, 600f, 50_000, 100_000, true, 1000f) }
        drag.move(160f, 600f)
        assertTrue(drag.move(160f, 249f)!!.isCancelPending)
        assertNull(drag.finish(160f, 249f))
        assertFalse(drag.isDragging)
    }

    @Test fun movingBackOutOfCancelZoneRestoresSeekWithBoundaryTolerance() {
        val drag = PlayerScrubGesture(24f, 2f).apply { begin(100f, 600f, 50_000, 100_000, true, 1000f) }
        drag.move(160f, 600f)
        assertTrue(drag.move(160f, 249f)!!.isCancelPending)
        assertTrue(drag.move(160f, 255f)!!.isCancelPending)
        assertFalse(drag.move(160f, 270f)!!.isCancelPending)
        assertEquals(80_000L, drag.finish(160f, 270f))
    }

    @Test fun startingInsideTopQuarterStillRequiresDeliberateUpwardMovement() {
        val drag = gesture()
        assertFalse(drag.move(140f, 100f)!!.isCancelPending)
        assertFalse(drag.move(140f, 80f)!!.isCancelPending)
        assertTrue(drag.move(140f, 50f)!!.isCancelPending)
        assertNull(drag.finish(140f, 50f))
    }

    @Test fun finalUpCoordinatesDetermineCancelOrResumeEvenWithoutLastMove() {
        val drag = PlayerScrubGesture(24f, 2f).apply { begin(100f, 600f, 50_000, 100_000, true, 1000f) }
        drag.move(160f, 600f)
        assertNull(drag.finish(160f, 240f))
        drag.begin(100f, 600f, 50_000, 100_000, true, 1000f)
        drag.move(160f, 600f)
        drag.move(160f, 240f)
        assertEquals(80_000L, drag.finish(160f, 300f))
        assertNull(drag.finish(160f, 300f))
    }

    @Test fun cancelZoneScalesWithLandscapeHeightAndSystemCancelNeverCommits() {
        val drag = PlayerScrubGesture(24f, 2f).apply { begin(100f, 200f, 50_000, 100_000, true, 400f) }
        drag.move(160f, 200f)
        assertFalse(drag.move(160f, 101f)!!.isCancelPending)
        assertTrue(drag.move(160f, 99f)!!.isCancelPending)
        drag.cancel()
        assertNull(drag.finish(160f, 200f))
    }
}
