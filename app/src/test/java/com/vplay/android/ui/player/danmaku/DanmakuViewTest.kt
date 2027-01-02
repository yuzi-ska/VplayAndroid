package com.vplay.android.ui.player.danmaku

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.vplay.android.data.danmaku.DANMAKU_ITEM_LIMIT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MAX_PERCENT
import com.vplay.android.data.settings.DANMAKU_FONT_SCALE_MIN_PERCENT
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DanmakuViewTest {
    private class CountingPaint : Paint(ANTI_ALIAS_FLAG) {
        var measurements = 0
        override fun measureText(text: String): Float {
            measurements++
            return super.measureText(text)
        }
    }

    private val first = DanmakuItem("1", 0, "弹幕 Ågj", DanmakuMode.Top, Color.WHITE)
    private var currentItems = listOf(first)
    private val view = DanmakuView(RuntimeEnvironment.getApplication()).apply {
        setDanmaku(currentItems, DanmakuPreferences())
        onPlaybackSample(4000, playing = false, speed = 1f)
    }

    @Test
    fun changingAreaReusesMeasurementsUntilFontOrEpisodeChanges() {
        val paint = CountingPaint()
        val player = DanmakuView(RuntimeEnvironment.getApplication(), paint)
        player.layout(0, 0, 1080, 2400)
        player.setVideoSize(1920, 1080)
        val items = List(DANMAKU_ITEM_LIMIT) { i ->
            DanmakuItem("$i", i * 40L, "弹幕${i % 776}", DanmakuMode.Scroll, Color.WHITE)
        }
        player.setDanmaku(items, DanmakuPreferences())
        val firstPass = paint.measurements
        for (area in 100 downTo 10 step 5) {
            player.setDanmaku(items, DanmakuPreferences(displayAreaPercent = area))
        }
        assertEquals(776, firstPass)
        assertEquals(firstPass, paint.measurements)
        val large = DanmakuPreferences(fontScalePercent = 160, displayAreaPercent = 10)
        player.setDanmaku(items, large)
        assertEquals(firstPass * 2, paint.measurements)
        player.setDanmaku(listOf(items.first()), large)
        assertEquals(firstPass * 2 + 1, paint.measurements)
    }

    @Test
    fun reenableWithNewFontAndFilterMeasuresOnlyVisibleTextOnce() {
        val paint = CountingPaint()
        val player = DanmakuView(RuntimeEnvironment.getApplication(), paint)
        player.layout(0, 0, 1080, 600)
        val items = List(DANMAKU_ITEM_LIMIT) { i ->
            DanmakuItem("$i", i * 40L, "弹幕${i % 776}", DanmakuMode.Scroll, Color.WHITE)
        }
        player.setDanmaku(items, DanmakuPreferences())
        assertEquals(776, paint.measurements)
        player.setDanmaku(items, DanmakuPreferences(enabled = false))
        paint.measurements = 0
        player.setDanmaku(
            items,
            DanmakuPreferences(fontScalePercent = 160, displayAreaPercent = 10, blockedKeywords = listOf("弹幕775")),
        )
        assertEquals(775, paint.measurements)
    }

    @Test
    fun filterFollowsKeywordsAndNewItemsAcrossAreaChanges() {
        view.layout(0, 0, 1080, 600)
        val clear = Bitmap.createBitmap(1080, 600, Bitmap.Config.ARGB_8888)
        fun blockedFrame(area: Int): Bitmap {
            view.setDanmaku(currentItems, DanmakuPreferences(displayAreaPercent = area, blockedKeywords = listOf("弹幕")))
            return Bitmap.createBitmap(1080, 600, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertTrue(clear.sameAs(blockedFrame(80)))
        assertTrue(clear.sameAs(blockedFrame(10)))
        currentItems = listOf(first.copy(text = "新内容"))
        assertFalse(clear.sameAs(blockedFrame(10)))
        currentItems = listOf(first)
        assertTrue(clear.sameAs(blockedFrame(10)))
        assertFalse(clear.sameAs(render(10, 100)))
    }

    @Test
    fun simultaneousBurst_fillsWholeRowsAcrossEveryAreaAndClearsOnExpiry() {
        view.layout(0, 0, 1080, 1080)
        // 在滚动弹幕的中点比较三种模式的绘制边界。
        val sample = first.copy(text = "弹幕")
        val burst = List(DANMAKU_ITEM_LIMIT) { index ->
            sample.copy(id = index.toString(), mode = DanmakuMode.entries[index % DanmakuMode.entries.size])
        }
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val pixels = IntArray(view.width)
        for ((font, rowHeight) in listOf(60 to 36, 100 to 60, 160 to 96)) {
            currentItems = listOf(sample)
            val reference = inkRows(render(10, font))
            currentItems = burst
            for (area in 100 downTo 10 step 5) {
                view.setDanmaku(currentItems, DanmakuPreferences(fontScalePercent = font, displayAreaPercent = area))
                frame.eraseColor(Color.TRANSPARENT)
                view.draw(canvas)
                // xxhdpi 下预留上下描边各 2px，最低档即使有余量也仅一行。
                val lanes = if (area == 10) 1 else ((1080 * area / 100 - 4) / rowHeight).coerceAtLeast(1)
                val ink = inkRows(frame)
                assertEquals("font=$font area=$area", reference.first..(reference.last + (lanes - 1) * rowHeight), ink)
                for (lane in 0 until lanes) {
                    val y = lane * rowHeight + (reference.first + reference.last) / 2
                    frame.getPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
                    assertTrue("空轨道 $lane / $lanes", pixels.any { Color.alpha(it) != 0 })
                }
            }
        }
        view.onPlaybackSample(8000, playing = false, speed = 1f)
        frame.eraseColor(Color.TRANSPARENT)
        view.draw(canvas)
        assertTrue(frame.sameAs(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun denseScroll_reachesTheVisibleLimitAndContractsBackToOneRow() {
        view.layout(0, 0, 2400, 1080)
        // 4 秒内入场的 201 条各有独立颜色，只统计实际绘制的实心像素。
        val items = List(DANMAKU_ITEM_LIMIT) { index ->
            DanmakuItem(
                id = index.toString(),
                timeMs = index * 20L,
                text = "高密度弹幕",
                mode = DanmakuMode.Scroll,
                colorArgb = Color.rgb(255, index % 256, 255 - index % 256),
            )
        }
        currentItems = items
        val row = IntArray(view.width)
        fun visibleCount(area: Int): Int {
            val frame = render(area, DANMAKU_FONT_SCALE_MIN_PERCENT)
            val colors = mutableSetOf<Int>()
            for (y in 0 until frame.height) {
                frame.getPixels(row, 0, row.size, 0, y, row.size, 1)
                for (pixel in row) {
                    if (Color.alpha(pixel) == 255 && Color.red(pixel) == 255) colors.add(pixel)
                }
            }
            return colors.size
        }
        val single = visibleCount(10)
        val narrow = visibleCount(15)
        assertTrue(single in 2 until narrow)
        assertTrue(narrow < 80)
        assertEquals(80, visibleCount(80))
        assertEquals(80, visibleCount(100))
        assertEquals(single, visibleCount(10))
    }

    @Test
    fun narrowVideo_keepsFullSizeAndOutlineEvenWhenOneLineExceedsThePercentage() {
        // 视频高 450px，10% 和 15% 都放不下最大字号的一行。
        view.layout(0, 0, 1080, 1200)
        view.setVideoSize(1920, 800)
        val reference = render(80)
        assertTrue("最大字号应高于 15% 的视频区域", inkRows(reference).count() > 450 * 0.15f)
        assertTrue(reference.sameAs(render(10)))
        assertTrue(reference.sameAs(render(15)))
        assertFalse(reference.sameAs(render(10, DANMAKU_FONT_SCALE_MIN_PERCENT)))
        assertTrue("切回大字号的首帧应与原图一致", reference.sameAs(render(10)))
    }

    @Test
    fun tenPercent_keepsOnlyTheTopRowEvenWhenSeveralRowsFit() {
        view.layout(0, 0, 2400, 1080)
        val font = DANMAKU_FONT_SCALE_MIN_PERCENT
        val top = render(80, font)
        assertTrue(inkRows(top).last < 108)
        currentItems = listOf(
            first,
            first.copy(id = "2", mode = DanmakuMode.Bottom),
            first.copy(id = "3", mode = DanmakuMode.Scroll),
        )
        assertTrue(top.sameAs(render(10, font)))
        assertTrue(inkRows(render(15, font)).last > inkRows(top).last)
        assertTrue(top.sameAs(render(10, font)))
    }

    private fun render(area: Int, font: Int = DANMAKU_FONT_SCALE_MAX_PERCENT): Bitmap {
        view.setDanmaku(currentItems, DanmakuPreferences(fontScalePercent = font, displayAreaPercent = area))
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun inkRows(bitmap: Bitmap): IntRange {
        val row = IntArray(bitmap.width)
        val rows = (0 until bitmap.height).filter { y ->
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            row.any { Color.alpha(it) != 0 }
        }
        return rows.first()..rows.last()
    }
}
