/*
 * 创建时间：2026-06-24 12:00:00
 *
 * 播放上报协调器：独立于 ExoPlayer 控制逻辑，只关注上报时机和状态。
 *
 * 设计原则：
 * - 协调器独立于引擎：只订阅 Player.Listener + 定时器，不参与播放控制
 * - 状态单一所有者：Player 是真实状态源，协调器只读取不维护镜像
 * - 对齐桌面端：Start/Progress/Stop 触发逻辑与 desktop playback-session-coordinator.ts 一致
 *
 * 关键语义（对齐桌面）：
 * - Start：首次真正播放触发（含暂停后恢复与晚绑定），每个 session 只一次
 * - Progress：3s 心跳 + 事件驱动（Pause/Unpause/PlaybackRateChange/Seek）
 * - Stop：STATE_ENDED 或 release() 触发，取当前位置，每个 session 只一次；上报成功后才
 *   PlaybackStateStaleness.markStoppedReported() 推进脏版本（失败与 Start/Progress 心跳都不推进）
 *
 * Guard 机制（防误报）：
 * - Startup Guard：加载阶段不上报，直到首次 Ready
 * - EOF Guard：STATE_ENDED 附近 position=0 跳过 Progress（直接走 Stop）
 *
 * 生命周期：与 PlaybackSession 绑定，创建 → start() → release() → 销毁
 * 上报策略：fire-and-forget，失败不阻塞播放，只记录日志
 */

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
    private val embySession: EmbySession,
    private val onPlaybackAdvanced: () -> Unit = {},
) : Player.Listener {

    private companion object {
        private const val PROGRESS_INTERVAL_MS = 3000L
        private const val TAG = "PlaybackCoordinator"
    }

    private val handler = Handler(Looper.getMainLooper())

    // 状态机标志
    private var started = false
    private var stopped = false
    private var listening = false

    // 上次上报的位置（用于 EOF Guard）
    private var lastReportedTicks = 0L

    // 上次的暂停状态（用于检测 Pause/Unpause 事件）
    private var lastIsPaused = false

    // 上次的播放速率（用于检测 PlaybackRateChange 事件）
    private var lastPlaybackRate = 1f

    // 心跳 Runnable
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!started || stopped) return
            reportProgressIfNeeded(eventName = "TimeUpdate")
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    /**
     * 启动协调器：注册监听、发送 Start 上报、启动心跳。
     *
     * 为什么不立即发 Start：
     * - 等待 Player 达到 STATE_READY 且 isPlaying=true
     * - 同时检查绑定时快照、READY 与 isPlaying 事件
     */
    fun start() {
        if (listening || stopped) return
        listening = true
        player.addListener(this)
        if (player.playbackState == Player.STATE_READY && player.isPlaying) reportStart()
        Logger.d(TAG, "Coordinator started for itemId=${session.itemId}")
    }

    /**
     * 释放协调器：停止心跳、注销监听、发送 Stop 上报（如果未发送过）。
     *
     * 释放顺序：
     * 1. 先移除监听 + 停止心跳（防止继续触发上报）
     * 2. 再发 Stop（媒体替换时使用替换前捕获的位置，其余情况使用当前 Player 位置）
     * 3. 标记 stopped（防止重入）
     */
    fun release(stopPositionMs: Long? = null) {
        if (stopped) return

        player.removeListener(this)
        handler.removeCallbacks(heartbeatRunnable)

        if (started) {
            reportStop(stopPositionMs ?: player.currentPosition)
        }

        stopped = true
        Logger.d(TAG, "Coordinator released for itemId=${session.itemId}")
    }

    // ── Player.Listener 实现 ──

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (stopped) return

        when (playbackState) {
            Player.STATE_READY -> {
                // 首次 Ready 且正在播放 → 发 Start
                if (!started && player.isPlaying) {
                    reportStart()
                }
            }
            Player.STATE_ENDED -> {
                // 播放结束 → 发 Stop
                if (started && !stopped) {
                    reportStop(player.currentPosition)
                    player.removeListener(this)
                    handler.removeCallbacks(heartbeatRunnable)
                    stopped = true
                }
            }
            else -> {}
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (stopped) return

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
        if (stopped) return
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
        if (stopped) return
        if (!started) return

        // 只有用户主动 Seek（reason=SEEK）才触发 Seek 事件
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            Logger.d(TAG, "Event: Seek from ${oldPosition.positionMs} to ${newPosition.positionMs}")
            reportProgressIfNeeded(eventName = "Seek")
        }
    }

    // ── 内部方法 ──

    private fun reportStart() {
        if (started || stopped) return

        started = true
        lastIsPaused = computeIsPaused()
        lastPlaybackRate = player.playbackParameters.speed

        val report = buildPlaybackReport(eventName = null)
        lastReportedTicks = report.positionTicks
        launchStartReport {
            repository.reportPlaybackStarted(embySession, report)
            Logger.d(TAG, "Start reported for itemId=${session.itemId}")
        }

        // 启动心跳
        handler.postDelayed(heartbeatRunnable, PROGRESS_INTERVAL_MS)
    }

    private fun reportProgressIfNeeded(eventName: String) {
        if (!started || stopped) return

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
        val report = buildPlaybackReport(eventName)

        launchProgressReport {
            repository.reportPlaybackProgress(embySession, report)
            if (eventName == "TimeUpdate") {
                Logger.d(TAG, "Progress reported: positionTicks=$currentPositionTicks")
            } else {
                Logger.d(TAG, "Progress reported: event=$eventName, positionTicks=$currentPositionTicks")
            }
        }
    }

    private fun reportStop(positionMs: Long) {
        if (!started || stopped) return

        val report = buildPlaybackReport(eventName = null, positionMs = positionMs)

        launchStopReport {
            repository.reportPlaybackStopped(embySession, report)
            Logger.d(TAG, "Stop reported: positionMs=$positionMs")
            // 服务器侧 resume/played 此刻才真正变化：必须排在上报调用之后，
            // 失败会走 launchStopReport 的 catch，不会打标。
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

    /**
     * 计算当前是否暂停状态。
     *
     * 为什么这样算：
     * - 桌面端逻辑：isPaused = !isPlaying && (duration > 0)
     * - ExoPlayer isPlaying=false 包含两种情况：暂停 + 加载中
     * - 只有 STATE_READY 且 !isPlaying 才是真正的暂停
     */
    private fun computeIsPaused(): Boolean {
        return !player.isPlaying && player.playbackState == Player.STATE_READY
    }

    /**
     * fire-and-forget 上报：失败只记录日志，不抛出异常。
     *
     * Progress 类上报挂在传入的 coroutineScope 下，且新上报前取消上一个（reportJob），
     * 缩短同位置类上报的网络乱序窗口；Start 单独走 reportJob 之外的路径，
     * 不会被紧随其后的 Pause/Seek 上报取消——Emby 没收到 /Sessions/Playing 就不会注册会话，
     * 恢复进度与继续观看都会丢。
     *
     * HTTP 取消会中断在途请求，但不能撤销服务端已接收的数据。Stop 上报必须
     * 脱离 scope（独立 SupervisorJob）：PlaybackService.onDestroy 先经 release() 触发
     * Stop、随后才 serviceScope.cancel()，若 Stop 挂在 scope 下会被取消，最终播放进度
     * 丢失。代价是 Stop 不受 scope 取消管理，单次、有界（网络层有超时兜底）。
     */
    private var reportJob: Job? = null
    private var startReportJob: Job? = null

    private fun launchStartReport(block: suspend () -> Unit) {
        startReportJob = coroutineScope.launch(SupervisorJob()) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Report failed", e)
            }
        }
    }

    private fun launchProgressReport(block: suspend () -> Unit) {
        reportJob?.cancel()
        reportJob = coroutineScope.launch {
            try {
                startReportJob?.join()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Report failed", e)
            }
        }
    }

    private fun launchStopReport(block: suspend () -> Unit) {
        reportJob?.cancel()
        reportJob = null
        coroutineScope.launch(SupervisorJob()) {
            try {
                // API 改为真正异步后，快速退出也必须先完成会话注册请求。
                startReportJob?.join()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Report failed", e)
            }
        }
    }
}
