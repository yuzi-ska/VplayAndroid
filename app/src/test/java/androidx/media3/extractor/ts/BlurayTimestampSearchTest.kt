package androidx.media3.extractor.ts

import androidx.media3.common.DataReader
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import com.vplay.android.playback.EmbyMediaSourceFactory
import org.junit.Assert.*
import org.junit.Test

/** 与 Media3 同包以测试它的真实 package-private PCR Seeker，不复制搜索实现。 */
class BlurayTimestampSearchTest {
    private val pcrPid = 0x1001
    private val targetUs = 1_400_000L
    private val pcrPackets = (0..10).map { it * 3000 } + (1..20).map { 30000 + it * 1000 }
    private val bytes = ByteArray(50001 * 188) { 0xff.toByte() }.apply {
        for (packet in 0..50000) {
            val offset = packet * 188
            this[offset] = 0x47
            this[offset + 1] = 0x1f
            this[offset + 2] = 0xff.toByte()
            this[offset + 3] = 0x10
        }
        pcrPackets.forEachIndexed { index, packet ->
            val offset = packet * 188
            val pcr = index * 8100L // 每 90 ms 一个 PCR，前段高码率、后段低码率。
            this[offset + 1] = (pcrPid shr 8).toByte()
            this[offset + 2] = pcrPid.toByte()
            this[offset + 3] = 0x20
            this[offset + 4] = 183.toByte()
            this[offset + 5] = 0x10
            this[offset + 6] = (pcr shr 25).toByte()
            this[offset + 7] = (pcr shr 17).toByte()
            this[offset + 8] = (pcr shr 9).toByte()
            this[offset + 9] = (pcr shr 1).toByte()
            this[offset + 10] = (((pcr and 1) shl 7) or 0x7e).toByte()
            this[offset + 11] = 0
        }
    }

    private fun seek(searchBytes: Int): Long {
        val adjuster = TimestampAdjuster(0).apply { adjustTsTimestamp(0) }
        val seeker = TsBinarySearchSeeker(adjuster, 2_700_000, bytes.size.toLong(), pcrPid, searchBytes)
        fun inputAt(position: Long): DefaultExtractorInput {
            var cursor = position.toInt()
            return DefaultExtractorInput(DataReader { target, offset, length ->
                if (cursor == bytes.size) -1 else {
                    val count = minOf(length, bytes.size - cursor)
                    bytes.copyInto(target, offset, cursor, cursor + count)
                    cursor += count
                    count
                }
            }, position, bytes.size.toLong())
        }
        var input = inputAt(0)
        val next = PositionHolder()
        seeker.setSeekTargetUs(targetUs)
        var attempts = 0
        while (seeker.isSeeking && attempts++ < 20) {
            if (seeker.handlePendingSeek(input, next) == Extractor.RESULT_SEEK) input = inputAt(next.position)
        }
        assertFalse("PCR search must terminate", seeker.isSeeking)
        return input.position
    }

    private fun pcrTimeBefore(position: Long): Long =
        pcrPackets.indexOfLast { it * 188L <= position } * 90_000L

    @Test fun defaultWindowMissesSparsePcrAndFallsBackFarBeforeTarget() {
        val position = seek(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
        assertTrue("fallback at $position", targetUs - pcrTimeBefore(position) > 500_000)
    }

    @Test fun blurayWindowFindsPcrWithinSeekToleranceWithoutLinearCatchUp() {
        val position = seek(EmbyMediaSourceFactory.BLURAY_TIMESTAMP_SEARCH_BYTES)
        assertTrue("PCR at $position", targetUs - pcrTimeBefore(position) in 0..100_000)
    }
}
