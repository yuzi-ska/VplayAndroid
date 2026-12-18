/*
 * 创建时间：2026-08-31 03:53:31
 *
 * 字幕 Cue 归一化：Cue 交给 PlayerView 渲染前的最后一道处理。
 *
 * 字幕规则见 docs/spec/frontend/subtitle-guidelines.md。
 * - 样式清理：剥离颜色、字体族与字符级字号 Span（破坏可读性的来源），
 *   但保留 ASS 作者字号与定位语义，字号只做上下限收敛
 * - 位图字幕宽高比修正：PGS/VobSub/DVB 位图按画布宽高比与 SubtitleView 宽高比
 *   独立映射，比例不一致时字形被非等比压扁，按等比缩放重写 bitmapHeight
 * - 字幕避让按渲染端实际测量的矩形找最近空隙，覆盖所有语言与定位方式；
 *   不猜自动换行高度、不按最大条目统一行距，也不按锚点/水平坐标分成互不检查的通道
 */

package com.vplay.android.playback

import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import kotlin.math.abs

internal fun normalizeSubtitleCues(
    cues: List<androidx.media3.common.text.Cue>,
): List<androidx.media3.common.text.Cue> =
    cues.map(::sanitizeSubtitleCueStyle)

private fun sanitizeSubtitleCueStyle(
    cue: androidx.media3.common.text.Cue,
): androidx.media3.common.text.Cue {
    if (cue.text == null) return cue

    val spannedText = cue.text as? Spanned
    val unsafeSpans = spannedText
        ?.getSpans(0, spannedText.length, Any::class.java)
        ?.filter(::isUnsafeSubtitleSpan)
        .orEmpty()
    val sanitizedTextSize = when (cue.textSizeType) {
        androidx.media3.common.text.Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        androidx.media3.common.text.Cue.TEXT_SIZE_TYPE_FRACTIONAL_IGNORE_PADDING,
        -> cue.textSize
            .takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(MIN_FRACTIONAL_SUBTITLE_SIZE, MAX_FRACTIONAL_SUBTITLE_SIZE)
            ?: androidx.media3.common.text.Cue.DIMEN_UNSET
        androidx.media3.common.text.Cue.TEXT_SIZE_TYPE_ABSOLUTE -> cue.textSize
            .takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(MIN_ABSOLUTE_SUBTITLE_SIZE_PX, MAX_ABSOLUTE_SUBTITLE_SIZE_PX)
            ?: androidx.media3.common.text.Cue.DIMEN_UNSET
        else -> androidx.media3.common.text.Cue.DIMEN_UNSET
    }
    if (
        unsafeSpans.isEmpty() &&
        !cue.windowColorSet &&
        sanitizedTextSize == cue.textSize
    ) return cue

    val builder = cue.buildUpon().clearWindowColor()
    if (sanitizedTextSize != cue.textSize) {
        builder.setTextSize(
            sanitizedTextSize,
            if (sanitizedTextSize == androidx.media3.common.text.Cue.DIMEN_UNSET) {
                androidx.media3.common.text.Cue.TYPE_UNSET
            } else {
                cue.textSizeType
            },
        )
    }
    if (spannedText != null && unsafeSpans.isNotEmpty()) {
        val sanitizedText = SpannableString(spannedText)
        unsafeSpans.forEach(sanitizedText::removeSpan)
        builder.setText(sanitizedText)
    }
    return builder.build()
}

private fun isUnsafeSubtitleSpan(span: Any): Boolean =
    span is ForegroundColorSpan ||
        span is BackgroundColorSpan ||
        span is TypefaceSpan ||
        span is AbsoluteSizeSpan ||
        span is RelativeSizeSpan

