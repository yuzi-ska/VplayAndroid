/*
 * 创建时间：2026-06-24 12:00:00
 *
 * Emby MediaItem 工厂：将 domain.PlaybackSession 转换为 Media3 MediaItem。
 *
 * 关键实现点：
 * - mediaId 编码："${itemId}|${mediaSourceId}"，用于 Service 端重建时检索 PlaybackSession
 * - MIME 类型推断：根据 streamUrl 后缀或 PlayMethod（Transcode 通常返回 HLS）
 * - HTTP headers 不放进 MediaItem：因为 MediaItem 跨进程会丢失，需要在 Service 侧通过 PlaybackSession 配置 DataSource.Factory
 * - 外挂字幕：通过 MediaItem.SubtitleConfiguration 附加到 MediaItem
 *
 * 为什么不把 headers 放进 MediaItem：
 * - MediaItem.Builder 没有 setRequestHeaders 方法
 * - MediaItem 跨进程传递时，localConfiguration 会被剥离
 * - 正确做法：通过 PlaybackSessionRegistry 传递，Service 侧重建 DataSource.Factory
 */

package com.vplay.android.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.common.util.TimestampAdjuster
import com.vplay.android.core.network.EmbyAuthInterceptor
import com.vplay.android.core.network.ServerAddressRegistry
import com.vplay.android.data.emby.EmbyUrlBuilder
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PlaybackSession
import com.vplay.android.domain.model.PlayMethod
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException

internal class ExternalSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory by delegate {
    override fun create(format: Format): SubtitleParser {
        val parser = delegate.create(format)
        if (format.sampleMimeType != MimeTypes.APPLICATION_SUBRIP ||
            format.id?.startsWith(EmbyMediaSourceFactory.EXTERNAL_SUBTITLE_ID_PREFIX) != true
        ) return parser

        return object : SubtitleParser by parser {
            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>,
            ) {
                var endUs = C.TIME_UNSET
                parser.parse(data, offset, length, outputOptions) { sample ->
                    endUs = maxOf(endUs, sample.endTimeUs)
                    output.accept(sample)
                }
                // Media3 按样本起点定位，末句结束处补空事件，避免跳入末句时被当成已播完。
                if (endUs > 0 && endUs >= outputOptions.startTimeUs) {
                    output.accept(CuesWithTiming(emptyList(), endUs, 0L))
                }
            }
        }
    }
}

object EmbyMediaSourceFactory {

    internal const val EXTERNAL_SUBTITLE_ID_PREFIX = "emby-external:"
    private const val MEDIA_ID_SEPARATOR = "|"
    private const val MAX_SUBTITLE_BYTES = 10L * 1024L * 1024L
    // 高码率 M2TS 的 PCR 间距超过默认 112,800 字节时，Seek 会退回粗略位置并线性补读。
    internal const val BLURAY_TIMESTAMP_SEARCH_BYTES = 1024 * 1024
    /**
     * 将 PlaybackSession 转换为 Media3 MediaItem，同时填充系统媒体控制（Android 通知栏/锁屏卡片）
     * 所需的 MediaMetadata（标题、副标题/剧集信息与封面 URI）。
     */
    fun createMediaItem(
        session: PlaybackSession,
        title: String = "",
        subtitle: String = "",
        artworkUrl: String? = null,
        mediaId: String = encodeMediaId(session.itemId, session.mediaSourceId),
    ): MediaItem {
        val mimeType = inferMimeType(session.streamUrl, session.playMethod, session.container)

        val subtitleConfigurations = session.externalSubtitles.map { subtitle ->
            val subtitleMimeType = when (subtitle.format.lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "srt" -> MimeTypes.APPLICATION_SUBRIP
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.TEXT_VTT
            }
            MediaItem.SubtitleConfiguration.Builder(SubtitleEncoding.encodeSubtitleUri(subtitle.url))
                .setId("$EXTERNAL_SUBTITLE_ID_PREFIX${subtitle.streamIndex}")
                .setMimeType(subtitleMimeType)
                .setLanguage(subtitle.language)
                .setLabel(subtitle.title)
                .build()
        }

        val builder = MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(session.streamUrl)
            .setSubtitleConfigurations(subtitleConfigurations)
            .setMediaMetadata(buildPlaybackMediaMetadata(title, subtitle, artworkUrl))
        // 仅在能可靠判断时设置 MIME；否则让 ExoPlayer 嗅探，避免 static 无扩展名误判 MP4
        if (mimeType != null) {
            builder.setMimeType(mimeType)
        }
        return builder.build()
    }

