package com.vplay.android.playback

import androidx.media3.common.DataReader
import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException

class M2tsPacketReaderTest {
    private val raw = ByteArray(192 * 300) { (it / 192 + it % 192).toByte() }.also {
        repeat(300) { p -> it[p * 192 + 4] = 0x47 }
    }
    private val ts = raw.toList().chunked(192).flatMap { it.drop(4) }.toByteArray()

    private fun reader(bytes: ByteArray, chunk: Int = 65536, skip: Int = 0): M2tsPacketReader {
        var position = 0
        return M2tsPacketReader(DataReader { target, offset, length ->
            if (position == bytes.size) -1 else {
                val count = minOf(length, chunk, bytes.size - position)
                bytes.copyInto(target, offset, position, position + count)
                position += count
                count
            }
        }, skip)
    }

    private fun readAll(reader: M2tsPacketReader, chunk: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(chunk)
        while (true) {
            val count = reader.read(buffer, 0, buffer.size)
            if (count == -1) return out.toByteArray()
            out.write(buffer, 0, count)
        }
    }

    @Test fun stripsPrefixesAcrossBatchAndCallerBoundaries() {
        assertArrayEquals(ts, readAll(reader(raw), 713))
    }

    @Test fun handlesOneByteUpstreamReads() {
        assertArrayEquals(ts, readAll(reader(raw, 1), 997))
    }

    @Test fun everySeekWithinPacketReturnsExactLogicalBytes() {
        repeat(188) { skip ->
            assertArrayEquals(ts.copyOfRange(188 * 3 + skip, ts.size),
                readAll(reader(raw.copyOfRange(192 * 3, raw.size), 127, skip), 101))
        }
    }

    @Test(expected = EOFException::class) fun truncatedPacketFailsInsteadOfSilentlyDroppingContent() {
        readAll(reader(raw.copyOf(raw.size - 1)), 188)
    }

    @Test fun zeroLengthReadDoesNotConsumeInput() {
        val reader = reader(raw)
        assertEquals(0, reader.read(ByteArray(1), 0, 0))
        assertArrayEquals(ts, readAll(reader, 1000))
    }

    @Test fun seekMappingUsesLongArithmetic() {
        val logical = 40_000_000_000L
        assertEquals((logical / 188) * 192, M2tsPacketReader.physicalPosition(logical))
        assertEquals(logical % 188, M2tsPacketReader.packetOffset(logical).toLong())
    }

    @Test fun framingRequiresFiveConsecutiveSyncBytes() {
        assertEquals(192, M2tsPacketReader.detectPacketSize(raw))
        assertEquals(188, M2tsPacketReader.detectPacketSize(ts))
        assertEquals(0, M2tsPacketReader.detectPacketSize(ByteArray(960)))
    }
}
