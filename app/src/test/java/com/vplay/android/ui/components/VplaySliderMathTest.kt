/*
 * 创建时间：2026-10-03 22:10:00
 *
 * VplaySlider 的坐标/值映射是纯函数：触点到值的换算与滑块中心定位共用同一套端点几何。
 * 这里锁定端点、越界钳制、RTL 翻转与退化宽度四个易错行为。
 */

package com.vplay.android.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class VplaySliderMathTest {

    private val range = 0f..100f

    @Test
    fun fractionFromPointerX_mapsEndpointsToFullRange() {
        // 轨道 200px、滑块 20px：可移动行程 180px，两端各留半个滑块
        assertEquals(0f, sliderFractionFromPointerX(10f, 200f, 20f, isRtl = false), 0.0001f)
        assertEquals(1f, sliderFractionFromPointerX(190f, 200f, 20f, isRtl = false), 0.0001f)
        assertEquals(0.5f, sliderFractionFromPointerX(100f, 200f, 20f, isRtl = false), 0.0001f)
    }

    @Test
    fun fractionFromPointerX_clampsOutsideTrack() {
        assertEquals(0f, sliderFractionFromPointerX(-40f, 200f, 20f, isRtl = false), 0.0001f)
        assertEquals(1f, sliderFractionFromPointerX(400f, 200f, 20f, isRtl = false), 0.0001f)
    }

    @Test
    fun fractionFromPointerX_flipsForRtl() {
        assertEquals(1f, sliderFractionFromPointerX(10f, 200f, 20f, isRtl = true), 0.0001f)
        assertEquals(0f, sliderFractionFromPointerX(190f, 200f, 20f, isRtl = true), 0.0001f)
        assertEquals(0.5f, sliderFractionFromPointerX(100f, 200f, 20f, isRtl = true), 0.0001f)
    }

    @Test
    fun fractionFromPointerX_degenerateWidthYieldsZero() {
        assertEquals(0f, sliderFractionFromPointerX(5f, 20f, 20f, isRtl = false), 0.0001f)
    }

    @Test
    fun valueFromPointerX_roundTripsThroughThumbCenter() {
        // 值 → 滑块中心 X → 值：端点与中间位置都应回到原值
        listOf(0f, 25f, 50f, 87.5f, 100f).forEach { value ->
            val centerX = sliderThumbCenterX(
                fraction = sliderFractionForValue(value, range),
                trackWidthPx = 400f,
                thumbWidthPx = 20f,
                isRtl = false,
            )
            assertEquals(
                value,
                sliderValueFromPointerX(centerX, 400f, 20f, range, isRtl = false),
                0.01f,
            )
        }
    }

    @Test
    fun valueFromPointerX_roundTripsForRtl() {
        listOf(0f, 25f, 50f, 87.5f, 100f).forEach { value ->
            val centerX = sliderThumbCenterX(
                fraction = sliderFractionForValue(value, range),
                trackWidthPx = 400f,
                thumbWidthPx = 20f,
                isRtl = true,
            )
            assertEquals(
                value,
                sliderValueFromPointerX(centerX, 400f, 20f, range, isRtl = true),
                0.01f,
            )
        }
    }

    @Test
    fun valueMapping_respectsNonZeroRangeStart() {
        val percentRange = 80f..160f
        assertEquals(0.5f, sliderFractionForValue(120f, percentRange), 0.0001f)
        assertEquals(120f, sliderValueFromFraction(0.5f, percentRange), 0.0001f)
    }

    @Test
    fun fractionForValue_clampsOutOfRangeAndHandlesEmptyRange() {
        assertEquals(0f, sliderFractionForValue(-10f, range), 0.0001f)
        assertEquals(1f, sliderFractionForValue(150f, range), 0.0001f)
        assertEquals(0f, sliderFractionForValue(5f, 5f..5f), 0.0001f)
    }

    @Test
    fun thumbCenterX_staysWithinHalfThumbFromEdges() {
        val widthPx = 300f
        val thumbPx = 20f
        assertEquals(10f, sliderThumbCenterX(0f, widthPx, thumbPx, isRtl = false), 0.0001f)
        assertEquals(widthPx - 10f, sliderThumbCenterX(1f, widthPx, thumbPx, isRtl = false), 0.0001f)
        assertEquals(widthPx - 10f, sliderThumbCenterX(0f, widthPx, thumbPx, isRtl = true), 0.0001f)
        assertEquals(10f, sliderThumbCenterX(1f, widthPx, thumbPx, isRtl = true), 0.0001f)
    }
}
