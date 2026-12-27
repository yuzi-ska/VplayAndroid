package com.vplay.android.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.vplay.android.core.log.Logger
import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackReport
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.repository.EmbyRepository
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PlaybackCoordinator(
    private val player: Player,
    private val session: PlaybackSession,
    private val repository: EmbyRepository,
    private val coroutineScope: CoroutineScope,
    embySession: EmbySession,
    private val onPlaybackAdvanced: () -> Unit = {},
) : Player.Listener {

    private companion object {
        private const val PROGRESS_INTERVAL_MS = 3000L
        private const val TAG = "PlaybackCoordinator"
    }

    private val handler = Handler(Looper.getMainLooper())

    private var account = embySession
    private var listening = false
    private var released = false
    private var started = false

    internal fun updateCredentials(session: EmbySession) {
        account = session
    }

    // 上次上报的位置（用于 EOF Guard）
    private var lastReportedTicks = 0L

    // 上次的暂停状态（用于检测 Pause/Unpause 事件）
    private var lastIsPaused = false

    // 上次的播放速率（用于检测 PlaybackRateChange 事件）
    private var lastPlaybackRate = 1f

    // 心跳 Runnable
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            reportProgressIfNeeded(eventName = "TimeUpdate")
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    fun start() {
        if (listening || released) return
        listening = true
        player.addListener(this)
        if (player.playbackState == Player.STATE_READY && player.isPlaying) reportStart()
    }

    fun release(stopPositionMs: Long? = null) {
        if (released) return
        released = true
        if (listening) player.removeListener(this)
        if (started) reportStop(stopPositionMs ?: player.currentPosition)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (released) return
        when (playbackState) {
            Player.STATE_READY -> if (!started && player.isPlaying) reportStart()
            // 片尾只结束本轮上报。原地回播仍使用同一个媒体项和监听器。
            Player.STATE_ENDED -> if (started) reportStop(player.currentPosition)
            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (released) return

        if (!started) {
            if (isPlaying && player.playbackState == Player.STATE_READY) reportStart()
            return
        }

        val currentIsPaused = computeIsPaused()
        if (currentIsPaused != lastIsPaused) {
            lastIsPaused = currentIsPaused
            val eventName = if (currentIsPaused) "Pause" else "Unpause"
            Logger.d(TAG, "Event: $eventName")
            reportProgressIfNeeded(eventName)
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
        if (!started) return

        val newRate = playbackParameters.speed
        if (newRate != lastPlaybackRate) {
            lastPlaybackRate = newRate
            Logger.d(TAG, "Event: PlaybackRateChange rate=$newRate")
            reportProgressIfNeeded(eventName = "PlaybackRateChange")
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (!started) return

        // 只有用户主动 Seek（reason=SEEK）才触发 Seek 事件
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            Logger.d(TAG, "Event: Seek from ${oldPosition.positionMs} to ${newPosition.positionMs}")
            reportProgressIfNeeded(eventName = "Seek")
        }
    }

    // ── 内部方法 ──

    private fun reportStart() {
        started = true
        lastIsPaused = computeIsPaused()
        lastPlaybackRate = player.playbackParameters.speed

        val report = buildPlaybackReport(eventName = null)
        lastReportedTicks = report.positionTicks
        enqueueBoundary {
            repository.reportPlaybackStarted(account, report)
            Logger.d(TAG, "Start reported for itemId=${session.itemId}")
        }

        // 启动心跳
        handler.postDelayed(heartbeatRunnable, PROGRESS_INTERVAL_MS)
    }

    private fun reportProgressIfNeeded(eventName: String) {
        if (!started) return

        val currentPositionMs = player.currentPosition
        val currentPositionTicks = TicksUtil.msToTicks(currentPositionMs)

        // EOF Guard：如果当前位置是 0，但上次位置 > 0，且播放已结束 → 跳过
        // （mpv/ExoPlayer 有时会在 EOF 时重置 position 为 0）
        if (currentPositionTicks == 0L && lastReportedTicks > 0L && player.playbackState == Player.STATE_ENDED) {
            Logger.d(TAG, "EOF Guard: skip progress at position=0")
            return
        }

        if (eventName == "TimeUpdate" && player.isPlaying && currentPositionTicks > lastReportedTicks) {
            onPlaybackAdvanced()
        }
        lastReportedTicks = currentPositionTicks
        val report = buildPlaybackReport(eventName, currentPositionMs)

        progressJob?.cancel()
        progressJob = launchReport {
            repository.reportPlaybackProgress(account, report)
            if (eventName == "TimeUpdate") {
                Logger.d(TAG, "Progress reported: positionTicks=$currentPositionTicks")
            } else {
                Logger.d(TAG, "Progress reported: event=$eventName, positionTicks=$currentPositionTicks")
            }
        }
    }

    private fun reportStop(positionMs: Long) {
        started = false
        handler.removeCallbacks(heartbeatRunnable)
        progressJob?.cancel()
        progressJob = null
        val report = buildPlaybackReport(eventName = null, positionMs = positionMs)

        enqueueBoundary {
            repository.reportPlaybackStopped(account, report)
            Logger.d(TAG, "Stop reported: positionMs=$positionMs")
            // 只有服务端确认停止后，首页才刷新续播记录。
            PlaybackStateStaleness.markStoppedReported()
        }
    }

    private fun buildPlaybackReport(
        eventName: String?,
        positionMs: Long = player.currentPosition,
    ): PlaybackReport {
        val positionTicks = TicksUtil.msToTicks(positionMs)
        val isPaused = computeIsPaused()
        val isMuted = player.volume == 0f
        val playbackRate = player.playbackParameters.speed.toDouble()

        return PlaybackReport(
            itemId = session.itemId,
            positionTicks = positionTicks,
            isPaused = isPaused,
            isMuted = isMuted,
            eventName = eventName,
            canSeek = true,
            mediaSourceId = session.mediaSourceId,
            playSessionId = session.playSessionId,
            playMethod = session.playMethod,
            playbackRate = playbackRate,
            queueableMediaTypes = listOf("Audio", "Video")
        )
    }

    // 缓冲期间 isPlaying 也为 false。
    private fun computeIsPaused() = !player.isPlaying && player.playbackState == Player.STATE_READY

    private var progressJob: Job? = null
    private var boundaryJob: Job? = null

    // 同一媒体的 Start → Stop → 重播 Start 必须有序，且服务销毁不能取消尚未发送的 Stop。
    private fun enqueueBoundary(block: suspend () -> Unit) {
        boundaryJob = launchReport(SupervisorJob(), block)
    }

    private fun launchReport(
        context: CoroutineContext = EmptyCoroutineContext,
        block: suspend () -> Unit,
    ): Job {
        val previous = boundaryJob
        return coroutineScope.launch(context) {
            try {
                previous?.join()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Report failed", e)
            }
        }
    }
}
