/*
 * 创建时间：2026-09-25 12:55:00
 *
 * 弹幕布局纯逻辑：轨道分配、密度准入、活动区间查询。
 *
 * 设计要点：
 * - 布局在弹幕加载/参数（字号、密度、速度、视图尺寸）变化时一次性算完，运行期只做区间查询与绘制；
 * - 文本宽度由调用方注入测量函数，本文件不依赖 Android，便于 JVM 单测；
 * - 轨道不足或密度超限时丢弃该条（行业标准行为），不做堆叠补偿。
 */

package com.vplay.android.ui.player.danmaku

import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 行高相对字号的倍率：留出上下间距，避免相邻轨道文字贴在一起 */
internal const val DANMAKU_LANE_HEIGHT_FACTOR = 1.25f

/** 同轨道两条滚动弹幕之间的最小水平间距（像素） */
internal const val DANMAKU_LANE_GAP_PX = 24f

/** 100% 速度下一条滚动弹幕横穿屏幕的时长 */
internal const val DANMAKU_BASE_LIFE_MS = 8_000

/** 已排好轨的一条弹幕；时间用 Int（毫秒，单集最长 24 天）省内存 */
internal class DanmakuLayoutItem(
    val item: DanmakuItem,
    val laneIndex: Int,
    val textWidthPx: Float,
    /** 滚动弹幕的横向速度（像素/毫秒）；顶部/底部为 0 */
    val speedPxPerMs: Float,
    val startTimeMs: Int,
    val endTimeMs: Int,
)

/** 一次布局的结果：条目 + 最长存活时长（活动区间查询用） */
internal class DanmakuLayout(
    val items: List<DanmakuLayoutItem>,
    val maxLifeMs: Int,
)

/**
 * 计算轨道数量：可用高度 = 视图高 × 显示区域比例，行高 = 字号 × [DANMAKU_LANE_HEIGHT_FACTOR]。
 * 至少 1 条轨道，避免极小窗口下直接不出弹幕。
 */
internal fun danmakuLaneCount(
    viewHeightPx: Float,
    textSizePx: Float,
    displayAreaPercent: Int,
): Int {
    if (viewHeightPx <= 0f || textSizePx <= 0f) return 1
    val usable = viewHeightPx * (displayAreaPercent.coerceIn(0, 100) / 100f)
    return max(1, floor(usable / (textSizePx * DANMAKU_LANE_HEIGHT_FACTOR)).toInt())
}

/**
 * 轨道分配 + 密度准入。
 *
 * [items] 必须已按时间升序；[textWidthOf] 由绘制层注入（带宽度缓存）。
 * [maxOnScreen] 是同屏上限（密度），超过则丢弃后到的条目。
 */
internal fun layoutDanmaku(
    items: List<DanmakuItem>,
    viewWidthPx: Float,
    laneCount: Int,
    textSizePx: Float,
    speedPercent: Int,
    maxOnScreen: Int,
    textWidthOf: (String) -> Float,
): DanmakuLayout {
    if (items.isEmpty() || viewWidthPx <= 0f || laneCount <= 0 || textSizePx <= 0f) {
        return DanmakuLayout(emptyList(), 0)
    }
    val speedFactor = (speedPercent.coerceAtLeast(1)) / 100f
    val lifeMs = max(1, (DANMAKU_BASE_LIFE_MS / speedFactor).toInt())
    val laneState: MutableList<LaneState> = MutableList(laneCount) { LaneState() }
    val placed = ArrayList<DanmakuLayoutItem>(min(items.size, maxOnScreen * 4))
    // 密度准入：按时间顺序维护"仍存活条目"的结束时间队列
    val aliveEndTimes = ArrayDeque<Int>()
    var maxLife = 0

    for (item in items) {
        val startMs = item.timeMs.coerceAtLeast(0L).toInt()
        while (aliveEndTimes.isNotEmpty() && aliveEndTimes.first() <= startMs) {
            aliveEndTimes.removeFirst()
        }
        if (aliveEndTimes.size >= maxOnScreen) continue

        val textWidth = textWidthOf(item.text)
        if (textWidth <= 0f) continue
        val laneIndex = when (item.mode) {
            DanmakuMode.Scroll -> findScrollLane(
                laneState = laneState,
                viewWidthPx = viewWidthPx,
                textWidthPx = textWidth,
                startTimeMs = startMs,
                lifeMs = lifeMs,
            )
            DanmakuMode.Top -> findFixedLane(laneState, startMs, fromBottom = false)
            DanmakuMode.Bottom -> findFixedLane(laneState, startMs, fromBottom = true)
        } ?: continue

        val speedPxPerMs = if (item.mode == DanmakuMode.Scroll) {
            (viewWidthPx + textWidth) / lifeMs.toFloat()
        } else {
            0f
        }
        val state = laneState[laneIndex]
        state.lastStartTimeMs = startMs
        state.lastTextWidthPx = textWidth
        state.lastSpeedPxPerMs = speedPxPerMs
        state.occupiedUntilMs = startMs + lifeMs
        aliveEndTimes.addLast(startMs + lifeMs)
        maxLife = max(maxLife, lifeMs)
        placed += DanmakuLayoutItem(
            item = item,
            laneIndex = laneIndex,
            textWidthPx = textWidth,
            speedPxPerMs = speedPxPerMs,
            startTimeMs = startMs,
            endTimeMs = startMs + lifeMs,
        )
    }
    return DanmakuLayout(placed, maxLife)
}

