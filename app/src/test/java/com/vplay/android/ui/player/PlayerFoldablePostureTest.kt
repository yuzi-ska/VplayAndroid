/*
 * 创建时间：2026-11-25 13:42:00
 *
 * 折叠屏姿态状态机、方向策略与时间戳格式化单元测试：
 * 覆盖直板机、合盖外屏、大折展开/书本/横置悬停、小折 Flip 悬停、0px/非 0px 折痕、
 * PiP/多窗口/高度不足回退、手动切回全屏与展平复位以及 Debug 模拟开关。
 */

package com.vplay.android.ui.player

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.vplay.android.ui.ComposeRobolectricHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerOrientationOverrideTest {
    @get:Rule(order = 0)
    val host = ComposeRobolectricHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun manualLockSurvivesRotationButNotSwitchingDisplays() {
        val width = mutableStateOf(411)
        lateinit var lock: MutableState<Boolean?>
        compose.setContent {
            lock = rememberPlayerOrientationOverride(shouldAllowNaturalPlayerOrientation(false, width.value))
        }
        compose.runOnIdle {
            lock.value = true
            width.value = 410
        }
        compose.runOnIdle {
            assertEquals(true, lock.value)
            width.value = 701
        }
        compose.runOnIdle {
            assertNull(lock.value)
            lock.value = false
            width.value = 411
        }
        compose.runOnIdle { assertNull(lock.value) }
    }

    @Test
    fun manualOverrideDoesNotLeakAcrossWindowModes() {
        val managed = mutableStateOf(false)
        lateinit var manual: MutableState<Boolean?>
        compose.setContent {
            manual = rememberPlayerOrientationOverride(false, managed.value)
        }
        compose.runOnIdle {
            manual.value = true
            managed.value = true
        }
        compose.runOnIdle {
            assertNull(manual.value)
            managed.value = false
        }
        compose.runOnIdle { assertNull(manual.value) }
    }
}

class PlayerFoldablePostureTest {

    @Test
    fun manualRotationReleasesOnlyWhenDeviceMatchesTarget() {
        for (naturalLandscape in listOf(false, true)) {
            for (angle in listOf(0, 25, 335, 359)) {
                assertTrue(matchesManualOrientation(angle, naturalLandscape, naturalLandscape))
                assertFalse(matchesManualOrientation(angle, naturalLandscape, !naturalLandscape))
            }
            for (angle in listOf(65, 90, 115, 245, 270, 295)) {
                assertTrue(matchesManualOrientation(angle, naturalLandscape, !naturalLandscape))
                assertFalse(matchesManualOrientation(angle, naturalLandscape, naturalLandscape))
            }
            for (angle in listOf(-1, 45, 135, 180, 225, 315, 360)) {
                assertFalse(matchesManualOrientation(angle, naturalLandscape, false))
                assertFalse(matchesManualOrientation(angle, naturalLandscape, true))
            }
        }
    }