/**
 * 位图字幕（PGS/VobSub/DVB）宽高比修正：SubtitlePainter 把位图画布的宽与高分别映射到
 * SubtitleView 的宽高，画布宽高比与视图宽高比不一致时（例如 16:9 画布的原盘 PGS 落在
 * 2.39:1 视频的内容框内），位图被非等比拉伸——实测银翼杀手 2049 国配 PGS 字形在
 * 1920x799 视图内为 48x40px（w/h 1.22，竖向被压到 74%），同屏系统文本均 ≈1.0。
 * 修正让渲染高度跟随渲染宽度等比，等效「画布宽度与视图宽度 1:1 映射」的等比缩放；
 * 两者宽高比一致时（常规 16:9 内容 + 16:9 画布）修正值与原值相同，天然 no-op。
 */
internal fun correctBitmapCueAspects(
    cues: List<androidx.media3.common.text.Cue>,
    viewWidthPx: Int,
    viewHeightPx: Int,
): List<androidx.media3.common.text.Cue> {
    var changed = false
    val corrected = cues.map { cue ->
        val bitmap = cue.bitmap ?: return@map cue
        // bitmapHeight 未设置时 SubtitlePainter 本就按 bitmap 宽高比缩放，无需修正
        if (cue.bitmapHeight == androidx.media3.common.text.Cue.DIMEN_UNSET) return@map cue
        val target = correctedBitmapHeightFraction(
            viewWidthPx = viewWidthPx,
            viewHeightPx = viewHeightPx,
            cueSizeFraction = cue.size,
            bitmapWidthPx = bitmap.width,
            bitmapHeightPx = bitmap.height,
        ) ?: return@map cue
        if (abs(cue.bitmapHeight - target) < BITMAP_HEIGHT_EPSILON) return@map cue
        changed = true
        cue.buildUpon().setBitmapHeight(target).build()
    }
    return if (changed) corrected else cues
}

/**
 * 等比重写后的 bitmapHeight（相对视图高度的比例）；无法修正时返回 null。
 *
 * SubtitlePainter 的映射为：渲染宽度 = viewWidthPx × cue.sizeFraction，
 * 渲染高度 = viewHeightPx × bitmapHeight。令渲染高度与渲染宽度等比
 * （高/宽 = bitmapH/bitmapW），得到比例 = 渲染宽度 × bitmapH / (bitmapW × viewHeightPx)。
 */
internal fun correctedBitmapHeightFraction(
    viewWidthPx: Int,
    viewHeightPx: Int,
    cueSizeFraction: Float,
    bitmapWidthPx: Int,
    bitmapHeightPx: Int,
): Float? {
    if (viewWidthPx <= 0 || viewHeightPx <= 0) return null
    if (bitmapWidthPx <= 0 || bitmapHeightPx <= 0) return null
    if (
        !cueSizeFraction.isFinite() ||
        cueSizeFraction <= 0f ||
        cueSizeFraction == androidx.media3.common.text.Cue.DIMEN_UNSET
    ) return null
    val renderedWidthPx = viewWidthPx * cueSizeFraction
    return renderedWidthPx * bitmapHeightPx / (bitmapWidthPx * viewHeightPx.toFloat())
}

private const val BITMAP_HEIGHT_EPSILON = 1e-4f

/** 真实渲染矩形（包含描边）；像素坐标与 SubtitleView 的去 padding 区域一致。 */
internal data class SubtitleCueBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height: Int get() = bottom - top
}

/**
 * 创建时间：2026-10-13 12:00:00。只在水平相交的已占区域之间寻找最近的空隙。
 * 空间不足返回 null，由渲染调用方按实测高度缩小后重测，不能把多个条目 clamp 到同一边缘。
 */
