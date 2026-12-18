package com.vplay.android.playback

import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsPayloadReader
import com.vplay.android.domain.model.MediaStream

/** 创建时间：2026-10-07 15:25:00。只对已确认的 192 字节 HDMV 流解释蓝光私有类型。 */
internal class BlurayTsPayloadReaderFactory(
    private val framing: M2tsFraming,
    private val audioStreams: List<MediaStream> = emptyList(),
    subtitleStreams: List<MediaStream> = emptyList(),
    private val clipped: Boolean = false,
) : TsPayloadReader.Factory {
    private val standard = DefaultTsPayloadReaderFactory()
    // CLPI 的随机访问点可指向非 IDR 的 I 图像；不能等待下一次 IDR 才让硬解开始。
    // 蓝光已有 AUD，不启用额外的访问单元拆分。
    private val hdmv = DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or
        if (clipped) DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES else 0)
    private val subtitles = subtitleStreams.filterNot { it.isExternal }
    private var audioOrdinal = 0
    private var subtitleOrdinal = 0
    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> = standard.createInitialPayloadReaders()
    override fun createPayloadReader(type: Int, info: TsPayloadReader.EsInfo): TsPayloadReader? {
        if (framing.packetSize != 192) return standard.createPayloadReader(type, info)
        // FFmpeg/Emby 的流索引按 PMT 声明顺序建立，不能使用按 Renderer 分组后的 Media3 顺序。
        val stream = when (type) {
            in 0x80..0x87, 0xa1, 0xa2 -> audioStreams.getOrNull(audioOrdinal++)
            0x90 -> subtitles.getOrNull(subtitleOrdinal++)
            else -> null
        }
        val reader = when (type) {
            0x85, 0x86 -> PesReader(BlurayDtsReader(info.language, info.roleFlags, clipped))
            0x90 -> PesReader(BlurayPgsReader(info.language, info.roleFlags, clipped))
            0x80 -> PesReader(BlurayLpcmReader(info.language, info.roleFlags, clipped))
            // 原型必须暴露未实现音轨，不能把缺音轨误报为完整兼容。
            0x83 -> throw ParserException.createForUnsupportedContainerFeature(
                "Media3 Blu-ray prototype does not yet support stream type 0x${type.toString(16)}")
            else -> hdmv.createPayloadReader(type, info)
        } ?: return null
        if (stream == null) return reader
        return object : TsPayloadReader {
            override fun init(adjuster: TimestampAdjuster, out: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
                reader.init(adjuster, object : ExtractorOutput {
                    override fun track(id: Int, trackType: Int): TrackOutput = object : ForwardingTrackOutput(out.track(id, trackType)) {
                        override fun format(format: Format) = super.format(bindBlurayStreamFormat(format, stream))
                    }
                    override fun endTracks() = out.endTracks()
                    override fun seekMap(map: SeekMap) = out.seekMap(map)
                }, ids)
            }
            override fun seek() = reader.seek()
            override fun consume(data: ParsableByteArray, flags: Int) = reader.consume(data, flags)
        }
    }
}

internal fun bindBlurayStreamFormat(format: Format, stream: MediaStream): Format {
    val matches = when (stream.codec?.lowercase()) {
        "dts", "dca" -> format.sampleMimeType?.startsWith("audio/vnd.dts") == true
        "ac3" -> format.sampleMimeType == MimeTypes.AUDIO_AC3
        "eac3" -> format.sampleMimeType == MimeTypes.AUDIO_E_AC3 ||
            format.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC
        "pcm_bluray" -> format.sampleMimeType == MimeTypes.AUDIO_RAW
        "truehd" -> format.sampleMimeType == MimeTypes.AUDIO_TRUEHD
        "pgssub", "pgs" -> format.sampleMimeType == MimeTypes.APPLICATION_PGS
        else -> false
    }
    if (!matches) throw ParserException.createForMalformedContainer("Emby Blu-ray stream index does not match PMT codec", null)
    return format.buildUpon().setId("emby-stream:${stream.index}")
        .setLabel(stream.displayTitle).setLanguage(stream.language ?: format.language).build()
}

/** PGS Display Set 可跨 PES；只在 END 段提交，保留 Media3 内置解析与位图渲染。 */
internal class BlurayPgsReader(private val language: String?, private val roles: Int,
    private val clipped: Boolean = false) : ElementaryStreamReader {
    private lateinit var output: TrackOutput
    private val header = ByteArray(3)
    private var headerSize = 0
    private var payloadRemaining = 0
    private var segmentType = 0
    private var sampleSize = 0
    private var timeUs = C.TIME_UNSET

    override fun createTracks(out: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
        ids.generateNewId()
        output = out.track(ids.trackId, C.TRACK_TYPE_TEXT)
        output.format(Format.Builder().setId(ids.formatId).setContainerMimeType(MimeTypes.VIDEO_MP2T)
            .setSampleMimeType(MimeTypes.APPLICATION_PGS).setLanguage(language).setRoleFlags(roles).build())
    }

    override fun seek() {
        headerSize = 0
        payloadRemaining = 0
        sampleSize = 0
        timeUs = C.TIME_UNSET
    }

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        if (sampleSize == 0 && headerSize == 0) timeUs = pesTimeUs
    }

    override fun consume(data: ParsableByteArray) {
        while (data.bytesLeft() > 0) {
            if (headerSize < 3) {
                val count = minOf(3 - headerSize, data.bytesLeft())
                data.readBytes(header, headerSize, count)
                headerSize += count
                if (headerSize < 3) return
                segmentType = header[0].toInt() and 255
                payloadRemaining = ((header[1].toInt() and 255) shl 8) or (header[2].toInt() and 255)
                if (segmentType == 0x80 && payloadRemaining != 0) {
                    throw ParserException.createForMalformedContainer("PGS END segment is not empty", null)
                }
                if (sampleSize + 3L + payloadRemaining > 4L * 1024 * 1024) {
                    throw ParserException.createForMalformedContainer("PGS display set exceeds 4 MiB", null)
                }
                // 尚无时间基准的集合不能写入下游：无 metadata 的字节无法按样本释放。
                if (timeUs != C.TIME_UNSET) output.sampleData(ParsableByteArray(header), 3)
                sampleSize += 3
            }
            val count = minOf(data.bytesLeft(), payloadRemaining)
            if (timeUs != C.TIME_UNSET) output.sampleData(data, count) else data.skipBytes(count)
            sampleSize += count
            payloadRemaining -= count
            if (payloadRemaining == 0) {
                headerSize = 0
                if (segmentType == 0x80) {
                    if (timeUs != C.TIME_UNSET) {
                        output.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, sampleSize, 0, null)
                    }
                    sampleSize = 0
                }
            }
        }
    }

    override fun packetFinished(isEndOfInput: Boolean) {
        if (isEndOfInput && !clipped && (sampleSize != 0 || headerSize != 0)) {
            throw ParserException.createForMalformedContainer("Incomplete PGS display set", null)
        }
    }
}
