/*
 * 创建时间：2026-09-19 12:00:00
 *
 * 播放器轨道选项层：把 Media3 的 Tracks 快照翻译成音轨/字幕面板可用的选项，并把用户选择写回
 * trackSelectionParameters。
 *
 * 从 PlayerScreen 拆出的原因：这一段是纯数据翻译与轨道选择，不含任何 Compose 依赖，和播放器
 * 界面（手势、PiP、系统栏、弹层）没有共同变化的理由；双语字幕的"同语言外挂文本轨优先"规则也在
 * 这里，需要独立可测。
 */

package com.vplay.android.ui.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.vplay.android.data.settings.selectPreferredSubtitleIndex
import com.vplay.android.playback.EmbyMediaSourceFactory.EXTERNAL_SUBTITLE_ID_PREFIX

internal data class PlayerTrackOption(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val selected: Boolean,
    val groupIndex: Int = -1,
    val trackIndex: Int = -1,
    val disableType: Boolean = false,
)

/** 关闭字幕的选项 id：与面板里那条「关闭字幕」共用同一字符串，避免关闭态被语言匹配重新打开 */
internal const val SUBTITLE_TRACK_OFF_ID = "off"

internal fun countTrackOptions(tracks: Tracks?, type: Int): Int {
    if (tracks == null) return 0
    var count = 0
    tracks.groups.forEach { group ->
        if (group.type == type) {
            count += group.length
        }
    }
    return count
}

internal fun buildAudioTrackOptions(tracks: Tracks?): List<PlayerTrackOption> {
    if (tracks == null) return emptyList()
    val options = mutableListOf<PlayerTrackOption>()
    tracks.groups.forEachIndexed { groupIndex, group ->
        if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
        for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            options += PlayerTrackOption(
                id = "audio-$groupIndex-$i",
                title = buildTrackDisplayName(format, i),
                selected = group.isTrackSelected(i),
                groupIndex = groupIndex,
                trackIndex = i,
            )
        }
    }
    return options
}

internal fun buildSubtitleTrackOptions(tracks: Tracks?): List<PlayerTrackOption> {
    if (tracks == null) return emptyList()
    val options = mutableListOf<PlayerTrackOption>()
    tracks.groups.forEachIndexed { groupIndex, group ->
        if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
        for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            options += PlayerTrackOption(
                id = "sub-$groupIndex-$i",
                title = buildTrackDisplayName(format, i),
                selected = group.isTrackSelected(i) && isSubtitleEnabled(tracks),
                groupIndex = groupIndex,
                trackIndex = i,
            )
        }
    }
    return options
}

internal fun isTrackSnapshotReady(tracks: Tracks): Boolean =
    !tracks.isEmpty() && tracks.groups.any { group ->
        group.type == C.TRACK_TYPE_TEXT && group.length > 0
    }

internal fun isSubtitleEnabled(tracks: Tracks?): Boolean {
    if (tracks == null) return false
    return tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
}

internal fun applyAudioTrack(player: Player, option: PlayerTrackOption) {
    val tracks = player.currentTracks
    val group = tracks.groups.getOrNull(option.groupIndex) ?: return
    if (option.trackIndex !in 0 until group.length) return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        .build()
}

internal fun applySubtitleTrack(player: Player, option: PlayerTrackOption) {
    if (option.id == SUBTITLE_TRACK_OFF_ID || option.disableType || option.groupIndex < 0) {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        return
    }
    val tracks = player.currentTracks
    val resolvedOption = preferExternalSubtitleOption(
        tracks = tracks,
        options = buildSubtitleTrackOptions(tracks),
        requested = option,
    )
    val group = tracks.groups.getOrNull(resolvedOption.groupIndex) ?: return
    if (resolvedOption.trackIndex !in 0 until group.length) return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, resolvedOption.trackIndex))
        .build()
}

/**
 * 详情预选的外挂轨先按流索引匹配，其余按语言、手动记忆或默认轨选择。
 *
 * 候选直接用面板同一份 [buildSubtitleTrackOptions]，保证"看到的"和"自动选中的"是同一批轨道；
 * 但用户显式关闭过字幕（[SUBTITLE_TRACK_OFF_ID]）时直接返回 null——关闭是用户的明确选择，
 * 语言偏好与服务端默认都不能把它重新打开。
 */
