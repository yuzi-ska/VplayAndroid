/*
 * 创建时间：2026-07-19 21:10:00
 *
 * 片头/片尾跳过标记解析：兼容 Emby MarkerType 与章节名弱匹配。
 */

package com.vplay.android.domain.playback

import com.vplay.android.core.util.TicksUtil
import com.vplay.android.domain.model.Chapter

data class SkipMarkers(
    val introStartMs: Long? = null,
    val introEndMs: Long? = null,
    val creditsStartMs: Long? = null,
)

fun resolveSkipMarkers(chapters: List<Chapter>): SkipMarkers {
    if (chapters.isEmpty()) return SkipMarkers()
    val ordered = chapters.sortedBy { it.startPositionTicks }
    var introStartMs: Long? = null
    var introEndMs: Long? = null
    var creditsStartMs: Long? = null

    for (chapter in ordered) {
        val marker = chapter.markerType?.trim().orEmpty()
        val name = chapter.name?.trim().orEmpty()
        val startMs = TicksUtil.ticksToMs(chapter.startPositionTicks)
        when {
            marker.equals("IntroStart", ignoreCase = true) ||
                name.contains("intro", ignoreCase = true) ||
                name.contains("opening", ignoreCase = true) ||
                name.contains("片头") -> {
                if (introStartMs == null) introStartMs = startMs
            }
            marker.equals("IntroEnd", ignoreCase = true) -> {
                introEndMs = startMs
            }
            marker.equals("CreditsStart", ignoreCase = true) ||
                marker.equals("OutroStart", ignoreCase = true) ||
                name.contains("credit", ignoreCase = true) ||
                name.contains("ending", ignoreCase = true) ||
                name.contains("片尾") ||
                name.contains("end credits", ignoreCase = true) -> {
                if (creditsStartMs == null) creditsStartMs = startMs
            }
        }
    }

    // 只有 IntroStart 时：片头终点取下一章节起点，避免无 IntroEnd 无法跳过
    if (introStartMs != null && introEndMs == null) {
        val next = ordered.firstOrNull {
            TicksUtil.ticksToMs(it.startPositionTicks) > introStartMs
        }
        introEndMs = next?.let { TicksUtil.ticksToMs(it.startPositionTicks) }
    }
    // IntroEnd 必须严格晚于 IntroStart
    if (introStartMs != null && introEndMs != null && introEndMs <= introStartMs) {
        introEndMs = null
    }

    return SkipMarkers(
        introStartMs = introStartMs,
        introEndMs = introEndMs,
        creditsStartMs = creditsStartMs,
    )
}

enum class SkipAction {
    INTRO,
    CREDITS,
}

fun resolveActiveSkipAction(
    positionMs: Long,
    durationMs: Long,
    markers: SkipMarkers,
): SkipAction? {
    val introStart = markers.introStartMs ?: 0L
    val introEnd = markers.introEndMs
    if (introEnd != null && positionMs in introStart until introEnd) {
        return SkipAction.INTRO
    }
    val creditsStart = markers.creditsStartMs
    if (creditsStart != null && durationMs > 0L && positionMs >= creditsStart && positionMs < durationMs) {
        return SkipAction.CREDITS
    }
    return null
}
