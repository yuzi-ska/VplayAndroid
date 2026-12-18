package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import com.vplay.android.domain.model.MediaStream
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.PlayMethod
import com.google.common.collect.ImmutableList
import org.junit.Assert.*
import org.junit.Test

class BlurayTrackMappingTest {
    private fun session(selected: Int? = null, streams: List<MediaStream> = emptyList()) = PlaybackSession(
        itemId = "411", playMethod = PlayMethod.DirectPlay, streamUrl = "https://example.test/stream",
        selectedAudioStreamIndex = selected, audioStreams = streams,
    )

    @Test fun continueWatchingUsesDefaultAudioWhenCallerHasNoSelection() {
        val source = session(streams = listOf(MediaStream(index = 1, codec = "dts"),
            MediaStream(index = 3, codec = "ac3", isDefault = true)))
        assertEquals(3, resolveInitialPlaybackAudioIndex(source))
    }

    @Test fun absentDefaultAudioUsesFirstSourceTrackInsteadOfRendererOrder() {
        assertEquals(1, resolveInitialPlaybackAudioIndex(session(streams = listOf(
            MediaStream(index = 1, codec = "dts"), MediaStream(index = 3, codec = "ac3")))))
    }

    @Test fun explicitSelectionWinsOverDefaultAndMissingAudioRemainsUnset() {
        assertEquals(8, resolveInitialPlaybackAudioIndex(session(8,
            listOf(MediaStream(index = 1, codec = "dts", isDefault = true)))))
        assertNull(resolveInitialPlaybackAudioIndex(session()))
    }