internal fun resolvePreferredSubtitleOption(
    tracks: Tracks,
    preferredLanguage: String,
    rememberedChoice: String?,
    externalIndex: Int? = null,
): PlayerTrackOption? {
    // 关闭态优先于语言匹配：否则用户关掉字幕后切集会被首选语言重新打开
    if (rememberedChoice == SUBTITLE_TRACK_OFF_ID) return null
    val options = buildSubtitleTrackOptions(tracks)
    if (externalIndex != null) {
        return options.firstOrNull { externalSubtitleIndex(subtitleFormat(tracks, it)?.id) == externalIndex }
    }
    val requested = if (preferredLanguage.isNotBlank()) {
        val index = selectPreferredSubtitleIndex(
            languages = options.map { subtitleFormat(tracks, it)?.language },
            preferredCode = preferredLanguage,
        )
        index?.let { options[it] }
    } else if (rememberedChoice != null) {
        // 用户手动选过：按记忆恢复（轨道可能因切集变化而不存在，此时保持关闭）
        options.firstOrNull { it.id == rememberedChoice }
    } else {
        // 没有语言偏好时保留服务端的默认选择，但仍修正已选中的嵌入式双语图片轨。
        options.firstOrNull { it.selected }
    }
    return requested?.let { target ->
        preferExternalSubtitleOption(
            tracks = tracks,
            options = options,
            requested = target,
        )
    }
}

/**
 * 服务端有时会同时返回嵌入式双语图片轨和外挂 ASS 文本轨；前者可能只包含日文位图，
 * 即使轨道语言标记为中文也会让中文“消失”。同语言的外挂文本轨存在时，统一选择可渲染的文本轨。
 */
internal fun preferExternalSubtitleOption(
    tracks: Tracks,
    options: List<PlayerTrackOption>,
    requested: PlayerTrackOption,
): PlayerTrackOption {
    val requestedFormat = subtitleFormat(tracks, requested) ?: return requested
    if (externalSubtitleIndex(requestedFormat.id) != null) return requested
    if (!isEmbeddedBilingualSubtitleLabel(requestedFormat.label)) return requested

    val requestedLanguage = normalizeSubtitleLanguage(requestedFormat.language) ?: return requested
    return options.firstOrNull { candidate ->
        if (candidate == requested) return@firstOrNull false
        val format = subtitleFormat(tracks, candidate) ?: return@firstOrNull false
        normalizeSubtitleLanguage(format.language) == requestedLanguage &&
            isExternalSubtitleFormat(format)
    } ?: requested
}

private fun subtitleFormat(
    tracks: Tracks,
    option: PlayerTrackOption,
): androidx.media3.common.Format? {
    val group = tracks.groups.getOrNull(option.groupIndex) ?: return null
    val trackIndex = option.trackIndex.takeIf { it in 0 until group.length } ?: return null
    return group.getTrackFormat(trackIndex)
}

internal fun isEmbeddedBilingualSubtitleLabel(label: String?): Boolean {
    val normalized = label.orEmpty().lowercase()
    return normalized.contains("chs&jpn") || normalized.contains("cht&jpn")
}

// MergingMediaPeriod 在 Format.id 前追加子源编号，例如 1:emby-external:3。
private fun externalSubtitleIndex(id: String?): Int? {
    val value = id ?: return null
    val localId = if (value.startsWith(EXTERNAL_SUBTITLE_ID_PREFIX)) value else value.substringAfter(':')
    return localId.takeIf { it.startsWith(EXTERNAL_SUBTITLE_ID_PREFIX) }
        ?.removePrefix(EXTERNAL_SUBTITLE_ID_PREFIX)?.toIntOrNull()
}

private fun isExternalSubtitleFormat(format: androidx.media3.common.Format): Boolean {
    val label = format.label.orEmpty()
    return format.id.isNullOrBlank() || externalSubtitleIndex(format.id) != null ||
        listOf("ass", "ssa", "srt", "vtt", "webvtt").any { marker ->
            label.contains(marker, ignoreCase = true)
        }
}

private fun normalizeSubtitleLanguage(language: String?): String? {
    val base = language?.trim()?.lowercase()?.substringBefore('-')?.takeIf { it.isNotBlank() }
        ?: return null
    return when (base) {
        "chi", "zho" -> "zh"
        "jpn" -> "ja"
        "eng" -> "en"
        else -> base
    }
}

internal fun buildTrackDisplayName(
    format: androidx.media3.common.Format,
    index: Int,
): String {
    val language = format.language
    val label = format.label
    return when {
        !label.isNullOrBlank() -> label
        !language.isNullOrBlank() -> language
        else -> "轨道 ${index + 1}"
    }
}
