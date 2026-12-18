/*
 * 创建时间：2026-09-25 13:10:00
 *
 * 视频矩形测试：竖屏黑边、宽片源左右贴边、尺寸未知退化为容器。
 */

package com.vplay.android.ui.player.danmaku

import com.vplay.android.data.settings.DisplayAspectMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuVideoRectTest {

    @Test
    fun widerVideo_letterboxesVertically() {
        // 1080x2400 竖屏容器里放 16:9 片源：上下黑边，视频贴左右
        val rect = danmakuVideoRect(
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            videoWidth = 1920,
            videoHeight = 1080,
        )

        assertEquals(0f, rect.left)
        assertEquals(1080f, rect.right)
        assertEquals(1080f / (1920f / 1080f), rect.height, 0.5f)
        assertTrue(rect.top > 0f)
        // 上下黑边等高
        assertEquals((2400f - rect.height) / 2f, rect.top, 0.5f)
    }

    @Test
    fun narrowerVideo_pillarboxesHorizontally() {
        // 4:3 片源放进 16:9 容器：左右黑边
        val rect = danmakuVideoRect(
            containerWidthPx = 1920f,
            containerHeightPx = 1080f,
            videoWidth = 1440,
            videoHeight = 1080,
        )

        assertEquals(0f, rect.top)
        assertEquals(1080f, rect.bottom)
        assertEquals(1440f, rect.width, 0.5f)
        assertTrue(rect.left > 0f)
    }

    @Test
    fun unknownVideoSize_fallsBackToWholeContainer() {
        val rect = danmakuVideoRect(
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            videoWidth = 0,
            videoHeight = 0,
        )

        assertEquals(0f, rect.left)
        assertEquals(0f, rect.top)
        assertEquals(1080f, rect.right)
        assertEquals(2400f, rect.bottom)
        assertTrue(rect.isValid)
    }

    @Test
    fun emptyContainer_isInvalid() {
        val rect = danmakuVideoRect(
            containerWidthPx = 0f,
            containerHeightPx = 0f,
            videoWidth = 1920,
            videoHeight = 1080,
        )

        assertFalse(rect.isValid)
    }

    @Test
    fun matchingAspectRatio_fillsContainer() {
        val rect = danmakuVideoRect(
            containerWidthPx = 1080f,
            containerHeightPx = 607.5f,
            videoWidth = 1920,
            videoHeight = 1080,
        )

        assertEquals(0f, rect.left)
        assertEquals(0f, rect.top)
        assertEquals(1080f, rect.width, 0.5f)
        assertEquals(607.5f, rect.height, 0.5f)
    }

    @Test
    fun stretchAndCrop_keepFitBand_forDanmakuLayout() {
        // 拉伸/裁剪只是画面形变，弹幕布局不跟随形变：仍取片源的 contain 展示带。
        // 横屏 2400x1080 容器 + 2.40 片源：contain = 2400x1000，上下各 40。
        // 若返回整容器，竖屏下弹幕会顶到屏幕最上沿（2026-10-05 真机回归）。
        listOf(DisplayAspectMode.STRETCH, DisplayAspectMode.CROP).forEach { mode ->
            val rect = danmakuVideoRect(
                containerWidthPx = 2400f,
                containerHeightPx = 1080f,
                videoWidth = 1920,
                videoHeight = 800,
                mode = mode,
            )

            assertEquals(0f, rect.left)
            assertEquals(40f, rect.top, 0.5f)
            assertEquals(2400f, rect.right)
            assertEquals(1040f, rect.bottom, 0.5f)
        }
    }

    @Test
    fun stretchPortrait_keepsVideoBandInMiddle() {
        // 竖屏 1080x2400 容器 + 2.40 片源：contain = 1080x450 居中（y 975..1425），
        // 弹幕保持在视频带内，不跑到屏幕顶部
        listOf(DisplayAspectMode.STRETCH, DisplayAspectMode.CROP).forEach { mode ->
            val rect = danmakuVideoRect(
                containerWidthPx = 1080f,
                containerHeightPx = 2400f,
                videoWidth = 1920,
                videoHeight = 800,
                mode = mode,
            )

            assertEquals(0f, rect.left)
            assertEquals(975f, rect.top, 0.5f)
            assertEquals(1080f, rect.right)
            assertEquals(1425f, rect.bottom, 0.5f)
        }
    }

    @Test
    fun ratio16x9_windowsTheVideoInside() {
        // 横屏 2400x1080 容器 + 2.40 片源：16:9 窗口 = 1920x1080 居中（左右各 240 黑边），
        // 视频再在窗口内 contain：1920x800，上下各 140
        val rect = danmakuVideoRect(
            containerWidthPx = 2400f,
            containerHeightPx = 1080f,
            videoWidth = 1920,
            videoHeight = 800,
            mode = DisplayAspectMode.RATIO_16_9,
        )

        assertEquals(240f, rect.left, 0.5f)
        assertEquals(140f, rect.top, 0.5f)
        assertEquals(2160f, rect.right, 0.5f)
        assertEquals(940f, rect.bottom, 0.5f)
    }

    @Test
    fun ratio4x3_portraitWindowsTheVideoInside() {
        // 竖屏 1080x2400 容器 + 16:9 片源：4:3 窗口 = 1080x810 居中，视频在窗口内 contain = 1080x607.5
        val rect = danmakuVideoRect(
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            videoWidth = 1920,
            videoHeight = 1080,
            mode = DisplayAspectMode.RATIO_4_3,
        )

        assertEquals(0f, rect.left)
        assertEquals(896.25f, rect.top, 0.5f)
        assertEquals(1080f, rect.right)
        assertEquals(1503.75f, rect.bottom, 0.5f)
    }

    @Test
    fun ratioMode_withUnknownVideoSize_returnsWindowOnly() {
        // 尺寸未知时固定比例模式仍应给出窗口（黑边位置由窗口决定），而不是整容器
        val rect = danmakuVideoRect(
            containerWidthPx = 2400f,
            containerHeightPx = 1080f,
            videoWidth = 0,
            videoHeight = 0,
            mode = DisplayAspectMode.RATIO_16_9,
        )

        assertEquals(240f, rect.left, 0.5f)
        assertEquals(0f, rect.top, 0.5f)
        assertEquals(2160f, rect.right, 0.5f)
        assertEquals(1080f, rect.bottom, 0.5f)
    }

    @Test
    fun fitMode_matchesLegacyBehaviour() {
        // 默认参数必须与旧行为完全一致：显式 FIT 与缺省调用结果相同
        val explicit = danmakuVideoRect(1080f, 2400f, 1920, 800, DisplayAspectMode.FIT)
        val implicit = danmakuVideoRect(1080f, 2400f, 1920, 800)

        assertEquals(implicit.left, explicit.left)
        assertEquals(implicit.top, explicit.top)
        assertEquals(implicit.right, explicit.right)
        assertEquals(implicit.bottom, explicit.bottom)
    }
}
