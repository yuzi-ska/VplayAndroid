package com.vplay.android.playback

import androidx.annotation.Keep
import androidx.media3.common.ParserException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** 创建时间：2026-10-08 14:30:00。单个媒体源拥有镜像缓存和 native 上下文，数据源只借用文件句柄。 */
@Keep
internal class BlurayIsoSession(client: OkHttpClient, url: String, headers: Map<String, String>) {
    private val ranges = BlurayRangeReader(client, url, headers)
    private val lock = Any()
    private val indexLock = Any()
    @Volatile private var handle = 0L
    private var files = 0
    @Volatile private var released = false
    @Volatile var title: BlurayTitleInfo? = null
        private set

    fun open() = synchronized(lock) {
        if (released) throw IOException("Blu-ray session was released")
        if (handle != 0L) return@synchronized
        if (!nativeAvailable) throw ParserException.createForUnsupportedContainerFeature("Blu-ray ISO requires arm64-v8a")
        ranges.probe()
        handle = nativeOpen()
        try {
            val info = Json.decodeFromString<BlurayTitleInfo>(nativeTitle(handle))
            info.validate()
            title = info
            ranges.streaming = true
        } catch (error: Exception) {
            nativeClose(handle)
            handle = 0
            throw error
        }
    }

    fun openFile(clip: Int): Long = synchronized(lock) {
        if (released || handle == 0L) throw IOException("Blu-ray session is not open")
        nativeOpenFile(handle, clip).also { files++ }
    }

    fun readFile(file: Long, position: Long, target: ByteBuffer, length: Int): Int = synchronized(lock) {
        if (released) throw IOException("Blu-ray session was released")
        nativeReadFile(handle, file, position, target, length)
    }

    fun closeFile(file: Long) = synchronized(lock) {
        nativeCloseFile(file)
        files--
        check(files >= 0)
        closeIfUnused()
    }

    // SeekMap 调用只访问 libbluray 已缓存的 CLPI，不移动文件指针、不发网络请求。
    fun seekPoint(clip: Int, timeUs: Long): LongArray = synchronized(indexLock) {
        if (released || handle == 0L) throw IllegalStateException("Blu-ray session is not open")
        nativeSeekPoint(handle, clip, timeUs)
    }

    fun close() {
        ranges.cancel()
        synchronized(lock) {
            released = true
            closeIfUnused()
        }
    }

    private fun closeIfUnused() {
        if (released && files == 0 && handle != 0L) {
            synchronized(indexLock) {
                nativeClose(handle)
                handle = 0
            }
        }
    }

    // libudfread 批量块回调；调用期间由 lock 串行化，DirectByteBuffer 不越过本次 native 调用。
    private fun readBlocks(lba: Long, blocks: Int, target: ByteBuffer): Int {
        ranges.read(Math.multiplyExact(lba, 2048), Math.multiplyExact(blocks, 2048), target)
        return blocks
    }

    private external fun nativeOpen(): Long
    private external fun nativeTitle(handle: Long): String
    private external fun nativeOpenFile(handle: Long, clip: Int): Long
    private external fun nativeReadFile(handle: Long, file: Long, position: Long, target: ByteBuffer, length: Int): Int
    private external fun nativeCloseFile(file: Long)
    private external fun nativeSeekPoint(handle: Long, clip: Int, timeUs: Long): LongArray
    private external fun nativeClose(handle: Long)

    companion object {
        private val nativeAvailable by lazy {
            try { System.loadLibrary("blurayJNI"); true } catch (_: UnsatisfiedLinkError) { false }
        }
        const val CHAPTER_TIMES = "vplay.bluray.chapterTimesMs"
    }
}

