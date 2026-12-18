/*
 * 创建时间：2026-06-28 11:30:00
 *
 * ContinueWatchingCard 进度计算纯函数测试。
 */

package com.vplay.android.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class ContinueWatchingCardProgressTest {

    @Test
    fun calculatePlayPercentage_withPlayedPercentage_usesItDirectly() {
        val percentage = calculatePlayPercentage(
            playedPercentage = 50.0,
            playbackPositionTicks = 0L,
            runTimeTicks = null,
        )
        assertEquals(50, percentage)
    }

    @Test
    fun calculatePlayPercentage_withPlayedPercentage_clampsTo0() {
        val percentage = calculatePlayPercentage(
            playedPercentage = -10.0,
            playbackPositionTicks = 0L,
            runTimeTicks = null,
        )
        assertEquals(0, percentage)
    }

    @Test
    fun calculatePlayPercentage_withPlayedPercentage_clampsTo100() {
        val percentage = calculatePlayPercentage(
            playedPercentage = 150.0,
            playbackPositionTicks = 0L,
            runTimeTicks = null,
        )
        assertEquals(100, percentage)
    }

    @Test
    fun calculatePlayPercentage_withPositionAndDuration_calculatesCorrectly() {
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 500000000L,
            runTimeTicks = 1000000000L,
        )
        assertEquals(50, percentage)
    }

    @Test
    fun calculatePlayPercentage_withZeroPosition_returns0() {
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 0L,
            runTimeTicks = 1000000000L,
        )
        assertEquals(0, percentage)
    }

    @Test
    fun calculatePlayPercentage_withNullDuration_returns0() {
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 500000000L,
            runTimeTicks = null,
        )
        assertEquals(0, percentage)
    }

    @Test
    fun calculatePlayPercentage_withZeroDuration_returns0() {
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 500000000L,
            runTimeTicks = 0L,
        )
        assertEquals(0, percentage)
    }

    @Test
    fun calculatePlayPercentage_withPositionOverDuration_clampsTo100() {
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 1500000000L,
            runTimeTicks = 1000000000L,
        )
        assertEquals(100, percentage)
    }

    @Test
    fun calculatePlayPercentage_withSmallProgress_calculatesFloor() {
        // 25% 整
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 250000000L,
            runTimeTicks = 1000000000L,
        )
        assertEquals(25, percentage)
    }

    @Test
    fun calculatePlayPercentage_withPartialProgress_floorsToInt() {
        // 25.999% → 25
        val percentage = calculatePlayPercentage(
            playedPercentage = null,
            playbackPositionTicks = 259999999L,
            runTimeTicks = 1000000000L,
        )
        assertEquals(25, percentage)
    }
}
