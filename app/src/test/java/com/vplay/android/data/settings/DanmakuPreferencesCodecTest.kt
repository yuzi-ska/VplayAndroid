/*
 * 弹幕偏好编解码测试：往返、默认值守卫、越界夹取、屏蔽词清洗、损坏 blob 回退。
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuPreferencesCodecTest {

    @Test
    fun defaults_areSafeAndMatchDocumentedValues() {
        val defaults = DanmakuPreferences()

        assertTrue(DEFAULT_DANMAKU_ENABLED)
        assertEquals(100, defaults.fontScalePercent)
        assertEquals(100, defaults.densityPercent)
        assertEquals(100, defaults.opacityPercent)
        assertEquals(100, defaults.speedPercent)
        // 默认只占上方 80%，底部留给字幕
        assertEquals(80, defaults.displayAreaPercent)
        assertTrue(defaults.blockedKeywords.isEmpty())
    }

    @Test
    fun displayArea_snapsAndPersistsEveryFivePercentFromTenToFullHeight() {
        val min = DANMAKU_DISPLAY_AREA_MIN_PERCENT
        val max = DANMAKU_DISPLAY_AREA_MAX_PERCENT
        val step = DANMAKU_DISPLAY_AREA_STEP_PERCENT
        assertEquals(17, danmakuSliderSteps(min, max, step))
        for (area in 10..100 step 5) {
            assertEquals(area, snapDanmakuPercent(area - 1f, min, max, step))
            val preferences = DanmakuPreferences(displayAreaPercent = area)
            assertEquals(preferences, decodeDanmakuPreferences(encodeDanmakuPreferences(preferences)))
        }
        assertEquals(10, decodeDanmakuPreferences("""{"displayAreaPercent":0}""").displayAreaPercent)
    }

    @Test
    fun encodeDecode_roundTrips() {
        val preferences = DanmakuPreferences(
            enabled = false,
            fontScalePercent = 130,
            densityPercent = 60,
            opacityPercent = 70,
            speedPercent = 150,
            displayAreaPercent = 90,
            blockedKeywords = listOf("剧透", "前方高能"),
        )

        assertEquals(preferences, decodeDanmakuPreferences(encodeDanmakuPreferences(preferences)))
    }

    @Test
    fun decode_clampsOutOfRangeValues() {
        val decoded = decodeDanmakuPreferences(
            """{"enabled":true,"fontScalePercent":999,"densityPercent":1,"opacityPercent":0,"speedPercent":-5,"displayAreaPercent":1000}""",
        )

        assertEquals(DANMAKU_FONT_SCALE_MAX_PERCENT, decoded.fontScalePercent)
        assertEquals(DANMAKU_DENSITY_MIN_PERCENT, decoded.densityPercent)
        assertEquals(DANMAKU_OPACITY_MIN_PERCENT, decoded.opacityPercent)
        assertEquals(DANMAKU_SPEED_MIN_PERCENT, decoded.speedPercent)
        assertEquals(DANMAKU_DISPLAY_AREA_MAX_PERCENT, decoded.displayAreaPercent)
    }

    @Test
    fun encode_sanitizesBlockedKeywords() {
        val encoded = encodeDanmakuPreferences(
            DanmakuPreferences(
                blockedKeywords = listOf("  剧透  ", "", "剧透", "  ", "前方高能"),
            ),
        )

        val decoded = decodeDanmakuPreferences(encoded)
        assertEquals(listOf("剧透", "前方高能"), decoded.blockedKeywords)
    }

    @Test
    fun decode_limitsBlockedKeywordCount() {
        val many = (0 until DANMAKU_BLOCKED_KEYWORDS_MAX + 20).map { "kw$it" }

        val decoded = decodeDanmakuPreferences(
            encodeDanmakuPreferences(DanmakuPreferences(blockedKeywords = many)),
        )

        assertEquals(DANMAKU_BLOCKED_KEYWORDS_MAX, decoded.blockedKeywords.size)
    }

    @Test
    fun decode_brokenOrMissingBlobFallsBackToDefault() {
        assertEquals(DanmakuPreferences(), decodeDanmakuPreferences(null))
        assertEquals(DanmakuPreferences(), decodeDanmakuPreferences(""))
        assertEquals(DanmakuPreferences(), decodeDanmakuPreferences("{not json"))
    }

    @Test
    fun decode_ignoresUnknownFields() {
        val decoded = decodeDanmakuPreferences("""{"enabled":false,"futureField":123}""")

        assertEquals(false, decoded.enabled)
    }

    @Test
    fun density_mapsToOnScreenLimit() {
        assertEquals(24, danmakuMaxOnScreen(DANMAKU_DENSITY_MIN_PERCENT))
        assertEquals(DANMAKU_MAX_ON_SCREEN_AT_FULL_DENSITY, danmakuMaxOnScreen(DANMAKU_DENSITY_MAX_PERCENT))
        assertEquals(40, danmakuMaxOnScreen(50))
    }

    @Test
    fun slider_snapsToStepAndStaysInRange() {
        assertEquals(100, snapDanmakuPercent(103f, 60, 160, 10))
        assertEquals(110, snapDanmakuPercent(107f, 60, 160, 10))
        // 越界值夹回区间（滑块理论上不会给，但浮点误差会）
        assertEquals(60, snapDanmakuPercent(12f, 60, 160, 10))
        assertEquals(160, snapDanmakuPercent(999f, 60, 160, 10))
        // 步进非法时退化为纯夹取，不产生 0 步长死循环
        assertEquals(87, snapDanmakuPercent(87.4f, 60, 160, 0))

        // steps = 区间内中间刻度数，区间不足一格时为 0
        assertEquals(9, danmakuSliderSteps(60, 160, 10))
        assertEquals(0, danmakuSliderSteps(60, 65, 10))
    }

    @Test
    fun clamp_dropsOverlongBlockedKeywords() {
        val clamped = clampDanmakuPreferences(
            DanmakuPreferences(blockedKeywords = listOf("短词", "长".repeat(DANMAKU_BLOCKED_KEYWORD_MAX_LENGTH + 1))),
        )

        assertEquals(listOf("短词"), clamped.blockedKeywords)
    }
}
