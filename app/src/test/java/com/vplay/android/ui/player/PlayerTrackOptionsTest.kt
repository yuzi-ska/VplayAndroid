/*
 * 创建时间：2026-07-19 12:00:00
 *
 * 播放器轨道选项层规则：轨名显示、以及首选字幕目标的三条选取路径（语言偏好 → 手动记忆 → 服务端默认）。
 * 用真实 Media3 Tracks/Format 实例，保证与面板里用户看到的条目一致。
 */

package com.vplay.android.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTrackOptionsTest {

    @Test
    fun detailSelectionWaitsForExactExternalStreamEvenWithSameLanguageTracks() {
        val embedded = textGroup(subtitleFormat("中文", "chi", "3"), selected = true)
        val other = textGroup(subtitleFormat("中文", "chi", "1:emby-external:5"))
        val requested = textGroup(subtitleFormat("中文", "chi", "2:emby-external:3"))
        val partial = Tracks(listOf(embedded, other))
        assertNull(resolvePreferredSubtitleOption(partial, "zh", null, externalIndex = 3))

        val complete = Tracks(listOf(embedded, other, requested))
        assertEquals("sub-2-0", resolvePreferredSubtitleOption(complete, "zh", null, externalIndex = 3)?.id)
        assertNull(resolvePreferredSubtitleOption(complete, "zh", SUBTITLE_TRACK_OFF_ID, externalIndex = 3))
    }

    @Test
    fun indexedExternalSubtitleWithoutCodecLabelStillReplacesBilingualBitmap() {
        val tracks = Tracks(listOf(
            textGroup(subtitleFormat("chs&jpn", "chi", "embedded"), selected = true),
            textGroup(subtitleFormat("简体", "chi", "emby-external:7")),
        ))
        assertEquals("sub-1-0", resolvePreferredSubtitleOption(tracks, "", null)?.id)
    }

    @Test
    fun playerTrackOption_offSubtitleIsDistinctId() {
        val off = PlayerTrackOption(
            id = "off",
            title = "关闭字幕",
            selected = true,
            disableType = true,
        )
        assertEquals("off", off.id)
        assertTrue(off.disableType)
        assertTrue(off.selected)
    }

    @Test
    fun playerTrackOption_defaultsDoNotDisableType() {
        val option = PlayerTrackOption(
            id = "audio-0-0",
            title = "日语",
            selected = false,
            groupIndex = 0,
            trackIndex = 0,
        )
        assertFalse(option.disableType)
        assertEquals(0, option.groupIndex)
        assertEquals(0, option.trackIndex)
    }

    @Test
    fun buildTrackDisplayName_withLabelDropsRedundantLanguageCode() {
        val format = subtitleFormat(label = "简体中文", language = "chi", trackId = "emb")

        assertEquals("简体中文", buildTrackDisplayName(format, index = 0))
    }

    @Test
    fun buildTrackDisplayName_withoutLabelFallsBackToLanguageThenIndex() {
        // Format 会把 ISO 639-2 归一成 ISO 639-1，面板显示的是归一后的标签
        assertEquals(
            "ja",
            buildTrackDisplayName(subtitleFormat(label = null, language = "jpn", trackId = "emb"), index = 0),
        )
        assertEquals(
            "轨道 2",
            buildTrackDisplayName(subtitleFormat(label = null, language = null, trackId = "emb"), index = 1),
        )
    }

    @Test
    fun resolvePreferredSubtitleOption_withLanguagePreference_ignoresOtherLanguages() {
        val tracks = Tracks(
            listOf(
                textGroup(subtitleFormat(label = "日本語", language = "jpn", trackId = "0")),
                textGroup(subtitleFormat(label = "简体中文", language = "chi", trackId = "1")),
            ),
        )

        val target = resolvePreferredSubtitleOption(tracks, preferredLanguage = "zh-Hans", rememberedChoice = null)

        assertEquals("sub-1-0", target?.id)
    }

    @Test
    fun resolvePreferredSubtitleOption_rememberedOffBeatsLanguagePreference() {
        val tracks = Tracks(
            listOf(textGroup(subtitleFormat(label = "简体中文", language = "chi", trackId = "0"))),
        )

        // 用户显式关掉字幕后，首选语言不能在新一集把它重新打开
        assertNull(
            resolvePreferredSubtitleOption(
                tracks,
                preferredLanguage = "zh",
                rememberedChoice = SUBTITLE_TRACK_OFF_ID,
            ),
        )
    }

    @Test
    fun resolvePreferredSubtitleOption_languageAppliesWithoutRememberedOff() {
        val tracks = Tracks(
            listOf(textGroup(subtitleFormat(label = "简体中文", language = "chi", trackId = "0"))),
        )

        val target = resolvePreferredSubtitleOption(tracks, preferredLanguage = "zh", rememberedChoice = null)

        assertEquals("sub-0-0", target?.id)
    }

    @Test
    fun resolvePreferredSubtitleOption_prefersRememberedTrackOverServerDefault() {
        val tracks = Tracks(
            listOf(
                textGroup(subtitleFormat(label = "English", language = "eng", trackId = "0"), selected = true),
                textGroup(subtitleFormat(label = "简体中文", language = "chi", trackId = "1")),
            ),
        )

        val target = resolvePreferredSubtitleOption(tracks, preferredLanguage = "", rememberedChoice = "sub-1-0")

        assertEquals("sub-1-0", target?.id)
    }

    @Test
    fun resolvePreferredSubtitleOption_withoutPreferenceOrMemoryKeepsServerDefault() {
        val tracks = Tracks(
            listOf(
                textGroup(subtitleFormat(label = "English", language = "eng", trackId = "0")),
                textGroup(subtitleFormat(label = "简体中文", language = "chi", trackId = "1"), selected = true),
            ),
        )

        val target = resolvePreferredSubtitleOption(tracks, preferredLanguage = "", rememberedChoice = null)

        assertEquals("sub-1-0", target?.id)
    }

    @Test
    fun resolvePreferredSubtitleOption_withNothingSelectedReturnsNull() {
        val tracks = Tracks(
            listOf(textGroup(subtitleFormat(label = "English", language = "eng", trackId = "0"))),
        )

        assertNull(resolvePreferredSubtitleOption(tracks, preferredLanguage = "", rememberedChoice = null))
    }

    @Test
    fun resolvePreferredSubtitleOption_rewritesEmbeddedBilingualToExternalSameLanguage() {
        val tracks = Tracks(
            listOf(
                textGroup(subtitleFormat(label = "chs&jpn", language = "chi", trackId = "emb")),
                textGroup(subtitleFormat(label = "中文 (ASS)", language = "chi", trackId = null)),
            ),
        )

        val target = resolvePreferredSubtitleOption(tracks, preferredLanguage = "zh-Hans", rememberedChoice = null)

        assertEquals("sub-1-0", target?.id)
    }

    private fun subtitleFormat(
        label: String?,
        language: String?,
        trackId: String?,
    ): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
        .setLabel(label)
        .setLanguage(language)
        .apply { if (trackId != null) setId(trackId) }
        .build()

    /**
     * 一条语言一个组：Media3 要求同一 TrackGroup 内的 Format 语言一致（组内是同一轨的备选），
     * 所以多语言字幕必须分组，才能和真机上的 Tracks 结构一致。
     */
    private fun textGroup(format: Format, selected: Boolean = false): Tracks.Group =
        Tracks.Group(
            TrackGroup(format),
            /* adaptiveSupported= */ false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(selected),
        )
}
