/*
 * 创建时间：2026-06-21 12:00:00
 *
 * Emby Ticks 转换工具：Emby 使用 .NET 的 100-nanosecond ticks（1 tick = 0.0001 ms）。
 *
 * Ticks 定义：1 秒 = 10,000,000 ticks；1 毫秒 = 10,000 ticks。
 * 负数/零处理：服务端可能返回负值（表示未知），统一归一化为 0。
 */

package com.vplay.android.core.util

object TicksUtil {

    private const val TICKS_PER_MILLISECOND = 10_000L
    private const val TICKS_PER_SECOND = 10_000_000L

    fun ticksToMs(ticks: Long): Long =
        if (ticks <= 0L) 0L else ticks / TICKS_PER_MILLISECOND

    fun msToTicks(ms: Long): Long =
        if (ms <= 0L) 0L else ms * TICKS_PER_MILLISECOND

    fun ticksToSeconds(ticks: Long): Long =
        if (ticks <= 0L) 0L else ticks / TICKS_PER_SECOND

    fun secondsToTicks(seconds: Long): Long =
        if (seconds <= 0L) 0L else seconds * TICKS_PER_SECOND
}
