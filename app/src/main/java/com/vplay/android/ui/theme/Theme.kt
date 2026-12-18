/*
 * 创建时间：2026-06-24 18:00:00
 *
 * Vplay Compose 主题：使用标准 MaterialTheme 与统一 Typography/ColorScheme。
 *
 * 动态取色策略：
 * - Android 8.1+ (SDK 27+)：直接从 WallpaperManager 读取桌面壁纸主色生成 Material 3 色板，
 *   绕过部分 OEM ROM（如 ColorOS 默认未开壁纸取色时将 system_palette 锁死在默认蓝）的限制，
 *   并监听壁纸颜色变化与回到前台事件实时刷新
 * - 关闭莫奈取色、旧版本或壁纸无有效色彩/读取失败：回退 fallbackLightColors/fallbackDarkColors
 */

package com.vplay.android.ui.theme

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vplay.android.data.settings.DEFAULT_MONET_COLOR_ENABLED
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private val fallbackLightColors = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    // 显式指定 surfaceContainer 色阶，避免回退主题色时漏出 Material 3 默认紫色顶栏/控件底色
    surfaceDim = LightSurfaceDim,
    surfaceBright = LightSurfaceBright,
    surfaceContainerLowest = LightSurfaceContainerLowest,
    surfaceContainerLow = LightSurfaceContainerLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    inverseSurface = LightInverseSurface,
    inverseOnSurface = LightInverseOnSurface,
    inversePrimary = LightInversePrimary,
)

private val fallbackDarkColors = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceDim = DarkSurfaceDim,
    surfaceBright = DarkSurfaceBright,
    surfaceContainerLowest = DarkSurfaceContainerLowest,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    inverseSurface = DarkInverseSurface,
    inverseOnSurface = DarkInverseOnSurface,
    inversePrimary = DarkInversePrimary,
)

/** 全局莫奈取色状态：供详情页海报取色等子模块与根主题 VplayTheme 保持单源一致。 */
val LocalMonetColorEnabled = staticCompositionLocalOf { DEFAULT_MONET_COLOR_ENABLED }

/** 桌面壁纸采样最小有效色度（OKLCH C）：过滤纯黑/纯白/中性灰壁纸，触发默认主题色回退。 */
private const val MIN_WALLPAPER_SEED_CHROMA = 0.032f

internal data class WallpaperMonetSeed(
    val primaryArgb: Int,
    val secondaryArgb: Int? = null,
    val tertiaryArgb: Int? = null,
)

