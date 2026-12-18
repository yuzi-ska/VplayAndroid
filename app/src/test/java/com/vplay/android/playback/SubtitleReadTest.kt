/*
 * 创建时间：2026-07-26 12:00:00
 *
 * readAllAndNormalizeSubtitle 测试：FakeDataSource 模拟字幕流，
 * 验证「读满字节 → 编码归一化 → finally 关闭连接」的完整契约，
 * 以及读取中途异常时连接仍被关闭（异常清理回归测试）。
 */

package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalSubtitleParserTest {
    private fun parse(id: String, text: String): List<CuesWithTiming> {
        val format = Format.Builder().setId(id).setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build()
        val data = text.toByteArray()
        val samples = mutableListOf<CuesWithTiming>()
        ExternalSubtitleParserFactory().create(format).parse(
            data, 0, data.size, SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(47_000_000L),
        ) { samples.add(it) }
        return samples
    }

    @Test
    fun seekIntoLastExternalCuePreservesTextAndEndsAtOriginalTimestamp() {
        val srt = "1\n00:00:03,500 --> 00:09:59,000\n末句\n\n"
        val samples = parse("emby-external:3", srt)
        assertEquals(2, samples.size)
        assertEquals("末句", samples.first().cues.single().text.toString())
        assertEquals(3_500_000L, samples.first().startTimeUs)
        assertEquals(599_000_000L, samples.first().endTimeUs)
        assertEquals(599_000_000L, samples.last().startTimeUs)
        assertTrue(samples.last().cues.isEmpty())
        assertEquals(1, parse("embedded", srt).size)
        assertTrue(parse("emby-external:3", "").isEmpty())
    }
}

class SubtitleReadTest {

    private class FakeDataSource(
        private val data: ByteArray,
        private val failAfterReads: Int = Int.MAX_VALUE,
    ) : DataSource {
        var closed = false
        private var position = 0
        private var reads = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long = data.size.toLong()

        override fun getUri(): Uri? = null

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            reads++
            if (reads > failAfterReads) throw IllegalStateException("simulated read failure")
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, data.size - position)
            System.arraycopy(data, position, target, offset, toRead)
            position += toRead
            return toRead
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `gbk bytes are normalized to utf-8 and connection is closed`() {
        val gbkLine = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,你好世界"
        val source = FakeDataSource(gbkLine.toByteArray(Charset.forName("GBK")))

        val result = EmbyMediaSourceFactory.readAllAndNormalizeSubtitle(source, openLength = gbkLine.toByteArray().size.toLong())

        assertEquals(gbkLine, String(result, StandardCharsets.UTF_8))
        assertTrue(source.closed)
    }

    @Test
    fun `utf-8 bytes pass through unchanged`() {
        val utf8 = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,中文".toByteArray(StandardCharsets.UTF_8)
        val source = FakeDataSource(utf8)

        val result = EmbyMediaSourceFactory.readAllAndNormalizeSubtitle(source, openLength = utf8.size.toLong())

        assertArrayEquals(utf8, result)
        assertTrue(source.closed)
    }

    @Test
    fun `empty resource returns empty array and still closes`() {
        val source = FakeDataSource(ByteArray(0))

        val result = EmbyMediaSourceFactory.readAllAndNormalizeSubtitle(source, openLength = 0L)

        assertEquals(0, result.size)
        assertTrue(source.closed)
    }

    @Test
    fun `read failure propagates and connection is still closed`() {
        // 读取中途抛异常：异常必须向上抛（不吞），且 finally 必须关闭连接
        val data = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,中文".toByteArray(StandardCharsets.UTF_8)
        val source = FakeDataSource(data, failAfterReads = 1)

        try {
            EmbyMediaSourceFactory.readAllAndNormalizeSubtitle(source, openLength = data.size.toLong())
            fail("Expected simulated read failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("simulated read failure", e.message)
        }

        assertTrue("Connection must be closed even on read failure", source.closed)
    }

    @Test
    fun `oversized resource is rejected before buffering and connection is closed`() {
        val source = FakeDataSource(ByteArray(0))

        try {
            EmbyMediaSourceFactory.readAllAndNormalizeSubtitle(
                source,
                openLength = 10L * 1024L * 1024L + 1L,
            )
            fail("Expected oversized subtitle response to be rejected")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("subtitle", ignoreCase = true))
        }

        assertTrue("Connection must be closed when size is rejected", source.closed)
    }
}
