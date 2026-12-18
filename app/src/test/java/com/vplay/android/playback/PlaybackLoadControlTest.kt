package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 创建时间：2026-10-12 11:53:00。验证实际 Media3 加载、起播与释放契约。 */
class PlaybackLoadControlTest {
    private val mib = 1024 * 1024
    private val playerId = PlayerId("test")
    private val timeline = SinglePeriodTimeline(60_000_000, true, false, false, null, MediaItem.EMPTY)
    private val periodId = MediaPeriodId(timeline.getUidOfPeriod(0))

    @Test
    fun budgetStopsHighBitrateLoadingBeforeTheFiftySecondTimeTarget() {
        for ((heapMiB, expectedMiB) in listOf(32 to 8, 128 to 32, 256 to 64, 1024 to 64)) {
            val loadControl = createPlaybackLoadControl(heapMiB.toLong() * mib)
            loadControl.onPrepared(playerId)
            loadControl.onTracksSelected(parameters(1_000_000), TrackGroupArray.EMPTY, emptyArray())
            val allocator = loadControl.getAllocator(playerId)
            val allocations = ArrayList<androidx.media3.exoplayer.upstream.Allocation>()
            val count = expectedMiB * mib / allocator.individualAllocationLength
            repeat(count - 1) { allocations += allocator.allocate() }
            assertTrue(loadControl.shouldContinueLoading(parameters(10_000_000)))
            allocations += allocator.allocate()
            assertEquals(expectedMiB * mib, allocator.totalBytesAllocated)
            assertFalse(loadControl.shouldContinueLoading(parameters(10_000_000)))
            // Consuming buffered data must resume loading, not latch at the cap forever.
            allocator.release(allocations.removeAt(allocations.lastIndex))
            assertTrue(loadControl.shouldContinueLoading(parameters(10_000_000)))
            allocations.forEach(allocator::release)
            loadControl.onStopped(playerId)
            loadControl.onReleased(playerId)
            loadControl.onPrepared(playerId)
            assertEquals(0, loadControl.getAllocator(playerId).totalBytesAllocated)
            assertTrue(loadControl.shouldContinueLoading(parameters(0)))
            loadControl.onReleased(playerId)
        }
    }

    @Test
    fun lowBitrateStillKeepsFiftySecondsAndStartupRebufferThresholds() {
        val loadControl = createPlaybackLoadControl(256L * mib)
        loadControl.onPrepared(playerId)
        assertTrue(loadControl.shouldContinueLoading(parameters(49_000_000)))
        assertFalse(loadControl.shouldContinueLoading(parameters(50_000_000)))
        assertFalse(loadControl.shouldStartPlayback(parameters(999_000)))
        assertTrue(loadControl.shouldStartPlayback(parameters(1_000_000)))
        assertFalse(loadControl.shouldStartPlayback(parameters(1_999_000, rebuffering = true)))
        assertTrue(loadControl.shouldStartPlayback(parameters(2_000_000, rebuffering = true)))
        assertFalse(loadControl.shouldStartPlayback(parameters(1_999_000, speed = 2f)))
        assertTrue(loadControl.shouldStartPlayback(parameters(2_000_000, speed = 2f)))
        assertEquals(0L, loadControl.getBackBufferDurationUs(playerId))
        loadControl.onReleased(playerId)
    }

    private fun parameters(bufferedUs: Long, rebuffering: Boolean = false, speed: Float = 1f) =
        LoadControl.Parameters(playerId, timeline, periodId, 0, bufferedUs, speed, true,
            rebuffering, C.TIME_UNSET, C.TIME_UNSET)
}