internal fun shouldUseDynamicColor(
    monetColorEnabled: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = monetColorEnabled && sdkInt >= Build.VERSION_CODES.O_MR1

internal fun resolveVplayColorScheme(
    darkTheme: Boolean,
    monetColorEnabled: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
    dynamicSchemeProvider: () -> ColorScheme?,
): ColorScheme {
    if (shouldUseDynamicColor(monetColorEnabled, sdkInt)) {
        runCatching(dynamicSchemeProvider).getOrNull()?.let { return it }
    }
    return if (darkTheme) fallbackDarkColors else fallbackLightColors
}

/**
 * 从候选壁纸颜色列表（按 primary → secondary → tertiary 优先级）挑选有效有彩种子。
 * 若全部候选均为无彩黑/白/灰或列表为空，返回 null 以回退应用默认主题色。
 */
internal fun selectWallpaperMonetSeed(candidates: List<Int>): WallpaperMonetSeed? {
    val chromatic = candidates.filter { argb ->
        srgbToOklch(argb).chroma >= MIN_WALLPAPER_SEED_CHROMA
    }
    val primary = chromatic.firstOrNull() ?: return null
    return WallpaperMonetSeed(
        primaryArgb = primary,
        secondaryArgb = chromatic.getOrNull(1),
        tertiaryArgb = chromatic.getOrNull(2),
    )
}

/**
 * 解析 ColorOS 等 ROM 写入 `Settings.System("wall_paper_seed_color")` 的壁纸种子串
 * （格式如 `"-8827202&0&211749418"`），作为动态视频壁纸下 `getWallpaperColors` 为空时的兜底。
 */
internal fun parseOemWallpaperSeedArgb(raw: String?): Int? {
    if (raw.isNullOrBlank()) return null
    val firstToken = raw.substringBefore('&').trim()
    val parsed = firstToken.toLongOrNull() ?: return null
    val argb = parsed.toInt()
    return if ((argb ushr 24) == 0) (argb or (0xFF shl 24)) else argb
}

private fun extractSeedFromWallpaperColors(wallpaperColors: WallpaperColors?): WallpaperMonetSeed? {
    if (wallpaperColors == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
    val candidates = buildList {
        add(wallpaperColors.primaryColor.toArgb())
        wallpaperColors.secondaryColor?.let { add(it.toArgb()) }
        wallpaperColors.tertiaryColor?.let { add(it.toArgb()) }
    }
    return selectWallpaperMonetSeed(candidates)
}

private fun extractWallpaperMonetSeed(context: Context): WallpaperMonetSeed? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
    return runCatching {
        val manager = WallpaperManager.getInstance(context)
        val wallpaperColors = manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            ?: manager.getWallpaperColors(WallpaperManager.FLAG_LOCK)
        extractSeedFromWallpaperColors(wallpaperColors) ?: run {
            val oemRaw = runCatching {
                Settings.System.getString(context.contentResolver, "wall_paper_seed_color")
            }.getOrNull()
            parseOemWallpaperSeedArgb(oemRaw)?.let { selectWallpaperMonetSeed(listOf(it)) }
        }
    }.getOrNull()
}

@Composable
private fun rememberWallpaperMonetSeed(
    context: Context,
    enabled: Boolean,
): WallpaperMonetSeed? {
    var seed by remember(context, enabled) {
        mutableStateOf(if (enabled) extractWallpaperMonetSeed(context) else null)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(context, enabled, lifecycleOwner) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            seed = null
            onDispose {}
        } else {
            val manager = runCatching { WallpaperManager.getInstance(context) }.getOrNull()
            val colorsListener = WallpaperManager.OnColorsChangedListener { colors: WallpaperColors?, which: Int ->
                if ((which and (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)) != 0) {
                    seed = extractSeedFromWallpaperColors(colors) ?: extractWallpaperMonetSeed(context)
                }
            }
            runCatching {
                manager?.addOnColorsChangedListener(colorsListener, Handler(Looper.getMainLooper()))
            }
            // 仅在经历过 ON_PAUSE 后重新回到前台时重读壁纸色，避免首次注册观察者时重复同步 IPC
            var hasPaused = false
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> hasPaused = true
                    Lifecycle.Event.ON_RESUME -> {
                        if (hasPaused) {
                            hasPaused = false
                            seed = extractWallpaperMonetSeed(context)
                        }
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
                runCatching { manager?.removeOnColorsChangedListener(colorsListener) }
            }
        }
    }
    return seed
}

/**
 * 基于感知均匀的 OKLCH 色彩空间，从桌面壁纸种子色生成完整的 Material 3 Light/Dark ColorScheme。
 */
