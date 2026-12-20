package com.vplay.android.playback

import androidx.media3.common.C
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.util.ArrayDeque
import java.util.TreeMap

/** 单个直出媒体源的 PCR 时钟。位置始终使用去掉 4 字节前缀后的 TS 地址。 */
internal class M2tsPcrIndex(private val capacity: Int = 8192) {
    private val points = TreeMap<Long, Long>()
    private val order = ArrayDeque<Long>()
    private val earlyPcr = TreeMap<Long, Long>()
    private var pid = -1
    private var origin = -1L
    private var headEnd = 0L
    private var valid = true

    init { require(capacity >= 3) }

    @Synchronized
    fun collect(bytes: ByteArray, length: Int, start: Long) {
        if (!valid) return
        // TsDurationReader 先扫尾再读头，只有从零连续读取的批次能建立原点。
        val fromHead = start <= headEnd
        if (origin < 0 && fromHead) headEnd = maxOf(headEnd, start + length / 192 * 188)
        for (i in 4 until length step 192) {
            fun u(n: Int) = bytes[i + n].toInt() and 255
            if (u(0) != 0x47 || u(1) and 0x80 != 0 || u(3) and 0x20 == 0 || u(4) !in 1..183) continue
            val stream = ((u(1) and 31) shl 8) or u(2)
            val position = start + (i - 4) / 192 * 188
            val discontinuity = u(5) and 0x80 != 0
            if (stream == pid && discontinuity) {
                val atOrigin = if (origin < 0) fromHead else position == points.firstEntry().value
                if (!atOrigin) return disable()
            }
            if (u(4) < 7 || u(5) and 0x10 == 0 || stream == 0x1fff) continue
            val ticks = (u(6).toLong() shl 25) or (u(7).toLong() shl 17) or
                (u(8).toLong() shl 9) or (u(9).toLong() shl 1) or (u(10).toLong() shr 7)
            if (pid == -1) pid = stream
            if (stream != pid) return disable()
            if (origin < 0 && !fromHead) {
                if (discontinuity) return disable()
                val old = earlyPcr.put(position, ticks)
                if (old != null && old != ticks) return disable()
                if (earlyPcr.size >= capacity) earlyPcr.pollFirstEntry()
                continue
            }
            if (origin < 0) {
                origin = ticks
                record(position, ticks)
                while (earlyPcr.isNotEmpty()) {
                    val (offset, raw) = earlyPcr.pollFirstEntry() ?: break
                    record(offset, raw)
                    if (!valid) return
                }
            } else {
                record(position, ticks)
                if (!valid) return
            }
        }
    }

    private fun record(position: Long, ticks: Long) {
        val timeUs = ((ticks - origin) and 0x1ffffffffL) * 1_000_000 / 90_000
        val previous = points.floorEntry(timeUs)
        if (previous?.key == timeUs && previous.value == position) return
        if (previous?.key == timeUs || (previous?.value ?: -1L) >= position ||
            (points.higherEntry(timeUs)?.value ?: Long.MAX_VALUE) <= position) return disable()
        points[timeUs] = position
        order.addLast(timeUs)
        // 首尾固定，两端之间轮换旧点，长片后段仍可学习新位置。
        while (points.size > capacity) {
            val oldest = order.removeFirst()
            if (oldest == 0L || oldest == points.lastKey()) order.addLast(oldest)
            else points.remove(oldest)
        }
    }

    private fun disable() {
        valid = false
        earlyPcr.clear()
        points.clear()
        order.clear()
    }

    data class Locate(val position: Long, val exact: Boolean)

    @Synchronized
    fun locate(timeUs: Long, durationUs: Long): Locate? {
        if (timeUs <= 0 || timeUs >= durationUs || points.size < 2) return null
        // 对照 Media3 从 PMT 指定的 PCR PID 算出的首尾时间，避免误用别的时钟。
        if (kotlin.math.abs(points.lastKey() - durationUs) > 1) return null
        val left = points.floorEntry(timeUs) ?: return null
        if (timeUs - left.key < 100_000) return Locate(left.value, true)
        val right = points.higherEntry(timeUs) ?: return null
        val fraction = (timeUs - left.key).toDouble() / (right.key - left.key)
        val predicted = left.value + ((right.value - left.value) * fraction).toLong()
        // 让目标前的 PCR 落进 1 MiB 探测窗，且不退到已知下界之前。
        return Locate(maxOf(left.value, predicted - 430_000) / 188 * 188, false)
    }
}

/** SeekMap 只查内存。校正由 Loader 通过当前 ExtractorInput 完成，沿用其取消和重试。 */
internal class M2tsSeekExtractor(
    private val ts: Extractor,
    private val index: M2tsPcrIndex,
    private val clock: TimestampAdjuster,
) : Extractor by ts {
    private var durationUs = C.TIME_UNSET
    private var targetUs = C.TIME_UNSET
    private var probes = 0
    @Volatile private var nativePending = false

    override fun init(output: ExtractorOutput) = ts.init(object : ExtractorOutput by output {
        override fun seekMap(map: SeekMap) {
            durationUs = if (map.isSeekable) map.durationUs else C.TIME_UNSET
            output.seekMap(object : SeekMap by map {
                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                    val point = locate(timeUs) ?: return map.getSeekPoints(timeUs)
                    return SeekMap.SeekPoints(SeekPoint(timeUs, point.position))
                }
            })
        }
    })

    private fun locate(timeUs: Long): M2tsPcrIndex.Locate? {
        if (nativePending || clock.firstSampleTimestampUs != 0L || clock.timestampOffsetUs == C.TIME_UNSET) return null
        return index.locate(timeUs, durationUs)
    }

    override fun seek(position: Long, timeUs: Long) {
        targetUs = C.TIME_UNSET
        probes = 0
        val point = locate(timeUs)
        if (point == null || point.position != position) {
            // TsExtractor.seek(0, 0) 不替换尚未结束的二分目标。1 微秒同样从片头查找。
            nativeSeek(position, if (nativePending && timeUs == 0L) 1L else timeUs)
            return
        }
        // 已建立零起点的 PTS 偏移，清空分包状态并跳过 TsExtractor 的二次搜索。
        ts.seek(position, 0)
        if (!point.exact) targetUs = timeUs
    }

    private fun nativeSeek(position: Long, timeUs: Long) {
        targetUs = C.TIME_UNSET
        nativePending = timeUs > 0
        ts.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, position: PositionHolder): Int {
        if (targetUs != C.TIME_UNSET) {
            val start = input.position
            val count = minOf(input.length - start, EmbyMediaSourceFactory.BLURAY_TIMESTAMP_SEARCH_BYTES.toLong())
            if (count > 0) {
                input.resetPeekPosition()
                input.advancePeekPosition(count.toInt())
                input.resetPeekPosition()
            }
            val next = if (count > 0) index.locate(targetUs, durationUs) else null
            probes++
            when {
                next == null -> nativeSeek(start, targetUs)
                next.exact && next.position in start until start + count -> {
                    input.skipFully((next.position - start).toInt())
                    targetUs = C.TIME_UNSET
                }
                next.position != start && (next.exact || probes < 4) -> {
                    if (next.exact) targetUs = C.TIME_UNSET
                    position.position = next.position
                    return Extractor.RESULT_SEEK
                }
                else -> nativeSeek(start, targetUs)
            }
        }
        val result = ts.read(input, position)
        if (result != Extractor.RESULT_SEEK) nativePending = false
        return result
    }
}
