package com.vplay.android.ui.player

import kotlin.math.abs
import kotlin.math.roundToLong

internal data class ScrubPreview(
    val basePositionMs: Long,
    val targetPositionMs: Long,
    val isCancelPending: Boolean = false,
) {
    val deltaMs: Long get() = targetPositionMs - basePositionMs
}

/** 一根手指的一次拖动；只认当前位置，不能依赖设备是否批量分发 MotionEvent 历史点。 */
internal class PlayerScrubGesture(private val thresholdPx: Float, private val pxPerSecond: Float) {
    private var startX = 0f
    private var startY = 0f
    private var baseMs = 0L
    private var durationMs = 0L
    private var cancelBoundaryY = 0f
    private var isCancelPending = false
    private var tracking = false
    var isDragging = false
        private set

    fun begin(x: Float, y: Float, positionMs: Long, durationMs: Long, seekable: Boolean, viewHeight: Float) {
        cancel()
        tracking = seekable && durationMs > 0 && positionMs >= 0 && viewHeight > 0
        startX = x
        startY = y
        cancelBoundaryY = viewHeight / 4f
        this.durationMs = durationMs.coerceAtLeast(0)
        baseMs = positionMs.coerceIn(0, this.durationMs)
    }

    fun move(x: Float, y: Float): ScrubPreview? {
        if (!tracking) return null
        val dx = x - startX
        val dy = y - startY
        if (!isDragging) {
            if (abs(dy) > thresholdPx && abs(dy) > abs(dx)) {
                cancel()
                return null
            }
            if (abs(dx) <= thresholdPx || abs(dx) <= abs(dy)) return null
            isDragging = true
        }
        // 顶部起滑也须明显上移；进入/退出相差半个启动距离，容纳边界附近的手部抖动。
        val tolerance = if (isCancelPending) thresholdPx / 2f else 0f
        isCancelPending = y <= cancelBoundaryY + tolerance && startY - y >= thresholdPx * 2f - tolerance
        val deltaMs = (dx / pxPerSecond * 1000.0).roundToLong()
        return ScrubPreview(baseMs, (baseMs + deltaMs).coerceIn(0, durationMs), isCancelPending)
    }

    fun finish(x: Float, y: Float): Long? {
        // UP 可能包含最后一次坐标变化，不能凭上一条 MOVE 提交或取消。
        val target = if (isDragging) move(x, y)?.takeUnless { it.isCancelPending }?.targetPositionMs else null
        cancel()
        return target
    }

    fun cancel() {
        tracking = false
        isDragging = false
        isCancelPending = false
    }
}
