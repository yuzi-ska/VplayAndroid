package com.vplay.android.playback

import androidx.media3.common.DataReader
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import org.junit.Assert.*
import org.junit.Test

class M2tsSeekExtractorTest {
    private val duration = 10_000_000L
    private val end = 188L * 100_000
    private val target = duration / 2
    private val index = M2tsPcrIndex()
    private val clock = TimestampAdjuster(0).apply { adjustTsTimestamp(90_000) }

    private fun packet(ticks: Long, pid: Int = 0x1001, discontinuity: Boolean = false) =
        ByteArray(192).apply {
            this[4] = 0x47
            this[5] = (pid shr 8).toByte()
            this[6] = pid.toByte()
            this[7] = 0x20
            this[8] = 183.toByte()
            this[9] = if (discontinuity) 0x90.toByte() else 0x10
            this[10] = (ticks shr 25).toByte()
            this[11] = (ticks shr 17).toByte()
            this[12] = (ticks shr 9).toByte()
            this[13] = (ticks shr 1).toByte()
            this[14] = (((ticks and 1) shl 7) or 0x7e).toByte()
        }

    private fun M2tsPcrIndex.point(seconds: Int) =
        collect(packet(seconds * 90_000L), 192, end / 10 * seconds)

    @Test fun packetReaderTracksLogicalOffsetsAcrossWrapAndNonAlignedReopens() {
        val wrapped = (1L shl 33) - 90_000
        index.collect(packet(wrapped), 192, 0)
        val position = 188L * 215_000_000
        val bytes = packet(360_000)
        var cursor = 0
        val reader = M2tsPacketReader(DataReader { buffer, offset, _ ->
            if (cursor >= bytes.size) -1 else {
                buffer[offset] = bytes[cursor++]
                1
            }
        }, 17, index, position)
        assertEquals(171, reader.read(ByteArray(188), 0, 188))
        index.collect(packet(810_000), 192, position * 2)
        assertEquals(M2tsPcrIndex.Locate(position, true), index.locate(target + 99_999, duration))
        assertFalse(index.locate(target + 100_000, duration)!!.exact)
        assertNull(index.locate(target, duration - 200_000))
    }

    @Test fun tailReadBeforeFirstPcrIsRebasedWithoutAnotherTailRequest() {
        index.collect(ByteArray(192 * 256), 192 * 256, 0)
        val first = 188L * 256
        index.collect(packet(720_000) + packet(810_000), 384, end)
        assertNull(index.locate(target, duration))
        index.collect(packet((1L shl 33) - 90_000), 192, first)
        assertEquals(M2tsPcrIndex.Locate(end, true), index.locate(9_000_000, duration))
        val guess = index.locate(target, duration)!!
        assertFalse(guess.exact)
        assertTrue(guess.position in first until end)
    }

    @Test fun earlyTailCannotOverrideTheHeadClockOrBypassValidation() {
        for (tail in listOf(packet(900_000, 42), packet(900_000, discontinuity = true))) {
            val source = M2tsPcrIndex()
            source.collect(tail, 192, end)
            source.point(0)
            assertNull(source.locate(target, duration))
        }
    }

    @Test fun missingBoundsCannotYieldASeek() {
        index.point(10)
        assertNull(index.locate(target, duration))
        index.point(0)
        assertNull(index.locate(0, duration))
        assertNull(index.locate(duration, duration))
        val guess = index.locate(target, duration)!!
        assertFalse(guess.exact)
        assertEquals(0L, guess.position % 188)
        assertTrue(guess.position in (end / 2 - 1_048_576)..(end / 2))
    }

    @Test fun fullIndexPreservesBoundsAndAdmitsLaterTargets() {
        val small = M2tsPcrIndex(3)
        small.point(0)
        small.point(10)
        for (i in 1..9) {
            small.point(i)
            small.point(i)
            assertTrue(small.locate(i * 1_000_000L, duration)!!.exact)
        }
        assertFalse(small.locate(target, duration)!!.exact)
        assertTrue(small.locate(50_000, duration)!!.exact)
    }

