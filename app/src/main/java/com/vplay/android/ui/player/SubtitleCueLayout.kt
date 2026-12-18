/*
 * Measurement adapted from AndroidX Media3 SubtitlePainter / CanvasSubtitleOutput.
 * Copyright (C) 2016 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at https://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * See the License for the specific language governing permissions and limitations under the License.
 *
 * 创建时间：2026-10-13 12:00:00。
 * 测量遵循 Media3 1.10.1 SubtitlePainter / CanvasSubtitleOutput 的 StaticLayout、padding 与锚点语义。
 * Android 排版负责 Unicode、系统字体回退和自动换行；纯几何避让不判断字幕轨语言。
 */
package com.vplay.android.ui.player

import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import com.vplay.android.R
import com.vplay.android.playback.SubtitleCueBounds
import com.vplay.android.playback.correctBitmapCueAspects
import com.vplay.android.playback.normalizeSubtitleCues
import com.vplay.android.playback.placeSubtitleCues
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private data class MeasuredSubtitleCue(
    val bounds: SubtitleCueBounds,
    val textSizePx: Float,
    val topInsetPx: Int,
)

/** 仅字幕事件/视图尺寸变化时执行；没有逐帧测量、字体下载或跨 View 的缓存。 */
internal fun layoutSubtitleCues(view: SubtitleView, rawCues: List<Cue>): List<Cue> {
    val width = view.width - view.paddingLeft - view.paddingRight
    val height = view.height - view.paddingTop - view.paddingBottom
    val sanitized = normalizeSubtitleCues(rawCues)
    if (width <= 0 || height <= 0 || sanitized.isEmpty()) return sanitized
    var cues = correctBitmapCueAspects(sanitized, width, height).map(::horizontalCanvasCue)
    val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.SUBPIXEL_TEXT_FLAG)
    paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    val attributes = view.context.obtainStyledAttributes(
        null, R.styleable.SubtitleLayout, 0, 0,
    )
    val spacingAdd: Float
    val spacingMult: Float
    try {
        spacingAdd = attributes.getDimensionPixelSize(R.styleable.SubtitleLayout_android_lineSpacingExtra, 0).toFloat()
        spacingMult = attributes.getFloat(R.styleable.SubtitleLayout_android_lineSpacingMultiplier, 1f)
    } finally {
        attributes.recycle()
    }
    val edge = ceil((2f * view.resources.displayMetrics.density).roundToInt() / 2f).toInt()
    val defaultSize = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * height
    // 字框已包含描边，只再留 1px；不按视图高度强加 8.4% 等固定间距。
    repeat(12) {
        val measured = cues.map { measureSubtitleCue(it, width, height, view.height, defaultSize, edge, paint, spacingMult, spacingAdd) }
        val tops = placeSubtitleCues(cues, measured.map { it?.bounds }, height, 1)
        if (tops != null) {
            return cues.mapIndexed { index, cue ->
                val measurement = measured[index] ?: return@mapIndexed cue
                if (tops[index] == measurement.bounds.top) cue else cue.buildUpon()
                    .setLine((tops[index] + measurement.topInsetPx).toFloat() / height, Cue.LINE_TYPE_FRACTION)
                    .setLineAnchor(Cue.ANCHOR_TYPE_START)
                    .build()
            }
        }
        // 用户允许：只有放不下才缩小。按总实测高度直接收敛，重新排版验证自动换行变化。
        val drawable = measured.filterNotNull()
        val room = (height - drawable.size - 2 * edge * drawable.size).coerceAtLeast(1)
        val scale = (room.toFloat() / drawable.sumOf { it.bounds.height }).coerceIn(0.1f, 0.9f)
        cues = cues.mapIndexed { index, cue ->
            val measurement = measured[index] ?: return@mapIndexed cue
            if (cue.text != null) cue.buildUpon()
                .setTextSize((measurement.textSizePx * scale).coerceAtLeast(1f), Cue.TEXT_SIZE_TYPE_ABSOLUTE)
                .build()
            else cue.buildUpon()
                .setSize(cue.size * scale)
                .setBitmapHeight(cue.bitmapHeight * scale)
                .build()
        }
    }
    // 极端密集文本共享一个排版块，避免每条固定描边本身耗尽像素；不清空字幕或丢弃对白。
    // 任意多信息无法保证在有限像素中可读，日志保留诊断，下一次正常尺寸/内容仍按作者布局计算。
    val merged = SpannableStringBuilder()
    cues.forEach { cue -> cue.text?.let { text ->
        if (merged.isNotEmpty()) merged.append('\n')
        merged.append(text)
    } }
    com.vplay.android.core.log.Logger.w("SubtitleCueLayout",
        "Subtitle density exceeds viewport: width=$width height=$height count=${cues.size}")
    return cues.filter { it.bitmap != null } + if (merged.isEmpty()) emptyList() else listOf(
        Cue.Builder().setText(merged).setTextSize(1f, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build(),
    )
}

/** 与 CanvasSubtitleOutput 一致：该输出不支持竖排，转成其既有水平定位再参与避让。 */
private fun horizontalCanvasCue(cue: Cue): Cue {
    if (cue.text == null || cue.verticalType == Cue.TYPE_UNSET) return cue
    val builder = cue.buildUpon().setVerticalType(Cue.TYPE_UNSET)
        .setPosition(Cue.DIMEN_UNSET).setPositionAnchor(Cue.TYPE_UNSET).setTextAlignment(null)
    if (cue.line != Cue.DIMEN_UNSET) builder.setLine(
        if (cue.lineType == Cue.LINE_TYPE_FRACTION) 1f - cue.line else -cue.line - 1f, cue.lineType,
    )
    when (cue.lineAnchor) {
        Cue.ANCHOR_TYPE_START -> builder.setLineAnchor(Cue.ANCHOR_TYPE_END)
        Cue.ANCHOR_TYPE_END -> builder.setLineAnchor(Cue.ANCHOR_TYPE_START)
    }
    return builder.build()
}