    /**
     * 构造供 MediaSession / Android 13+ 系统媒体控制卡片使用的 MediaMetadata：
     * Android SystemUI 优先读 title/displayTitle 作为主标题、artist（其次 subtitle）作为副标题。
     */
    internal fun buildPlaybackMediaMetadata(
        title: String,
        subtitle: String,
        artworkUrl: String?,
        existingExtras: android.os.Bundle? = null,
    ): MediaMetadata {
        val cleanTitle = title.trim().takeIf { it.isNotEmpty() }
        val cleanSubtitle = subtitle.trim().takeIf { it.isNotEmpty() }
        val cleanArtwork = artworkUrl?.trim()?.takeIf { it.isNotEmpty() }
        return MediaMetadata.Builder()
            .apply {
                cleanTitle?.let {
                    setTitle(it)
                    setDisplayTitle(it)
                }
                cleanSubtitle?.let {
                    setSubtitle(it)
                    setArtist(it)
                }
                cleanArtwork?.let { setArtworkUri(Uri.parse(it)) }
                existingExtras?.let { setExtras(android.os.Bundle(it)) }
            }
            .build()
    }

    internal data class ArtworkRequestSpec(
        val url: String,
        val headers: Map<String, String>,
    )

    /**
     * 解析系统媒体控制封面请求的目标 URL 与认证头（纯函数，JVM 可测）：
     * - 活动会话已就绪：仅对信任源（配置地址/内网直连生效地址）自动 rebase 并附加 X-Emby-Token；
     * - 冷启动首帧会话尚未从 DataStore 返回：仅当封面与当前播放流同源时回退使用 PlaybackSessionRegistry
     *   已写入的 token，避免强鉴权服务端首帧 401 毒化 CacheBitmapLoader，且绝不向外域泄漏凭据。
     */
    internal fun resolveArtworkRequest(
        rawUrl: String,
        session: EmbySession?,
        fallbackOriginAndToken: Pair<String, String>? = null,
    ): ArtworkRequestSpec {
        if (session != null) {
            val trustedBases = listOf(
                session.serverUrl,
                ServerAddressRegistry.effectiveBaseUrl(session.serverUrl),
            ).distinct()
            val isTrustedEmby = EmbyUrlBuilder.isRelativeOrTrustedOrigin(trustedBases, rawUrl)
            val targetUrl = if (isTrustedEmby) {
                ServerAddressRegistry.rebaseUrl(rawUrl, session.serverUrl)
            } else {
                rawUrl
            }
            val headers = if (isTrustedEmby && session.accessToken.isNotBlank()) {
                mapOf(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN to session.accessToken)
            } else {
                emptyMap()
            }
            return ArtworkRequestSpec(url = targetUrl, headers = headers)
        }
        val (fallbackOrigin, fallbackToken) = fallbackOriginAndToken ?: return ArtworkRequestSpec(rawUrl, emptyMap())
        val isSameOrigin = fallbackOrigin.isNotBlank() &&
            fallbackToken.isNotBlank() &&
            EmbyUrlBuilder.isRelativeOrTrustedOrigin(listOf(fallbackOrigin), rawUrl)
        val headers = if (isSameOrigin) {
            mapOf(EmbyAuthInterceptor.HEADER_X_EMBY_TOKEN to fallbackToken)
        } else {
            emptyMap()
        }
        return ArtworkRequestSpec(url = rawUrl, headers = headers)
    }

    /**
     * 供 PlaybackService MediaSession BitmapLoader 使用的认证封面数据源：
     * 委托 [resolveArtworkRequest] 处理内网 rebase、信任源校验与冷启动兜底凭据，
     * 保持「图片 URL 不带 api_key」的安全不变量。
     */
    internal fun createArtworkDataSourceFactory(
        okHttpClient: OkHttpClient,
        sessionProvider: () -> EmbySession?,
        fallbackOriginAndTokenProvider: () -> Pair<String, String>? = { null },
    ): DataSource.Factory = DataSource.Factory {
        object : DataSource {
            private var delegate: DataSource? = null
            private val transferListeners = mutableSetOf<androidx.media3.datasource.TransferListener>()

            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                if (transferListeners.add(transferListener)) {
                    delegate?.addTransferListener(transferListener)
                }
            }

            override fun open(dataSpec: DataSpec): Long {
                val resolved = resolveArtworkRequest(
                    rawUrl = dataSpec.uri.toString(),
                    session = sessionProvider(),
                    fallbackOriginAndToken = fallbackOriginAndTokenProvider(),
                )
                val ds = OkHttpDataSource.Factory(okHttpClient)
                    .setDefaultRequestProperties(resolved.headers)
                    .createDataSource()
                transferListeners.forEach(ds::addTransferListener)
                delegate = ds
                return ds.open(dataSpec.withUri(Uri.parse(resolved.url)))
            }

            override fun getUri(): Uri? = delegate?.getUri()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val d = delegate ?: throw IllegalStateException("Artwork DataSource not open")
                return d.read(buffer, offset, length)
            }