    @Test
    fun noFeature_returnsStandard() {
        val mode = resolvePlayerFoldableMode(
            feature = null,
            windowHeightPx = 2400,
            minPaneHeightPx = 450,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        assertEquals(PlayerFoldableMode.Standard, mode)
    }

    @Test
    fun flatFoldable_returnsStandard() {
        val flatFeature = FoldableFeatureSnapshot(
            state = FoldablePostureState.FLAT,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 920,
            hingeBottomPx = 920,
            isSeparating = false,
        )
        val mode = resolvePlayerFoldableMode(
            feature = flatFeature,
            windowHeightPx = 1840,
            minPaneHeightPx = 450,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        assertEquals(PlayerFoldableMode.Standard, mode)
    }

    @Test
    fun bookModeVerticalHalfOpened_returnsStandard() {
        val bookFeature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.VERTICAL,
            hingeTopPx = 0,
            hingeBottomPx = 1840,
            isSeparating = true,
        )
        val mode = resolvePlayerFoldableMode(
            feature = bookFeature,
            windowHeightPx = 1840,
            minPaneHeightPx = 450,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        assertEquals(PlayerFoldableMode.Standard, mode)
    }

    @Test
    fun horizontalHalfOpened_softZeroHinge_returnsTabletop() {
        // Pixel Fold 横置悬停：软折痕高度为 0px
        val feature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 1080,
            hingeBottomPx = 1080,
            isSeparating = true,
        )
        val mode = resolvePlayerFoldableMode(
            feature = feature,
            windowHeightPx = 2208,
            minPaneHeightPx = 472,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        assertEquals(PlayerFoldableMode.Tabletop(hingeTopPx = 1080, hingeBottomPx = 1080), mode)
        assertEquals(0, (mode as PlayerFoldableMode.Tabletop).hingeHeightPx)
    }

    @Test
    fun horizontalHalfOpened_physicalHingeGap_preservesGap() {
        val feature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 900,
            hingeBottomPx = 960,
            isSeparating = true,
        )
        val mode = resolvePlayerFoldableMode(
            feature = feature,
            windowHeightPx = 1860,
            minPaneHeightPx = 450,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        val tabletop = mode as PlayerFoldableMode.Tabletop
        assertEquals(900, tabletop.hingeTopPx)
        assertEquals(960, tabletop.hingeBottomPx)
        assertEquals(60, tabletop.hingeHeightPx)
    }

    @Test
    fun flipVerticalFoldable_horizontalHalfOpened_returnsTabletop() {
        val flipFeature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 1320,
            hingeBottomPx = 1320,
            isSeparating = true,
        )
        val mode = resolvePlayerFoldableMode(
            feature = flipFeature,
            windowHeightPx = 2640,
            minPaneHeightPx = 472,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        )
        assertEquals(PlayerFoldableMode.Tabletop(1320, 1320), mode)
    }

    @Test
    fun pipOrMultiWindow_alwaysFallsBackToStandard() {
        val feature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 1000,
            hingeBottomPx = 1000,
            isSeparating = true,
        )
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = feature,
                windowHeightPx = 2000,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = true,
                isInMultiWindowMode = false,
                manualFullscreenOverride = false,
                debugSimulatedTabletop = true,
            ),
        )
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = feature,
                windowHeightPx = 2000,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = true,
                manualFullscreenOverride = false,
                debugSimulatedTabletop = true,
            ),
        )
    }

    @Test
    fun insufficientPaneHeight_fallsBackToStandard() {
        // 系统级悬停缩屏或小窗场景下剩余高度不足，防止二次切分压扁画面
        val feature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 400,
            hingeBottomPx = 400,
            isSeparating = true,
        )
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = feature,
                windowHeightPx = 1200,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = false,
                manualFullscreenOverride = false,
            ),
        )
    }

    @Test
    fun manualFullscreenOverride_suppressesTabletop_andResetsWhenFlattened() {
        val halfOpened = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 1000,
            hingeBottomPx = 1000,
            isSeparating = true,
        )
        val flat = halfOpened.copy(state = FoldablePostureState.FLAT)

        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = halfOpened,
                windowHeightPx = 2000,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = false,
                manualFullscreenOverride = true,
            ),
        )
        assertFalse(shouldResetManualFullscreenOverride(halfOpened, debugSimulatedTabletop = false))
        assertTrue(shouldResetManualFullscreenOverride(flat, debugSimulatedTabletop = false))
        assertTrue(shouldResetManualFullscreenOverride(null, debugSimulatedTabletop = false))
        assertFalse(shouldResetManualFullscreenOverride(null, debugSimulatedTabletop = true))
    }

    @Test
    fun debugSimulatedTabletop_splitsAtMidpoint_whenWindowTallEnough() {
        val mode = resolvePlayerFoldableMode(
            feature = null,
            windowHeightPx = 2400,
            minPaneHeightPx = 472,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
            debugSimulatedTabletop = true,
        )
        assertEquals(PlayerFoldableMode.Tabletop(1200, 1200), mode)

        // 过矮横屏窗口不强拆
        val tooShort = resolvePlayerFoldableMode(
            feature = null,
            windowHeightPx = 800,
            minPaneHeightPx = 472,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
            debugSimulatedTabletop = true,
        )
        assertEquals(PlayerFoldableMode.Standard, tooShort)
    }

    @Test
    fun shouldAllowNaturalPlayerOrientation_matchesFoldableAndLargeScreenRules() {
        assertFalse(shouldAllowNaturalPlayerOrientation(hasFoldingFeature = false, smallestScreenWidthDp = 411))
        assertTrue(shouldAllowNaturalPlayerOrientation(hasFoldingFeature = true, smallestScreenWidthDp = 411))
        assertTrue(shouldAllowNaturalPlayerOrientation(hasFoldingFeature = false, smallestScreenWidthDp = 600))
        assertTrue(shouldAllowNaturalPlayerOrientation(hasFoldingFeature = true, smallestScreenWidthDp = 700))
    }

    @Test
    fun formatPlayerTimestamp_handlesBoundsAndHours() {
        assertEquals("00:00", formatPlayerTimestamp(-5_000L))
        assertEquals("00:00", formatPlayerTimestamp(0L))
        assertEquals("00:09", formatPlayerTimestamp(9_500L))
        assertEquals("12:34", formatPlayerTimestamp((12 * 60 + 34) * 1_000L))
        assertEquals("1:05:08", formatPlayerTimestamp((3_600 + 5 * 60 + 8) * 1_000L))
    }

    @Test
    fun formatFoldableDiagnostic_containsObjectiveFields() {
        val line = formatFoldableDiagnostic(
            feature = FoldableFeatureSnapshot(
                state = FoldablePostureState.HALF_OPENED,
                orientation = FoldableOrientation.HORIZONTAL,
                hingeTopPx = 1080,
                hingeBottomPx = 1080,
                isSeparating = true,
            ),
            windowWidthPx = 1840,
            windowHeightPx = 2208,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
            debugSimulatedTabletop = false,
            resolvedMode = PlayerFoldableMode.Tabletop(1080, 1080),
        )
        assertTrue(line.contains("HALF_OPENED/HORIZONTAL[1080..1080,sep=true]"))
        assertTrue(line.contains("1840x2208"))
        assertTrue(line.contains("-> Tabletop(1080..1080)"))
    }

    @Test
    fun invalidWindowOrBounds_safelyClampsOrFallsBackToStandard() {
        val validFeature = FoldableFeatureSnapshot(
            state = FoldablePostureState.HALF_OPENED,
            orientation = FoldableOrientation.HORIZONTAL,
            hingeTopPx = 1000,
            hingeBottomPx = 1000,
            isSeparating = true,
        )
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = validFeature,
                windowHeightPx = 0,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = false,
                manualFullscreenOverride = false,
            ),
        )
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = validFeature,
                windowHeightPx = 2000,
                minPaneHeightPx = 0,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = false,
                manualFullscreenOverride = false,
            ),
        )
        // 负值坐标钳位到 0 后上半区高度不足 → 回退 Standard
        assertEquals(
            PlayerFoldableMode.Standard,
            resolvePlayerFoldableMode(
                feature = validFeature.copy(hingeTopPx = -100, hingeBottomPx = 200),
                windowHeightPx = 2000,
                minPaneHeightPx = 450,
                isInPictureInPictureMode = false,
                isInMultiWindowMode = false,
                manualFullscreenOverride = false,
            ),
        )
        // 倒置折痕坐标（bottom < top）安全钳位为 0px 软折痕，不产生负高度
        val inverted = resolvePlayerFoldableMode(
            feature = validFeature.copy(hingeTopPx = 1000, hingeBottomPx = 800),
            windowHeightPx = 2000,
            minPaneHeightPx = 450,
            isInPictureInPictureMode = false,
            isInMultiWindowMode = false,
            manualFullscreenOverride = false,
        ) as PlayerFoldableMode.Tabletop
        assertEquals(1000, inverted.hingeTopPx)
        assertEquals(1000, inverted.hingeBottomPx)
        assertEquals(0, inverted.hingeHeightPx)
    }

    @Test
    fun nextManualLandscapeOverride_releasesLockOnLargeScreen_togglesOnPhone() {
        // 普通直板机：始终在横屏与竖屏间切换
        assertEquals(
            true,
            nextManualLandscapeOverride(
                allowNaturalOrientation = false,
                currentEffectiveLandscape = false,
                currentManualOverride = null,
            ),
        )
        assertEquals(
            false,
            nextManualLandscapeOverride(
                allowNaturalOrientation = false,
                currentEffectiveLandscape = true,
                currentManualOverride = true,
            ),
        )
        // 折叠屏/大屏：首次点击手动锁定目标方向，再次点击释放回 null（恢复自然方向）
        assertEquals(
            true,
            nextManualLandscapeOverride(
                allowNaturalOrientation = true,
                currentEffectiveLandscape = false,
                currentManualOverride = null,
            ),
        )
        assertEquals(
            null,
            nextManualLandscapeOverride(
                allowNaturalOrientation = true,
                currentEffectiveLandscape = true,
                currentManualOverride = true,
            ),
        )
        assertEquals(
            false,
            nextManualLandscapeOverride(
                allowNaturalOrientation = true,
                currentEffectiveLandscape = true,
                currentManualOverride = null,
            ),
        )
        assertEquals(
            null,
            nextManualLandscapeOverride(
                allowNaturalOrientation = true,
                currentEffectiveLandscape = false,
                currentManualOverride = false,
            ),
        )
    }
}
