/*
 * 创建时间：2026-09-25 13:35:00
 *
 * 弹幕自绘 View：Choreographer 驱动的帧循环 + Canvas.drawText。
 *
 * 性能约定（对应计划的预算）：
 * - 布局在"条目/字号/密度/速度/尺寸"变化时一次性重算，帧内只做区间查询与绘制；
 * - 文本宽度带 LRU 缓存，帧内不测量、不分配；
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
import android.util.LruCache
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.vplay.android.data.settings.DEFAULT_DISPLAY_ASPECT_MODE
import com.vplay.android.data.settings.DisplayAspectMode
import com.vplay.android.data.settings.danmakuMaxOnScreen
import com.vplay.android.domain.model.DanmakuItem
import com.vplay.android.domain.model.DanmakuMode

internal class DanmakuView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        style = Paint.Style.STROKE
    }
    /**
     * 测量专用画笔：字号只能来自 [textSizePx]，不得复用绘制画笔。
     *
     * 绘制画笔的 textSize 只在 [onDraw] 里写入，首帧之前或字号变更后立即排版时它还是旧字号
     * （首帧甚至是 Paint 默认值），按它测出的预留宽度与实际绘制宽度不符，同轨会叠字。
     */
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    // 帧内不测量：文本宽度单独缓存，容量按同屏上限的两倍留余量；缓存只对当前字号有效，见 rebuildLayout
    private val textWidthCache = LruCache<String, Float>(TEXT_WIDTH_CACHE_SIZE)

    private val clock = DanmakuClock()

    private var allItems: List<DanmakuItem> = emptyList()
    private var layout: DanmakuLayout = DanmakuLayout(emptyList(), 0)
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var displayAspectMode: DisplayAspectMode = DEFAULT_DISPLAY_ASPECT_MODE
    private var videoRect: DanmakuVideoRect = DanmakuVideoRect(0f, 0f, 0f, 0f)
    private var textSizePx: Float = spToPx(DEFAULT_TEXT_SIZE_SP)
    private var fontScalePercent: Int = 100
    private var densityPercent: Int = 100
    private var speedPercent: Int = 100
    private var displayAreaPercent: Int = 80
    private var opacity: Float = 1f
    private var blockedKeywords: List<String> = emptyList()

    private var frameScheduled = false
    private var nextDrawTimeMs: Int? = null
    private val timedDraw = Runnable { requestDraw() }
    private var attached = false
    private var playing = false

    init {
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

    fun setDanmaku(items: List<DanmakuItem>) {
        if (items === allItems) return
        allItems = items
        rebuildLayout()
        requestDraw()
        invalidate()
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
        requestDraw()
        invalidate()
    }

    /** 画面比例模式变化：重算视频矩形（黑边位置/轨道数），不清空已加载条目 */
    fun setDisplayAspectMode(mode: DisplayAspectMode) {
        if (displayAspectMode == mode) return
        displayAspectMode = mode
        rebuildLayout()
        requestDraw()
        invalidate()
    }

    fun updateOptions(
        fontScalePercent: Int,
        densityPercent: Int,
        opacityPercent: Int,
        speedPercent: Int,
        displayAreaPercent: Int,
        blockedKeywords: List<String>,
    ) {
        val fontChanged = this.fontScalePercent != fontScalePercent
        val layoutChanged = fontChanged ||
            this.densityPercent != densityPercent ||
            this.speedPercent != speedPercent ||
            this.displayAreaPercent != displayAreaPercent ||
            this.blockedKeywords != blockedKeywords
        this.fontScalePercent = fontScalePercent
        this.densityPercent = densityPercent
        this.opacity = (opacityPercent.coerceIn(0, 100)) / 100f
        this.speedPercent = speedPercent
        this.displayAreaPercent = displayAreaPercent
        this.blockedKeywords = blockedKeywords
        if (layoutChanged) rebuildLayout()
        requestDraw()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
        requestDraw()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        frameScheduled = false
        scheduleTimedDraw(null)
        val currentLayout = layout
        val rect = videoRect
        if (currentLayout.items.isEmpty() || !rect.isValid) {
            frameScheduled = false
            return
        }
        // 弹幕可用区域 = 视频区顶部「显示区域」比例：底部留白给字幕，滚动/顶部/底部都不得越界
        val areaRect = displayAreaRect(rect)
        val timeMs = clock.positionAt(SystemClock.elapsedRealtime()).toInt()
        val range = currentLayout.activeRange(timeMs)
        val laneHeight = laneHeightPx()
        val metrics = paint.fontMetrics
        val textHeight = metrics.descent - metrics.ascent
        val alpha = (opacity * 255f).toInt().coerceIn(0, 255)
        var hasScrolling = false

        // 字号与描边在一次绘制内恒定：放到循环外，避免逐条重设，也避免布置期与绘制期字号取值分叉
        paint.textSize = textSizePx
        strokePaint.textSize = textSizePx
        strokePaint.color = Color.BLACK
        strokePaint.alpha = (alpha * STROKE_ALPHA_FACTOR).toInt()
        strokePaint.strokeWidth = STROKE_WIDTH_PX

        // 裁剪到显示区域：视频黑边、底部字幕带、状态栏区域都不允许出现弹幕
        val saveCount = canvas.save()
        canvas.clipRect(areaRect.left, areaRect.top, areaRect.right, areaRect.bottom)
        for (index in range) {
            val placed = currentLayout.items[index]
            if (placed.endTimeMs <= timeMs) continue
            val elapsed = (timeMs - placed.startTimeMs).toFloat()
            val x = when (placed.item.mode) {
                DanmakuMode.Scroll -> rect.right - elapsed * placed.speedPxPerMs
                else -> rect.left + (rect.width - placed.textWidthPx) / 2f
            }
            if (placed.item.mode == DanmakuMode.Scroll && x + placed.textWidthPx < rect.left) continue
            if (x > rect.right) continue
            if (placed.item.mode == DanmakuMode.Scroll) hasScrolling = true
            // 行 = 轨道索引（三种模式同一套空间），底部弹幕的行由布局从最后一行往上分配
            val laneTop = areaRect.top + placed.laneIndex * laneHeight
            val baseline = laneTop + (laneHeight - textHeight) / 2f - metrics.ascent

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
        layout = DanmakuLayout(emptyList(), 0)
        textWidthCache.evictAll()
    }

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

    /** 弹幕可用区域：视频区顶部按「显示区域」比例切一刀，底部留白给字幕 */
    private fun displayAreaRect(rect: DanmakuVideoRect): DanmakuVideoRect {
        val areaHeight = rect.height * (displayAreaPercent.coerceIn(1, 100) / 100f)
        return DanmakuVideoRect(rect.left, rect.top, rect.right, rect.top + areaHeight)
    }

    private fun laneHeightPx(): Float = textSizePx * DANMAKU_LANE_HEIGHT_FACTOR

    private fun rebuildLayout() {
        videoRect = danmakuVideoRect(
            containerWidthPx = width.toFloat(),
            containerHeightPx = height.toFloat(),
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            mode = displayAspectMode,
        )
        val scaledTextSize = spToPx(DEFAULT_TEXT_SIZE_SP) * (fontScalePercent.coerceIn(1, 400) / 100f)
        if (textSizePx != scaledTextSize) {
            // 宽度缓存只对当前字号有效：换字号必须整体失效，否则旧字号的宽度会被当成新字号的宽度复用
            textSizePx = scaledTextSize
            textWidthCache.evictAll()
        }
        val rect = videoRect
        if (!rect.isValid) {
            layout = DanmakuLayout(emptyList(), 0)
            return
        }
        val filtered = if (blockedKeywords.isEmpty()) allItems else allItems.filterNot(::isBlocked)
        val laneCount = danmakuLaneCount(
            viewHeightPx = displayAreaRect(rect).height,
            textSizePx = scaledTextSize,
            displayAreaPercent = 100,
        )
        layout = layoutDanmaku(
            items = filtered,
            // 与绘制同基准：滚动弹幕在 rect.right 处生成（见 onDraw），轨道判定不能改用 rect.width
            viewWidthPx = rect.right,
            laneCount = laneCount,
            textSizePx = scaledTextSize,
            speedPercent = speedPercent,
            maxOnScreen = danmakuMaxOnScreen(densityPercent),
            textWidthOf = ::measureTextWidth,
        )
    }

    private fun isBlocked(item: DanmakuItem): Boolean {
        val text = item.text
        return blockedKeywords.any { keyword -> text.contains(keyword, ignoreCase = true) }
    }

    private fun measureTextWidth(text: String): Float {
        textWidthCache.get(text)?.let { return it }
        measurePaint.textSize = textSizePx
        val width = measurePaint.measureText(text)
        textWidthCache.put(text, width)
        return width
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
        const val STROKE_ALPHA_FACTOR = 0.55f
        const val TEXT_WIDTH_CACHE_SIZE = 512
    }
}
