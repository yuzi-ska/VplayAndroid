/*
 * 创建时间：2026-11-26 16:22:00
 *
 * 响应式窗口分级与大屏布局策略：统一收口折叠屏展开态/平板的断点判定、
 * 网格列数与主界面方向策略，手机端（<600dp）维持既有竖屏与 3 列观感不变。
 */

package com.vplay.android.ui.components

import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import kotlin.math.roundToInt

/** 折叠屏展开内屏与平板断点（dp），对齐 Material 3 Medium/Expanded 与 Android 16 大屏阈值 */
internal const val LARGE_SCREEN_WIDTH_DP = 600
internal const val EXTRA_WIDE_SCREEN_WIDTH_DP = 840

/** 当前应用窗口可用宽度（dp），基于窗口容器尺寸而非整屏配置，适配分屏与折叠屏展开态。 */
@Composable
internal fun currentWindowWidthDp(): Int {
    val widthPx = LocalWindowInfo.current.containerSize.width
    val density = LocalDensity.current.density
    return if (density > 0f) (widthPx / density).toInt() else 0
}

/** 当前应用窗口可用高度（dp），与 [currentWindowWidthDp] 同源，避免混用整屏配置。 */
@Composable
internal fun currentWindowHeightDp(): Int {
    val heightPx = LocalWindowInfo.current.containerSize.height
    val density = LocalDensity.current.density
    return if (density > 0f) (heightPx / density).toInt() else 0
}

internal fun isExpandedWidth(screenWidthDp: Int): Boolean =
    screenWidthDp >= LARGE_SCREEN_WIDTH_DP

/**
 * 竖版海报网格列数：
 * - 手机 / 折叠屏合盖外屏（<600dp）：维持既有 3 列；
 * - 折叠屏展开态 / 小平板（600..839dp）：4 列；
 * - 横屏大屏 / 大平板（>=840dp）：5 列。
 */
internal fun adaptivePosterGridColumns(screenWidthDp: Int): Int = when {
    screenWidthDp >= EXTRA_WIDE_SCREEN_WIDTH_DP -> 5
    screenWidthDp >= LARGE_SCREEN_WIDTH_DP -> 4
    else -> 3
}

/**
 * 非播放页方向策略：
 * - 手机 / 折叠屏合盖外屏（smallestScreenWidthDp < 600）：固定竖屏；
 * - 折叠屏展开态 / 平板（>= 600）：使用 UNSPECIFIED 解除系统 Letterbox 黑边并适配 Android 16。
 */
internal fun resolveMainUiOrientation(smallestScreenWidthDp: Int): Int =
    if (smallestScreenWidthDp >= LARGE_SCREEN_WIDTH_DP) {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

/**
 * 计算方向策略应使用的物理显示区最小宽度（dp）。
 *
 * 在大屏 `ignoreOrientationRequest` 设备（如 Pixel Fold）上，合盖外屏锁定的 `PORTRAIT` 在展开到内屏时会先被
 * 系统竖向 Letterbox（例如 `2208×1840` 内屏上的 `1380×1840` 窗口，`sw=526dp < 600dp`），直接读
 * `Configuration.smallestScreenWidthDp` 会导致永久无法解开竖屏锁。结合 `computeMaximumWindowMetrics`
 * 提供的物理显示区短边（`mMaxBounds`）后，展开瞬间即可识别 `701dp >= 600dp` 并恢复 `UNSPECIFIED`。
 */
internal fun effectiveDisplaySmallestWidthDp(
    configSmallestScreenWidthDp: Int,
    maxWindowWidthPx: Int,
    maxWindowHeightPx: Int,
    density: Float,
): Int {
    val displayShortSideDp = if (maxWindowWidthPx > 0 && maxWindowHeightPx > 0 && density > 0f) {
        (minOf(maxWindowWidthPx, maxWindowHeightPx) / density).roundToInt()
    } else {
        0
    }
    return maxOf(configSmallestScreenWidthDp, displayShortSideDp)
}