internal fun buildWallpaperMonetColorScheme(
    seed: WallpaperMonetSeed,
    darkTheme: Boolean,
): ColorScheme {
    val primaryOklch = srgbToOklch(seed.primaryArgb)
    val hP = primaryOklch.hueRadians
    val cPrimary = primaryOklch.chroma.coerceIn(0.09f, 0.128f)

    // 对齐 Material 3 SchemeTonalSpot：secondary/secondaryContainer 与 primary 固定同色相并压低色度，
    // 避免把壁纸第二颜色（如珊瑚粉）混入滑块未激活轨道造成撞色
    val hS = hP
    val cSecondary = 0.028f

    val tertiaryOklch = (seed.tertiaryArgb ?: seed.secondaryArgb)?.let(::srgbToOklch)
    val hT = if (tertiaryOklch != null && tertiaryOklch.chroma >= MIN_WALLPAPER_SEED_CHROMA) {
        tertiaryOklch.hueRadians
    } else {
        hP + 1.0471976f
    }
    val cTertiary = 0.056f

    val cNeutral = 0.010f
    val cNeutralVariant = 0.022f

    return if (!darkTheme) {
        lightColorScheme(
            primary = oklchToneColor(48f, cPrimary, hP),
            onPrimary = Color.White,
            primaryContainer = oklchToneColor(90.5f, cPrimary * 0.52f, hP),
            onPrimaryContainer = oklchToneColor(22f, cPrimary * 0.78f, hP),
            inversePrimary = oklchToneColor(80f, cPrimary * 0.75f, hP),
            secondary = oklchToneColor(48f, cSecondary, hS),
            onSecondary = Color.White,
            secondaryContainer = oklchToneColor(91f, cSecondary * 0.85f, hS),
            onSecondaryContainer = oklchToneColor(22f, cSecondary, hS),
            tertiary = oklchToneColor(48f, cTertiary, hT),
            onTertiary = Color.White,
            tertiaryContainer = oklchToneColor(90f, cTertiary * 0.75f, hT),
            onTertiaryContainer = oklchToneColor(22f, cTertiary * 0.90f, hT),
            background = oklchToneColor(98.5f, cNeutral, hP),
            onBackground = oklchToneColor(18f, cNeutral * 1.2f, hP),
            surface = oklchToneColor(98.5f, cNeutral, hP),
            onSurface = oklchToneColor(18f, cNeutral * 1.2f, hP),
            surfaceVariant = oklchToneColor(91f, cNeutralVariant, hP),
            onSurfaceVariant = oklchToneColor(38f, cNeutralVariant * 1.1f, hP),
            surfaceDim = oklchToneColor(88f, cNeutral * 1.3f, hP),
            surfaceBright = oklchToneColor(98.5f, cNeutral, hP),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = oklchToneColor(96.5f, cNeutral * 1.2f, hP),
            surfaceContainer = oklchToneColor(94.5f, cNeutral * 1.4f, hP),
            surfaceContainerHigh = oklchToneColor(92.5f, cNeutral * 1.5f, hP),
            surfaceContainerHighest = oklchToneColor(90.5f, cNeutral * 1.6f, hP),
            outline = oklchToneColor(54f, cNeutralVariant, hP),
            outlineVariant = oklchToneColor(82f, cNeutralVariant, hP),
            inverseSurface = oklchToneColor(26f, cNeutral * 1.2f, hP),
            inverseOnSurface = oklchToneColor(95f, cNeutral, hP),
            error = LightError,
            onError = LightOnError,
            errorContainer = LightErrorContainer,
            onErrorContainer = LightOnErrorContainer,
        )
    } else {
        darkColorScheme(
            primary = oklchToneColor(80f, cPrimary * 0.75f, hP),
            onPrimary = oklchToneColor(24f, cPrimary * 0.85f, hP),
            primaryContainer = oklchToneColor(33f, cPrimary * 0.85f, hP),
            onPrimaryContainer = oklchToneColor(90f, cPrimary * 0.58f, hP),
            inversePrimary = oklchToneColor(48f, cPrimary, hP),
            secondary = oklchToneColor(80f, cSecondary, hS),
            onSecondary = oklchToneColor(24f, cSecondary, hS),
            secondaryContainer = oklchToneColor(33f, cSecondary, hS),
            onSecondaryContainer = oklchToneColor(90f, cSecondary * 0.85f, hS),
            tertiary = oklchToneColor(80f, cTertiary * 0.85f, hT),
            onTertiary = oklchToneColor(24f, cTertiary * 0.90f, hT),
            tertiaryContainer = oklchToneColor(33f, cTertiary * 0.90f, hT),
            onTertiaryContainer = oklchToneColor(90f, cTertiary * 0.75f, hT),
            background = oklchToneColor(17f, cNeutral, hP),
            onBackground = oklchToneColor(90f, cNeutral, hP),
            surface = oklchToneColor(17f, cNeutral, hP),
            onSurface = oklchToneColor(90f, cNeutral, hP),
            surfaceVariant = oklchToneColor(35f, cNeutralVariant, hP),
            onSurfaceVariant = oklchToneColor(82f, cNeutralVariant, hP),
            surfaceDim = oklchToneColor(15f, cNeutral, hP),
            surfaceBright = oklchToneColor(32f, cNeutral * 1.2f, hP),
            surfaceContainerLowest = oklchToneColor(12f, cNeutral, hP),
            surfaceContainerLow = oklchToneColor(19f, cNeutral, hP),
            surfaceContainer = oklchToneColor(22f, cNeutral * 1.2f, hP),
            surfaceContainerHigh = oklchToneColor(26f, cNeutral * 1.3f, hP),
            surfaceContainerHighest = oklchToneColor(30f, cNeutral * 1.4f, hP),
            outline = oklchToneColor(62f, cNeutralVariant, hP),
            outlineVariant = oklchToneColor(35f, cNeutralVariant, hP),
            inverseSurface = oklchToneColor(90f, cNeutral, hP),
            inverseOnSurface = oklchToneColor(24f, cNeutral * 1.2f, hP),
            error = DarkError,
            onError = DarkOnError,
            errorContainer = DarkErrorContainer,
            onErrorContainer = DarkOnErrorContainer,
        )
    }
}

