package com.vplay.android.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.TsExtractor
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.MediaStream
import okhttp3.OkHttpClient
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer

/** 创建时间：2026-10-08 14:30:00。发现正片在 Loader 中运行；裁剪、拼接、轨道与硬解仍交给 Media3。 */
internal class BlurayIsoMediaSource(
    private val context: Context,
    private val client: OkHttpClient,
    private val item: MediaItem,
    private val session: PlaybackSession,
    private val drm: DrmSessionManagerProvider?,
    private val policy: LoadErrorHandlingPolicy?,
) : CompositeMediaSource<Int>() {
    private lateinit var disc: BlurayIsoSession
    private var loader: Loader? = null
    private var child: MediaSource? = null
    private var publishedItem = item

    override fun getMediaItem(): MediaItem = publishedItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean =
        mediaItem.mediaId == item.mediaId && mediaItem.localConfiguration == item.localConfiguration

    override fun updateMediaItem(mediaItem: MediaItem) {
        val existingExtras = publishedItem.mediaMetadata.extras
        val mergedMetadata = if (existingExtras != null && mediaItem.mediaMetadata.extras == null) {
            mediaItem.mediaMetadata.buildUpon().setExtras(Bundle(existingExtras)).build()
        } else {
            mediaItem.mediaMetadata
        }
        publishedItem = mediaItem.buildUpon().setMediaMetadata(mergedMetadata).build()
        child?.updateMediaItem(publishedItem)
    }
    override fun prepareSourceInternal(listener: TransferListener?) {
        super.prepareSourceInternal(listener)
        val activeDisc = BlurayIsoSession(client, session.streamUrl, session.httpHeaders)
        disc = activeDisc
        val discovery = object : Loader.Loadable {
            override fun cancelLoad() = activeDisc.close()
            override fun load() = activeDisc.open()
        }
        loader = Loader("BlurayTitle").also { it.startLoading(discovery, object : Loader.Callback<Loader.Loadable> {
            override fun onLoadCompleted(load: Loader.Loadable, elapsed: Long, duration: Long) {
                val title = checkNotNull(activeDisc.title)
                val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
                    putLongArray(BlurayIsoSession.CHAPTER_TIMES, title.chapters90k.map { ticksToUs(it) / 1000 }.toLongArray())
                }
                publishedItem = item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
                val builder = ConcatenatingMediaSource2.Builder().setMediaItem(publishedItem)
                val audioStreams = session.audioStreams.filterNot { it.isExternal }
                var titleTimeUs = 0L
                title.clips.forEachIndexed { index, clip ->
                    val clipStartUs = titleTimeUs
                    val dataSource = EmbyMediaSourceFactory.createDynamicDataSourceFactory(context, client, { item.mediaId },
                        clipFactory = { BlurayClipDataSource(activeDisc, index, clip, item.localConfiguration!!.uri) })
                    val factory = DefaultMediaSourceFactory(dataSource,
                        ExtractorsFactory { arrayOf(BlurayClipExtractor(activeDisc, index, clip, clipStartUs,
                            audioStreams)) })
                    drm?.let(factory::setDrmSessionManagerProvider)
                    policy?.let(factory::setLoadErrorHandlingPolicy)
                    titleTimeUs += clip.outUs - clip.inUs
                    // 主流和外挂字幕统一到正片时钟，复用默认工厂的字幕延迟加载和精确时间裁剪。
                    val clippedItem = item.buildUpon().setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(clipStartUs).setEndPositionUs(titleTimeUs).build()).build()
                    builder.add(factory.createMediaSource(clippedItem), (clip.outUs - clip.inUs + 999) / 1000)
                }
                child = builder.build().also { prepareChildSource(0, it) }
            }
            override fun onLoadCanceled(load: Loader.Loadable, elapsed: Long, duration: Long, released: Boolean) = Unit
            override fun onLoadError(load: Loader.Loadable, elapsed: Long, duration: Long, error: IOException, count: Int): Loader.LoadErrorAction =
                Loader.DONT_RETRY_FATAL
        }, 0) }
    }

    override fun maybeThrowSourceInfoRefreshError() { loader?.maybeThrowError(); super.maybeThrowSourceInfoRefreshError() }
    override fun onChildSourceInfoRefreshed(id: Int, source: MediaSource, timeline: Timeline) = refreshSourceInfo(timeline)
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        checkNotNull(child).createPeriod(id, allocator, startPositionUs)
    override fun releasePeriod(period: MediaPeriod) = checkNotNull(child).releasePeriod(period)
    override fun releaseSourceInternal() {
        disc.close() // 先取消 Range，解除在途 native 回调；文件句柄最后关闭时释放 UDF 上下文。
        loader?.release()
        loader = null
        super.releaseSourceInternal()
        child = null
    }
}

