/*
 * 创建时间：2026-06-29 00:00:00
 *
 * 启动鉴权路由测试：Splash 阶段完成会话读取后再决定真实首页。
 */

package com.vplay.android

import android.content.pm.ActivityInfo
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.test.FakeSessionRepository
import com.vplay.android.ui.navigation.Routes
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityStartupTest {

    @Test
    fun resolveStartupState_withSavedSession_returnsHome() = runTest {
        val state = resolveStartupState(
            FakeSessionRepository(savedSession = testSession),
        )

        assertEquals(StartupState.Ready(Routes.HOME), state)
    }

    @Test
    fun resolveStartupState_withoutSavedSession_returnsLogin() = runTest {
        val state = resolveStartupState(
            FakeSessionRepository(savedSession = null),
        )

        assertEquals(StartupState.Ready(Routes.LOGIN), state)
    }

    @Test
    fun resolveStartupState_whenSessionReadFails_returnsError() = runTest {
        val state = resolveStartupState(
            FakeSessionRepository(loadException = IllegalStateException("session failed")),
        )

        assertTrue(state is StartupState.Error)
        // 英文/框架原文不上屏，中文兜底
        assertEquals("会话读取失败，请重试", (state as StartupState.Error).message)
    }

    @Test
    fun shouldEnterPictureInPicture_requiresActivePlayback() {
        assertFalse(shouldEnterPictureInPicture(playbackActive = false, alreadyInPictureInPicture = false))
        assertFalse(shouldEnterPictureInPicture(playbackActive = true, alreadyInPictureInPicture = true))
        assertTrue(shouldEnterPictureInPicture(playbackActive = true, alreadyInPictureInPicture = false))
    }

    @Test
    fun shouldReapplyPlaybackImmersiveChrome_onlyActiveDuringNonEndedPlayback() {
        assertTrue(shouldReapplyPlaybackImmersiveChrome(playbackUiActive = true, playbackEndedChrome = false))
        assertFalse(shouldReapplyPlaybackImmersiveChrome(playbackUiActive = true, playbackEndedChrome = true))
        assertFalse(shouldReapplyPlaybackImmersiveChrome(playbackUiActive = false, playbackEndedChrome = false))
    }

    @Test
    fun shouldApplyPlaybackEndedChrome_ignoresCallbacksAfterExitingPlayer() {
        assertTrue(shouldApplyPlaybackEndedChrome(playbackUiActive = true))
        assertFalse(shouldApplyPlaybackEndedChrome(playbackUiActive = false))
    }

    @Test
    fun shouldUseLightSystemBarAppearance_keepsLightIconsOnDarkEndedPlayerEvenInLightTheme() {
        // 浅色主题主界面使用深色图标（light appearance = true），深色主题使用浅色图标
        assertTrue(shouldUseLightSystemBarAppearance(isNightMode = false, forceDarkBackground = false))
        assertFalse(shouldUseLightSystemBarAppearance(isNightMode = true, forceDarkBackground = false))
        // 片尾仍停在黑底播放页：无论系统日夜均强制浅色图标，避免黑底暗字不可读
        assertFalse(shouldUseLightSystemBarAppearance(isNightMode = false, forceDarkBackground = true))
        assertFalse(shouldUseLightSystemBarAppearance(isNightMode = true, forceDarkBackground = true))
    }

    @Test
    fun playerFollowsSensorOnPhoneAndSystemOnLargeScreenUnlessManuallyRotated() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR,
            resolvePlayerRequestedOrientation(allowNaturalOrientation = false, manualLandscapeOverride = null),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            resolvePlayerRequestedOrientation(allowNaturalOrientation = true, manualLandscapeOverride = null),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            resolvePlayerRequestedOrientation(allowNaturalOrientation = false, manualLandscapeOverride = true),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            resolvePlayerRequestedOrientation(allowNaturalOrientation = true, manualLandscapeOverride = false),
        )
    }

    @Test
    fun endedPlaybackFollowsDisplayChangesAndIgnoresOldManualAndLockedState() {
        fun endedOrientation(largeScreen: Boolean, managed: Boolean = false) =
            resolvePlayerRequestedOrientation(
                allowNaturalOrientation = largeScreen,
                manualLandscapeOverride = true,
                screenLocked = true,
                windowManaged = managed,
                ended = true,
            )

        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, endedOrientation(false))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, endedOrientation(true))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, endedOrientation(false, managed = true))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, endedOrientation(false))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR, resolvePlayerRequestedOrientation(false, null))
    }

    @Test
    fun lockFreezesActualRotationEvenAfterManualTurnAndDefersToManagedWindows() {
        for (largeScreen in listOf(false, true)) {
            for (manual in listOf(null, false, true)) {
                assertEquals(
                    ActivityInfo.SCREEN_ORIENTATION_LOCKED,
                    resolvePlayerRequestedOrientation(largeScreen, manual, screenLocked = true),
                )
                assertEquals(
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                    resolvePlayerRequestedOrientation(largeScreen, manual, screenLocked = true, windowManaged = true),
                )
                assertEquals(
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                    resolvePlayerRequestedOrientation(largeScreen, manual, windowManaged = true),
                )
            }
        }
    }

    @Test
    fun clampPictureInPictureAspectRatioPair_clampsWidescreenAndUltraTallRatios() {
        assertEquals(null, clampPictureInPictureAspectRatioPair(0, 1080))
        assertEquals(null, clampPictureInPictureAspectRatioPair(1920, 0))
        // 常规 16:9 原样保留
        assertEquals(1920 to 1080, clampPictureInPictureAspectRatioPair(1920, 1080))
        // 2.40:1 宽银幕电影（3840x1600）钳位到系统上限 2.39:1，防止 IllegalArgumentException
        assertEquals(239 to 100, clampPictureInPictureAspectRatioPair(3840, 1600))
        // 超长竖屏（900x2200 = 0.409）钳位到系统下限 100:239
        assertEquals(100 to 239, clampPictureInPictureAspectRatioPair(900, 2200))
    }

    private companion object {
        val testSession = EmbySession(
            serverUrl = "https://emby.example.com",
            accessToken = "token",
            userId = "user-1",
        )
    }
}
