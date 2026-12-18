package com.vplay.android.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerOptionSheetPresentationTest {

    @Test
    fun `resolvePlayerOptionSheetPresentation picks Embedded for tabletop mode regardless of width`() {
        assertEquals(
            PlayerOptionSheetPresentation.Embedded,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = true,
                windowWidthDp = 841,
                windowHeightDp = 701,
            ),
        )
    }

    @Test
    fun `resolvePlayerOptionSheetPresentation picks SideDrawer on unfolded foldables tablets and landscape phones`() {
        // 折叠屏展开态 / 平板
        assertEquals(
            PlayerOptionSheetPresentation.SideDrawer,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = false,
                windowWidthDp = 841,
                windowHeightDp = 701,
            ),
        )
        assertEquals(
            PlayerOptionSheetPresentation.SideDrawer,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = false,
                windowWidthDp = 600,
                windowHeightDp = 900,
            ),
        )
        // 横屏手机
        assertEquals(
            PlayerOptionSheetPresentation.SideDrawer,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = false,
                windowWidthDp = 780,
                windowHeightDp = 360,
            ),
        )
    }

    @Test
    fun `resolvePlayerOptionSheetPresentation picks BottomSheet on portrait phones and narrow split-screen`() {
        assertEquals(
            PlayerOptionSheetPresentation.BottomSheet,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = false,
                windowWidthDp = 390,
                windowHeightDp = 844,
            ),
        )
        assertEquals(
            PlayerOptionSheetPresentation.BottomSheet,
            resolvePlayerOptionSheetPresentation(
                isTabletopMode = false,
                windowWidthDp = 420,
                windowHeightDp = 700,
            ),
        )
    }

    @Test
    fun `resolveSideDrawerWidthDp clamps between 280dp and 360dp within 42 percent width`() {
        assertEquals(320, resolveSideDrawerWidthDp(0))
        assertEquals(280, resolveSideDrawerWidthDp(600))
        assertEquals(336, resolveSideDrawerWidthDp(800))
        assertEquals(353, resolveSideDrawerWidthDp(841))
        assertEquals(360, resolveSideDrawerWidthDp(1200))
    }
}
