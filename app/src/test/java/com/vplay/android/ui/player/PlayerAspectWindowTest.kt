/*
 * 创建时间：2026-10-05 00:15:00
 *
 * 固定比例窗口计算与生效模式回退测试：竖屏/横屏下 16:9 与 4:3 窗口必须随容器选择受限边，
 * 未测量时返回 null；竖屏拉伸与 PiP 必须按自适应回退且保留用户选择。
 */

package com.vplay.android.ui.player

import android.content.res.Configuration
import com.vplay.android.data.settings.DisplayAspectMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAspectWindowTest {

    @Test
    fun landscape_16x9_windowIsHeightLimited() {
        // 2400x1080 横屏容器：16:9 窗口比容器窄，受高度限制 → 1920x1080 居中
        assertEquals(1920 to 1080, fixedWindowSize(2400, 1080, 16f / 9f))
    }

    @Test
    fun portrait_16x9_windowIsWidthLimited() {
        // 1080x2400 竖屏容器：16:9 窗口受宽度限制 → 1080x608
        assertEquals(1080 to 608, fixedWindowSize(1080, 2400, 16f / 9f))
    }

    @Test
    fun portrait_4x3_windowIsWidthLimited() {
        assertEquals(1080 to 810, fixedWindowSize(1080, 2400, 4f / 3f))
    }

    @Test
    fun landscape_4x3_windowIsHeightLimited() {
        assertEquals(1440 to 1080, fixedWindowSize(2400, 1080, 4f / 3f))
    }

    @Test
    fun zeroSize_returnsNull() {
        // 尺寸为零时由布局监听器在下一次布局后重算。
        assertNull(fixedWindowSize(0, 0, 16f / 9f))
        assertNull(fixedWindowSize(1080, 0, 16f / 9f))
    }

    @Test
    fun portraitStretch_fallsBackToFit() {
        // 竖屏拉伸会把横屏片源拉成不可看比例（2.39:1 拉满 9:20 形变约 5 倍），按自适应回退
        assertEquals(
            DisplayAspectMode.FIT,
            effectiveAspectMode(
                requested = DisplayAspectMode.STRETCH,
                isPortrait = true,
                isInPictureInPictureMode = false,
            ),
        )
    }

    @Test
    fun landscapeStretch_staysStretch() {
        assertEquals(
            DisplayAspectMode.STRETCH,
            effectiveAspectMode(
                requested = DisplayAspectMode.STRETCH,
                isPortrait = false,
                isInPictureInPictureMode = false,
            ),
        )
    }

    @Test
    fun pip_alwaysFallsBackToFit() {
        DisplayAspectMode.entries.forEach { mode ->
            assertEquals(
                DisplayAspectMode.FIT,
                effectiveAspectMode(
                    requested = mode,
                    isPortrait = false,
                    isInPictureInPictureMode = true,
                ),
            )
        }
    }

    @Test
    fun otherModes_passThroughInBothOrientations() {
        listOf(DisplayAspectMode.FIT, DisplayAspectMode.CROP, DisplayAspectMode.RATIO_16_9, DisplayAspectMode.RATIO_4_3)
            .forEach { mode ->
                assertEquals(mode, effectiveAspectMode(mode, isPortrait = true, isInPictureInPictureMode = false))
                assertEquals(mode, effectiveAspectMode(mode, isPortrait = false, isInPictureInPictureMode = false))
            }
    }

    @Test
    fun flipTabletopTopPane_isLandscapeContainer_allowsStretch() {
        // 小折 Flip 整屏仍为 ORIENTATION_PORTRAIT，但上半屏容器宽 > 高，不应误拦截拉伸模式
        val portraitContainer = isPortraitContainer(
            containerWidthPx = 1080,
            containerHeightPx = 860,
            fallbackOrientation = Configuration.ORIENTATION_PORTRAIT,
        )
        assertFalse(portraitContainer)
        assertEquals(
            DisplayAspectMode.STRETCH,
            effectiveAspectMode(
                requested = DisplayAspectMode.STRETCH,
                isPortrait = portraitContainer,
                isInPictureInPictureMode = false,
            ),
        )
    }

    @Test
    fun unmeasuredContainer_fallsBackToConfigurationOrientation() {
        assertTrue(isPortraitContainer(0, 0, Configuration.ORIENTATION_PORTRAIT))
        assertFalse(isPortraitContainer(0, 0, Configuration.ORIENTATION_LANDSCAPE))
        assertTrue(isPortraitContainer(1080, 2400, Configuration.ORIENTATION_LANDSCAPE))
    }
}
