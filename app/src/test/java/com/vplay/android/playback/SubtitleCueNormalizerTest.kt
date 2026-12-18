/*
 * 创建时间：2026-10-13 12:00:00。
 * 样式/字号纯行为；几何见 SubtitleCuePlacementTest，系统字体与实际绘制见 Android Test。
 */
package com.vplay.android.playback

import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SubtitleCueNormalizerTest {
    private fun cueWithoutSize(text: String, line: Float) = Cue.Builder().setText(text)
        .setLine(line, Cue.LINE_TYPE_FRACTION).build()
    private fun fractionalCue(text: String, line: Float, textSize: Float) = Cue.Builder().setText(text)
        .setLine(line, Cue.LINE_TYPE_FRACTION).setTextSize(textSize, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

    @Test
    fun normalizeSubtitleCues_limitsOversizedAuthorTextSize() {
        val cue = Cue.Builder()
            .setText("超大字号")
            .setTextSize(0.5f, Cue.TEXT_SIZE_TYPE_FRACTIONAL_IGNORE_PADDING)
            .build()

        val normalized = normalizeSubtitleCues(listOf(cue)).single()

        assertEquals(0.12f, normalized.textSize, 0.001f)
        assertEquals(Cue.TEXT_SIZE_TYPE_FRACTIONAL_IGNORE_PADDING, normalized.textSizeType)
    }

    // ── 字号收敛（无 Span 路径，经公开入口 normalizeSubtitleCues） ──

    @Test
    fun sanitizeWithoutStyleDifferenceReturnsSameInstance() {
        val cue = cueWithoutSize("你好", line = 0.2f)

        val result = normalizeSubtitleCues(listOf(cue))

        // 无样式差异时 sanitize 原样返回 Cue 实例，仅列表容器是新的
        assertSame(cue, result.single())
    }

    @Test
    fun sanitizeClampsFractionalSizeAndPreservesText() {
        val cue = fractionalCue("你好", line = 0.2f, textSize = 0.5f)

        val sanitized = normalizeSubtitleCues(listOf(cue)).single()

        assertEquals(0.12f, sanitized.textSize, 1e-6f)
        assertEquals(Cue.TEXT_SIZE_TYPE_FRACTIONAL, sanitized.textSizeType)
        assertEquals("你好", sanitized.text.toString())
    }

    @Test
    fun sanitizeClampsAbsoluteSize() {
        val cue = Cue.Builder()
            .setText("你好")
            .setTextSize(5000f, Cue.TEXT_SIZE_TYPE_ABSOLUTE)
            .build()

        val sanitized = normalizeSubtitleCues(listOf(cue)).single()

        assertEquals(128f, sanitized.textSize, 1e-4f)
        assertEquals(Cue.TEXT_SIZE_TYPE_ABSOLUTE, sanitized.textSizeType)
    }

    @Test
    fun sanitizeFallsBackToDimenUnsetForInvalidSize() {
        val cue = Cue.Builder()
            .setText("你好")
            .setTextSize(-1f, Cue.TEXT_SIZE_TYPE_FRACTIONAL)
            .build()

        val sanitized = normalizeSubtitleCues(listOf(cue)).single()

        assertEquals(Cue.DIMEN_UNSET, sanitized.textSize, 0f)
        assertEquals(Cue.TYPE_UNSET, sanitized.textSizeType)
    }


    @Test fun allOriginalUnicodeAndLayoutFieldsSurviveStyleNormalization() {
        for (text in listOf("English", "日本語", "한국어", "مرحبا", "ภาษาไทย", "", "𠮷")) {
            val cue = Cue.Builder().setText(text).setLine(-2f, Cue.LINE_TYPE_NUMBER)
                .setPosition(0.2f).setPositionAnchor(Cue.ANCHOR_TYPE_END).build()
            val result = normalizeSubtitleCues(listOf(cue)).single()
            assertSame(cue, result)
            assertEquals(text, result.text.toString())
            assertEquals(Cue.LINE_TYPE_NUMBER, result.lineType)
            assertEquals(-2f, result.line, 0f)
        }
    }
}
