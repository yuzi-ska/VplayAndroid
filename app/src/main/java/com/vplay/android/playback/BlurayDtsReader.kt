package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DtsUtil
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DtsReader
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.EOFException

/** 创建时间：2026-10-07 15:45:00。保留 Media3 帧解析，HDMV core + HD 合成一个解码访问单元。 */
internal class BlurayDtsReader(language: String?, roles: Int, private val clipped: Boolean = false) : ElementaryStreamReader {
    // Media3 1.10.1 的 DTS-HD 头部上限，库内常量是包私有。
    private val reader = DtsReader(language, roles, 4096, MimeTypes.VIDEO_MP2T)
    private lateinit var samples: BlurayDtsSampleOutput
    override fun createTracks(out: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
        reader.createTracks(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = BlurayDtsSampleOutput(out.track(id, type)).also { samples = it }
            override fun endTracks() = out.endTracks()
            override fun seekMap(map: SeekMap) = out.seekMap(map)
        }, ids)
    }
    override fun seek() { reader.seek(); samples.seek() }
    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        samples.packetStarted(pesTimeUs)
        // 无 PTS 的后续 PES 延续时钟，不能覆盖 Media3 内部已建立的时间。
        if (pesTimeUs != C.TIME_UNSET) reader.packetStarted(pesTimeUs, flags)
    }
    override fun consume(data: ParsableByteArray) {
        // Seek 可落在尚无时间基准的 PES；等待下一次有效 PTS，不伪造时间戳。
        if (samples.hasTimestamp) reader.consume(data) else data.skipBytes(data.bytesLeft())
    }
    override fun packetFinished(isEndOfInput: Boolean) {
        // MPLS 的 OUT 可以切在 PES 中间；该 period 销毁后不能把半个访问单元带入下一片段。
        if (isEndOfInput && clipped) { reader.seek(); samples.seek(); return }
        reader.packetFinished(isEndOfInput)
        if (isEndOfInput) samples.endOfInput()
    }
}

/** 帧缓冲由单条轨道拥有，Seek 清空。不能把相同声音的 core 和 HD 分别解码并播放。 */
internal class BlurayDtsSampleOutput(private val output: TrackOutput) : TrackOutput {
    private val frame = ByteArray(128 * 1024)
    private val core = ByteArray(128 * 1024)
    private val coreHeader = ByteArray(18)
    private var frameSize = 0
    private var coreSize = 0
    private var coreSampleRate = 0
    private var coreSamples = 0
    private var nextTimeUs = C.TIME_UNSET
    private var coreTimeUs = C.TIME_UNSET
    private var remainder = 0L
    private var synchronized = false

    val hasTimestamp: Boolean get() = nextTimeUs != C.TIME_UNSET

    fun packetStarted(timeUs: Long) {
        if (timeUs != C.TIME_UNSET && coreSize == 0) { nextTimeUs = timeUs; remainder = 0 }
    }
    fun seek() {
        frameSize = 0; coreSize = 0; nextTimeUs = C.TIME_UNSET; coreTimeUs = C.TIME_UNSET; remainder = 0
        synchronized = false
    }
    fun endOfInput() {
        if (!hasTimestamp) malformed("DTS-HD stream ended without a timestamp")
        if (frameSize != 0 || coreSize != 0) malformed("Incomplete DTS-HD access unit")
    }
    override fun format(format: Format) {
        output.format(format.buildUpon().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).build())
    }
    override fun sampleData(data: ParsableByteArray, length: Int, part: Int) {
        if (length > frame.size - frameSize) malformed("DTS-HD frame exceeds bound")
        data.readBytes(frame, frameSize, length)
        frameSize += length
    }
    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int {
        if (length > frame.size - frameSize) malformed("DTS-HD frame exceeds bound")
        val count = input.read(frame, frameSize, length)
        if (count == -1) { if (!allowEndOfInput) throw EOFException(); return -1 }
        frameSize += count
        return count
    }
    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (size != frameSize || offset != 0 || size < 4 || cryptoData != null) malformed("Invalid DTS-HD sample framing")
        val sync = ((frame[0].toInt() and 255) shl 24) or ((frame[1].toInt() and 255) shl 16) or
            ((frame[2].toInt() and 255) shl 8) or (frame[3].toInt() and 255)
        when (DtsUtil.getFrameType(sync)) {
            DtsUtil.FRAME_TYPE_CORE -> {
                if (coreSize != 0) malformed("DTS-HD extension missing before next core")
                if (size < coreHeader.size) malformed("Invalid DTS core header")
                // HD 可输出 96/192 kHz，帧时长仍由 core 样本数及 core 采样率决定。
                // 只交给已有解析器一个固定大小的头，避免小端归一化复制整帧。
                frame.copyInto(coreHeader, endIndex = coreHeader.size)
                val rate = DtsUtil.parseDtsFormat(coreHeader, null, null, 0, MimeTypes.VIDEO_MP2T, null).sampleRate
                if (rate <= 0) malformed("Invalid DTS core sample rate")
                if (rate != coreSampleRate) remainder = 0
                coreSampleRate = rate
                frame.copyInto(core, 0, 0, size)
                coreSize = size
                coreSamples = DtsUtil.parseDtsAudioSampleCount(core)
                coreTimeUs = nextTimeUs
                synchronized = true
            }
            DtsUtil.FRAME_TYPE_EXTENSION_SUBSTREAM -> {
                if (coreSize == 0) {
                    // Seek 可以落在 core 与扩展之间。仅在重新同步阶段跳过孤立扩展。
                    if (synchronized) malformed("DTS-HD extension has no matching core")
                    frameSize = 0
                    return
                }
                if (coreTimeUs == C.TIME_UNSET) malformed("DTS-HD timestamp missing")
                output.sampleData(ParsableByteArray(core, coreSize), coreSize)
                output.sampleData(ParsableByteArray(frame, frameSize), frameSize)
                output.sampleMetadata(coreTimeUs, flags, coreSize + frameSize, 0, null)
                val numerator = coreSamples * 1_000_000L + remainder
                nextTimeUs = coreTimeUs + numerator / coreSampleRate
                remainder = numerator % coreSampleRate
                coreSize = 0
            }
            else -> malformed("Unsupported HDMV DTS frame type")
        }
        frameSize = 0
    }
    private fun malformed(message: String): Nothing = throw ParserException.createForMalformedContainer(message, null)
}
