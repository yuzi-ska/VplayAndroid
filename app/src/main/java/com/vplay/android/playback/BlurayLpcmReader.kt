package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.IOException

/** 创建时间：2026-10-07 15:35:00。只归一化 LPCM 排列，不引入音频或视频编解码器。 */
internal object BlurayLpcm {
    data class Packet(val bytes: ByteArray, val channels: Int, val sampleRate: Int,
        val validBits: Int, val storageBits: Int)

    fun normalize(data: ByteArray, size: Int = data.size): Packet {
        if (size < 4 || size > data.size) throw IOException("Truncated Blu-ray LPCM header")
        val assignment = (data[2].toInt() and 255) shr 4
        val validBits = when ((data[3].toInt() and 255) shr 6) {
            1 -> 16
            2 -> 20
            3 -> 24
            else -> throw IOException("Reserved Blu-ray LPCM sample depth")
        }
        val sampleRate = when (data[2].toInt() and 15) {
            1 -> 48000
            4 -> 96000
            5 -> 192000
            else -> throw IOException("Reserved Blu-ray LPCM sample rate")
        }
        // 目标为 Android 标准声道顺序。不能用声道数量把 BC 或 7.0 错当成别的扬声器。
        // 罕见的 2/1、3/1 和 7.0 用静音补足 Media3 可表达的 6.1 / 7.1 布局。
        val mapping = when (assignment) {
            1 -> intArrayOf(0)
            3 -> intArrayOf(0, 1)
            4 -> intArrayOf(0, 1, 2)
            5 -> intArrayOf(0, 1, -1, -1, -1, -1, 2)
            6 -> intArrayOf(0, 1, 2, -1, -1, -1, 3)
            7 -> intArrayOf(0, 1, 2, 3)
            8 -> intArrayOf(0, 1, 2, 3, 4)
            9 -> intArrayOf(0, 1, 2, 5, 3, 4)
            10 -> intArrayOf(0, 1, 2, -1, 4, 5, 3, 6)
            11 -> intArrayOf(0, 1, 2, 7, 4, 5, 3, 6)
            else -> throw IOException("Reserved Blu-ray LPCM channel assignment")
        }
        val sourceChannels = when (assignment) { 1 -> 2; 3 -> 2; in 4..7 -> 4; 8, 9 -> 6; else -> 8 }
        val storageBits = if (validBits == 16) 16 else 24
        val bytesPerSample = storageBits / 8
        val frameBytes = sourceChannels * bytesPerSample
        val payload = size - 4
        val declared = ((data[0].toInt() and 255) shl 8) or (data[1].toInt() and 255)
        if (payload % frameBytes != 0 || declared != payload) throw IOException("Truncated Blu-ray LPCM frame")
        val frames = payload / frameBytes
        val output = ByteArray(frames * mapping.size * bytesPerSample)
        var target = 0
        repeat(frames) { frame ->
            for (sourceChannel in mapping) {
                if (sourceChannel >= 0) {
                    val source = 4 + frame * frameBytes + sourceChannel * bytesPerSample
                    repeat(bytesPerSample) { byte -> output[target + byte] = data[source + bytesPerSample - 1 - byte] }
                }
                target += bytesPerSample
            }
        }
        return Packet(output, mapping.size, sampleRate, validBits, storageBits)
    }
}

internal class BlurayLpcmReader(private val language: String?, private val roles: Int,
    private val clipped: Boolean = false) : ElementaryStreamReader {
    private val packet = ByteArray(65540)
    private var size = 0
    private var timeUs = C.TIME_UNSET
    private lateinit var output: TrackOutput
    private lateinit var formatId: String
    private var format: Format? = null

    override fun createTracks(out: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
        ids.generateNewId()
        formatId = ids.formatId
        output = out.track(ids.trackId, C.TRACK_TYPE_AUDIO)
    }
    override fun seek() { size = 0; timeUs = C.TIME_UNSET }
    override fun packetStarted(pesTimeUs: Long, flags: Int) { size = 0; timeUs = pesTimeUs }
    override fun consume(data: ParsableByteArray) {
        val count = data.bytesLeft()
        if (count > packet.size - size) throw ParserException.createForMalformedContainer("LPCM PES exceeds bound", null)
        data.readBytes(packet, size, count)
        size += count
    }
    override fun packetFinished(isEndOfInput: Boolean) {
        if (size == 0) return
        // 只容忍经 MPLS 限定的物理 OUT；正常 M2TS 的短读与损坏仍报错。
        if (isEndOfInput && clipped && (size < 4 ||
            (((packet[0].toInt() and 255) shl 8) or (packet[1].toInt() and 255)) != size - 4)) {
            size = 0
            return
        }
        val normalized = BlurayLpcm.normalize(packet, size)
        val nextFormat = Format.Builder().setId(formatId).setContainerMimeType(MimeTypes.VIDEO_MP2T)
            .setSampleMimeType(MimeTypes.AUDIO_RAW).setLanguage(language).setRoleFlags(roles)
            .setChannelCount(normalized.channels).setSampleRate(normalized.sampleRate)
            .setPcmEncoding(if (normalized.storageBits == 16) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_24BIT).build()
        if (format != nextFormat) { output.format(nextFormat); format = nextFormat }
        if (timeUs != C.TIME_UNSET) {
            output.sampleData(ParsableByteArray(normalized.bytes), normalized.bytes.size)
            output.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, normalized.bytes.size, 0, null)
        }
        size = 0
    }
}