internal fun placeSubtitleCues(
    cues: List<androidx.media3.common.text.Cue>,
    bounds: List<SubtitleCueBounds?>,
    viewportHeightPx: Int,
    gapPx: Int,
): List<Int>? {
    require(cues.size == bounds.size)
    val indices = cues.indices.filter { bounds[it] != null }
    val hasHanAndKana = indices.any { cues[it].text?.toString().orEmpty().containsHanCharacter() } &&
        indices.any { cues[it].text?.toString().orEmpty().containsKanaCharacter() }
    fun bottomAligned(index: Int): Boolean = cues[index].let { cue ->
        cue.line == androidx.media3.common.text.Cue.DIMEN_UNSET ||
            cue.lineAnchor == androidx.media3.common.text.Cue.ANCHOR_TYPE_END ||
            (cue.lineType == androidx.media3.common.text.Cue.LINE_TYPE_NUMBER && cue.line < 0f)
    }
    // 顶部先保留最上方作者位置；底部先保留最下方，保证同位多条按原输入顺序由上到下阅读。
    val ordered = indices.sortedWith(compareBy<Int>(
        { if (bottomAligned(it)) 1 else 0 },
        { if (bottomAligned(it)) -requireNotNull(bounds[it]).bottom else requireNotNull(bounds[it]).top },
        { if (hasHanAndKana) cues[it].subtitleLanguageRank() * (if (bottomAligned(it)) -1 else 1) else 0 },
        { if (bottomAligned(it)) -it else it },
    ))
    val placed = ArrayList<SubtitleCueBounds>(indices.size)
    val tops = bounds.map { it?.top ?: 0 }.toMutableList()
    for (index in ordered) {
        val box = requireNotNull(bounds[index])
        if (box.height <= 0 || box.height > viewportHeightPx) return null
        val desired = box.top.coerceIn(0, viewportHeightPx - box.height)
        val obstacles = placed.filter { box.left < it.right && it.left < box.right }.sortedBy { it.top }
        var cursor = 0
        var best: Int? = null
        // 每段空隙只需检查离原坐标最近的一个位置；不逐像素搜索，不预留固定的大行距。
        for (obstacle in obstacles + SubtitleCueBounds(0, viewportHeightPx + gapPx, 0, viewportHeightPx + gapPx)) {
            val maxTop = obstacle.top - gapPx - box.height
            if (cursor <= maxTop) {
                val candidate = desired.coerceIn(cursor, maxTop)
                val previous = best
                val distance = kotlin.math.abs(candidate - desired)
                val preferredDirection = if (bottomAligned(index)) candidate <= desired else candidate >= desired
                val previousPreferred = previous?.let { if (bottomAligned(index)) it <= desired else it >= desired }
                if (previous == null || (preferredDirection && previousPreferred == false) ||
                    (preferredDirection == previousPreferred && distance < kotlin.math.abs(previous - desired)) ||
                    (preferredDirection == previousPreferred && distance == kotlin.math.abs(previous - desired) &&
                        if (bottomAligned(index)) candidate < previous else candidate > previous)
                ) {
                    best = candidate
                }
            }
            cursor = maxOf(cursor, obstacle.bottom + gapPx)
        }
        val top = best ?: return null
        tops[index] = top
        placed += box.copy(top = top, bottom = top + box.height)
    }
    return tops
}

private fun androidx.media3.common.text.Cue.subtitleLanguageRank(): Int {
    val value = text?.toString().orEmpty()
    return when {
        value.containsHanCharacter() && !value.containsKanaCharacter() -> 0
        value.containsKanaCharacter() -> 1
        else -> 2
    }
}

private fun String.containsHanCharacter(): Boolean {
    var index = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        if (codePoint.isHanCodePoint()) return true
        index += Character.charCount(codePoint)
    }
    return false
}

private fun Int.isHanCodePoint(): Boolean =
    this in 0x3400..0x4DBF ||
        this in 0x4E00..0x9FFF ||
        this in 0xF900..0xFAFF ||
        this in 0x20000..0x2EBEF ||
        this in 0x30000..0x323AF

private fun String.containsKanaCharacter(): Boolean = any { character ->
    character in '\u3040'..'\u309F' ||
        character in '\u30A0'..'\u30FF' ||
        character in '\u31F0'..'\u31FF' ||
        character in '\uFF65'..'\uFF9F'
}

private const val MIN_FRACTIONAL_SUBTITLE_SIZE = 0.015f
private const val MAX_FRACTIONAL_SUBTITLE_SIZE = 0.12f
private const val MIN_ABSOLUTE_SUBTITLE_SIZE_PX = 8f
private const val MAX_ABSOLUTE_SUBTITLE_SIZE_PX = 128f
