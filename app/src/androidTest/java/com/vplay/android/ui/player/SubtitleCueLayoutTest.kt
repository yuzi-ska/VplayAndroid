package com.vplay.android.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 创建时间：2026-10-13 12:00:00。对真实 Release 的系统字体与 Media3 Canvas 做像素契约。 */
class SubtitleCueLayoutTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val corpus = listOf(
        "English subtitles wrap naturally without losing words.",
        "中文对白与画面说明同时显示时不能重叠",
        "日本語の字幕も重ならず読みやすく表示する",
        "한국어 자막도 겹치지 않고 표시되어야 합니다",
        "مرحبا بالعالم هذه ترجمة عربية واضحة وقابلة للقراءة",
        "ภาษาไทยควรแสดงคำบรรยายโดยไม่มีข้อความทับซ้อน",
        "Кириллица тоже должна оставаться читаемой",
    )

    private fun cue(text: String, size: Float = 0.0533f) = Cue.Builder().setText(text)
        .setTextSize(size, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()

    private fun view(width: Int, height: Int): SubtitleView =
        SubtitleView(instrumentation.targetContext).apply {
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(true)
            setStyle(createSubtitleCaptionStyle(Typeface.create("sans-serif", Typeface.NORMAL)))
            measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            layout(0, 0, width, height)
        }

    private fun render(view: SubtitleView, cues: List<Cue>): Bitmap {
        view.setCues(cues)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun ink(bitmap: Bitmap): Rect {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var left = bitmap.width
        var right = -1
        var top = bitmap.height
        var bottom = -1
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            val color = pixels[y * bitmap.width + x]
            if (Color.alpha(color) > 32 && Color.red(color) > 128) {
                left = minOf(left, x); right = maxOf(right, x)
                top = minOf(top, y); bottom = maxOf(bottom, y)
            }
        }
        assertTrue("字幕必须实际画出，不能返回空帧或空白字形", right >= left && bottom >= top)
        return Rect(left, top, right + 1, bottom + 1)
    }

    private fun assertReadable(view: SubtitleView, input: List<Cue>, name: String): List<Cue> {
        val start = SystemClock.elapsedRealtimeNanos()
        val result = layoutSubtitleCues(view, input)
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
        assertEquals("不丢失任何 Cue", input.size, result.size)
        assertEquals(input.map { it.text.toString() }, result.map { it.text.toString() })
        val boxes = result.map { cue ->
            render(view, listOf(cue)).let { bitmap -> try { ink(bitmap) } finally { bitmap.recycle() } }
        }
        boxes.forEachIndexed { i, a -> for (j in 0 until i) {
            assertFalse("$name: $i 与 $j 实际字形重叠 $a / ${boxes[j]}", Rect.intersects(a, boxes[j]))
        } }
        val output = File(instrumentation.targetContext.getExternalFilesDir(null), "subtitle-layout-tests")
        output.mkdirs()
        val image = render(view, result)
        File(output, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        File(output, "timings.txt").appendText("$name: $elapsedMs ms; ${view.width}x${view.height}; $boxes\n")
        return result
    }

    @Test fun everyScriptSeparatesUnpositionedCuesInLandscapeAndPortrait() {
        instrumentation.runOnMainSync {
            for ((index, text) in corpus.withIndex()) for ((w, h) in listOf(1920 to 1080, 1080 to 608)) {
                val result = assertReadable(view(w, h), listOf(cue(text), cue(text)), "language-$index-$w")
                assertEquals(0.0533f, result.first().textSize, 0f)
            }
        }
    }

    @Test fun automaticWrapAndMoreThanThreeLinesAreMeasured() {
        instrumentation.runOnMainSync {
            val target = view(640, 360)
            assertReadable(target, listOf(cue(corpus[0].repeat(5)), cue("a\nb\nc\nd\ne\nf"), cue(corpus[4])), "wrap-six-lines")
        }
    }

    @Test fun absoluteSizeNumberLinesAndMixedAnchorsAvoidEachOther() {
        instrumentation.runOnMainSync {
            val cues = listOf(
                cue("English").buildUpon().setLine(-1f, Cue.LINE_TYPE_NUMBER).setTextSize(40f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build(),
                cue("한국어").buildUpon().setLine(0.92f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build(),
                cue("مرحبا").buildUpon().setLine(0.9f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE).build(),
            )
            assertReadable(view(1280, 720), cues, "absolute-number-anchors")
        }
    }

    @Test fun unequalAuthorSizesKeepCompactGap() {
        instrumentation.runOnMainSync {
            val target = view(1920, 1080)
            val cues = listOf(cue("梓喵果然好可爱啊", 0.05f), cue("やっぱあずにゃん可愛いね", 0.027083334f))
                .map { it.buildUpon().setLine(0.05f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build() }
            val result = assertReadable(target, cues, "authored-top-compact")
            assertEquals(0.05f, result[0].line, 0.001f)
            assertTrue("间距不能继续使用 0.084 视图高度下限", result[1].line - result[0].line < 0.084f)
        }
    }

    @Test fun collidingHorizontalPositionsAndEdgeClampingRemainReadable() {
        instrumentation.runOnMainSync {
            val cues = listOf(
                cue(corpus[1]).buildUpon().setLine(0.97f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).setPosition(0.2f).build(),
                cue(corpus[0]).buildUpon().setLine(0.99f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE).setPosition(0.25f).build(),
                cue(corpus[6]).buildUpon().setLine(0.99f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build(),
            )
            assertReadable(view(1280, 720), cues, "horizontal-edge")
        }
    }

    @Test fun nonCollidingAuthorsPositionsAndSizesAreUntouched() {
        instrumentation.runOnMainSync {
            val cues = listOf(
                cue("Left").buildUpon().setLine(0.2f, Cue.LINE_TYPE_FRACTION).setPosition(0.1f).build(),
                cue("Right").buildUpon().setLine(0.2f, Cue.LINE_TYPE_FRACTION).setPosition(0.7f).build(),
            )
            val result = assertReadable(view(1920, 1080), cues, "side-by-side")
            cues.indices.forEach { assertSame(cues[it], result[it]) }
        }
    }

    @Test fun crowdedSmallViewportShrinksOnlyWhenNeededAndKeepsEveryCaption() {
        instrumentation.runOnMainSync {
            val input = List(8) { cue("字幕 $it / caption $it", 0.12f) }
            val result = assertReadable(view(360, 160), input, "crowded-small-view")
            assertTrue(result.all { it.textSizeType == Cue.TEXT_SIZE_TYPE_ABSOLUTE })
            assertTrue(result.all { it.textSize < 160 * 0.12f })
        }
    }

    @Test fun repeatedLayoutIsIdempotentAndViewportChangeRecalculates() {
        instrumentation.runOnMainSync {
            val target = view(1920, 1080)
            val input = listOf(cue(corpus[1]), cue(corpus[0]))
            val first = assertReadable(target, input, "idempotent-wide")
            val again = layoutSubtitleCues(target, first)
            first.indices.forEach { assertEquals(first[it].line, again[it].line, 0.0001f) }
            assertReadable(view(640, 360), input, "resize-small")
        }
    }
}
