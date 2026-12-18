/*
 * 创建时间：2026-09-25 13:50:00
 *
 * 弹幕覆盖层（Compose）：把 Player 位置按 400ms 采样喂给自绘 [DanmakuView]，
 * 并在播放事件（暂停/恢复/seek/倍速）发生时立即补一次采样。
 *
 * 只做绑定与下发，不含渲染逻辑：暂停时 View 自行停帧，seek 后由新样本重同步。
 */

package com.vplay.android.ui.player.danmaku

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.domain.model.DanmakuItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 位置采样间隔：帧间靠单调时钟插值，IPC 读取不进入每帧路径 */
private const val SAMPLE_INTERVAL_MS = 400L

@Composable
internal fun DanmakuOverlay(
    player: Player?,
    items: List<DanmakuItem>,
    enabled: Boolean,
    preferences: DanmakuPreferences,
    displayAspectMode: DisplayAspectMode,
    modifier: Modifier = Modifier,
) {
    val viewState = remember { mutableStateOf<DanmakuView?>(null) }
    val danmakuView = viewState.value

    AndroidView(
        modifier = modifier,
        factory = { context -> DanmakuView(context).also { viewState.value = it } },
        onRelease = { view ->
            view.release()
            if (viewState.value === view) viewState.value = null
        },
    )

    // 视频尺寸下发：决定黑边位置与轨道数；只在变化时重排，不影响已加载条目
    LaunchedEffect(danmakuView, player) {
        val view = danmakuView ?: return@LaunchedEffect
        val target = player ?: return@LaunchedEffect
        val size = target.videoSize
        view.setVideoSize(size.width, size.height)
    }

    // 画面比例模式与视频矩形同源：模式变化立即重排，与 PlayerView 的渲染模式保持同屏一致
    LaunchedEffect(danmakuView, displayAspectMode) {
        danmakuView?.setDisplayAspectMode(displayAspectMode)
    }

    // 条目与偏好下发：偏好变化即时生效（字号/密度触发重排，透明度/速度/区域即时改属性）
    LaunchedEffect(danmakuView, items, enabled, preferences) {
        val view = danmakuView ?: return@LaunchedEffect
        if (!enabled) {
            view.setDanmaku(emptyList())
            return@LaunchedEffect
        }
        view.setDanmaku(items)
        view.updateOptions(
            fontScalePercent = preferences.fontScalePercent,
            densityPercent = preferences.densityPercent,
            opacityPercent = preferences.opacityPercent,
            speedPercent = preferences.speedPercent,
            displayAreaPercent = preferences.displayAreaPercent,
            blockedKeywords = preferences.blockedKeywords,
        )
    }

    // 定时采样兜底：保证恢复播放后继续推进、长播不漂移
    LaunchedEffect(player, enabled, danmakuView) {
        val target = player ?: return@LaunchedEffect
        if (!enabled) return@LaunchedEffect
        while (isActive) {
            viewState.value?.onPlaybackSample(
                positionMs = target.currentPosition,
                playing = target.isPlaying,
                speed = target.playbackParameters.speed,
            )
            delay(SAMPLE_INTERVAL_MS)
        }
    }

    // 播放事件立即补采样：seek/暂停/倍速发生时不必等下一次定时采样
    DisposableEffect(player, enabled) {
        val target = player
        if (target == null || !enabled) {
            onDispose { }
        } else {
            val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    sample(target)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    sample(target)
                }

                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    sample(target)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    viewState.value?.setVideoSize(videoSize.width, videoSize.height)
                }

                private fun sample(target: Player) {
                    viewState.value?.onPlaybackSample(
                        positionMs = target.currentPosition,
                        playing = target.isPlaying,
                        speed = target.playbackParameters.speed,
                        forceRedraw = true,
                    )
                }
            }
            target.addListener(listener)
            onDispose { target.removeListener(listener) }
        }
    }
}
