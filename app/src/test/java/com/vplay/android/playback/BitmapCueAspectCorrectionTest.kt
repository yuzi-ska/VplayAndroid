/*
 * 创建时间：2026-10-05 14:20:00
 *
 * 位图字幕宽高比修正的行为回归测试（correctedBitmapHeightFraction）：
 * - 常规 16:9 视图 + 16:9 画布：修正值与原始 bitmapHeight 相同（no-op，普通内容不受影响）
 * - 2.39:1 内容框（裁边 REMUX 的 FIT 显示）：渲染高度回到位图原生像素高，字形不再被压扁
 * - 竖屏拉伸（视图宽高比与画布不同）：高度跟随宽度等比
 * - 非法输入（零尺寸、未设置/非正尺寸分数）返回 null，由调用方保持原值
 *
 * correctBitmapCueAspects 的 bitmap 分支依赖 android.graphics.Bitmap，JVM 侧只能覆盖
 * 文本 Cue 原样通过；位图路径按 AGENTS.md 走真机截图验收（银翼杀手 2049 国配 PGS）。
 */

package com.vplay.android.playback

import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapCueAspectCorrectionTest {

    private companion object {
        // 参照真机基线：1920x1080 画布的原盘 PGS，字幕行位图 700x54 画布像素
        const val BITMAP_W = 700
        const val BITMAP_H = 54
        const val CUE_SIZE = BITMAP_W / 1920f
    }

    /** 渲染尺寸 = (viewW × cueSize, viewH × fraction)，返回 (宽, 高) */
    private fun renderedSize(viewWidth: Int, viewHeight: Int, fraction: Float): Pair<Float, Float> =
        viewWidth * CUE_SIZE to viewHeight * fraction

    @Test
    fun sixteenNineViewOnSixteenNineCanvasIsNoOp() {
        // 画布与视图同为 16:9：修正值应等于原始 bitmapHeight（54/1080）
        val fraction = correctedBitmapHeightFraction(
            viewWidthPx = 1920,
            viewHeightPx = 1080,
            cueSizeFraction = CUE_SIZE,
            bitmapWidthPx = BITMAP_W,
            bitmapHeightPx = BITMAP_H,
        )
        assertEquals(BITMAP_H / 1080f, fraction!!, 1e-6f)
    }

    @Test
    fun croppedContentFrameRestoresNativeBitmapHeight() {
        // 2.39:1 视频 FIT 进 16:9 窗口后内容框 1920x799：修复前渲染高度被压到 799×54/1080≈40px
        val fraction = correctedBitmapHeightFraction(
            viewWidthPx = 1920,
            viewHeightPx = 799,
            cueSizeFraction = CUE_SIZE,
            bitmapWidthPx = BITMAP_W,
            bitmapHeightPx = BITMAP_H,
        )
        val (width, height) = renderedSize(1920, 799, fraction!!)
        assertEquals(BITMAP_W.toFloat(), width, 1f)
        assertEquals(BITMAP_H.toFloat(), height, 1f)
    }

    @Test
    fun renderedHeightFollowsWidthForMismatchedAspects() {
        val bitmapAspect = BITMAP_H.toFloat() / BITMAP_W
        listOf(
            1920 to 799,   // 16:9 窗口内的 2.39:1 内容框
            1080 to 2400,  // 竖屏拉伸视图
            1440 to 1080,  // 4:3 视图
            2592 to 1080,  // 裁剪铺满放大后的内容框
        ).forEach { (viewW, viewH) ->
            val fraction = correctedBitmapHeightFraction(
                viewWidthPx = viewW,
                viewHeightPx = viewH,
                cueSizeFraction = CUE_SIZE,
                bitmapWidthPx = BITMAP_W,
                bitmapHeightPx = BITMAP_H,
            )!!
            val (width, height) = renderedSize(viewW, viewH, fraction)
            assertEquals(
                "view ${viewW}x$viewH 渲染高度应与宽度等比",
                bitmapAspect,
                height / width,
                1e-5f,
            )
        }
    }

    @Test
    fun invalidInputsReturnNull() {
        assertNull(
            correctedBitmapHeightFraction(0, 1080, CUE_SIZE, BITMAP_W, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 0, CUE_SIZE, BITMAP_W, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, CUE_SIZE, 0, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, CUE_SIZE, BITMAP_W, 0),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, 0f, BITMAP_W, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, -0.5f, BITMAP_W, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, Float.NaN, BITMAP_W, BITMAP_H),
        )
        assertNull(
            correctedBitmapHeightFraction(1920, 1080, Cue.DIMEN_UNSET, BITMAP_W, BITMAP_H),
        )
    }

    @Test
    fun textCuesPassThroughWithoutCopy() {
        val textCue = Cue.Builder().setText("你好").build()
        val cues = listOf(textCue)
        assertSame(cues, correctBitmapCueAspects(cues, 1920, 799))
    }

    @Test
    fun zeroViewSizeKeepsCueListUntouched() {
        val textCue = Cue.Builder().setText("你好").build()
        val cues = listOf(textCue)
        assertTrue(correctBitmapCueAspects(cues, 0, 0).size == 1)
    }
}
