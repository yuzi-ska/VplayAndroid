package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsPayloadReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.junit.Assert.*
import org.junit.Test

class BlurayH264SeekTest {
    @Test fun media3InitialAndRepeatedSeeksKeepAbsoluteBlurayPts() {
        val clock = TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET)
        val extractor = TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, DefaultSubtitleParserFactory(), clock,
            BlurayTsPayloadReaderFactory(M2tsFraming().apply { packetSize = 192 }, clipped = true),
            EmbyMediaSourceFactory.BLURAY_TIMESTAMP_SEARCH_BYTES)
        try {
            extractor.seek(0, 0)
            assertEquals(C.TIME_UNSET, clock.firstSampleTimestampUs)
            assertEquals(0L, clock.timestampOffsetUs)
            assertEquals(600_000_000L, clock.adjustTsTimestamp(54_000_000))
            for (targetUs in listOf(1_200_000_000L, 120_000_000L, 0L)) {
                extractor.seek(188, targetUs)
                assertEquals(C.TIME_UNSET, clock.firstSampleTimestampUs)
                assertEquals(0L, clock.timestampOffsetUs)
                assertEquals(600_000_000L + targetUs,
                    clock.adjustTsTimestamp(54_000_000 + TimestampAdjuster.usToNonWrappedPts(targetUs)))
            }
        } finally { extractor.release() }
    }

    private fun read(clipped: Boolean, packetSize: Int = 192, sliceHeader: Int = 0xb8): List<Int> {
        val flags = mutableListOf<Int>()
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = if (type != C.TRACK_TYPE_VIDEO) DiscardingTrackOutput() else
                object : ForwardingTrackOutput(DiscardingTrackOutput()) {
                    override fun sampleMetadata(timeUs: Long, sampleFlags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
                        flags += sampleFlags
                    }
                }
            override fun endTracks() = Unit
            override fun seekMap(map: SeekMap) = Unit
        }
        val reader = BlurayTsPayloadReaderFactory(M2tsFraming().apply { this.packetSize = packetSize }, clipped = clipped)
            .createPayloadReader(0x1b, TsPayloadReader.EsInfo(0x1b, null, 0, null, byteArrayOf()))!!
        reader.init(TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET), output, TsPayloadReader.TrackIdGenerator(4113, 8192))
        // SPS/PPS from the Apache-2.0 Media3 sample_h264_iframes_only fixture; non-IDR slices + AUDs.
        val sps = "6764101facb81b07bcdc2000000300200000078080".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val pps = "68ee0f2c8b".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val prefix = byteArrayOf(0, 0, 1)
        val aud = prefix + byteArrayOf(9, -16)
        val slice = prefix + byteArrayOf(0x61, sliceHeader.toByte(), 0)
        val bytes = prefix + sps + prefix + pps + aud + slice + aud + slice + aud + slice + aud
        val pes = byteArrayOf(0, 0, 1, 0xe0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 0x21, 0, 1, 0, 1) + bytes
        reader.consume(ParsableByteArray(pes), TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR)
        return flags
    }

    @Test fun clpiNonIdrIntraPicturesCanStartHardwareDecodingAfterSeek() {
        val flags = read(clipped = true)
        assertTrue(flags.isNotEmpty())
        assertTrue(flags.any { it and C.BUFFER_FLAG_KEY_FRAME != 0 })
    }

    @Test fun directM2tsCanResumeAtNonIdrIntraPicturesWithoutClpi() {
        val flags = read(clipped = false)
        assertTrue(flags.isNotEmpty())
        assertTrue(flags.any { it and C.BUFFER_FLAG_KEY_FRAME != 0 })
    }

    @Test fun directM2tsDoesNotTreatPredictiveSlicesAsKeyFrames() {
        val flags = read(clipped = false, sliceHeader = 0xe0)
        assertTrue(flags.isNotEmpty())
        assertTrue(flags.none { it and C.BUFFER_FLAG_KEY_FRAME != 0 })
    }

    @Test fun ordinaryTsRetainsItsPreviousIdrPolicy() {
        val flags = read(clipped = false, packetSize = 188)
        assertTrue(flags.isNotEmpty())
        assertTrue(flags.none { it and C.BUFFER_FLAG_KEY_FRAME != 0 })
    }
}
