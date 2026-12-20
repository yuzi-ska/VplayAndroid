package com.vplay.android.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/** 响应头阶段拒绝失效的随机读取，避免 OkHttpDataSource 从文件头补读数十 GB。 */
internal class M2tsRangeInterceptor(private val framing: M2tsFraming) : Interceptor {
    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val start = chain.request().header("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
        // 包长未确认或普通 188 字节 TS 继续沿用原行为；非成功响应交给 Media3 分类。
        if (framing.packetSize == 192 && start != null && start > 0 && response.isSuccessful) {
            val range = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire)
            val actualStart = range?.groupValues?.get(1)?.toLongOrNull()
            val end = range?.groupValues?.get(2)?.toLongOrNull()
            val total = range?.groupValues?.get(3)?.toLongOrNull()
            if (response.code != 206 || actualStart != start || end == null || end < start ||
                (total != null && end >= total)) {
                response.close()
                throw IOException("M2TS source did not honor the requested byte range")
            }
        }
        return response
    }
}

/** 创建时间：2026-10-07 15:20:00。为 TS 提供不含蓝光到达时间前缀的虚拟字节地址。 */
internal class M2tsPacketReader(
    private val upstream: DataReader,
    skip: Int = 0,
    private val index: M2tsPcrIndex? = null,
    private var packetPosition: Long = 0,
) : DataReader {
    companion object {
        fun physicalPosition(logical: Long): Long = Math.multiplyExact(logical / 188, 192)
        fun packetOffset(logical: Long): Int = (logical % 188).toInt()
        fun detectPacketSize(bytes: ByteArray): Int = when {
            bytes.size >= 192 * 5 && (0..4).all { bytes[it * 192 + 4] == 0x47.toByte() } -> 192
            bytes.size >= 188 * 5 && (0..4).all { bytes[it * 188] == 0x47.toByte() } -> 188
            else -> 0
        }
    }

    // 一次填充 256 包，避免每个扇区或 TS 包触发上游读取。
    private val buffer = ByteArray(192 * 256)
    private var position = 0
    private var limit = 0
    private var payloadOffset = skip

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position == limit) {
            position = 0
            limit = 0
            while (limit < buffer.size) {
                val count = upstream.read(buffer, limit, buffer.size - limit)
                if (count == C.RESULT_END_OF_INPUT) break
                if (count == 0) throw IOException("M2TS upstream made no progress")
                limit += count
            }
            if (limit == 0) return C.RESULT_END_OF_INPUT
            if (limit % 192 != 0) throw EOFException("Truncated M2TS packet")
            index?.collect(buffer, limit, packetPosition)
            packetPosition += limit / 192 * 188
        }
        var written = 0
        while (written < length && position < limit) {
            val count = minOf(length - written, 188 - payloadOffset)
            buffer.copyInto(target, offset + written, position + 4 + payloadOffset,
                position + 4 + payloadOffset + count)
            written += count
            payloadOffset += count
            if (payloadOffset == 188) {
                payloadOffset = 0
                position += 192
            }
        }
        return written
    }
}

/** 每个 MediaSource 拥有探测结果，Loader 的重试/Seek 共用；切换媒体时自然销毁。 */
internal class M2tsFraming {
    @Volatile var packetSize: Int = 0
    val index by lazy { M2tsPcrIndex() }
}

internal class M2tsDataSource(
    private val upstream: DataSource,
    private val framing: M2tsFraming,
) : DataSource {
    private var reader: DataReader = upstream
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        if (framing.packetSize == 0) {
            // 探测实际返回内容；声明 bluray 的服务器也可能已返回普通 188 字节 TS。
            val prefix = ByteArray(192 * 5)
            try {
                upstream.open(dataSpec.buildUpon().setPosition(0).setLength(prefix.size.toLong()).build())
                var count = 0
                while (count < prefix.size) {
                    val read = upstream.read(prefix, count, prefix.size - count)
                    if (read == -1) break
                    if (read == 0) throw IOException("TS probe made no progress")
                    count += read
                }
                // 未识别为 M2TS 时仍走原始嗅探，保留普通 TS 的前导元数据容忍能力。
                framing.packetSize = M2tsPacketReader.detectPacketSize(prefix.copyOf(count)).takeIf { it != 0 } ?: -1
            } finally {
                upstream.close()
            }
        }
        if (framing.packetSize != 192) {
            reader = upstream
            remaining = upstream.open(dataSpec)
            return remaining
        }
        val skip = M2tsPacketReader.packetOffset(dataSpec.position)
        val physicalLength = if (dataSpec.length == C.LENGTH_UNSET.toLong()) dataSpec.length else {
            Math.multiplyExact(Math.addExact(dataSpec.length, skip + 187L) / 188, 192)
        }
        val length = upstream.open(dataSpec.buildUpon()
            .setPosition(M2tsPacketReader.physicalPosition(dataSpec.position))
            .setLength(physicalLength).build())
        if (length >= 0 && length % 192 != 0L) throw EOFException("Truncated M2TS response")
        reader = M2tsPacketReader(upstream, skip, framing.index, dataSpec.position - skip)
        val available = if (length < 0) length else length / 192 * 188 - skip
        if (length >= 0 && available < 0) throw EOFException("M2TS seek exceeds response")
        remaining = if (dataSpec.length < 0) available else {
            if (available < 0) dataSpec.length else minOf(available, dataSpec.length)
        }
        return remaining
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = reader.read(target, offset,
            if (remaining < 0) length else minOf(length.toLong(), remaining).toInt())
        if (count > 0 && remaining >= 0) remaining -= count
        return count
    }

    override fun close() {
        reader = upstream
        remaining = C.LENGTH_UNSET.toLong()
        upstream.close()
    }
}
