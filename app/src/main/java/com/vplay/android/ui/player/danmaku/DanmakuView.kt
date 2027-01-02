/*
 * 弹幕自绘 View：Choreographer 驱动的帧循环 + Canvas.drawText。
 *
 * 性能约定（对应计划的预算）：
 * - 布局在"条目/字号/密度/速度/尺寸"变化时一次性重算，帧内只做区间查询与绘制；
 * - 同一集同一字号按文本复用宽度，帧内不测量、不分配；
 * - 当前有滚动弹幕才逐帧；空档/固定弹幕只保留一个出现/消失唤醒，暂停/不可见立即取消；
 * - onTouchEvent 恒返回 false，触摸穿透到下层（Media3 控制栏、手势 seek）。
 */

package com.vplay.android.ui.player.danmaku

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.vplay.android.data.settings.DANMAKU_DISPLAY_AREA_MIN_PERCENT
import com.vplay.android.data.settings.DEFAULT_DISPLAY_ASPECT_MODE
import com.vplay.android.data.settings.DanmakuPreferences
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.data.settings.danmakuMaxOnScreen
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode
import kotlin.math.ceil

internal class DanmakuView(
    context: Context,
    private val measurePaint: Paint,
) : View(context) {
    constructor(context: Context) : this(context, Paint(Paint.ANTI_ALIAS_FLAG))

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = STROKE_WIDTH_PX
    }
    // 单集条数已受 DANMAKU_ITEM_LIMIT 限制。缓存整集用过的文本，避免顺序重排时反复淘汰。
    private val textWidths = HashMap<String, Float>()

    private val clock = DanmakuClock()

    private var allItems: List<DanmakuItem> = emptyList()
    private var filteredItems: List<DanmakuItem> = emptyList()
    private var layout: DanmakuLayout = DanmakuLayout(emptyList(), 0)
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var displayAspectMode: DisplayAspectMode = DEFAULT_DISPLAY_ASPECT_MODE
    private var areaRect = DanmakuVideoRect(0f, 0f, 0f, 0f)
    private var laneHeightPx = 0f
    private var baselineOffsetPx = 0f
    private var preferences = DanmakuPreferences()
    private val opacity: Float get() = preferences.opacityPercent / 100f

    private var frameScheduled = false
    private var nextDrawTimeMs: Int? = null
    private val timedDraw = Runnable { requestDraw() }
    private var attached = false
    private var playing = false

    init {
        measurePaint.typeface = paint.typeface
        // 纯装饰层：不进 TalkBack 树，也不接受焦点
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = false
        setWillNotDraw(false)
    }

    /** 播放器位置采样：由覆盖层按 400ms 触发，暂停/seek/倍速事件额外补一次 */
    fun onPlaybackSample(positionMs: Long, playing: Boolean, speed: Float, forceRedraw: Boolean = false) {
        val wasPlaying = this.playing
        clock.onSample(
            positionMs = positionMs,
            realtimeMs = SystemClock.elapsedRealtime(),
            playing = playing,
            speed = speed,
        )
        this.playing = playing
        if (forceRedraw || wasPlaying != playing) {
            // seek、倍速和暂停事件立即重画；正常的 400ms 校时不让空档重新开始绘制。
            stopFrames()
            requestDraw()
        } else if (!frameScheduled) {
            scheduleTimedDraw(nextDrawTimeMs)
        }
    }

    /** 条目和偏好属于同一帧，重新开启时直接用新筛选条件和字号排版。 */
    fun setDanmaku(items: List<DanmakuItem>, preferences: DanmakuPreferences) {
        val previous = this.preferences
        val next = if (preferences.enabled) items else emptyList()
        val itemsChanged = allItems !== next
        val filterChanged = itemsChanged || previous.blockedKeywords != preferences.blockedKeywords
        val layoutChanged = filterChanged ||
            previous.fontScalePercent != preferences.fontScalePercent ||
            previous.densityPercent != preferences.densityPercent ||
            previous.speedPercent != preferences.speedPercent
        val areaChanged = previous.displayAreaPercent != preferences.displayAreaPercent
        val opacityChanged = previous.opacityPercent != preferences.opacityPercent

        this.preferences = preferences
        allItems = next
        if (itemsChanged) textWidths.clear()
        if (filterChanged) filterItems()
        if (layoutChanged || areaChanged) {
            rebuildLayout(areaOnly = !layoutChanged && !opacityChanged)
        } else if (opacityChanged) {
            invalidateContent()
        }
    }

    /**
     * 视频尺寸变化：只改排版基准（黑边位置/轨道数），不重新取数、不清空已加载条目。
     * 尺寸未知（0）时退化为整个容器。
     */
    fun setVideoSize(width: Int, height: Int) {
        if (videoWidth == width && videoHeight == height) return
        videoWidth = width
        videoHeight = height
        rebuildLayout()
    }

    /** 画面比例模式变化：重算视频矩形（黑边位置/轨道数），不清空已加载条目 */
    fun setDisplayAspectMode(mode: DisplayAspectMode) {
        if (displayAspectMode == mode) return
        displayAspectMode = mode
        rebuildLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        frameScheduled = false
        scheduleTimedDraw(null)
        val currentLayout = layout
        if (currentLayout.items.isEmpty()) return
        val timeMs = clock.positionAt(SystemClock.elapsedRealtime()).toInt()
        val range = currentLayout.activeRange(timeMs)
        val alpha = (opacity * 255f).toInt().coerceIn(0, 255)
        var hasScrolling = false

        strokePaint.alpha = (alpha * STROKE_ALPHA_FACTOR).toInt()

        // 裁剪到显示区域：视频黑边、底部字幕带、状态栏区域都不允许出现弹幕
        val saveCount = canvas.save()
        canvas.clipRect(areaRect.left, areaRect.top, areaRect.right, areaRect.bottom)
        for (index in range) {
            val placed = currentLayout.items[index]
            if (placed.endTimeMs <= timeMs) continue
            val elapsed = (timeMs - placed.startTimeMs).toFloat()
            val x = when (placed.item.mode) {
                DanmakuMode.Scroll -> areaRect.right - elapsed * placed.speedPxPerMs
                else -> areaRect.left + (areaRect.width - placed.textWidthPx) / 2f
            }
            if (placed.item.mode == DanmakuMode.Scroll && x + placed.textWidthPx < areaRect.left) continue
            if (x > areaRect.right) continue
            if (placed.item.mode == DanmakuMode.Scroll) hasScrolling = true
            // 行 = 轨道索引（三种模式同一套空间），底部弹幕的行由布局从最后一行往上分配
            val laneTop = areaRect.top + placed.laneIndex * laneHeightPx
            val baseline = laneTop + baselineOffsetPx

            paint.color = placed.item.colorArgb
            paint.alpha = alpha
            canvas.drawText(placed.item.text, x, baseline, strokePaint)
            canvas.drawText(placed.item.text, x, baseline, paint)
        }
        canvas.restoreToCount(saveCount)

        if (canAnimate() && hasScrolling) {
            frameScheduled = true
            // 只失效显示区域：整屏逐帧失效会干扰控制栏出现时的合成，肉眼表现为控制栏闪一下
            postInvalidateOnAnimation(
                areaRect.left.toInt(),
                areaRect.top.toInt(),
                areaRect.right.toInt().coerceAtLeast(areaRect.left.toInt() + 1),
                areaRect.bottom.toInt().coerceAtLeast(areaRect.top.toInt() + 1),
            )
        } else {
            scheduleTimedDraw(currentLayout.nextChangeTimeMs(timeMs))
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        requestDraw()
    }

    override fun onDetachedFromWindow() {
        attached = false
        stopFrames()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) requestDraw() else stopFrames()
    }

    fun release() {
        stopFrames()
        playing = false
        allItems = emptyList()
        filteredItems = emptyList()
        layout = DanmakuLayout(emptyList(), 0)
        textWidths.clear()
    }

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

    private fun rebuildLayout(areaOnly: Boolean = false) {
        val video = danmakuVideoRect(
            containerWidthPx = width.toFloat(),
            containerHeightPx = height.toFloat(),
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            mode = displayAspectMode,
        )
        if (!video.isValid) {
            layout = DanmakuLayout(emptyList(), 0)
            invalidateContent()
            return
        }
        val textSizePx = spToPx(DEFAULT_TEXT_SIZE_SP) * (preferences.fontScalePercent / 100f)
        if (measurePaint.textSize != textSizePx || laneHeightPx == 0f) {
            laneHeightPx = textSizePx * DANMAKU_LANE_HEIGHT_FACTOR
            measurePaint.textSize = textSizePx
            paint.textSize = textSizePx
            strokePaint.textSize = textSizePx
            baselineOffsetPx = STROKE_INSET_PX + (laneHeightPx - paint.ascent() - paint.descent()) / 2f
            textWidths.clear()
        }
        // 最低档固定一行。按实际行数和描边裁剪，避免小区域截字或改变用户字号。
        val displayAreaPercent = preferences.displayAreaPercent
        val laneCount = if (displayAreaPercent == DANMAKU_DISPLAY_AREA_MIN_PERCENT) {
            1
        } else {
            val contentHeight = video.height * (displayAreaPercent / 100f) - 2 * STROKE_INSET_PX
            danmakuLaneCount(contentHeight, laneHeightPx)
        }
        val bottom = video.top + laneCount * laneHeightPx + 2 * STROKE_INSET_PX
        val nextArea = video.copy(bottom = minOf(bottom, video.bottom))
        // 多个相邻档位可能容纳相同的整行数。
        if (areaOnly && nextArea == areaRect) return
        areaRect = nextArea
        layout = layoutDanmaku(
            items = filteredItems,
            // 滚动弹幕在右边界生成，轨道判定不能改用区域宽度。
            viewWidthPx = areaRect.right,
            laneCount = laneCount,
            textSizePx = textSizePx,
            speedPercent = preferences.speedPercent,
            maxOnScreen = danmakuMaxOnScreen(preferences.densityPercent),
            textWidthOf = { text -> textWidths.getOrPut(text) { measurePaint.measureText(text) } },
        )
        invalidateContent()
    }

    private fun filterItems() {
        val blockedKeywords = preferences.blockedKeywords
        filteredItems = if (blockedKeywords.isEmpty()) allItems else allItems.filterNot { item ->
            blockedKeywords.any { keyword -> item.text.contains(keyword, ignoreCase = true) }
        }
    }

    // 排版和偏好都在主线程更新。直接失效即可，不再额外预约下一帧。
    private fun invalidateContent() {
        scheduleTimedDraw(null)
        invalidate()
    }

    private fun requestDraw() {
        scheduleTimedDraw(null)
        if (!attached || !isShown || windowVisibility != VISIBLE || frameScheduled) return
        frameScheduled = true
        postInvalidateOnAnimation()
    }

    /** View 自己拥有唯一的延时回调；校时会重新计算，seek/重排/隐藏/释放会取消。 */
    private fun scheduleTimedDraw(timeMs: Int?) {
        // 滚动的每帧路径没有延时任务，避免无意义地扫描主线程消息队列。
        if (nextDrawTimeMs != null) removeCallbacks(timedDraw)
        nextDrawTimeMs = if (canAnimate()) timeMs else null
        val target = nextDrawTimeMs ?: return
        val delay = clock.delayUntil(target.toLong(), SystemClock.elapsedRealtime()) ?: return
        postDelayed(timedDraw, delay.coerceAtLeast(1L))
    }

    private fun stopFrames() {
        frameScheduled = false
        scheduleTimedDraw(null)
    }

    private fun canAnimate(): Boolean =
        attached && isShown && windowVisibility == VISIBLE && playing && opacity > 0f

    private companion object {
        const val DEFAULT_TEXT_SIZE_SP = 16f
        const val STROKE_WIDTH_PX = 3f
        val STROKE_INSET_PX = ceil(STROKE_WIDTH_PX / 2f)
        const val STROKE_ALPHA_FACTOR = 0.55f
    }
}