/** 固定 4 MiB 缓存；发现阶段按 256 KiB 合并相邻元数据，播放阶段批量读取，禁止从文件头补读。 */
internal class BlurayRangeReader(
    private val client: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String>,
) {
    private val cache = ByteArray(4 * 1024 * 1024)
    private var start = -1L
    private var size = 0
    private var total = -1L
    // libbluray 会在目录、MPLS 与 CLPI 间往返；固定槽复用同一块 4 MiB 内存。
    private val metadataStarts = LongArray(cache.size / METADATA_BLOCK_BYTES) { -1 }
    private val metadataSizes = IntArray(metadataStarts.size)
    private var nextSlot = 0
    private val cancelled = AtomicBoolean()
    @Volatile private var call: Call? = null
    var streaming = false
        set(value) {
            if (field != value) {
                start = -1
                size = 0
                metadataStarts.fill(-1)
                metadataSizes.fill(0)
                nextSlot = 0
                field = value
            }
        }

    fun probe() {
        fill(0)
        if (total <= 0 || total % 2048 != 0L) throw IOException("Blu-ray ISO has an invalid image size")
    }

    fun read(position: Long, length: Int, target: ByteBuffer) {
        if (position < 0 || length < 0 || length > target.remaining() ||
            position > total - length) throw EOFException("UDF block read exceeds the ISO image")
        var current = position
        var remaining = length
        while (remaining > 0) {
            if (cancelled.get()) throw IOException("Blu-ray read cancelled")
            val slot = if (streaming) {
                if (current < start || current >= start + size) fill(current)
                0
            } else {
                val found = metadataStarts.indexOf(current / METADATA_BLOCK_BYTES * METADATA_BLOCK_BYTES)
                if (found >= 0) found else fill(current)
            }
            val rangeStart = if (streaming) start else metadataStarts[slot]
            val rangeSize = if (streaming) size else metadataSizes[slot]
            val offset = (current - rangeStart).toInt()
            val count = minOf(remaining, rangeSize - offset)
            target.put(cache, if (streaming) offset else slot * METADATA_BLOCK_BYTES + offset, count)
            current += count
            remaining -= count
        }
    }

    private fun fill(position: Long): Int {
        if (cancelled.get()) throw IOException("Blu-ray read cancelled")
        val alignment = if (streaming) 1024 * 1024 else METADATA_BLOCK_BYTES
        val nextStart = position / alignment * alignment
        val count = if (total < 0) alignment else minOf(
            if (streaming) cache.size.toLong() else alignment.toLong(), total - nextStart).toInt()
        if (count <= 0) throw EOFException("ISO read exceeds image")
        val end = nextStart + count - 1
        val request = Request.Builder().url(url).apply { headers.forEach { (key, value) -> header(key, value) } }
            .header("Accept-Encoding", "identity").header("Range", "bytes=$nextStart-$end").build()
        val active = client.newCall(request)
        val slot = if (streaming) 0 else nextSlot.also { nextSlot = (nextSlot + 1) % metadataStarts.size }
        val cacheOffset = if (streaming) 0 else slot * alignment
        // 新响应会复用这块内存；失败后不能把部分覆盖的数据当成旧缓存命中。
        start = -1
        size = 0
        metadataStarts[slot] = -1
        metadataSizes[slot] = 0
        call = active
        try {
            if (cancelled.get()) active.cancel()
            active.execute().use { response ->
                if (!response.isSuccessful) throw IOException("ISO range request failed: HTTP ${response.code}")
                val match = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire)
                val imageSize = match?.groupValues?.get(3)?.toLongOrNull()
                if (response.code != 206 || match == null || match.groupValues[1].toLongOrNull() != nextStart ||
                    match.groupValues[2].toLongOrNull() != end || imageSize == null || imageSize <= end ||
                    (total >= 0 && imageSize != total)) {
                    throw IOException("ISO source did not honor the requested byte range")
                }
                total = imageSize
                val input = response.body.byteStream()
                var read = 0
                while (read < count) {
                    val n = input.read(cache, cacheOffset + read, count - read)
                    if (n < 0) throw EOFException("Truncated ISO range response")
                    if (n == 0) throw IOException("ISO range response made no progress")
                    read += n
                }
                if (streaming) { start = nextStart; size = count }
                else { metadataStarts[slot] = nextStart; metadataSizes[slot] = count }
            }
        } finally { call = null }
        return slot
    }

    fun cancel() { cancelled.set(true); call?.cancel() }

    private companion object {
        const val METADATA_BLOCK_BYTES = 256 * 1024
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }
}

@Serializable
internal data class BlurayTitleInfo(val playlist: Int, val duration90k: Long,
    val clips: List<BlurayClipInfo>, val chapters90k: List<Long>) {
    fun validate() {
        if (duration90k <= 0 || clips.isEmpty() || clips.size > 1024 || chapters90k.size > 4096 ||
            clips.any { it.in90k < 0 || it.out90k <= it.in90k || it.startPacket < 0 || it.endPacket <= it.startPacket } ||
            clips.sumOf { it.out90k - it.in90k } != duration90k ||
            chapters90k.any { it < 0 || it >= duration90k } || chapters90k.zipWithNext().any { it.second < it.first }) {
            throw ParserException.createForMalformedContainer("Invalid Blu-ray playlist", null)
        }
    }
}

@Serializable
internal data class BlurayClipInfo(val id: String, val in90k: Long, val out90k: Long,
    val startPacket: Long, val endPacket: Long, val streams: List<BlurayStreamInfo>) {
    val inUs: Long get() = ticksToUs(in90k)
    val outUs: Long get() = ticksToUs(out90k)
    val length: Long get() = Math.multiplyExact(endPacket - startPacket, 188)
}

@Serializable
internal data class BlurayStreamInfo(val pid: Int, val type: Int, val ordinal: Int, val language: String)

internal fun ticksToUs(ticks: Long): Long = Math.multiplyExact(ticks, 1_000_000) / 90_000
