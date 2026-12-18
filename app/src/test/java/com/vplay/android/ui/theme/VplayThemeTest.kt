/*
 * 创建时间：2026-11-22 13:33:00
 *
 * VplayTheme 莫奈动态取色与主题色回退测试：覆盖桌面壁纸种子挑选、OKLCH 色板派生、全局开关关闭与取色失效回退路径。
 */

package com.vplay.android.ui.theme

import android.os.Build
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VplayThemeTest {

    @Test
    fun shouldUseDynamicColor_requiresBothSwitchAndApi27() {
        assertTrue(shouldUseDynamicColor(monetColorEnabled = true, sdkInt = Build.VERSION_CODES.O_MR1))
        assertTrue(shouldUseDynamicColor(monetColorEnabled = true, sdkInt = Build.VERSION_CODES.S))
        assertFalse(shouldUseDynamicColor(monetColorEnabled = false, sdkInt = Build.VERSION_CODES.S))
        assertFalse(shouldUseDynamicColor(monetColorEnabled = true, sdkInt = Build.VERSION_CODES.O))
    }

    @Test
    fun selectWallpaperMonetSeed_picksChromaticWallpaperColorsAndRejectsGrayscale() {
        // 1. 桌面壁纸返回紫色 + 珊瑚红 + 玫瑰褐 → 优先采用主色紫，保留次/三色
        val seed = selectWallpaperMonetSeed(
            listOf(0xFF794EBE.toInt(), 0xFFC76E63.toInt(), 0xFF88505B.toInt()),
        )
        assertEquals(
            WallpaperMonetSeed(
                primaryArgb = 0xFF794EBE.toInt(),
                secondaryArgb = 0xFFC76E63.toInt(),
                tertiaryArgb = 0xFF88505B.toInt(),
            ),
            seed,
        )

        // 2. 第一候选为深灰无彩色，第二候选为有彩色 → 自动提升有彩色为主种子
        val promoted = selectWallpaperMonetSeed(
            listOf(0xFF2D2C30.toInt(), 0xFF794EBE.toInt()),
        )
        assertNotNull(promoted)
        assertEquals(0xFF794EBE.toInt(), promoted?.primaryArgb)

        // 3. 全部为黑白灰无彩色或空列表（莫奈取色失效）→ 返回 null 触发默认主题色回退
        assertNull(selectWallpaperMonetSeed(emptyList()))
        assertNull(selectWallpaperMonetSeed(listOf(0xFF000000.toInt(), 0xFF808080.toInt(), 0xFFFFFFFF.toInt())))
    }

    @Test
    fun parseOemWallpaperSeedArgb_extractsPrimaryArgbFromOemString() {
        assertEquals(0xFF794EBE.toInt(), parseOemWallpaperSeedArgb("-8827202&0&211749418"))
        assertNull(parseOemWallpaperSeedArgb(null))
        assertNull(parseOemWallpaperSeedArgb(""))
        assertNull(parseOemWallpaperSeedArgb("invalid"))
    }

    @Test
    fun buildWallpaperMonetColorScheme_generatesDistinctReadableWallpaperScheme() {
        val purpleSeed = WallpaperMonetSeed(
            primaryArgb = 0xFF794EBE.toInt(),
            secondaryArgb = 0xFFC76E63.toInt(),
            tertiaryArgb = 0xFF88505B.toInt(),
        )
        val lightScheme = buildWallpaperMonetColorScheme(seed = purpleSeed, darkTheme = false)
        val darkScheme = buildWallpaperMonetColorScheme(seed = purpleSeed, darkTheme = true)

        // 桌面紫色壁纸派生的主色与容器必须明显区别于默认蓝色主题，且 secondaryContainer 保持同色相低饱和、不混入次色珊瑚粉
        assertNotEquals(LightPrimary, lightScheme.primary)
        assertTrue(lightScheme.primary.red > lightScheme.primary.green)
        assertTrue(lightScheme.primary.blue > lightScheme.primary.green)
        assertTrue(lightScheme.primaryContainer.blue > lightScheme.primaryContainer.green)
        assertTrue(lightScheme.secondaryContainer.blue > lightScheme.secondaryContainer.red)
        assertNotEquals(DarkPrimary, darkScheme.primary)
        assertTrue(darkScheme.primary.blue > darkScheme.primary.green)
        assertTrue(darkScheme.secondaryContainer.blue > darkScheme.secondaryContainer.red)
    }

    @Test
    fun resolveVplayColorScheme_usesDynamicWhenEnabledAndAvailable() {
        val dynamicPrimary = Color(0xFF2E8B57)
        val dynamicLight = lightColorScheme(primary = dynamicPrimary)
        val dynamicDark = darkColorScheme(primary = dynamicPrimary)

        val light = resolveVplayColorScheme(
            darkTheme = false,
            monetColorEnabled = true,
            sdkInt = Build.VERSION_CODES.O_MR1,
        ) { dynamicLight }
        val dark = resolveVplayColorScheme(
            darkTheme = true,
            monetColorEnabled = true,
            sdkInt = Build.VERSION_CODES.O_MR1,
        ) { dynamicDark }

        assertEquals(dynamicPrimary, light.primary)
        assertEquals(dynamicPrimary, dark.primary)
    }

    @Test
    fun resolveVplayColorScheme_fallsBackToDefaultThemeWhenDisabledOrMonetFails() {
        val dynamicPrimary = Color(0xFF2E8B57)
        val dynamicLight = lightColorScheme(primary = dynamicPrimary)

        // 1. 用户在设置页关闭全局莫奈取色 → 回退默认主题色（VplayBlue / DarkPrimary）
        val disabledLight = resolveVplayColorScheme(
            darkTheme = false,
            monetColorEnabled = false,
            sdkInt = Build.VERSION_CODES.S,
        ) { dynamicLight }
        val disabledDark = resolveVplayColorScheme(
            darkTheme = true,
            monetColorEnabled = false,
            sdkInt = Build.VERSION_CODES.S,
        ) { dynamicLight }
        assertEquals(LightPrimary, disabledLight.primary)
        assertEquals(LightSurfaceContainer, disabledLight.surfaceContainer)
        assertEquals(LightSurfaceContainerHighest, disabledLight.surfaceContainerHighest)
        assertEquals(DarkPrimary, disabledDark.primary)
        assertEquals(DarkSurfaceContainer, disabledDark.surfaceContainer)
        assertEquals(DarkSurfaceContainerHighest, disabledDark.surfaceContainerHighest)

        // 2. 系统版本低于 Android 8.1（无 WallpaperColors 能力）→ 回退默认主题色
        val legacyLight = resolveVplayColorScheme(
            darkTheme = false,
            monetColorEnabled = true,
            sdkInt = Build.VERSION_CODES.O,
        ) { dynamicLight }
        assertEquals(LightPrimary, legacyLight.primary)

        // 3. 桌面壁纸莫奈取色抛异常或返回 null（失效/黑白灰壁纸）→ 安全回退默认主题色
        val thrownLight = resolveVplayColorScheme(
            darkTheme = false,
            monetColorEnabled = true,
            sdkInt = Build.VERSION_CODES.S,
        ) { throw IllegalStateException("dynamic palette unavailable") }
        val nullDark = resolveVplayColorScheme(
            darkTheme = true,
            monetColorEnabled = true,
            sdkInt = Build.VERSION_CODES.S,
        ) { null }
        assertEquals(LightPrimary, thrownLight.primary)
        assertEquals(DarkPrimary, nullDark.primary)
    }
}
