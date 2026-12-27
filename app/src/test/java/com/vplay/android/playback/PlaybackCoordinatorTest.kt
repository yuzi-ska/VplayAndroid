package com.vplay.android.playback

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import com.vplay.android.domain.model.*
import com.vplay.android.test.FakeEmbyRepository
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackCoordinatorTest {
    @Test fun pausedReady_thenResume_reportsStartAndStopOnce() = verifyReports(false)
    @Test fun alreadyPlaying_whenBound_reportsStartAndStopOnce() = verifyReports(true)
    @Test fun stopWaitsForPendingStart_soServerRegistersSessionBeforeStopping() = verifyReports(true, true)

    @Test
    fun playbackAdvance_requiresPlayingAndAnAdvancingServicePosition() = runTest {
        var playing = false
        var positionMs = 42_000L
        var advances = 0
        val coordinator = PlaybackCoordinator(
            player = reportingPlayer({ playing }, { positionMs }),
            session = PlaybackSession("movie", playMethod = PlayMethod.DirectPlay, streamUrl = "https://example/movie"),
            repository = FakeEmbyRepository(),
            coroutineScope = this,
            embySession = EmbySession("https://example", "test-token", "user"),
            onPlaybackAdvanced = { advances++ },
        )
        coordinator.start()
        playing = true
        coordinator.onIsPlayingChanged(true)
        val looper = shadowOf(Looper.getMainLooper())

        looper.idleFor(3L, TimeUnit.SECONDS)
        assertEquals(0, advances)
        positionMs += 3_000L
        looper.idleFor(3L, TimeUnit.SECONDS)
        assertEquals(1, advances)
        playing = false
        positionMs += 3_000L
        looper.idleFor(3L, TimeUnit.SECONDS)
        assertEquals(1, advances)
        coordinator.release()
    }

    private fun verifyReports(initialPlaying: Boolean, delayedStart: Boolean = false) = runTest {
        var playing = initialPlaying
        val startGate = if (delayedStart) CompletableDeferred<Unit>() else null
        var starts = 0
        var stops = 0
        val player = reportingPlayer({ playing }, { 42_000L })
        val repository = object : FakeEmbyRepository() {
            override suspend fun reportPlaybackStarted(session: EmbySession, report: PlaybackReport) {
                starts++
                startGate?.await()
            }
            override suspend fun reportPlaybackStopped(session: EmbySession, report: PlaybackReport) { stops++ }
        }
        val coordinator = PlaybackCoordinator(player,
            PlaybackSession("movie", playMethod = PlayMethod.DirectPlay, streamUrl = "https://example/movie"),
            repository, this, EmbySession("https://example", "test-token", "user"))
        coordinator.start()
        coordinator.start()
        coordinator.onPlaybackStateChanged(Player.STATE_READY)
        if (!initialPlaying) assertEquals(0, starts)
        playing = true
        coordinator.onIsPlayingChanged(true)
        coordinator.onPlaybackStateChanged(Player.STATE_READY)
        coordinator.release()
        coordinator.release()
        if (startGate != null) {
            runCurrent()
            assertEquals(1, starts)
            assertEquals(0, stops)
            startGate.complete(Unit)
        }
        advanceUntilIdle()
        assertEquals(1, starts)
        assertEquals(1, stops)
    }

    @Test
    fun replay_waitsForPreviousStop_thenReportsNewCycleUntilRelease() = runTest {
        val events = mutableListOf<String>()
        val firstStop = CompletableDeferred<Unit>()
        var position = 12_000L
        val player = reportingPlayer({ true }, { position })
        val repository = object : FakeEmbyRepository() {
            override suspend fun reportPlaybackStarted(session: EmbySession, report: PlaybackReport) {
                events += "start"
            }
            override suspend fun reportPlaybackStopped(session: EmbySession, report: PlaybackReport) {
                firstStop.await()
                events += "stop"
            }
            override suspend fun reportPlaybackProgress(session: EmbySession, report: PlaybackReport) {
                events += "progress"
            }
        }
        val coordinator = PlaybackCoordinator(
            player, PlaybackSession("film", playMethod = PlayMethod.DirectPlay, streamUrl = "https://example.com/film"),
            repository, this, EmbySession("https://example.com", "test-token", "user"),
        )
        coordinator.start()
        coordinator.onPlaybackStateChanged(Player.STATE_ENDED)
        coordinator.onPlaybackStateChanged(Player.STATE_ENDED)
        position = 0L
        coordinator.onPlaybackStateChanged(Player.STATE_READY)
        coordinator.onIsPlayingChanged(true)
        runCurrent()
        assertEquals(listOf("start"), events)
        firstStop.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("start", "stop", "start"), events)
        position = 3_000L
        shadowOf(Looper.getMainLooper()).idleFor(3L, TimeUnit.SECONDS)
        runCurrent()
        coordinator.release()
        coordinator.onPlaybackStateChanged(Player.STATE_READY)
        coordinator.start()
        advanceUntilIdle()
        assertEquals(listOf("start", "stop", "start", "progress", "stop"), events)
    }

    private fun reportingPlayer(isPlaying: () -> Boolean, positionMs: () -> Long): Player =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "isPlaying" -> isPlaying()
                "getPlaybackState" -> Player.STATE_READY
                "getCurrentPosition" -> positionMs()
                "getVolume" -> 1f
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                else -> null
            }
        } as Player
}
