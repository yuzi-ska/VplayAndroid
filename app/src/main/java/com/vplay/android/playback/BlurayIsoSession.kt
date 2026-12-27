package com.vplay.android.playback

import androidx.annotation.Keep
import androidx.media3.common.ParserException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** 单个媒体源拥有镜像缓存和 native 上下文，数据源只借用文件句柄。 */
@Keep
internal class BlurayIsoSession(client: OkHttpClient, mediaId: String, url: String) {
    private val ranges = BlurayRangeReader(client) { PlaybackSessionRegistry.request(mediaId, url) }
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
        if (files == 0) ranges.closeStream()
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
            ranges.closeStream()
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

/** 目录索引与正片复用 4 MiB 缓存。会话锁串行读写，取消可从其他线程发起。 */
internal class BlurayRangeReader(
    private val client: OkHttpClient,
    private val resolveRequest: () -> PlaybackSessionRegistry.MediaRequest,
) {
    private val cache = ByteArray(4 * 1024 * 1024)
    private var start = -1L
    private var size = 0
    private var total = -1L
    private var currentResponse: Response? = null
    private var windowLength = 0
    private var streamCapacity = cache.size
    private var pinnedStart = -1L
    private var pinnedSize = 0
    private var firstStreamRead = false
    @Volatile private var ahead: Prefetch? = null
    private val metadataStarts = LongArray(cache.size / METADATA_BLOCK_BYTES) { -1 }
    private val metadataSizes = IntArray(metadataStarts.size)
    private var nextSlot = 0
    private val cancelled = AtomicBoolean()
    @Volatile private var call: Call? = null
    var streaming = false
        set(value) {
            if (field != value) {
                closeStream()
                if (!value) metadataStarts.fill(-1)
                firstStreamRead = value
                streamCapacity = cache.size
                pinnedStart = -1
                pinnedSize = 0
                nextSlot = 0
                field = value
            }
        }

    fun probe() {
        fillMetadata(0)
        if (total <= 0 || total % 2048 != 0L) throw IOException("Blu-ray ISO has an invalid image size")
    }

    fun read(position: Long, length: Int, target: ByteBuffer) {
        if (position < 0 || length < 0 || length > target.remaining() ||
            position > total - length) throw EOFException("UDF block read exceeds the ISO image")
        if (streaming && length > 0) {
            checkOpen()
            if (firstStreamRead) pinFileEntry(position, length)
            if (pinnedSize > 0 && position >= pinnedStart && position + length <= pinnedStart + pinnedSize) {
                target.put(cache, streamCapacity + (position - pinnedStart).toInt(), length)
                return
            }
        }
        var current = position
        var remaining = length
        while (remaining > 0) {
            checkOpen()
            val count = if (streaming) {
                readStream(current, remaining, target)
            } else {
                val aligned = current / METADATA_BLOCK_BYTES * METADATA_BLOCK_BYTES
                val slot = metadataStarts.indexOf(aligned).takeIf { it >= 0 } ?: fillMetadata(aligned)
                val offset = (current - aligned).toInt()
                val n = minOf(remaining, metadataSizes[slot] - offset)
                target.put(cache, slot * METADATA_BLOCK_BYTES + offset, n)
                n
            }
            current += count
            remaining -= count
        }
    }

    // 首次打开片段若命中发现阶段的 UDF 目录块，留在缓存末尾，Seek 重开文件可直接复用。
    private fun pinFileEntry(position: Long, length: Int) {
        firstStreamRead = false
        val aligned = position / METADATA_BLOCK_BYTES * METADATA_BLOCK_BYTES
        val slot = metadataStarts.indexOf(aligned)
        if (slot < 0 || position + length > aligned + metadataSizes[slot]) return
        streamCapacity = cache.size - METADATA_BLOCK_BYTES
        pinnedStart = aligned
        pinnedSize = metadataSizes[slot]
        cache.copyInto(cache, streamCapacity, slot * METADATA_BLOCK_BYTES, slot * METADATA_BLOCK_BYTES + pinnedSize)
    }

    private fun fillMetadata(position: Long): Int {
        val count = if (total < 0) METADATA_BLOCK_BYTES else minOf(METADATA_BLOCK_BYTES.toLong(), total - position).toInt()
        val slot = nextSlot
        nextSlot = (slot + 1) % metadataStarts.size
        metadataStarts[slot] = -1
        try {
            openRange(position, count).use { readFully(it, slot * METADATA_BLOCK_BYTES, count) }
            metadataStarts[slot] = position
            metadataSizes[slot] = count
            return slot
        } finally { call = null }
    }

    // 只等到本次 UDF 请求的末尾。响应留给后续连续读，已到达的部分可直接回读。
    private fun readStream(position: Long, length: Int, target: ByteBuffer): Int {
        try {
            if (position < start || position >= start + windowLength ||
                position > start + size + METADATA_BLOCK_BYTES || call?.isCanceled() == true) {
                closeWindow()
                start = position
                windowLength = minOf(streamCapacity.toLong(), total - start).toInt()
                currentResponse = openRange(start, windowLength)
            }
            val offset = (position - start).toInt()
            val count = minOf(length, windowLength - offset)
            val required = offset + count
            if (required > size) {
                readFully(checkNotNull(currentResponse), size, required - size)
                size = required
                if (size == windowLength) {
                    currentResponse?.close()
                    currentResponse = null
                    call = null
                }
                val next = start + windowLength
                if (ahead == null && size >= streamCapacity * 3 / 4 && size < windowLength && next < total) {
                    val pending = Prefetch(next, newCall(next, minOf(streamCapacity.toLong(), total - next).toInt()))
                    ahead = pending
                    checkOpen()
                    pending.call.enqueue(pending)
                }
            }
            checkOpen()
            target.put(cache, offset, count)
            return count
        } catch (e: Exception) {
            closeStream()
            throw e
        }
    }

    private fun readFully(response: Response, offset: Int, count: Int) {
        val source = response.body.source()
        var read = 0
        while (read < count) {
            checkOpen()
            val n = source.read(cache, offset + read, count - read)
            if (n < 0) throw EOFException("Truncated ISO range response")
            if (n == 0) throw IOException("ISO range response made no progress")
            read += n
        }
    }

    private fun newCall(position: Long, count: Int): Call {
        val end = position + count - 1
        val (url, headers) = resolveRequest()
        val request = Request.Builder().url(url).apply { headers.forEach { (key, value) -> header(key, value) } }
            .header("Accept-Encoding", "identity").header("Range", "bytes=$position-$end").build()
        return client.newCall(request)
    }

    private fun openRange(position: Long, count: Int): Response {
        checkOpen()
        val pending = ahead?.takeIf { it.position == position && !it.call.isCanceled() }
        val response = pending?.take()?.also { call = pending.call } ?: run {
            ahead?.discard()
            checkOpen()
            val active = newCall(position, count)
            call = active
            checkOpen()
            active.execute()
        }
        ahead = null
        try {
            checkOpen()
            if (!response.isSuccessful) throw IOException("ISO range request failed: HTTP ${response.code}")
            val match = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire)
            val imageSize = match?.groupValues?.get(3)?.toLongOrNull()
            val end = position + count - 1
            if (response.code != 206 || match == null || match.groupValues[1].toLongOrNull() != position ||
                match.groupValues[2].toLongOrNull() != end || imageSize == null || imageSize <= end ||
                (total >= 0 && imageSize != total)) {
                throw IOException("ISO source did not honor the requested byte range")
            }
            val declared = response.body.contentLength()
            if (declared >= 0 && declared != count.toLong()) throw EOFException("Invalid ISO range length")
            total = imageSize
            return response
        } catch (e: Exception) {
            response.close()
            throw e
        }
    }