/**
 * 活动区间：返回在 [timeMs] 时刻仍然存活的条目下标区间（含两端）。
 * 条目按开始时间升序，用上下界二分把范围压到"最长存活时长"窗口内，
 * 由调用方逐个判断 `endTimeMs > timeMs`。
 */
internal fun DanmakuLayout.activeRange(timeMs: Int): IntRange {
    if (items.isEmpty()) return IntRange.EMPTY
    val lower = lowerBoundStart(timeMs - maxLifeMs)
    if (lower >= items.size) return IntRange.EMPTY
    val upper = upperBoundStart(timeMs)
    if (upper <= lower) return IntRange.EMPTY
    return lower until upper
}

/** 空档和固定弹幕只需在下一条出现或现有条目消失时重画；不保存另一份活动列表。 */
internal fun DanmakuLayout.nextChangeTimeMs(timeMs: Int): Int? {
    val nextIndex = upperBoundStart(timeMs)
    var next = items.getOrNull(nextIndex)?.startTimeMs
    for (index in activeRange(timeMs)) {
        val end = items[index].endTimeMs
        if (end > timeMs && (next == null || end < next)) next = end
    }
    return next
}

private fun DanmakuLayout.lowerBoundStart(timeMs: Int): Int {
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (items[mid].startTimeMs < timeMs) low = mid + 1 else high = mid
    }
    return low
}

private fun DanmakuLayout.upperBoundStart(timeMs: Int): Int {
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (items[mid].startTimeMs <= timeMs) low = mid + 1 else high = mid
    }
    return low
}

/**
 * 滚动弹幕选轨：找第一条"上一条已完全进入 + 不会被追上"的轨道。
 * 返回 null 表示所有轨道都满，该条被丢弃。
 */
private fun findScrollLane(
    laneState: List<LaneState>,
    viewWidthPx: Float,
    textWidthPx: Float,
    startTimeMs: Int,
    lifeMs: Int,
): Int? {
    val speed = (viewWidthPx + textWidthPx) / lifeMs.toFloat()
    for (index in laneState.indices) {
        val state = laneState[index]
        val previousSpeed = state.lastSpeedPxPerMs
        if (previousSpeed <= 0f) {
            // 该轨上一条是固定弹幕（顶部/底部）：存活期内独占轨道，不允许滚动弹幕叠上去
            if (state.occupiedUntilMs > startTimeMs) continue
            return index
        }
        val elapsed = (startTimeMs - state.lastStartTimeMs).toFloat()
        if (elapsed <= 0f) continue
        // 上一条的左/右边界位置（可能在屏幕外）
        val previousLeft = viewWidthPx - elapsed * previousSpeed
        val previousRight = previousLeft + state.lastTextWidthPx
        if (previousRight + DANMAKU_LANE_GAP_PX > viewWidthPx) continue
        if (previousLeft + state.lastTextWidthPx < 0f) return index
        if (speed > previousSpeed) {
            // 追及判定：新条追上"上一条右边缘"所需时间，必须长于上一条右边缘离开屏幕的时间
            // （用左边缘会少算一个文本宽度的存活时间，放行出会压字的情形）
            val catchUpMs = (viewWidthPx - previousRight) / (speed - previousSpeed)
            val remainingMs = previousRight / previousSpeed
            if (catchUpMs < remainingMs) continue
        }
        return index
    }
    return null
}

/**
 * 顶部/底部弹幕：水平居中，存活期内独占一条轨道。
 * 轨道上一条还没消失时（含滚动弹幕未出屏）不叠放，宁可丢弃该条。
 *
 * 行索引对三种模式是同一套空间（行 = 索引，见 [DanmakuView] 的绘制），所以固定弹幕占住的行
 * 滚动弹幕也不会复用；否则底部弹幕会与滚动弹幕画在同一行上被穿过。
 * 顶部从第一行往下排，底部从最后一行往上排（贴住显示区下沿）。
 */
private fun findFixedLane(laneState: List<LaneState>, startTimeMs: Int, fromBottom: Boolean): Int? {
    for (offset in laneState.indices) {
        val index = if (fromBottom) laneState.size - 1 - offset else offset
        if (laneState[index].occupiedUntilMs <= startTimeMs) return index
    }
    return null
}

private class LaneState {
    var lastStartTimeMs: Int = 0
    var lastTextWidthPx: Float = 0f
    var lastSpeedPxPerMs: Float = 0f
    var occupiedUntilMs: Int = 0
}