    @Test fun contradictoryTimesPidsAndDiscontinuitiesDisableOnlyCurrentSource() {
        for (bad in listOf(packet(540_000), packet(450_000), packet(360_000, 42),
            packet(360_000, discontinuity = true))) {
            val source = M2tsPcrIndex()
            source.point(0)
            source.point(5)
            source.point(10)
            assertTrue(source.locate(target, duration)!!.exact)
            source.collect(bad, 192, end * 4 / 10)
            assertNull(source.locate(target, duration))
        }
        index.point(0)
        index.point(10)
        assertNotNull(index.locate(target, duration))
    }

    private lateinit var map: SeekMap
    private val seeks = mutableListOf<Long>()
    private var readAt = -1L
    private val ts = object : Extractor {
        override fun sniff(input: ExtractorInput) = true
        override fun init(output: ExtractorOutput) {
            output.seekMap(object : SeekMap {
                override fun isSeekable() = true
                override fun getDurationUs() = duration
                override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0))
            })
        }
        override fun seek(position: Long, timeUs: Long) { seeks.add(timeUs) }
        override fun read(input: ExtractorInput, position: PositionHolder): Int {
            readAt = input.position
            return Extractor.RESULT_CONTINUE
        }
        override fun release() = Unit
    }

    private fun prepare(): M2tsSeekExtractor {
        index.point(0)
        index.point(10)
        return M2tsSeekExtractor(ts, index, clock).also {
            it.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int) = DiscardingTrackOutput()
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) { map = seekMap }
            })
        }
    }

    private fun input(position: Long, onRead: () -> Unit = {}) =
        DefaultExtractorInput(DataReader { _, _, length -> onRead(); length }, position, end)

    @Test fun probeReusesPeekedBytesAndNextSeekGoesStraightToThePcr() {
        val extractor = prepare()
        val guess = map.getSeekPoints(target).first.position
        extractor.seek(guess, target)
        val data = input(guess) { index.point(5) }
        assertEquals(Extractor.RESULT_CONTINUE, extractor.read(data, PositionHolder()))
        assertEquals(end / 2, readAt)
        val hit = map.getSeekPoints(target).first.position
        assertEquals(end / 2, hit)
        extractor.seek(hit, target)
        extractor.read(input(hit) { fail("unexpected probe") }, PositionHolder())
        assertEquals(listOf(0L, 0L), seeks)
    }

    @Test fun noProgressRestoresOriginalTargetAndPendingSearchCanReturnToStart() {
        val extractor = prepare()
        val guess = map.getSeekPoints(target).first.position
        extractor.seek(guess, target)
        extractor.read(input(guess), PositionHolder())
        assertEquals(listOf(0L, target), seeks)
        extractor.seek(0, target)
        extractor.seek(0, 0)
        assertEquals(1L, seeks.last())
    }

    @Test fun newSeekCancelsOutstandingCorrectionAndUninitializedClockUsesMedia3() {
        val extractor = prepare()
        val guess = map.getSeekPoints(target).first.position
        extractor.seek(guess, target)
        val next = PositionHolder()
        val data = input(guess) { index.collect(packet(360_000), 192, guess) }
        assertEquals(Extractor.RESULT_SEEK, extractor.read(data, next))
        assertTrue(next.position > guess)
        extractor.seek(0, 0)
        extractor.read(input(0) { fail("old target still active") }, next)
        assertEquals(0L, readAt)
        clock.reset(0)
        assertEquals(0L, map.getSeekPoints(target).first.position)
        extractor.seek(0, target)
        assertEquals(target, seeks.last())
    }

    @Test fun fourChangingGuessesExhaustCorrectionBudget() {
        val extractor = prepare()
        val next = PositionHolder()
        next.position = map.getSeekPoints(target).first.position
        extractor.seek(next.position, target)
        repeat(4) { i ->
            val start = next.position
            val data = input(start) { index.collect(packet(90_000L * (i + 1)), 192, start) }
            val result = extractor.read(data, next)
            assertEquals(if (i < 3) Extractor.RESULT_SEEK else Extractor.RESULT_CONTINUE, result)
        }
        assertEquals(listOf(0L, target), seeks)
    }
}