            override fun close() {
                delegate?.close()
                delegate = null
            }
        }
    }

    /**
     * 拉取外挂字幕原始字节并做编码归一化（GBK→UTF-8）。
     * 字幕 URL 固定为 Emby 的 http(s) 流，直接用 OkHttpDataSource，不套 DefaultDataSource（无需 Context）。
     * 下载/读取异常统一在此关闭数据源后向上抛，由 media3 Loader 按失败重试处理，不残留半开连接。
     */
    internal fun fetchSubtitleBytes(
        okHttpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
    ): ByteArray {
        val dataSource = OkHttpDataSource.Factory(okHttpClient)
            .setDefaultRequestProperties(headers)
            .createDataSource()
        // open 失败同样关闭连接；读取阶段由 readAllAndNormalizeSubtitle 的 finally 负责
        val length = try {
            dataSource.open(DataSpec(Uri.parse(url)))
        } catch (e: Exception) {
            dataSource.close()
            throw e
        }
        return readAllAndNormalizeSubtitle(dataSource, length)
    }

    /**
     * 读满数据源全部字节并做编码归一化，finally 保证数据源关闭。
     * 独立于 DataSpec/Context，可在 JVM 单测中用 FakeDataSource 验证读取出错时连接仍被关闭。
     */
    internal fun readAllAndNormalizeSubtitle(
        dataSource: DataSource,
        openLength: Long,
    ): ByteArray {
        try {
            if (openLength == 0L) return ByteArray(0)
            if (openLength > MAX_SUBTITLE_BYTES) {
                throw IOException("Subtitle response exceeds ${MAX_SUBTITLE_BYTES} bytes")
            }
            val initialSize = openLength.takeIf { it > 0L }?.toInt() ?: 0
            val buffer = ByteArrayOutputStream(initialSize)
            val chunk = ByteArray(64 * 1024)
            var totalBytes = 0L
            while (true) {
                val r = dataSource.read(chunk, 0, chunk.size)
                if (r == C.RESULT_END_OF_INPUT) break
                if (r > 0) {
                    totalBytes += r
                    if (totalBytes > MAX_SUBTITLE_BYTES) {
                        throw IOException("Subtitle response exceeds ${MAX_SUBTITLE_BYTES} bytes")
                    }
                    buffer.write(chunk, 0, r)
                }
            }
            return SubtitleEncoding.normalizeSubtitleBytesToUtf8(buffer.toByteArray())
        } finally {
            dataSource.close()
        }
    }

    /**
     * 创建带默认 HTTP headers 的 DataSource.Factory。
     *
     * 为什么需要单独的 factory：
     * - headers 是 per-PlaybackSession 的，不是全局的
     * - Service 侧切换媒体时，需要用新的 headers 重建 factory
     *
     * @param context Android Context
     * @param okHttpClient OkHttpClient 实例（来自 AppContainer）
     * @param headers HTTP headers（从 PlaybackSession.httpHeaders 获取）
     * @return DataSource.Factory
     */
    fun createDataSourceFactory(
        context: Context,
        okHttpClient: OkHttpClient,
        headers: Map<String, String> = emptyMap()
    ): DataSource.Factory {
        val okHttpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
            .setDefaultRequestProperties(headers)

        return DefaultDataSource.Factory(context, okHttpDataSourceFactory)
    }

    /**
     * 创建一个动态 DataSource.Factory，每次打开时从 PlaybackSessionRegistry 查询当前 mediaId 对应的 headers。
     *
     * 为什么需要动态 Factory：
     * - ExoPlayer 的 mediaSourceFactory 只能在构建时设置一次
     * - 不同 mediaId 需要不同的认证 headers
     * - 每次打开 DataSource 时动态从 Registry 获取当前 session 的 headers
     *
     * @param context Android Context
     * @param okHttpClient OkHttpClient 实例（来自 AppContainer）
     * @param currentMediaIdProvider 提供当前播放的 mediaId 的函数
     * @return DataSource.Factory
     */
    internal fun createDynamicDataSourceFactory(
        context: Context,
        okHttpClient: OkHttpClient,
        currentMediaIdProvider: () -> String?,
        framing: M2tsFraming? = null,
        clipFactory: DataSource.Factory? = null,
    ): DataSource.Factory {
        // 每个媒体源只派生一次；连接池、认证及超时复用现有 client。
        val streamingClient = if (framing == null) okHttpClient else okHttpClient.newBuilder()
            .addNetworkInterceptor(M2tsRangeInterceptor(framing)).build()
        return DataSource.Factory {
            object : DataSource {
                private var delegate: DataSource? = null
                // Loader 在 open 前注册监听；每次换认证数据源时必须转接，不能丢掉带宽统计。
                private val transferListeners = mutableSetOf<androidx.media3.datasource.TransferListener>()
                // 字幕转码后的内存数据源：存在时 read/getUri 优先走它
                private var memorySource: DataSource? = null
                private var memoryOpen = false
                // open 时的请求 URI：字幕分支转码后 delegate 被置空，getUri 用它兜底返回原始字幕 URL
                private var lastUri: Uri? = null

                override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                    if (transferListeners.add(transferListener)) {
                        delegate?.addTransferListener(transferListener)
                        memorySource?.addTransferListener(transferListener)
                    }
                }

                override fun open(dataSpec: DataSpec): Long {
                    lastUri = dataSpec.uri
                    val subtitleUrl = SubtitleEncoding.decodeSubtitleUrl(dataSpec.uri)
                    if (subtitleUrl != null) {
                        // 文本字幕：拉原始字节做编码归一化（GBK→UTF-8）。
                        // media3 的 SsaParser 等只认 UTF-8/UTF-16(BOM)，GBK 字幕会乱码甚至整条轨道被禁用；
                        // 下载与转码在 fetchSubtitleBytes 内完成，其内部 try/finally 保证连接关闭
                        memoryOpen = false
                        memorySource = null
                        val mediaId = currentMediaIdProvider()
                        val session = mediaId?.let { PlaybackSessionRegistry.get(it) }
                        val normalized = fetchSubtitleBytes(
                            okHttpClient = okHttpClient,
                            url = subtitleUrl,
                            headers = session?.httpHeaders ?: emptyMap(),
                        )
                        memoryOpen = true
                        if (normalized.isEmpty()) return 0L
                        memorySource = ByteArrayDataSource(normalized).also { source ->
                            transferListeners.forEach(source::addTransferListener)
                        }
                        return memorySource!!.open(DataSpec(dataSpec.uri))
                    }

                    val mediaId = currentMediaIdProvider()
                    val session = mediaId?.let { PlaybackSessionRegistry.get(it) }
                    val headers = session?.httpHeaders ?: emptyMap()

                    if (clipFactory != null) {
                        val ds = clipFactory.createDataSource()
                        transferListeners.forEach(ds::addTransferListener)
                        delegate = ds
                        return ds.open(dataSpec)
                    }
                    val factory = createDataSourceFactory(context, streamingClient, headers)
                    val raw = factory.createDataSource()
                    val ds = if (framing == null) raw else M2tsDataSource(raw, framing)
                    transferListeners.forEach(ds::addTransferListener)
                    delegate = ds
                    return ds.open(dataSpec)
                }

                override fun getUri(): Uri? {
                    memorySource?.let { return it.getUri() }
                    return delegate?.getUri() ?: lastUri
                }

                override fun read(target: ByteArray, offset: Int, length: Int): Int {
                    memorySource?.let { return it.read(target, offset, length) }
                    if (memoryOpen) return C.RESULT_END_OF_INPUT
                    val d = delegate ?: throw IllegalStateException("DataSource not open")
                    return d.read(target, offset, length)
                }

                override fun close() {
                    memorySource?.close()
                    memorySource = null
                    memoryOpen = false
                    delegate?.close()
                    delegate = null
                    lastUri = null
                }
            }
        }
    }

    /** 媒体源拥有原盘读取与包长探测状态；认证、Seek 和重试沿用现有 Media3/OkHttp 生命周期。 */
    internal fun createPlaybackMediaSourceFactory(
        context: Context,
        okHttpClient: OkHttpClient,
        currentMediaIdProvider: () -> String?,
    ): MediaSource.Factory {
        val subtitleParsers = ExternalSubtitleParserFactory()
        val normal = DefaultMediaSourceFactory(createDynamicDataSourceFactory(context, okHttpClient, currentMediaIdProvider))
            .setSubtitleParserFactory(subtitleParsers)
        return object : MediaSource.Factory {
            private var drmProvider: DrmSessionManagerProvider? = null
            private var errorPolicy: LoadErrorHandlingPolicy? = null
            override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
                drmProvider = provider
                normal.setDrmSessionManagerProvider(provider)
                return this
            }
            override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
                errorPolicy = policy
                normal.setLoadErrorHandlingPolicy(policy)
                return this
            }
            override fun getSupportedTypes(): IntArray = normal.supportedTypes
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val session = PlaybackSessionRegistry.get(mediaItem.mediaId)
                // Emby 也会把 static 原始镜像标为 DirectStream；真实 Range/UDF 校验才是读取门槛。
                if (session != null && session.playMethod != PlayMethod.Transcode &&
                    (session.container?.trim()?.equals("iso", ignoreCase = true) == true ||
                        session.fileName?.endsWith(".iso", ignoreCase = true) == true)) {
                    return BlurayIsoMediaSource(context, okHttpClient, mediaItem, session, drmProvider, errorPolicy)
                }
                val candidate = session != null && session.playMethod != PlayMethod.Transcode && (
                    session.container?.lowercase() in setOf("bluray", "m2ts", "mpegts", "ts") ||
                        session.fileName?.endsWith(".m2ts", ignoreCase = true) == true)
                if (!candidate) return normal.createMediaSource(mediaItem)
                val framing = M2tsFraming()
                val dataSource = createDynamicDataSourceFactory(context, okHttpClient, { mediaItem.mediaId }, framing)
                val extractors = ExtractorsFactory {
                    if (framing.packetSize == 192) {
                        val clock = TimestampAdjuster(0)
                        val ts = TsExtractor(
                            TsExtractor.MODE_SINGLE_PMT, 0, DefaultSubtitleParserFactory(), clock,
                            BlurayTsPayloadReaderFactory(framing, session.audioStreams, session.subtitleStreams),
                            BLURAY_TIMESTAMP_SEARCH_BYTES,
                        )
                        arrayOf(M2tsSeekExtractor(ts, framing.index, clock))
                    } else DefaultExtractorsFactory().createExtractors()
                }
                val factory = DefaultMediaSourceFactory(dataSource, extractors)
                    .setSubtitleParserFactory(subtitleParsers)
                drmProvider?.let(factory::setDrmSessionManagerProvider)
                errorPolicy?.let(factory::setLoadErrorHandlingPolicy)
                return factory.createMediaSource(mediaItem)
            }
        }
    }

    /**
     * 编码 mediaId："${itemId}|${mediaSourceId}"。
     *
     * @param itemId Emby 媒体项 ID
     * @param mediaSourceId Emby 媒体源 ID（可以为 null）
     * @return 编码后的 mediaId
     */
    fun encodeMediaId(itemId: String, mediaSourceId: String?): String {
        return if (mediaSourceId.isNullOrEmpty()) {
            itemId
        } else {
            "$itemId$MEDIA_ID_SEPARATOR$mediaSourceId"
        }
    }

    internal fun itemIdOfMediaId(mediaId: String): String = mediaId.substringBefore(MEDIA_ID_SEPARATOR)

    /**
     * 解码 mediaId：从 "itemId|mediaSourceId" 提取 (itemId, mediaSourceId)。
     *
     * @param mediaId 编码后的 mediaId
     * @return Pair(itemId, mediaSourceId)，mediaSourceId 不存在时为 null
     */
    fun decodeMediaId(mediaId: String): Pair<String, String?> {
        val index = mediaId.indexOf(MEDIA_ID_SEPARATOR)
        return if (index == -1) {
            mediaId to null
        } else {
            mediaId.substring(0, index) to mediaId.substring(index + 1)
        }
    }

    /**
     * 根据 streamUrl、container 推断 MIME。
     * @return null 表示不强制 MIME，交给 ExoPlayer 嗅探
     */
    internal fun inferMimeType(
        streamUrl: String,
        playMethod: PlayMethod,
        container: String? = null,
    ): String? {
        val lowerUrl = streamUrl.lowercase()
        when {
            lowerUrl.contains(".m3u8") -> return MimeTypes.APPLICATION_M3U8
            lowerUrl.contains(".mp4") || lowerUrl.contains(".m4v") || lowerUrl.contains(".mov") ->
                return MimeTypes.VIDEO_MP4
            lowerUrl.contains(".mkv") -> return MimeTypes.VIDEO_MATROSKA
            lowerUrl.contains(".webm") -> return MimeTypes.VIDEO_WEBM
        }

        return when (container?.lowercase()?.trim()) {
            "mp4", "m4v", "mov" -> MimeTypes.VIDEO_MP4
            "mkv", "matroska" -> MimeTypes.VIDEO_MATROSKA
            "webm" -> MimeTypes.VIDEO_WEBM
            "ts", "mpegts" -> null // 不强制 H264 MIME，避免 HEVC-in-TS 误判
            else -> null
        }
    }
}
