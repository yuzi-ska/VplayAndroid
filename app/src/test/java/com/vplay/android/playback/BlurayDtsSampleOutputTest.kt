package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsPayloadReader
import org.junit.Assert.*
import org.junit.Test

class BlurayDtsSampleOutputTest {
    private class Output : TrackOutput, ExtractorOutput {
        val samples = mutableListOf<Pair<Long, ByteArray>>()
        private var bytes = java.io.ByteArrayOutputStream()
        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() = Unit
        override fun seekMap(map: SeekMap) = Unit
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int = error("unused")
        override fun sampleData(data: ParsableByteArray, length: Int, part: Int) {
            val chunk = ByteArray(length)
            data.readBytes(chunk, 0, length)
            bytes.write(chunk)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            assertEquals(bytes.size(), size)
            samples += timeUs to bytes.toByteArray()
            bytes = java.io.ByteArrayOutputStream()
        }
    }
    // 合成头可由真实 Media3 DtsReader 读取；不在仓库内放影视音频样本。
    private val core = ByteArray(32).also {
        ParsableBitArray(it).apply {
            putInt(0x7ffe8001, 32)
            setPosition(39)
            putInt(15, 7) // 16 blocks * 32 samples。
            putInt(31, 14) // 32-byte frame。
            putInt(9, 6) // 5 channels + LFE。
            putInt(13, 4) // 48 kHz core。
            setPosition(85)
            putInt(1, 2)
        }
    }
    private val extension = ByteArray(64).also {
        ParsableBitArray(it).apply {
            putInt(0x64582025, 32)
            setPosition(43)
            putInt(31, 8) // 32-byte header。
            putInt(63, 16) // 64-byte frame，未提供静态参数。
        }
    }
    private fun send(join: BlurayDtsSampleOutput, bytes: ByteArray, time: Long) {
        join.sampleData(ParsableByteArray(bytes), bytes.size)
        join.sampleMetadata(time, 1, bytes.size, 0, null)
    }
    private fun join(out: Output): BlurayDtsSampleOutput = BlurayDtsSampleOutput(out).apply {
        format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setSampleRate(48000).setChannelCount(6).build())
    }

    @Test fun coreAndHdExtensionDecodeAsOneAccessUnitAtCoreTimestamp() {
        val out = Output()
        val join = join(out)
        join.packetStarted(120000)
        send(join, core, 120000)
        assertTrue(out.samples.isEmpty())
        send(join, extension, 130666)
        assertEquals(1, out.samples.size)
        assertEquals(120000L, out.samples.single().first)
        assertArrayEquals(core + extension, out.samples.single().second)
    }

    @Test fun secondPairInSamePesDoesNotDoubleTheTimeline() {
        val out = Output()
        val join = join(out)
        join.packetStarted(0)
        send(join, core, 0); send(join, extension, 10666)
        send(join, core, 21332); send(join, extension, 31998)
        assertEquals(listOf(0L, 10666L), out.samples.map { it.first })
    }

    @Test fun hdOutputRateDoesNotChangeTheCoreClock() {
        val out = Output()
        val join = join(out)
        join.packetStarted(0)
        send(join, core, 0)
        join.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setSampleRate(96000).setChannelCount(6).build())
        send(join, extension, 10666)
        repeat(2) { send(join, core, 0); send(join, extension, 0) }
        assertEquals(listOf(0L, 10666L, 21333L), out.samples.map { it.first })
    }

    @Test fun subsequentPesWithoutPtsContinuesTheEstablishedClock() {
        val out = Output()
        val reader = BlurayDtsReader(null, 0).apply {
            createTracks(out, TsPayloadReader.TrackIdGenerator(1, 1))
        }
        reader.packetStarted(0, 0)
        reader.consume(ParsableByteArray(core + extension))
        reader.packetStarted(C.TIME_UNSET, 0)
        reader.consume(ParsableByteArray(core + extension))
        assertEquals(listOf(0L, 10666L), out.samples.map { it.first })
    }

    @Test fun seekWaitsForATimestampedPesBeforeConsumingFrames() {
        val out = Output()
        val reader = BlurayDtsReader(null, 0).apply {
            createTracks(out, TsPayloadReader.TrackIdGenerator(1, 1))
        }
        reader.packetStarted(0, 0)
        reader.consume(ParsableByteArray(core + extension))
        reader.seek()
        reader.packetStarted(C.TIME_UNSET, 0)
        reader.consume(ParsableByteArray(core + extension))
        assertEquals(1, out.samples.size)
        reader.packetStarted(900000, 0)
        reader.consume(ParsableByteArray(core + extension))
        assertEquals(listOf(0L, 900000L), out.samples.map { it.first })
    }

    @Test(expected = ParserException::class) fun eofWithoutAnyTimestampReportsInvalidInput() {
        val reader = BlurayDtsReader(null, 0).apply {
            createTracks(Output(), TsPayloadReader.TrackIdGenerator(1, 1))
        }
        reader.packetStarted(C.TIME_UNSET, 0)
        reader.consume(ParsableByteArray(core + extension))
        reader.packetFinished(true)
    }

    @Test fun playlistOutDropsTheIncompleteFinalAccessUnit() {
        val out = Output()
        val reader = BlurayDtsReader(null, 0, clipped = true).apply {
            createTracks(out, TsPayloadReader.TrackIdGenerator(1, 1))
        }
        reader.packetStarted(0, 0)
        reader.consume(ParsableByteArray(core + extension + core + extension.copyOf(6)))
        reader.packetFinished(true)
        assertEquals(listOf(0L), out.samples.map { it.first })
    }

    @Test fun seekClearsPendingCore() {
        val out = Output()
        val join = join(out)
        join.packetStarted(0); send(join, core, 0)
        join.seek()
        join.packetStarted(900000); send(join, core, 900000); send(join, extension, 910666)
        assertEquals(1, out.samples.size)
        assertEquals(900000L, out.samples.single().first)
    }

    @Test fun pairCanSpanPesWithoutAdoptingTheExtensionTimestamp() {
        val out = Output()
        val join = join(out)
        join.packetStarted(1234); send(join, core, 1234)
        join.packetStarted(11899); send(join, extension, 11899)
        assertEquals(1234L, out.samples.single().first)
    }

    @Test fun seekInsideAnAccessUnitWaitsForNextCoreBeforeDecoding() {
        val out = Output()
        val join = join(out)
        join.seek()
        join.packetStarted(900000)
        send(join, extension, 900000)
        assertTrue(out.samples.isEmpty())
        join.packetStarted(910666)
        send(join, core, 910666); send(join, extension, 921332)
        assertEquals(910666L, out.samples.single().first)
    }

    @Test(expected = ParserException::class) fun missingHdDataIsNotSilentlyReducedToLossyCore() {
        val join = join(Output())
        join.packetStarted(0); send(join, core, 0)
        send(join, core, 10666)
    }
}
