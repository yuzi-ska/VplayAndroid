/*
 * 创建时间：2026-07-26 12:00:00
 *
 * SubtitleEncoding 编码归一化契约测试：GBK 字幕必须被转成合法 UTF-8，
 * 合法 UTF-8/UTF-16(BOM)/纯 ASCII 必须原样放行，避免无谓重编码。
 */

package com.vplay.android.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

class SubtitleEncodingTest {

    @Test
    fun `gbk subtitle bytes are converted to valid utf-8 with correct chinese text`() {
        // 模拟字幕组 GBK 编码的 ASS 片段（无 BOM）
        val gbkLine = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,你好世界\\NWelcome"
        val gbkBytes = gbkLine.toByteArray(Charset.forName("GBK"))

        val normalized = SubtitleEncoding.normalizeSubtitleBytesToUtf8(gbkBytes)

        // 转码后必须能按 UTF-8 解码且中文无损
        val decoded = String(normalized, StandardCharsets.UTF_8)
        assertEquals(gbkLine, decoded)
        assertTrue(decoded.contains("你好世界"))
    }

    @Test
    fun `utf-8 without bom passes through unchanged`() {
        val utf8 = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,中文字幕".toByteArray(StandardCharsets.UTF_8)
        assertArrayEquals(utf8, SubtitleEncoding.normalizeSubtitleBytesToUtf8(utf8))
    }

    @Test
    fun `utf-8 with bom passes through unchanged so media3 can detect it`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val utf8 = "字幕".toByteArray(StandardCharsets.UTF_8)
        val withBom = bom + utf8
        assertArrayEquals(withBom, SubtitleEncoding.normalizeSubtitleBytesToUtf8(withBom))
    }

    @Test
    fun `utf-16 le with bom passes through unchanged so media3 can detect it`() {
        val withBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "字幕".toByteArray(StandardCharsets.UTF_16LE)
        assertArrayEquals(withBom, SubtitleEncoding.normalizeSubtitleBytesToUtf8(withBom))
    }

    @Test
    fun `utf-16 be with bom passes through unchanged so media3 can detect it`() {
        val withBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) +
            "字幕".toByteArray(StandardCharsets.UTF_16BE)
        assertArrayEquals(withBom, SubtitleEncoding.normalizeSubtitleBytesToUtf8(withBom))
    }

    @Test
    fun `gb18030 four-byte sequence converts to utf-8 correctly`() {
        // GB18030 四字节编码的生僻字（U+20BB7 𠮷），GBK 无法表示但 GB18030 可以
        val text = "𠮷野家"
        val gb18030Bytes = text.toByteArray(Charset.forName("GB18030"))
        // 前置断言：严格 UTF-8 校验必须失败（首字节 0x95 为续字节区间），确保走 GB18030 分支；
        // 注意不能用 ByteArray.toString(Charset)——它是 lenient 解码永不抛异常
        val strictValid = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(gb18030Bytes))
            true
        } catch (e: Exception) {
            false
        }
        assertFalse(strictValid)
        val normalized = SubtitleEncoding.normalizeSubtitleBytesToUtf8(gb18030Bytes)
        assertEquals(text, String(normalized, StandardCharsets.UTF_8))
    }

    @Test
    fun `non-utf8 non-gbk bytes do not crash and yield valid utf-8`() {
        // Latin-1 编码的西欧字幕：既非 UTF-8 也非 GBK 目标；GB18030 超集总能解码，
        // 关键契约是输出必须是合法 UTF-8（media3 可解析），不抛异常不破坏轨道加载
        val latin1 = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,café".toByteArray(Charset.forName("ISO-8859-1"))
        val normalized = SubtitleEncoding.normalizeSubtitleBytesToUtf8(latin1)
        val strictValid = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(normalized))
            true
        } catch (e: Exception) {
            false
        }
        assertTrue(strictValid)
        assertTrue(normalized.isNotEmpty())
    }

    @Test
    fun `pure ascii passes through unchanged`() {
        val ascii = "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hello".toByteArray(StandardCharsets.US_ASCII)
        assertArrayEquals(ascii, SubtitleEncoding.normalizeSubtitleBytesToUtf8(ascii))
    }

    @Test
    fun `empty input passes through unchanged`() {
        assertArrayEquals(ByteArray(0), SubtitleEncoding.normalizeSubtitleBytesToUtf8(ByteArray(0)))
    }
}
