/*
 * 创建时间：2026-10-03 22:00:00
 *
 * VplaySlider：项目自控手势的参数滑块。外观与颜色完全交给 Material3 官方渲染
 * （SliderDefaults.Track / SliderDefaults.Thumb），与替换前的 Slider 逐像素一致；
 * 只有手势行为由本文件接管。
 *
 * 为什么不用 Material3 Slider 本体：其触控契约是「按下轨道立即改值」（press-to-seek，
 * 官方行为不可关闭），且落在滑块区域内的手势会被它全部消费。播放器横屏弹层里多条全宽
 * 滑块占满可视区域时，用户上滑找内容必然按到轨道，参数被当场改写并落盘；竖向滑动也
 * 无法传给外层滚动容器。这里保留官方视觉，仅替换手势层。
 *
 * 触控规则（防误触）：
 * - 只有水平拖动（越过 touchSlop 且横向位移占优）才改值，拖动起点不区分轨道/滑块；
 * - 点按（含点轨道）不改值；竖向滑动不改值也不消费手势，交给外层滚动容器滚动；
 * - 拖动中回调 onValueChange（预览），松手或手势取消回调 onValueChangeFinished（落盘）。
 */

package com.vplay.android.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val SliderTouchHeight = 48.dp

@Composable
internal fun VplaySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    colors: SliderColors = SliderDefaults.colors(),
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val interactionSource = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnFinish by rememberUpdatedState(onValueChangeFinished)
    // 转发 lambda 读 rememberUpdatedState：状态对象只建一次，也不会捕获重组时的过期闭包
    val sliderState = remember(steps, valueRange) {
        SliderState(value = value, steps = steps, valueRange = valueRange)
    }
    sliderState.onValueChange = { currentOnValueChange(it) }
    // 外部来源的值变化（如设置从 DataStore 异步载入）同步进状态；拖动中的回写在这里是等值 no-op
    LaunchedEffect(value) {
        if (sliderState.value != value) sliderState.value = value
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var thumbSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(SliderTouchHeight)
            .onSizeChanged { boxSize = it }
            .pointerInput(valueRange, steps, isRtl) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val widthPx = size.width.toFloat()
                    val thumbWidthPx = thumbSize.width.toFloat()
                    val downX = down.position.x
                    val downY = down.position.y
                    var engaged = false
                    var finished = false
                    var press: PressInteraction.Press? = null
                    fun finishGesture() {
                        if (engaged && !finished) {
                            finished = true
                            currentOnFinish()
                        }
                        press?.let {
                            press = null
                            scope.launch { interactionSource.emit(PressInteraction.Release(it)) }
                        }
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dx = change.position.x - downX
                            val dy = change.position.y - downY
                            if (!engaged) {
                                val horizontal = abs(dx)
                                val vertical = abs(dy)
                                if (vertical > viewConfiguration.touchSlop && vertical >= horizontal) {
                                    // 竖向手势不改值也不消费，让外层滚动容器接管
                                    return@awaitEachGesture
                                }
                                if (horizontal > viewConfiguration.touchSlop && horizontal > vertical) {
                                    engaged = true
                                    val p = PressInteraction.Press(down.position)
                                    press = p
                                    scope.launch { interactionSource.emit(p) }
                                } else {
                                    continue
                                }
                            }
                            // 双写：状态更新保证轨道/滑块视觉立即跟随；显式回调保证预览链路不依赖
                            // SliderState.value setter 的触发语义（两条路径对调用方都是幂等快照）
                            val nextValue = sliderValueFromPointerX(
                                pointerX = change.position.x,
                                trackWidthPx = widthPx,
                                thumbWidthPx = thumbWidthPx,
                                valueRange = valueRange,
                                isRtl = isRtl,
                            )
                            sliderState.value = nextValue
                            currentOnValueChange(nextValue)
                            change.consume()
                        }
                    } finally {
                        finishGesture()
                    }
                }
            }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                setProgress { target ->
                    onValueChange(target)
                    onValueChangeFinished()
                    true
                }
            },
    ) {
        SliderDefaults.Track(
            sliderState = sliderState,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center),
            enabled = true,
            colors = colors,
            // 等效于官方 SliderImpl 的留空：滑块宽/2（HandleWidth 4dp）+ ActiveHandleLeadingSpace 6dp。
            // 官方靠内部状态 sliderState.thumbWidth 计算，应用层写不进去；不显式传值时留空偏小，
            // 最小/最大刻度点会顶到轨道圆角边缘，外观与原版不一致。
            thumbTrackGapSize = 8.dp,
        )
        // 位置按值分数算：屏幕坐标（左起）与值空间在 RTL 下相反，与手势映射同一套几何
        val fraction = sliderFractionForValue(sliderState.value, valueRange)
        val screenFraction = if (isRtl) 1f - fraction else fraction
        val thumbLeftPx = (boxSize.width - thumbSize.width).coerceAtLeast(0) * screenFraction
        val thumbTopPx = (boxSize.height - thumbSize.height).coerceAtLeast(0) / 2f
        SliderDefaults.Thumb(
            interactionSource = interactionSource,
            colors = colors,
            enabled = true,
            modifier = Modifier
                .onSizeChanged { thumbSize = it }
                .absoluteOffset {
                    IntOffset(thumbLeftPx.roundToInt(), thumbTopPx.roundToInt())
                },
        )
    }
}

/** 触点 X → 值空间比例（0..1）。与 Material3 轨道几何一致：数值行程在两端各留半个滑块宽。 */
internal fun sliderFractionFromPointerX(
    pointerX: Float,
    trackWidthPx: Float,
    thumbWidthPx: Float,
    isRtl: Boolean,
): Float {
    val half = thumbWidthPx / 2f
    val travel = trackWidthPx - thumbWidthPx
    if (travel <= 0f) return 0f
    val clamped = pointerX.coerceIn(half, trackWidthPx - half)
    val ltrFraction = (clamped - half) / travel
    return if (isRtl) 1f - ltrFraction else ltrFraction
}

internal fun sliderValueFromFraction(
    fraction: Float,
    valueRange: ClosedFloatingPointRange<Float>,
): Float {
    val coerced = fraction.coerceIn(0f, 1f)
    return valueRange.start + (valueRange.endInclusive - valueRange.start) * coerced
}

internal fun sliderValueFromPointerX(
    pointerX: Float,
    trackWidthPx: Float,
    thumbWidthPx: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    isRtl: Boolean,
): Float = sliderValueFromFraction(
    fraction = sliderFractionFromPointerX(pointerX, trackWidthPx, thumbWidthPx, isRtl),
    valueRange = valueRange,
)

/** 当前值 → 值空间比例（0..1）。区间非法（跨度 <= 0）时视为 0，避免除零。 */
internal fun sliderFractionForValue(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
): Float {
    val span = valueRange.endInclusive - valueRange.start
    if (span <= 0f) return 0f
    return ((value - valueRange.start) / span).coerceIn(0f, 1f)
}

/** 值空间比例 → 滑块中心 X（像素）。RTL 下值空间自右向左排列。 */
internal fun sliderThumbCenterX(
    fraction: Float,
    trackWidthPx: Float,
    thumbWidthPx: Float,
    isRtl: Boolean,
): Float {
    val half = thumbWidthPx / 2f
    val travel = (trackWidthPx - thumbWidthPx).coerceAtLeast(0f)
    val ltrX = half + travel * fraction.coerceIn(0f, 1f)
    return if (isRtl) trackWidthPx - ltrX else ltrX
}
