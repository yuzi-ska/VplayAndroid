/*
 * 创建时间：2026-06-30 18:00:00
 *
 * 统一动画规范：全项目非线性缓动 + 时长分档。
 *
 * 为什么分档：人类视觉对 150-300ms 的位移感知自然、跟手；>500ms 拖沓显得卡。
 * 微交互（图标色变、按下）需短才跟手；局部展开/收起中等；页面切换稍长让视线跟上；
 * hero 跨屏位移需最长才不突兀。统一缓动 FastOutSlowInEasing（减速进入）让所有动画
 * 落地有重量感，避免线性动画的机械感。
 *
 * 用法：tween(durationMillis = DURATION_xxx, easing = VplayEmphasizedEasing)
 */

package com.vplay.android.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing

// 统一非线性缓动：减速进入，落地有重量感
val VplayEmphasizedEasing = FastOutSlowInEasing

// 时长档位（毫秒）：快的快、慢的慢，不一刀切
const val DURATION_MICRO = 150   // 微交互：图标颜色、按下反馈，需跟手
const val DURATION_SHORT = 220   // 局部展开/收起、淡入淡出，中等
const val DURATION_MEDIUM = 300  // 页面切换过渡，视线需跟上
const val DURATION_LONG = 450    // hero 共享元素跨屏位移，需久才自然