    private fun group(id: String, mime: String): Tracks.Group = Tracks.Group(
        TrackGroup(id, Format.Builder().setId(id).setSampleMimeType(mime).build()),
        false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false),
    )

    @Test fun requestedDtsTrackIsChosenEvenWhenPlatformAc3GroupsAppearFirst() {
        val ac3 = group("0:emby-stream:3", MimeTypes.AUDIO_AC3)
        val dts = group("0:emby-stream:1", MimeTypes.AUDIO_DTS_HD)
        val override = resolveBlurayAudioOverride(Tracks(ImmutableList.of(ac3, dts)), 1)
        assertEquals(dts.mediaTrackGroup, override?.mediaTrackGroup)
        assertEquals(listOf(0), override?.trackIndices)
    }

    @Test fun normalMediaIdsDoNotChangeExistingSelection() {
        val ordinary = group("1/4352", MimeTypes.AUDIO_DTS_HD)
        assertNull(resolveBlurayAudioOverride(Tracks(ImmutableList.of(ordinary)), 1))
    }

    @Test fun isoMetadataMapsDefaultAndExplicitAudioBeforeRendererGrouping() {
        val streams = listOf(MediaStream(index = 3, codec = "ac3"),
            MediaStream(index = 8, codec = "dts", isDefault = true, language = "jpn", displayTitle = "日语 DTS-HD"))
        val ac3 = bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
            BlurayStreamInfo(0x1100, C.TRACK_TYPE_AUDIO, 0, "eng"), streams)
        val dts = bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
            .setChannelCount(6).setSampleRate(48000).build(), BlurayStreamInfo(0x1101, C.TRACK_TYPE_AUDIO, 1, "jpn"), streams)
        val ac3Group = group("0:${ac3.id}", ac3.sampleMimeType!!)
        val dtsGroup = group("0:${dts.id}", dts.sampleMimeType!!)
        val tracks = Tracks(ImmutableList.of(ac3Group, dtsGroup))
        assertEquals(dtsGroup.mediaTrackGroup,
            resolveBlurayAudioOverride(tracks, resolveInitialPlaybackAudioIndex(session(streams = streams))!!)?.mediaTrackGroup)
        assertEquals(ac3Group.mediaTrackGroup,
            resolveBlurayAudioOverride(tracks, resolveInitialPlaybackAudioIndex(session(3, streams))!!)?.mediaTrackGroup)
        assertEquals("emby-stream:8", dts.id)
        assertEquals("日语 DTS-HD", dts.label)
        assertEquals("ja", dts.language)
        assertEquals(6, dts.channelCount)
        assertEquals(48000, dts.sampleRate)
    }

    @Test fun isoTrackMappingIsStableAcrossClipPidChanges() {
        val raw = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
        val stream = BlurayStreamInfo(0x1100, C.TRACK_TYPE_AUDIO, 0, "eng")
        val metadata = listOf(MediaStream(index = 7, codec = "ac3", language = "eng"))
        val first = bindBlurayIsoStreamFormat(raw, stream, metadata)
        val second = bindBlurayIsoStreamFormat(raw, stream.copy(pid = 0x1103), metadata)
        assertEquals("emby-stream:7", first.id)
        assertEquals(first, second)
    }

    @Test fun isoWithoutEmbyMetadataKeepsNativeIdentityAndLanguage() {
        val raw = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_PGS).setLanguage("eng").build()
        val result = bindBlurayIsoStreamFormat(raw, BlurayStreamInfo(0x1200, C.TRACK_TYPE_TEXT, 1, "zho"), emptyList())
        assertEquals("bluray:3:1", result.id)
        assertEquals("zh", result.language)
        assertEquals(raw.sampleMimeType, result.sampleMimeType)
        assertNull(resolveBlurayAudioOverride(Tracks(ImmutableList.of(group(result.id!!, result.sampleMimeType!!))), 1))
    }

    @Test(expected = androidx.media3.common.ParserException::class)
    fun isoMappingRejectsMismatchingEmbyCodec() {
        bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
            BlurayStreamInfo(0x1100, C.TRACK_TYPE_AUDIO, 0, "eng"), listOf(MediaStream(index = 8, codec = "dts")))
    }

    @Test fun isoMissingAudioOrdinalDoesNotInventAnEmbyIndex() {
        val result = bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
            BlurayStreamInfo(0x1101, C.TRACK_TYPE_AUDIO, 1, "eng"), listOf(MediaStream(index = 8, codec = "ac3")))
        assertEquals("bluray:1:1", result.id)
        assertNull(resolveBlurayAudioOverride(Tracks(ImmutableList.of(group(result.id!!, result.sampleMimeType!!))), 9))
    }

    @Test fun isoVideoAndParsedPgsDoNotUseAudioMetadata() {
        val metadata = listOf(MediaStream(index = 8, codec = "ac3"))
        val video = bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build(),
            BlurayStreamInfo(0x1011, C.TRACK_TYPE_VIDEO, 0, "jpn"), metadata)
        val pgs = bindBlurayIsoStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
            .setCodecs(MimeTypes.APPLICATION_PGS).build(), BlurayStreamInfo(0x1200, C.TRACK_TYPE_TEXT, 0, "zho"), metadata)
        assertEquals("bluray:2:0", video.id)
        assertEquals("bluray:3:0", pgs.id)
        assertEquals(MimeTypes.APPLICATION_MEDIA3_CUES, pgs.sampleMimeType)
        assertEquals(MimeTypes.APPLICATION_PGS, pgs.codecs)
    }

    @Test fun bindingPreservesCodecAndAddsEmbyLabelLanguageAndIndex() {
        val source = MediaStream(index = 8, codec = "dts", language = "eng", displayTitle = "DTS-HD MA 5.1")
        val raw = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(6).setSampleRate(48000).build()
        val bound = bindBlurayStreamFormat(raw, source)
        assertEquals("emby-stream:8", bound.id)
        assertEquals(source.displayTitle, bound.label)
        assertEquals("en", bound.language)
        assertEquals(raw.sampleMimeType, bound.sampleMimeType)
        assertEquals(6, bound.channelCount)
    }

    @Test(expected = androidx.media3.common.ParserException::class)
    fun mismatchingMetadataDoesNotSilentlyBindWrongAudioIndex() {
        bindBlurayStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
            MediaStream(index = 1, codec = "dts"))
    }

    @Test fun eac3MappingPreservesPlainAndJocFormatsForM2tsAndIso() {
        val stream = MediaStream(index = 4, codec = "eac3", language = "eng", displayTitle = "E-AC3 5.1")
        for (mime in listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC)) {
            val raw = Format.Builder().setSampleMimeType(mime).setCodecs("ec-3")
                .setChannelCount(6).setSampleRate(48000).build()
            val expected = raw.buildUpon().setId("emby-stream:4")
                .setLabel(stream.displayTitle).setLanguage("eng").build()
            assertEquals(expected, bindBlurayStreamFormat(raw, stream))
            assertEquals(expected, bindBlurayIsoStreamFormat(raw,
                BlurayStreamInfo(0x1100, C.TRACK_TYPE_AUDIO, 0, "eng"), listOf(stream)))
        }
    }

    @Test(expected = androidx.media3.common.ParserException::class)
    fun eac3MappingStillRejectsAc3() {
        bindBlurayStreamFormat(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
            MediaStream(index = 4, codec = "eac3"))
    }
}