/** 匹配当前 Media3 Canvas 渲染；升级 Media3 时由真实 SubtitleView 像素契约复核。 */
@Suppress("DEPRECATION")
private fun measureSubtitleCue(
    cue: Cue, width: Int, height: Int, rawHeight: Int, defaultSize: Float, edge: Int,
    paint: TextPaint, spacingMult: Float, spacingAdd: Float,
): MeasuredSubtitleCue? {
    val bitmap = cue.bitmap
    if (bitmap != null) {
        val w = (width * cue.size).roundToInt()
        val h = if (cue.bitmapHeight != Cue.DIMEN_UNSET) (height * cue.bitmapHeight).roundToInt()
            else (w * bitmap.height.toFloat() / bitmap.width).roundToInt()
        if (w <= 0 || h <= 0) return null
        val x = width * cue.position
        val y = height * cue.line
        val left = (x - when (cue.positionAnchor) { Cue.ANCHOR_TYPE_END -> w.toFloat(); Cue.ANCHOR_TYPE_MIDDLE -> w / 2f; else -> 0f }).roundToInt()
        val top = (y - when (cue.lineAnchor) { Cue.ANCHOR_TYPE_END -> h.toFloat(); Cue.ANCHOR_TYPE_MIDDLE -> h / 2f; else -> 0f }).roundToInt()
        return MeasuredSubtitleCue(SubtitleCueBounds(left, top, left + w, top + h), 0f, 0)
    }
    val originalText = cue.text ?: return null
    if (originalText.isEmpty()) return null
    val textSize = when (cue.textSizeType) {
        Cue.TEXT_SIZE_TYPE_FRACTIONAL -> cue.textSize * height
        Cue.TEXT_SIZE_TYPE_FRACTIONAL_IGNORE_PADDING -> cue.textSize * rawHeight
        Cue.TEXT_SIZE_TYPE_ABSOLUTE -> cue.textSize
        else -> defaultSize
    }
    val text = SpannableStringBuilder(originalText)
    if (cue.textSizeType != Cue.TYPE_UNSET) text.setSpan(
        AbsoluteSizeSpan(textSize.toInt()), 0, text.length, Spanned.SPAN_PRIORITY,
    )
    paint.textSize = defaultSize
    val padding = (defaultSize * 0.125f + 0.5f).toInt()
    var available = width - 2 * padding
    if (cue.size != Cue.DIMEN_UNSET) available = (available * cue.size).toInt()
    if (available <= 0) return null
    val alignment = cue.textAlignment ?: Layout.Alignment.ALIGN_CENTER
    val initial = StaticLayout(text, paint, available, alignment, spacingMult, spacingAdd, true)
    var textWidth = (0 until initial.lineCount).maxOf { ceil(initial.getLineWidth(it)).toInt() }
    if (cue.size != Cue.DIMEN_UNSET) textWidth = maxOf(textWidth, available)
    textWidth += 2 * padding
    val left = if (cue.position == Cue.DIMEN_UNSET) (width - textWidth) / 2 else {
        val anchor = (width * cue.position).roundToInt()
        when (cue.positionAnchor) {
            Cue.ANCHOR_TYPE_END -> anchor - textWidth
            Cue.ANCHOR_TYPE_MIDDLE -> (anchor * 2 - textWidth) / 2
            else -> anchor
        }.coerceAtLeast(0)
    }
    textWidth = if (cue.position == Cue.DIMEN_UNSET) textWidth else minOf(left + textWidth, width) - left
    if (textWidth <= 0) return null
    val layout = StaticLayout(text, paint, textWidth, alignment, spacingMult, spacingAdd, true)
    val positioningHeight = initial.height
    var top = if (cue.line == Cue.DIMEN_UNSET) height - positioningHeight - (height * SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION).toInt()
    else if (cue.lineType == Cue.LINE_TYPE_NUMBER) {
        val firstLineHeight = initial.getLineBottom(0) - initial.getLineTop(0)
        if (cue.line >= 0) (cue.line * firstLineHeight).roundToInt()
        else ((cue.line + 1f) * firstLineHeight).roundToInt() + height - positioningHeight
    } else {
        val anchor = (height * cue.line).roundToInt()
        when (cue.lineAnchor) { Cue.ANCHOR_TYPE_END -> anchor - positioningHeight; Cue.ANCHOR_TYPE_MIDDLE -> (anchor * 2 - positioningHeight) / 2; else -> anchor }
    }
    if (cue.line != Cue.DIMEN_UNSET) {
        if (top + positioningHeight > height) top = height - positioningHeight else if (top < 0) top = 0
    }
    val inkLeft = (0 until layout.lineCount).minOf { layout.getLineLeft(it) }
    val inkRight = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
    return MeasuredSubtitleCue(
        SubtitleCueBounds(floor(left + inkLeft).toInt() - edge, top - edge,
            ceil(left + inkRight).toInt() + edge, top + maxOf(positioningHeight, layout.height) + edge),
        textSize, edge,
    )
}