private data class Oklch(
    val lightness: Float,
    val chroma: Float,
    val hueRadians: Float,
)

private fun srgbChannelToLinear(channel: Float): Float =
    if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)

private fun linearChannelToSrgb(channel: Float): Float {
    val clamped = channel.coerceIn(0f, 1f)
    return if (clamped <= 0.0031308f) 12.92f * clamped else 1.055f * clamped.pow(1f / 2.4f) - 0.055f
}

private fun srgbToOklch(argb: Int): Oklch {
    val r = srgbChannelToLinear(((argb ushr 16) and 0xFF) / 255f)
    val g = srgbChannelToLinear(((argb ushr 8) and 0xFF) / 255f)
    val b = srgbChannelToLinear((argb and 0xFF) / 255f)
    val l = 0.41222146f * r + 0.53633255f * g + 0.051445995f * b
    val m = 0.2119035f * r + 0.6806995f * g + 0.10739696f * b
    val s = 0.08830246f * r + 0.28171885f * g + 0.6299787f * b
    val lRoot = cbrt(l)
    val mRoot = cbrt(m)
    val sRoot = cbrt(s)
    val okL = 0.21045426f * lRoot + 0.7936178f * mRoot - 0.004072047f * sRoot
    val okA = 1.9779985f * lRoot - 2.4285922f * mRoot + 0.4505937f * sRoot
    val okB = 0.025904037f * lRoot + 0.78277177f * mRoot - 0.80867577f * sRoot
    return Oklch(
        lightness = okL,
        chroma = hypot(okA, okB),
        hueRadians = atan2(okB, okA),
    )
}

private fun oklchToLinearRgb(l: Float, c: Float, h: Float): FloatArray {
    val a = c * cos(h)
    val b = c * sin(h)
    val lRoot = l + 0.39633778f * a + 0.21580376f * b
    val mRoot = l - 0.105561346f * a - 0.06385417f * b
    val sRoot = l - 0.08948418f * a - 1.2914855f * b
    val lLin = lRoot * lRoot * lRoot
    val mLin = mRoot * mRoot * mRoot
    val sLin = sRoot * sRoot * sRoot
    return floatArrayOf(
        4.0767417f * lLin - 3.3077116f * mLin + 0.23096994f * sLin,
        -1.268438f * lLin + 2.6097574f * mLin - 0.34131938f * sLin,
        -0.0041960864f * lLin - 0.7034186f * mLin + 1.7076147f * sLin,
    )
}

private fun oklchToneColor(tone: Float, targetChroma: Float, hueRadians: Float): Color {
    val l = (tone / 100f).coerceIn(0f, 1f)
    var lo = 0f
    var hi = targetChroma.coerceAtLeast(0f)
    repeat(12) {
        val mid = (lo + hi) * 0.5f
        val rgb = oklchToLinearRgb(l, mid, hueRadians)
        if (rgb[0] in 0f..1f && rgb[1] in 0f..1f && rgb[2] in 0f..1f) {
            lo = mid
        } else {
            hi = mid
        }
    }
    val rgb = oklchToLinearRgb(l, lo, hueRadians)
    val r = (linearChannelToSrgb(rgb[0]) * 255f).roundToInt().coerceIn(0, 255)
    val g = (linearChannelToSrgb(rgb[1]) * 255f).roundToInt().coerceIn(0, 255)
    val b = (linearChannelToSrgb(rgb[2]) * 255f).roundToInt().coerceIn(0, 255)
    return Color(red = r, green = g, blue = b)
}

@Composable
fun VplayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = DEFAULT_MONET_COLOR_ENABLED,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val wallpaperSeed = rememberWallpaperMonetSeed(
        context = context,
        enabled = dynamicColor,
    )
    val colorScheme = remember(darkTheme, dynamicColor, wallpaperSeed) {
        resolveVplayColorScheme(
            darkTheme = darkTheme,
            monetColorEnabled = dynamicColor,
        ) {
            wallpaperSeed?.let { seed ->
                buildWallpaperMonetColorScheme(seed = seed, darkTheme = darkTheme)
            }
        }
    }

    CompositionLocalProvider(LocalMonetColorEnabled provides dynamicColor) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = VplayTypography,
            shapes = VplayShapes,
            content = content,
        )
    }
}
