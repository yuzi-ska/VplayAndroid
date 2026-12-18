/*
 * 创建时间：2026-09-25 12:45:00
 *
 * 视频显示矩形纯逻辑：按当前「画面比例」模式算出弹幕可用的视频展示带。
 *
 * 为什么需要它：弹幕图层按容器整屏排版会把弹幕画到黑边甚至状态栏区域；
 * 轨道数、左右速度与绘制位置都必须以视频矩形为准，并把绘制裁剪在矩形内。
 *
 * 各模式：
 * - FIT 自适应 / STRETCH 拉伸铺满 / CROP 裁剪铺满：都按片源比例 contain。
 *   拉伸/裁剪只是画面形变，弹幕布局不跟随形变——跟随会复发「弹幕顶到屏幕最上沿、
 *   压住顶栏/状态栏区域」的旧问题（2026-10-05 回归修复），保持展示带与自适应一致。
 * - RATIO_16_9 / RATIO_4_3：视频渲染在容器内居中的固定比例窗口里，弹幕随之收进窗口
 *   （视频比例与窗口不一致时，再在窗口内 contain 一次）
 */

package com.vplay.android.ui.player.danmaku

import com.vplay.android.data.settings.DisplayAspectMode

/** 视频显示矩形（像素，容器坐标系） */
internal data class DanmakuVideoRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** 容器内不可见的退化矩形：尺寸未知时调用方应跳过绘制 */
    val isValid: Boolean get() = width > 0f && height > 0f
}

/**
 * 计算视频矩形。
 * 容器与视频都按 contain 处理——宽高比更宽的片源左右贴边、上下留黑边，反之亦然；
 * 固定比例模式先求出居中窗口，再对窗口做同一步 contain。
 */
internal fun danmakuVideoRect(
    containerWidthPx: Float,
    containerHeightPx: Float,
    videoWidth: Int,
    videoHeight: Int,
    mode: DisplayAspectMode = DisplayAspectMode.FIT,
): DanmakuVideoRect {
    if (containerWidthPx <= 0f || containerHeightPx <= 0f) {
        return DanmakuVideoRect(0f, 0f, 0f, 0f)
    }
    when (mode) {
        DisplayAspectMode.RATIO_16_9,
        DisplayAspectMode.RATIO_4_3,
        -> {
            val windowAspect = fixedWindowAspect(mode)
            val window = containRect(
                containerWidthPx,
                containerHeightPx,
                windowAspect,
                offsetLeft = 0f,
                offsetTop = 0f,
            )
            if (videoWidth <= 0 || videoHeight <= 0) return window
            return containRect(
                window.width,
                window.height,
                videoWidth.toFloat() / videoHeight.toFloat(),
                offsetLeft = window.left,
                offsetTop = window.top,
            )
        }
        DisplayAspectMode.FIT,
        DisplayAspectMode.STRETCH,
        DisplayAspectMode.CROP,
        -> Unit
    }
    if (videoWidth <= 0 || videoHeight <= 0) {
        return DanmakuVideoRect(0f, 0f, containerWidthPx, containerHeightPx)
    }
    return containRect(
        containerWidthPx,
        containerHeightPx,
        videoWidth.toFloat() / videoHeight.toFloat(),
        offsetLeft = 0f,
        offsetTop = 0f,
    )
}

private fun fixedWindowAspect(mode: DisplayAspectMode): Float = when (mode) {
    DisplayAspectMode.RATIO_16_9 -> 16f / 9f
    DisplayAspectMode.RATIO_4_3 -> 4f / 3f
    else -> error("not a fixed-ratio mode: $mode")
}

/** 在 [containerWidthPx] x [containerHeightPx] 内居中的 contain 矩形，再整体平移偏移量 */
private fun containRect(
    containerWidthPx: Float,
    containerHeightPx: Float,
    aspect: Float,
    offsetLeft: Float,
    offsetTop: Float,
): DanmakuVideoRect {
    val containerAspect = containerWidthPx / containerHeightPx
    return if (aspect > containerAspect) {
        // 内容更宽：左右贴边，上下居中
        val height = containerWidthPx / aspect
        val top = (containerHeightPx - height) / 2f
        DanmakuVideoRect(offsetLeft, offsetTop + top, offsetLeft + containerWidthPx, offsetTop + top + height)
    } else {
        // 内容更高（或等宽高比）：上下贴边，左右居中
        val width = containerHeightPx * aspect
        val left = (containerWidthPx - width) / 2f
        DanmakuVideoRect(offsetLeft + left, offsetTop, offsetLeft + left + width, offsetTop + containerHeightPx)
    }
}
