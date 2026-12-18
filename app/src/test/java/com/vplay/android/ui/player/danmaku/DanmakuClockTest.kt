/*
 * 创建时间：2026-09-25 13:20:00
 *
 * 弹幕时钟测试：播放中插值推进、暂停冻结、倍速缩放、seek 后重同步、未采样时的安全默认值。
 */

package com.vplay.android.ui.player.danmaku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuClockTest {

    @Test
    fun idleWakeUsesPlaybackSpeedAndRoundsUpToAvoidAnEarlyWakeLoop() {
        val clock = DanmakuClock()
        assertNull(clock.delayUntil(1_000, 0))
        clock.onSample(0, 1_000, true, 2f)
        assertEquals(501L, clock.delayUntil(1_001, 1_000))
        assertEquals(251L, clock.delayUntil(1_001, 1_250))
        assertEquals(0L, clock.delayUntil(1_001, 1_501))
        clock.onSample(1_000, 2_000, false, 2f)
        assertNull(clock.delayUntil(2_000, 3_000))
        clock.onSample(0, 3_000, true, 0.5f)
        assertEquals(2_000L, clock.delayUntil(1_000, 3_000))
        clock.onSample(50_000, 3_100, true, 1f)
        assertEquals(1_000L, clock.delayUntil(51_000, 3_100))
    }

    @Test
    fun beforeAnySample_positionIsZero() {
        val clock = DanmakuClock()

        assertEquals(0L, clock.positionAt(realtimeMs = 10_000L))
    }

    @Test
    fun playing_interpolatesBetweenSamples() {
        val clock = DanmakuClock()
        clock.onSample(positionMs = 10_000L, realtimeMs = 1_000L, playing = true, speed = 1f)

        assertEquals(10_000L, clock.positionAt(realtimeMs = 1_000L))
        assertEquals(10_400L, clock.positionAt(realtimeMs = 1_400L))
    }

    @Test
    fun paused_freezesAtSamplePosition() {
        val clock = DanmakuClock()
        clock.onSample(positionMs = 5_000L, realtimeMs = 1_000L, playing = false, speed = 1f)

        assertEquals(5_000L, clock.positionAt(realtimeMs = 1_000L))
        assertEquals(5_000L, clock.positionAt(realtimeMs = 9_000L))
    }

    @Test
    fun speed_scalesInterpolatedProgress() {
        val clock = DanmakuClock()
        clock.onSample(positionMs = 0L, realtimeMs = 0L, playing = true, speed = 2f)

        assertEquals(2_000L, clock.positionAt(realtimeMs = 1_000L))
    }

    @Test
    fun resumingAfterPause_continuesFromFrozenPosition() {
        val clock = DanmakuClock()
        clock.onSample(positionMs = 5_000L, realtimeMs = 1_000L, playing = false, speed = 1f)
        clock.onSample(positionMs = 5_000L, realtimeMs = 9_000L, playing = true, speed = 1f)

        // 暂停期间不推进：恢复后从 5s 继续
        assertEquals(5_000L, clock.positionAt(realtimeMs = 9_000L))
        assertEquals(5_500L, clock.positionAt(realtimeMs = 9_500L))
    }

    @Test
    fun seekResyncsImmediatelyOnNewSample() {
        val clock = DanmakuClock()
        clock.onSample(positionMs = 10_000L, realtimeMs = 1_000L, playing = true, speed = 1f)
        // 采样间隔内仍按旧样本插值
        assertEquals(10_100L, clock.positionAt(realtimeMs = 1_100L))

        // seek 到 120s：新样本一到就以新样本为准，不再沿用旧插值
        clock.onSample(positionMs = 120_000L, realtimeMs = 1_100L, playing = true, speed = 1f)

        assertEquals(120_000L, clock.positionAt(realtimeMs = 1_100L))
        assertEquals(120_500L, clock.positionAt(realtimeMs = 1_600L))
    }

    @Test
    fun freshClockReportsZeroUntilFirstSample() {
        // 位置在首次采样前不可猜：未采样时一律返回 0（等价于"从片头开始"，由调用方保证采样先于绘制）
        val clock = DanmakuClock()

        assertEquals(0L, clock.positionAt(realtimeMs = 5_000L))
    }
}