    private fun checkOpen() {
        if (cancelled.get()) throw IOException("Blu-ray read cancelled")
    }

    private fun closeWindow() {
        call?.cancel()
        currentResponse?.close()
        currentResponse = null
        call = null
        start = -1
        size = 0
        windowLength = 0
    }

    fun closeStream() {
        ahead?.discard()
        ahead = null
        closeWindow()
    }

    fun cancel() {
        cancelled.set(true)
        call?.cancel()
        ahead?.cancel()
    }

    // 仅提前建立一个响应，缓存仍由串行读取线程写入。
    private class Prefetch(val position: Long, val call: Call) : Callback {
        private val response = CompletableFuture<Response>()
        override fun onFailure(call: Call, e: IOException) { response.completeExceptionally(e) }
        override fun onResponse(call: Call, response: Response) {
            if (!this.response.complete(response)) response.close()
        }
        fun take(): Response? = try {
            // OkHttp 的异步 callTimeout 不含调度排队时间。换块时限制等待，超时改走同步读取。
            response.get(PREFETCH_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (e: ExecutionException) {
            throw IOException("ISO prefetch failed", e.cause)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("ISO prefetch interrupted", e)
        }
        fun cancel() {
            call.cancel()
            // 即使还在 OkHttp 队列中，也立即唤醒等待换块的读取线程。
            response.completeExceptionally(IOException("Blu-ray read cancelled"))
        }
        fun discard() {
            cancel()
            response.thenAccept { it.close() }
        }
    }

    private companion object {
        const val PREFETCH_WAIT_MS = 500L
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