internal class BlurayClipDataSource(
    private val disc: BlurayIsoSession,
    private val index: Int,
    private val clip: BlurayClipInfo,
    private val sourceUri: Uri,
) : BaseDataSource(true) {
    private var file = 0L
    private var position = 0L
    private var remaining = 0L
    private var opened = false
    private val nativeBuffer = ByteBuffer.allocateDirect(192 * 256)
    private var packets: M2tsPacketReader? = null
    override fun getUri(): Uri = sourceUri
    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        if (spec.position < 0 || spec.position > clip.length) throw EOFException("Blu-ray clip seek exceeds file")
        file = disc.openFile(index)
        position = clip.startPacket * 192 + M2tsPacketReader.physicalPosition(spec.position)
        remaining = if (spec.length < 0) clip.length - spec.position else minOf(spec.length, clip.length - spec.position)
        val end = clip.endPacket * 192
        packets = M2tsPacketReader({ target, offset, length ->
            if (position >= end) C.RESULT_END_OF_INPUT else {
                val count = minOf(length.toLong(), end - position, nativeBuffer.capacity().toLong()).toInt()
                nativeBuffer.clear()
                val read = disc.readFile(file, position, nativeBuffer, count)
                if (read <= 0) throw EOFException("Truncated Blu-ray clip")
                nativeBuffer.position(0)
                nativeBuffer.get(target, offset, read)
                position += read
                read
            }
        }, M2tsPacketReader.packetOffset(spec.position))
        opened = true
        transferStarted(spec)
        return remaining
    }
    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = checkNotNull(packets).read(target, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw EOFException("Truncated Blu-ray clip")
        remaining -= count
        bytesTransferred(count)
        return count
    }
    override fun close() {
        packets = null
        if (file != 0L) { disc.closeFile(file); file = 0 }
        if (opened) { opened = false; transferEnded() }
    }
}

/** CLPI 的随机访问位置取代 TS 的 PCR 尾部探测，PES 保留原始时钟，MPLS 裁剪由 ClippingMediaSource 完成。 */
internal class BlurayClipExtractor(private val disc: BlurayIsoSession, private val index: Int,
    private val clip: BlurayClipInfo, private val titleStartUs: Long,
    private val audioStreams: List<MediaStream>) : Extractor {
    private val delegate = TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, DefaultSubtitleParserFactory(),
        TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
        BlurayTsPayloadReaderFactory(M2tsFraming().apply { packetSize = 192 }, clipped = true),
        EmbyMediaSourceFactory.BLURAY_TIMESTAMP_SEARCH_BYTES)
    private var childInput: DefaultExtractorInput? = null
    private var outerInput: ExtractorInput? = null
    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)
    override fun init(output: ExtractorOutput) = delegate.init(object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput {
            val stream = clip.streams.firstOrNull { it.pid == id && it.type == type }
            val stableId = if (stream == null) 100_000 + id else (type shl 16) + stream.ordinal
            return object : ForwardingTrackOutput(output.track(stableId, type)) {
                override fun format(format: Format) = super.format(if (stream == null) format else
                    bindBlurayIsoStreamFormat(format, stream, audioStreams))
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) =
                    super.sampleMetadata(if (timeUs == C.TIME_UNSET) timeUs else timeUs - clip.inUs + titleStartUs,
                        flags, size, offset, crypto)
            }
        }
        override fun endTracks() = output.endTracks()
        override fun seekMap(ignored: SeekMap) = output.seekMap(object : SeekMap {
            override fun isSeekable(): Boolean = true
            override fun getDurationUs(): Long = titleStartUs + clip.outUs - clip.inUs
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val rawTimeUs = (timeUs - titleStartUs + clip.inUs).coerceIn(clip.inUs, clip.outUs - 1)
                val point = disc.seekPoint(index, rawTimeUs)
                return SeekMap.SeekPoints(SeekPoint(point[1] - clip.inUs + titleStartUs, point[0]))
            }
        })
    })
    override fun read(input: ExtractorInput, position: PositionHolder): Int {
        if (outerInput !== input) {
            outerInput = input
            // 长度隐藏只用于禁止通用 TS 扫尾和 PCR 二分；真实 I/O 仍由有界数据源校验。
            childInput = DefaultExtractorInput(input, input.position, C.LENGTH_UNSET.toLong())
        }
        return delegate.read(checkNotNull(childInput), position)
    }
    override fun seek(position: Long, timeUs: Long) { delegate.seek(position, timeUs); childInput = null; outerInput = null }
    override fun release() = delegate.release()
}

internal fun bindBlurayIsoStreamFormat(format: Format, stream: BlurayStreamInfo,
    audioStreams: List<MediaStream>): Format {
    val nativeFormat = format.buildUpon().setId("bluray:${stream.type}:${stream.ordinal}")
        .setLanguage(stream.language.takeIf { it.isNotEmpty() } ?: format.language).build()
    // MPLS 逻辑序号不随片段 PID 或 Renderer 分组变化；没有 Emby 音轨元数据时保留原盘身份。
    val metadata = if (stream.type == C.TRACK_TYPE_AUDIO) audioStreams.getOrNull(stream.ordinal) else null
    return if (metadata == null) nativeFormat else bindBlurayStreamFormat(nativeFormat, metadata)
}
