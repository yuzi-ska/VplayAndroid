/*
 * 创建时间：2026-06-22 12:00:00
 *
 * TicksUtil 测试：验证 ticks 与毫秒/秒之间的转换逻辑。
 */

package com.vplay.android.util

import com.vplay.android.core.util.TicksUtil
import org.junit.Assert.assertEquals
import org.junit.Test

class TicksUtilTest {

    @Test
    fun `ticksToMs - 0 returns 0`() {
        val result = TicksUtil.ticksToMs(0L)
        assertEquals(0L, result)
    }

    @Test
    fun `ticksToMs - negative returns 0`() {
        val result = TicksUtil.ticksToMs(-10000L)
        assertEquals(0L, result)
    }

    @Test
    fun `ticksToMs - 10 million ticks returns 1000 ms`() {
        // 10,000,000 ticks = 1 second = 1000 ms
        val result = TicksUtil.ticksToMs(10_000_000L)
        assertEquals(1000L, result)
    }

    @Test
    fun `ticksToMs - 10 thousand ticks returns 1 ms`() {
        // 10,000 ticks = 1 ms
        val result = TicksUtil.ticksToMs(10_000L)
        assertEquals(1L, result)
    }

    @Test
    fun `ticksToMs - large value`() {
        // 1 hour = 3600 seconds = 36,000,000,000 ticks
        val result = TicksUtil.ticksToMs(36_000_000_000L)
        assertEquals(3_600_000L, result)
    }

    @Test
    fun `msToTicks - 0 returns 0`() {
        val result = TicksUtil.msToTicks(0L)
        assertEquals(0L, result)
    }

    @Test
    fun `msToTicks - negative returns 0`() {
        val result = TicksUtil.msToTicks(-1000L)
        assertEquals(0L, result)
    }

    @Test
    fun `msToTicks - 1000 ms returns 10 million ticks`() {
        val result = TicksUtil.msToTicks(1000L)
        assertEquals(10_000_000L, result)
    }

    @Test
    fun `msToTicks - 1 ms returns 10 thousand ticks`() {
        val result = TicksUtil.msToTicks(1L)
        assertEquals(10_000L, result)
    }

    @Test
    fun `round trip - ms to ticks to ms`() {
        val originalMs = 5000L
        val ticks = TicksUtil.msToTicks(originalMs)
        val resultMs = TicksUtil.ticksToMs(ticks)
        assertEquals(originalMs, resultMs)
    }

    @Test
    fun `ticksToSeconds - 0 returns 0`() {
        val result = TicksUtil.ticksToSeconds(0L)
        assertEquals(0L, result)
    }

    @Test
    fun `ticksToSeconds - negative returns 0`() {
        val result = TicksUtil.ticksToSeconds(-10_000_000L)
        assertEquals(0L, result)
    }

    @Test
    fun `ticksToSeconds - 10 million ticks returns 1 second`() {
        val result = TicksUtil.ticksToSeconds(10_000_000L)
        assertEquals(1L, result)
    }

    @Test
    fun `secondsToTicks - 0 returns 0`() {
        val result = TicksUtil.secondsToTicks(0L)
        assertEquals(0L, result)
    }

    @Test
    fun `secondsToTicks - negative returns 0`() {
        val result = TicksUtil.secondsToTicks(-1L)
        assertEquals(0L, result)
    }

    @Test
    fun `secondsToTicks - 1 second returns 10 million ticks`() {
        val result = TicksUtil.secondsToTicks(1L)
        assertEquals(10_000_000L, result)
    }

    @Test
    fun `round trip - seconds to ticks to seconds`() {
        val originalSeconds = 3600L
        val ticks = TicksUtil.secondsToTicks(originalSeconds)
        val resultSeconds = TicksUtil.ticksToSeconds(ticks)
        assertEquals(originalSeconds, resultSeconds)
    }
}
