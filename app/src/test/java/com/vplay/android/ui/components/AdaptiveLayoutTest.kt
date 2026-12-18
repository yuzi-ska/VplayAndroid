package com.vplay.android.ui.components

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutTest {

    @Test
    fun `isExpandedWidth switches at 600dp boundary`() {
        assertFalse(isExpandedWidth(360))
        assertFalse(isExpandedWidth(599))
        assertTrue(isExpandedWidth(600))
        assertTrue(isExpandedWidth(840))
    }

    @Test
    fun `adaptivePosterGridColumns scales across compact medium and expanded widths`() {
        assertEquals(3, adaptivePosterGridColumns(360))
        assertEquals(3, adaptivePosterGridColumns(599))
        assertEquals(4, adaptivePosterGridColumns(600))
        assertEquals(4, adaptivePosterGridColumns(839))
        assertEquals(5, adaptivePosterGridColumns(840))
        assertEquals(5, adaptivePosterGridColumns(1024))
    }

    @Test
    fun `resolveMainUiOrientation locks compact phones to portrait and unlocks large screens`() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, resolveMainUiOrientation(360))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, resolveMainUiOrientation(599))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, resolveMainUiOrientation(600))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, resolveMainUiOrientation(720))
    }

    @Test
    fun `effectiveDisplaySmallestWidthDp breaks letterbox deadlock when unfolding to large display`() {
        // Pixel Fold 展开态 2208x1840@420dpi 在被竖屏锁 Letterbox 时 config.smallestScreenWidthDp 仅报 526dp；
        // 用物理显示区短边（701dp，对齐系统 roundToInt）兜底后必须解锁为 UNSPECIFIED
        val unfoldedSw = effectiveDisplaySmallestWidthDp(
            configSmallestScreenWidthDp = 526,
            maxWindowWidthPx = 2208,
            maxWindowHeightPx = 1840,
            density = 2.625f,
        )
        assertEquals(701, unfoldedSw)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, resolveMainUiOrientation(unfoldedSw))

        // 贴近 600dp 阈值的设备（1574px @ 420dpi = 599.62dp）按四舍五入与系统一致归入 600dp
        val boundarySw = effectiveDisplaySmallestWidthDp(
            configSmallestScreenWidthDp = 520,
            maxWindowWidthPx = 1574,
            maxWindowHeightPx = 2000,
            density = 2.625f,
        )
        assertEquals(600, boundarySw)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, resolveMainUiOrientation(boundarySw))

        // 合盖外屏 1080x2092@420dpi（411dp）仍维持竖屏锁
        val foldedSw = effectiveDisplaySmallestWidthDp(
            configSmallestScreenWidthDp = 411,
            maxWindowWidthPx = 1080,
            maxWindowHeightPx = 2092,
            density = 2.625f,
        )
        assertEquals(411, foldedSw)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, resolveMainUiOrientation(foldedSw))

        // 无效 maxBounds / 密度回退到配置值
        assertEquals(
            620,
            effectiveDisplaySmallestWidthDp(
                configSmallestScreenWidthDp = 620,
                maxWindowWidthPx = 0,
                maxWindowHeightPx = 0,
                density = 0f,
            ),
        )
    }
}
