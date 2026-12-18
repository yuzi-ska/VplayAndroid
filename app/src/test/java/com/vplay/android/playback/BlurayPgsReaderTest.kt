package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsPayloadReader
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class BlurayPgsReaderTest {
    private class Output : ExtractorOutput, TrackOutput {
        val bytes = ByteArrayOutputStream()
        val samples = mutableListOf<Pair<Long, Int>>()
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
            samples += timeUs to size
        }
    }
    private fun reader(output: Output): BlurayPgsReader = BlurayPgsReader("eng", 0).apply {
        createTracks(output, TsPayloadReader.TrackIdGenerator(1, 8192))
    }

    @Test fun completeDisplaySetAcrossPesAndOneByteFragmentsIsOneSample() {
        val out = Output()
        val reader = reader(out)
        val data = byteArrayOf(0x16, 0, 4, 1, 2, 3, 4, 0x80.toByte(), 0, 0)
        reader.packetStarted(120000, 0)
        data.take(5).forEach { reader.consume(ParsableByteArray(byteArrayOf(it))) }
        reader.packetFinished(false)
        assertTrue(out.samples.isEmpty())
        reader.packetStarted(130000, 0)
        data.drop(5).forEach { reader.consume(ParsableByteArray(byteArrayOf(it))) }
        assertArrayEquals(data, out.bytes.toByteArray())
        assertEquals(listOf(120000L to data.size), out.samples)
    }

    @Test fun seekDropsIncompleteHeaderAndDisplaySet() {
        val out = Output()
        val reader = reader(out)
        reader.packetStarted(1, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x16, 0)))
        reader.seek()
        reader.packetStarted(2, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x80.toByte(), 0, 0)))
        assertEquals(listOf(2L to 3), out.samples)
    }

    @Test fun timestampMissingDisplaySetsDoNotWriteUncommittedBytes() {
        val out = Output()
        val reader = reader(out)
        val data = ByteArray(4102).also { it[0] = 0x15; it[1] = 0x10; it[4099] = 0x80.toByte() }
        repeat(2000) {
            reader.packetStarted(C.TIME_UNSET, 0)
            reader.consume(ParsableByteArray(data))
        }
        assertEquals(0, out.bytes.size())
        assertTrue(out.samples.isEmpty())
        reader.packetStarted(120000, 0)
        reader.consume(ParsableByteArray(data))
        assertArrayEquals(data, out.bytes.toByteArray())
        assertEquals(listOf(120000L to data.size), out.samples)
    }

    @Test fun timestampInTheMiddleOfAnUnknownSetWaitsForTheNextSet() {
        val out = Output()
        val reader = reader(out)
        reader.packetStarted(C.TIME_UNSET, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x16, 0, 4, 1, 2)))
        reader.packetStarted(100000, 0)
        reader.consume(ParsableByteArray(byteArrayOf(3, 4, 0x80.toByte(), 0, 0)))
        assertEquals(0, out.bytes.size())
        reader.packetStarted(120000, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x80.toByte(), 0, 0)))
        assertEquals(listOf(120000L to 3), out.samples)
        assertEquals(3, out.bytes.size())
    }

    @Test(expected = ParserException::class) fun eofReportsIncompleteDisplaySet() {
        val reader = reader(Output())
        reader.packetStarted(1, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x16, 0, 0)))
        reader.packetFinished(true)
    }

    @Test fun playlistOutDoesNotCommitAnIncompleteDisplaySet() {
        val out = Output()
        val reader = BlurayPgsReader("jpn", 0, clipped = true).apply {
            createTracks(out, TsPayloadReader.TrackIdGenerator(1, 8192))
        }
        reader.packetStarted(1, 0)
        reader.consume(ParsableByteArray(byteArrayOf(0x16, 0, 4, 1, 2)))
        reader.packetFinished(true)
        assertTrue(out.samples.isEmpty())
    }

    @Test(expected = ParserException::class) fun unterminatedDisplaySetHasBoundedSize() {
        val reader = reader(Output())
        reader.packetStarted(1, 0)
        val segment = ByteArray(65538).also { it[0] = 0x15; it[1] = -1; it[2] = -1 }
        repeat(65) { reader.consume(ParsableByteArray(segment)) }
    }
}
