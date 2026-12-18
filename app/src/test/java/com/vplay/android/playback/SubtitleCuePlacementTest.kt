package com.vplay.android.playback

import androidx.media3.common.text.Cue
import org.junit.Assert.*
import org.junit.Test

/** 创建时间：2026-10-13 12:00:00。用已测量的矩形验证紧凑避让，不模拟 Android 字体排版。 */
class SubtitleCuePlacementTest {
    private fun cue(text: String = "caption", anchor: Int = Cue.ANCHOR_TYPE_END) =
        Cue.Builder().setText(text).setLine(0.9f, Cue.LINE_TYPE_FRACTION).setLineAnchor(anchor).build()

    private fun box(top: Int, height: Int, left: Int = 0, right: Int = 100) =
        SubtitleCueBounds(left, top, right, top + height)

    @Test fun allScriptsSeparateWithOnlyMeasuredHeightAndTwoPixelGap() {
        for (text in listOf("English", "日本語です", "한국어", "مرحبا بالعالم", "ภาษาไทย", "Привет", "中文")) {
            val result = placeSubtitleCues(listOf(cue(text), cue(text)), listOf(box(160, 20), box(160, 20)), 200, 2)
            assertEquals(listOf(138, 160), result)
        }
    }

    @Test fun unequalHeightsDoNotUseLargestHeightForEveryStep() {
        assertEquals(listOf(78, 160),
            placeSubtitleCues(listOf(cue(), cue()), listOf(box(100, 80), box(160, 20)), 200, 2))
        assertEquals(listOf(148, 160),
            placeSubtitleCues(listOf(cue(), cue()), listOf(box(170, 10), box(160, 20)), 200, 2))
    }

    @Test fun multilineHeightIsNotCappedAtThreeLines() {
        assertEquals(listOf(38, 160),
            placeSubtitleCues(listOf(cue("a\nb\nc\nd\ne"), cue()), listOf(box(60, 120), box(160, 20)), 200, 2))
    }

    @Test fun touchingWithSafeGapKeepsAuthorPositions() {
        assertEquals(listOf(10, 32), placeSubtitleCues(listOf(cue(), cue()), listOf(box(10, 20), box(32, 20)), 200, 2))
    }

    @Test fun differentHorizontalAnchorsStillAvoidIntersectingRectangles() {
        val a = cue(anchor = Cue.ANCHOR_TYPE_START).buildUpon().setPosition(0.4f).setPositionAnchor(Cue.ANCHOR_TYPE_START).build()
        val b = cue(anchor = Cue.ANCHOR_TYPE_END).buildUpon().setPosition(0.6f).setPositionAnchor(Cue.ANCHOR_TYPE_END).build()
        val result = placeSubtitleCues(listOf(a, b), listOf(box(10, 20, 20, 80), box(15, 20, 40, 100)), 200, 2)
        assertEquals(listOf(10, 32), result)
    }

    @Test fun sideBySideCuesNeverMoveJustBecauseTheirHeightsIntersect() {
        assertEquals(listOf(30, 30), placeSubtitleCues(listOf(cue(), cue()), listOf(box(30, 40, 0, 40), box(30, 40, 60, 100)), 200, 2))
    }

    @Test fun numberLineCuesParticipateInTheSameGeometry() {
        val numbered = Cue.Builder().setText("English").setLine(-1f, Cue.LINE_TYPE_NUMBER).build()
        assertEquals(listOf(138, 160), placeSubtitleCues(listOf(numbered, cue()), listOf(box(160, 20), box(160, 20)), 200, 2))
    }

    @Test fun mixedAnchorClampingCannotCollapseTwoCuesOntoScreenEdge() {
        val cues = listOf(cue(anchor = Cue.ANCHOR_TYPE_START), cue(anchor = Cue.ANCHOR_TYPE_MIDDLE), cue())
        val bounds = listOf(box(180, 20), box(180, 20), box(180, 20))
        val tops = requireNotNull(placeSubtitleCues(cues, bounds, 200, 2))
        assertEquals(3, tops.distinct().size)
        tops.forEach { assertTrue(it in 0..180) }
        for (i in tops.indices) for (j in 0 until i) assertTrue(kotlin.math.abs(tops[i] - tops[j]) >= 22)
    }

    @Test fun findsClosestFreeGapInsteadOfPushingAcrossWholeScreen() {
        val cues = List(3) { cue(anchor = Cue.ANCHOR_TYPE_START) }
        assertEquals(listOf(0, 60, 38), placeSubtitleCues(cues, listOf(box(0, 20), box(60, 20), box(65, 20)), 100, 2))
    }

    @Test fun hanRemainsAboveKanaForCollidingBottomCues() {
        assertEquals(listOf(160, 138), placeSubtitleCues(listOf(cue("こんにちは"), cue("你好")), listOf(box(160, 20), box(160, 20)), 200, 2))
    }

    @Test fun alreadyPlacedOutputIsIdempotent() {
        val cues = List(4) { cue() }
        val bounds = List(4) { box(160, 20) }
        val tops = requireNotNull(placeSubtitleCues(cues, bounds, 200, 2))
        assertEquals(tops, placeSubtitleCues(cues, tops.map { box(it, 20) }, 200, 2))
    }

    @Test fun insufficientViewportIsReportedRatherThanClampingIntoOverlap() {
        assertNull(placeSubtitleCues(List(3) { cue() }, List(3) { box(0, 40) }, 100, 2))
    }
}
